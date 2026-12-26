package org.amnezia.vpn

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.amnezia.vpn.util.Log

class VoloUpdateService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var handling = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (handling) {
            return START_NOT_STICKY
        }
        handling = true
        val configText = intent?.getStringExtra(EXTRA_CONFIG)
        if (configText == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(VoloUpdater.SERVICE_NOTIFICATION_ID, VoloUpdater.progressNotification(this, 0))
        scope.launch {
            try {
                VoloUpdater.runAutoUpdate(applicationContext, configText)
            } catch (e: Exception) {
                Log.w("VoloUpdateService", "Update failed: ${e.message}")
            } finally {
                stopForeground(Service.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "VoloUpdateService"
        private const val EXTRA_CONFIG = "volo_config"

        @Volatile
        private var running = false

        fun start(context: Context, configText: String) {
            if (running) {
                return
            }
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, VoloUpdateService::class.java).putExtra(EXTRA_CONFIG, configText)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Start failed: ${e.message}")
            }
        }
    }
}
