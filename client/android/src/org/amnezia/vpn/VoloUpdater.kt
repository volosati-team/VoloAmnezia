package org.amnezia.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
    private const val READY_CHANNEL_ID = "volo_update_ready"
    const val PROGRESS_NOTIFICATION_ID = 0x701
    const val SERVICE_NOTIFICATION_ID = 0x703
    private const val READY_NOTIFICATION_ID = 0x704
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun start(context: Context) {
        val appContext = context.applicationContext
        VoloWidgetProvider.beginAction(appContext, VOLO_ACTION_UPDATE)
        toast(appContext, appContext.getString(R.string.volo_toast_update_started))
        scope.launch {
            try {
                update(appContext)
            } catch (e: Exception) {
                Log.w(TAG, "Manual update failed: ${e.message}")
                VoloWidgetProvider.finishAction(appContext, VOLO_ACTION_UPDATE, false)
                toast(appContext, appContext.getString(R.string.volo_toast_update_failed))
            }
        }
    }

    fun apkFile(context: Context): File =
        File(File(context.filesDir, "volo-update").apply { mkdirs() }, "volo-update.apk")

    private fun finishManual(context: Context, success: Boolean, message: String) {
        VoloWidgetProvider.finishAction(context, VOLO_ACTION_UPDATE, success)
        toast(context, message)
    }

    private suspend fun update(context: Context) {
        val configText = VoloRemote.fetchText(VoloRemote.CONFIG_PATH)
        if (configText == null) {
            finishManual(context, false, context.getString(R.string.volo_toast_no_connection))
            return
        }
        val config = try {
            JSONObject(configText)
        } catch (e: Exception) {
            Log.w(TAG, "Invalid config: ${e.message}")
            finishManual(context, false, context.getString(R.string.volo_toast_update_failed))
            return
        }
        val latestBuild = config.optInt("build", 0)
        VoloWidgetProvider.setUpdateAvailable(context, latestBuild > VoloRemote.APP_BUILD)
        VoloWidgetProvider.refreshAll(context, VpnStateStore.getVpnState())
        if (latestBuild <= VoloRemote.APP_BUILD) {
            finishManual(context, true, context.getString(R.string.volo_toast_latest_version, VoloRemote.APP_BUILD))
            return
        }
        val apkUrls = stringList(config.optJSONArray("apk_urls"))
        if (apkUrls.isEmpty()) {
            finishManual(context, false, context.getString(R.string.volo_toast_update_failed))
            return
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            finishManual(context, false, context.getString(R.string.volo_toast_allow_install))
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
        val apkFile = apkFile(context)
        val partFile = File(apkFile.parentFile, "volo-update.apk.part")
        var downloaded = false
        for (url in apkUrls) {
            if (VoloRemote.downloadApk(url, partFile) { percent ->
                    notifyProgress(context, PROGRESS_NOTIFICATION_ID, percent)
                }
            ) {
                if (partFile.renameTo(apkFile)) {
                    downloaded = true
                    break
                }
            }
            partFile.delete()
        }
        cancelProgress(context, PROGRESS_NOTIFICATION_ID)
        if (!downloaded) {
            finishManual(context, false, context.getString(R.string.volo_toast_update_failed))
            return
        }
        VoloAutoUpdate.markDownloadedBuild(context, latestBuild)
        if (install(context, apkFile)) {
            VoloAutoUpdate.markPromptedBuild(latestBuild)
            VoloAutoUpdate.saveReconnectState()
            finishManual(context, true, context.getString(R.string.volo_toast_update_downloaded))
        } else {
            finishManual(context, false, context.getString(R.string.volo_toast_update_failed))
        }
    }

    suspend fun runAutoUpdate(context: Context, configText: String) {
        val config = try {
            JSONObject(configText)
        } catch (e: Exception) {
            Log.w(TAG, "Invalid config: ${e.message}")
            return
        }
        val latestBuild = config.optInt("build", 0)
        if (latestBuild <= VoloRemote.APP_BUILD) {
            return
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            notifyInstallPermission(context)
            return
        }
        val apkUrls = stringList(config.optJSONArray("apk_urls"))
        if (apkUrls.isEmpty()) {
            return
        }
        val apkFile = apkFile(context)
        val partFile = File(apkFile.parentFile, "volo-update.apk.part")
        var downloaded = false
        for (url in apkUrls) {
            if (VoloRemote.downloadApk(url, partFile) { percent ->
                    notifyProgress(context, SERVICE_NOTIFICATION_ID, percent)
                }
            ) {
                if (partFile.renameTo(apkFile)) {
                    downloaded = true
                    break
                }
            }
            partFile.delete()
        }
        if (!downloaded) {
            return
        }
        VoloAutoUpdate.markDownloadedBuild(context, latestBuild)
        VoloAutoUpdate.saveReconnectState()
        if (promptInstall(context, apkFile, latestBuild, AmneziaActivity.isForeground())) {
            VoloAutoUpdate.markPromptedBuild(latestBuild)
        }
    }

    fun promptInstall(context: Context, apkFile: File, build: Int, foreground: Boolean): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            notifyInstallPermission(context)
            return false
        }
        if (foreground || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return install(context, apkFile)
        }
        notifyInstallReady(context, apkFile, build)
        return true
    }

    private fun installIntent(context: Context, apkFile: File): Intent? {
        val uri = try {
            FileProvider.getUriForFile(context, FILE_PROVIDER_AUTHORITY, apkFile)
        } catch (e: Exception) {
            Log.e(TAG, "FileProvider failed: ${e.message}")
            return null
        }
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = ClipData.newRawUri("apk", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun install(context: Context, apkFile: File): Boolean {
        val intent = installIntent(context, apkFile) ?: return false
        mainHandler.post {
            try {
                context.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "Package installer unavailable: ${e.message}")
                toast(context, context.getString(R.string.volo_toast_update_failed))
            }
        }
        return true
    }

    private fun notifyInstallReady(context: Context, apkFile: File, build: Int) {
        val intent = installIntent(context, apkFile) ?: return
        try {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        READY_CHANNEL_ID,
                        context.getString(R.string.volo_update_ready_channel),
                        NotificationManager.IMPORTANCE_HIGH
                    )
                )
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                READY_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, READY_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_amnezia_round)
                .setContentTitle(context.getString(R.string.volo_update_ready_title))
                .setContentText(context.getString(R.string.volo_update_ready_text, build))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(context).notify(READY_NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Install notification failed: ${e.message}")
        }
    }

    private fun notifyInstallPermission(context: Context) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        READY_CHANNEL_ID,
                        context.getString(R.string.volo_update_ready_channel),
                        NotificationManager.IMPORTANCE_HIGH
                    )
                )
            }
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pendingIntent = PendingIntent.getActivity(
                context,
                READY_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, READY_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_amnezia_round)
                .setContentTitle(context.getString(R.string.volo_update_ready_title))
                .setContentText(context.getString(R.string.volo_toast_allow_install))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()
            NotificationManagerCompat.from(context).notify(READY_NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            Log.w(TAG, "Permission notification failed: ${e.message}")
        }
    }

    fun cancelInstallNotification(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(READY_NOTIFICATION_ID)
        } catch (_: Exception) {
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

    fun progressNotification(context: Context, percent: Int): android.app.Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.volo_update_channel),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_amnezia_round)
            .setContentTitle(context.getString(R.string.volo_update_downloading))
            .setProgress(100, percent.coerceIn(0, 100), percent <= 0)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    private fun notifyProgress(context: Context, notificationId: Int, percent: Int) {
        try {
            NotificationManagerCompat.from(context).notify(notificationId, progressNotification(context, percent))
        } catch (e: Exception) {
            Log.w(TAG, "Progress notification failed: ${e.message}")
        }
    }

    private fun cancelProgress(context: Context, notificationId: Int) {
        try {
            NotificationManagerCompat.from(context).cancel(notificationId)
        } catch (_: Exception) {
        }
    }
}
