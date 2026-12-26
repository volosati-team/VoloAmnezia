package org.amnezia.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.amnezia.vpn.util.Log
import org.json.JSONArray
import org.json.JSONObject

object VoloUpdater {
    private const val TAG = "VoloUpdater"
    private const val CHANNEL_ID = "volo_update"
    private const val NOTIFICATION_ID = 0x701
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun start(activity: AmneziaActivity) {
        val context = activity.applicationContext
        scope.launch {
            update(context)
        }
    }

    private suspend fun update(context: Context) {
        val configText = VoloRemote.fetchText(VoloRemote.CONFIG_PATH)
        if (configText == null) {
            toast(context, context.getString(R.string.volo_toast_no_connection))
            return
        }
        val config = try {
            JSONObject(configText)
        } catch (e: Exception) {
            Log.w(TAG, "Invalid config: ${e.message}")
            toast(context, context.getString(R.string.volo_toast_update_failed))
            return
        }
        val latestBuild = config.optInt("build", 0)
        VoloWidgetProvider.setUpdateAvailable(context, latestBuild > VoloRemote.APP_BUILD)
        VoloWidgetProvider.refreshAll(context, VpnStateStore.getVpnState())
        if (latestBuild <= VoloRemote.APP_BUILD) {
            toast(context, context.getString(R.string.volo_toast_latest_version, VoloRemote.APP_BUILD))
            return
        }
        val apkUrls = stringList(config.optJSONArray("apk_urls"))
        if (apkUrls.isEmpty()) {
            toast(context, context.getString(R.string.volo_toast_update_failed))
            return
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            toast(context, context.getString(R.string.volo_toast_allow_install))
            mainHandler.post {
                try {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (e: ActivityNotFoundException) {
                    Log.w(TAG, "Unknown sources settings unavailable: ${e.message}")
                }
            }
            return
        }
        val dir = File(context.filesDir, "volo-update").apply { mkdirs() }
        val apkFile = File(dir, "volo-update.apk")
        val partFile = File(dir, "volo-update.apk.part")
        var downloaded = false
        for (url in apkUrls) {
            if (VoloRemote.downloadApk(url, partFile) { percent -> notifyProgress(context, percent) }) {
                if (partFile.renameTo(apkFile)) {
                    downloaded = true
                    break
                }
            }
            partFile.delete()
        }
        cancelProgress(context)
        if (!downloaded) {
            toast(context, context.getString(R.string.volo_toast_update_failed))
            return
        }
        install(context, apkFile)
    }

    private fun install(context: Context, apkFile: File) {
        val uri = try {
            FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, apkFile)
        } catch (e: Exception) {
            Log.e(TAG, "FileProvider failed: ${e.message}")
            toast(context, context.getString(R.string.volo_toast_update_failed))
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = ClipData.newRawUri("apk", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        mainHandler.post {
            try {
                context.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "Package installer unavailable: ${e.message}")
                toast(context, context.getString(R.string.volo_toast_update_failed))
            }
        }
    }

    private fun stringList(array: JSONArray?): List<String> {
        if (array == null) {
            return emptyList()
        }
        val result = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i)
            if (value.isNotEmpty()) {
                result.add(value)
            }
        }
        return result
    }

    private fun toast(context: Context, text: String) {
        mainHandler.post { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
    }

    private fun notifyProgress(context: Context, percent: Int) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.volo_update_channel),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_amnezia_round)
                .setContentTitle(context.getString(R.string.volo_update_downloading))
                .setProgress(100, percent.coerceIn(0, 100), percent <= 0)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .build()
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Progress notification failed: ${e.message}")
        }
    }

    private fun cancelProgress(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }
}
