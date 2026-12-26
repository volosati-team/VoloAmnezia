package org.amnezia.vpn

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.amnezia.vpn.protocol.ProtocolState
import org.amnezia.vpn.util.Log
import org.amnezia.vpn.util.Prefs
import org.json.JSONObject

const val VOLO_ACTION_AUTO_CONFIG = "auto_config"
const val VOLO_ACTION_PERIODIC_CHECK = "org.amnezia.vpn.volo.action.PERIODIC_CHECK"
private const val TAG = "VoloAutoUpdate"
private const val CONFIG_NOTIFICATION_ID = 0x702
private const val CONFIG_CHANNEL_ID = "volo_config"
private const val DEFAULT_CHECK_MINUTES = 30
private const val MIN_CHECK_MINUTES = 5
private const val ALARM_REQUEST_CODE = 0x1701
private const val KEY_APPLIED_CONFIG_VERSION = "volo_applied_config_version"
private const val KEY_CHECK_MINUTES = "volo_check_minutes"
private const val KEY_SCHEDULED_MINUTES = "volo_scheduled_minutes"
private const val KEY_PROMPTED_BUILD = "volo_prompted_build"
private const val KEY_DOWNLOADED_BUILD = "volo_downloaded_build"
const val KEY_RECONNECT_AFTER_INSTALL = "volo_reconnect_after_install"
const val KEY_RECONNECT_PROTO = "volo_reconnect_proto"

object VoloAutoUpdate {
    fun isGreen(config: JSONObject): Boolean {
        return when (val value = config.opt("update_flag")) {
            is Boolean -> value
            is String -> {
                val text = value.trim()
                text.equals("green", ignoreCase = true) || text.equals("true", ignoreCase = true)
            }
            is Number -> value.toInt() != 0
            else -> false
        }
    }

    fun configVersion(config: JSONObject): Int = config.optInt("config_version", 0)

    private fun checkMinutes(config: JSONObject): Int =
        config.optInt("check_minutes", DEFAULT_CHECK_MINUTES).coerceAtLeast(MIN_CHECK_MINUTES)

    fun appliedConfigVersion(): Int = Prefs.load<Int>(KEY_APPLIED_CONFIG_VERSION)

    fun recordConfigApplied(context: Context, configJson: String) {
        val version = try {
            configVersion(JSONObject(configJson))
        } catch (_: Exception) {
            0
        }
        if (version <= 0) {
            return
        }
        Prefs.save(KEY_APPLIED_CONFIG_VERSION, version)
        cancelConfigNotification(context)
    }

    fun markDownloadedBuild(context: Context, build: Int) {
        Prefs.save(KEY_DOWNLOADED_BUILD, build)
    }

    fun downloadedBuild(): Int = Prefs.load<Int>(KEY_DOWNLOADED_BUILD)

    fun markPromptedBuild(build: Int) {
        Prefs.save(KEY_PROMPTED_BUILD, build)
    }

    fun promptedBuild(): Int = Prefs.load<Int>(KEY_PROMPTED_BUILD)

    suspend fun saveReconnectState() {
        val state = VpnStateStore.getVpnState()
        val proto = state.vpnProto
        val active = state.serverName != null && proto != null &&
            (state.protocolState == ProtocolState.CONNECTED ||
                state.protocolState == ProtocolState.CONNECTING ||
                state.protocolState == ProtocolState.RECONNECTING)
        if (active && proto != null) {
            Prefs.save(KEY_RECONNECT_AFTER_INSTALL, true)
            Prefs.save(KEY_RECONNECT_PROTO, proto.name)
        } else {
            Prefs.save(KEY_RECONNECT_AFTER_INSTALL, false)
        }
    }

    fun schedule(context: Context, force: Boolean = false) {
        val desired = Prefs.load<Int>(KEY_CHECK_MINUTES).let {
            if (it <= 0) DEFAULT_CHECK_MINUTES else it.coerceAtLeast(MIN_CHECK_MINUTES)
        }
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val queryIntent = Intent(context, VoloPeriodicReceiver::class.java).setAction(VOLO_ACTION_PERIODIC_CHECK)
        val existing = PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST_CODE,
            queryIntent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (!force && existing != null && Prefs.load<Int>(KEY_SCHEDULED_MINUTES) == desired) {
            return
        }
        val pendingIntent = existing ?: PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST_CODE,
            queryIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val intervalMs = desired * 60_000L
        try {
            alarmManager.setInexactRepeating(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + minOf(intervalMs, 60_000L),
                intervalMs,
                pendingIntent
            )
            Prefs.save(KEY_SCHEDULED_MINUTES, desired)
        } catch (e: Exception) {
            Log.w(TAG, "Schedule failed: ${e.message}")
        }
    }

    suspend fun check(context: Context) {
        val configText = VoloRemote.fetchText(VoloRemote.CONFIG_PATH) ?: return
        val config = try {
            JSONObject(configText)
        } catch (e: Exception) {
            Log.w(TAG, "Invalid config: ${e.message}")
            return
        }
        val latestBuild = config.optInt("build", 0)
        VoloWidgetProvider.setUpdateAvailable(context, latestBuild > VoloRemote.APP_BUILD)
        VoloWidgetProvider.refreshAll(context, VpnStateStore.getVpnState())
        if (!isGreen(config)) {
            return
        }
        val minutes = checkMinutes(config)
        if (Prefs.load<Int>(KEY_CHECK_MINUTES) != minutes) {
            Prefs.save(KEY_CHECK_MINUTES, minutes)
            schedule(context, force = true)
        }
        val version = configVersion(config)
        if (version > 0 && version != appliedConfigVersion()) {
            val applied = appliedConfigVersion()
            val activity = AmneziaActivity.currentInstance()
            if (activity != null) {
                activity.applyVoloConfigFromAuto(configText, reconnect = applied > 0)
            } else if (applied == 0) {
                Prefs.save(KEY_APPLIED_CONFIG_VERSION, version)
            } else {
                notifyConfigReady(context, version)
            }
        }
        if (latestBuild > VoloRemote.APP_BUILD && promptedBuild() != latestBuild) {
            val apkFile = VoloUpdater.apkFile(context)
            if (downloadedBuild() == latestBuild && apkFile.exists()) {
                if (VoloUpdater.promptInstall(context, apkFile, latestBuild, AmneziaActivity.isForeground())) {
                    markPromptedBuild(latestBuild)
                }
            } else {
                VoloUpdateService.start(context, configText)
            }
        }
    }

    private fun notifyConfigReady(context: Context, version: Int) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CONFIG_CHANNEL_ID,
                        context.getString(R.string.volo_config_channel),
                        NotificationManager.IMPORTANCE_HIGH
                    )
                )
            }
            val intent = Intent(context, AmneziaActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(VOLO_EXTRA_ACTION, VOLO_ACTION_AUTO_CONFIG)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                CONFIG_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CONFIG_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_amnezia_round)
                .setContentTitle(context.getString(R.string.volo_config_ready_title))
                .setContentText(context.getString(R.string.volo_config_ready_text, version))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(context).notify(CONFIG_NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Config notification failed: ${e.message}")
        }
    }

    fun cancelConfigNotification(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(CONFIG_NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }
}

class VoloPeriodicReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != VOLO_ACTION_PERIODIC_CHECK) {
            return
        }
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                VoloAutoUpdate.check(appContext)
            } catch (e: Exception) {
                Log.w("VoloPeriodicReceiver", "Check failed: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }
}

class VoloBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) {
            return
        }
        VoloAutoUpdate.schedule(context.applicationContext, force = true)
    }
}

class VoloPackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val appContext = context.applicationContext
        VoloUpdater.cancelInstallNotification(appContext)
        VoloAutoUpdate.cancelConfigNotification(appContext)
        VoloAutoUpdate.schedule(appContext, force = true)
        if (Prefs.load<Boolean>(KEY_RECONNECT_AFTER_INSTALL)) {
            Prefs.save(KEY_RECONNECT_AFTER_INSTALL, false)
            val proto = try {
                VpnProto.get(Prefs.load<String>(KEY_RECONNECT_PROTO))
            } catch (_: Exception) {
                null
            }
            if (proto != null && android.net.VpnService.prepare(appContext) == null) {
                try {
                    ContextCompat.startForegroundService(appContext, Intent(appContext, proto.serviceClass))
                } catch (e: Exception) {
                    Log.w("VoloPackageReplacedReceiver", "Reconnect failed: ${e.message}")
                }
            }
        }
        VoloWidgetProvider.refreshAll(appContext, kotlinx.coroutines.runBlocking { VpnStateStore.getVpnState() })
    }
}
