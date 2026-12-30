package org.amnezia.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlinx.coroutines.runBlocking
import org.amnezia.vpn.protocol.ProtocolState
import org.amnezia.vpn.util.Log

private const val TAG = "VoloWidgetProvider"
const val ACTION_VOLO_TOGGLE_VPN = "org.amnezia.vpn.volo.action.TOGGLE_VPN"
const val ACTION_VOLO_REFRESH_CONFIGS = "org.amnezia.vpn.volo.action.REFRESH_CONFIGS"
const val ACTION_VOLO_UPDATE_APP = "org.amnezia.vpn.volo.action.UPDATE_APP"
const val VOLO_EXTRA_ACTION = "VOLO_ACTION"
const val VOLO_ACTION_VPN = "vpn"
const val VOLO_ACTION_REFRESH = "refresh"
const val VOLO_ACTION_UPDATE = "update"
private const val PREFS_NAME = "volo_widget"
private const val PREF_UPDATE_AVAILABLE = "update_available"
private const val PREF_RUNNING_ACTION = "running_action"
private const val PREF_RESULT_ACTION = "result_action"
private const val PREF_RESULT_SUCCESS = "result_success"
private const val COLOR_CONNECTED = 0xFF34C759.toInt()
private const val COLOR_CONNECTING = 0xFFFFB300.toInt()
private const val COLOR_DISCONNECTING = 0xFFFF9500.toInt()
private const val COLOR_OFF = 0xFF8E8E93.toInt()
private const val COLOR_NO_CONFIG = 0xFF48484A.toInt()
private const val COLOR_IDLE_ICON = 0xFFFFFFFF.toInt()
private const val COLOR_UPDATE = 0xFFFFB300.toInt()
private const val COLOR_ERROR = 0xFFFF3B30.toInt()

class VoloWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        runBlocking { refreshAll(context.applicationContext, VpnStateStore.getVpnState()) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        when (intent.action) {
            ACTION_VOLO_TOGGLE_VPN -> runBlocking { toggleVpn(appContext) }
            ACTION_VOLO_REFRESH_CONFIGS -> {
                beginAction(appContext, VOLO_ACTION_REFRESH)
                launchActivityAction(appContext, VOLO_ACTION_REFRESH)
            }
            ACTION_VOLO_UPDATE_APP -> VoloUpdater.start(appContext)
            else -> super.onReceive(context, intent)
        }
    }

    companion object {
        fun refreshAll(context: Context, state: VpnState) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, VoloWidgetProvider::class.java))
            if (ids.isEmpty()) {
                return
            }
            val prefs = widgetPrefs(context)
            if (prefs.getString(PREF_RUNNING_ACTION, null) == VOLO_ACTION_VPN &&
                (state.protocolState == ProtocolState.CONNECTED || state.protocolState == ProtocolState.DISCONNECTED)
            ) {
                prefs.edit()
                    .remove(PREF_RUNNING_ACTION)
                    .remove(PREF_RESULT_ACTION)
                    .apply()
            }
            val views = buildViews(context, state)
            for (id in ids) {
                manager.updateAppWidget(id, views)
            }
        }

        fun beginAction(context: Context, action: String) {
            widgetPrefs(context).edit()
                .putString(PREF_RUNNING_ACTION, action)
                .remove(PREF_RESULT_ACTION)
                .apply()
            runBlocking { refreshAll(context, VpnStateStore.getVpnState()) }
        }

        fun finishAction(context: Context, action: String, success: Boolean) {
            val prefs = widgetPrefs(context)
            prefs.edit()
                .remove(PREF_RUNNING_ACTION)
                .putString(PREF_RESULT_ACTION, action)
                .putBoolean(PREF_RESULT_SUCCESS, success)
                .apply()
            runBlocking { refreshAll(context, VpnStateStore.getVpnState()) }
        }

        private suspend fun toggleVpn(context: Context) {
            val state = VpnStateStore.getVpnState()
            val proto = state.vpnProto
            if (state.serverName == null || proto == null) {
                openApp(context)
                return
            }
            when (state.protocolState) {
                ProtocolState.CONNECTED -> {
                    widgetPrefs(context).edit().putString(PREF_RUNNING_ACTION, VOLO_ACTION_VPN).apply()
                    refreshAll(context, state.copy(protocolState = ProtocolState.DISCONNECTING))
                    context.sendBroadcast(Intent(ACTION_DISCONNECT).setPackage(context.packageName))
                }
                ProtocolState.DISCONNECTED, ProtocolState.UNKNOWN -> {
                    widgetPrefs(context).edit().putString(PREF_RUNNING_ACTION, VOLO_ACTION_VPN).apply()
                    refreshAll(context, state.copy(protocolState = ProtocolState.CONNECTING))
                    startVpn(context, proto)
                }
                else -> {}
            }
        }

        private fun startVpn(context: Context, proto: VpnProto) {
            if (VpnService.prepare(context) != null) {
                context.startActivity(
                    Intent(context, VpnRequestActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra(EXTRA_PROTOCOL, proto)
                    }
                )
                return
            }
            try {
                ContextCompat.startForegroundService(context, Intent(context, proto.serviceClass))
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start VPN service: $e")
                finishAction(context, VOLO_ACTION_VPN, false)
                showToast(context, R.string.volo_toast_vpn_failed)
            }
        }

        fun setUpdateAvailable(context: Context, available: Boolean) {
            widgetPrefs(context).edit().putBoolean(PREF_UPDATE_AVAILABLE, available).apply()
        }

        fun hasUpdate(context: Context): Boolean =
            widgetPrefs(context).getBoolean(PREF_UPDATE_AVAILABLE, false)

        private fun widgetPrefs(context: Context): SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        private fun buildViews(context: Context, state: VpnState): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.volo_widget)
            val prefs = widgetPrefs(context)
            val runningAction = prefs.getString(PREF_RUNNING_ACTION, null)
            val resultAction = prefs.getString(PREF_RESULT_ACTION, null)
            val resultSuccess = prefs.getBoolean(PREF_RESULT_SUCCESS, false)
            val noConfig = state.serverName == null || state.vpnProto == null
            val statusRes = when {
                noConfig -> R.string.volo_widget_state_no_config
                state.protocolState == ProtocolState.CONNECTED -> R.string.volo_widget_state_connected
                state.protocolState == ProtocolState.CONNECTING ||
                    state.protocolState == ProtocolState.RECONNECTING -> R.string.volo_widget_state_connecting
                state.protocolState == ProtocolState.DISCONNECTING -> R.string.volo_widget_state_disconnecting
                else -> R.string.volo_widget_state_disconnected
            }
            val statusColor = when {
                noConfig -> COLOR_NO_CONFIG
                state.protocolState == ProtocolState.CONNECTED -> COLOR_CONNECTED
                state.protocolState == ProtocolState.CONNECTING ||
                    state.protocolState == ProtocolState.RECONNECTING -> COLOR_CONNECTING
                state.protocolState == ProtocolState.DISCONNECTING -> COLOR_DISCONNECTING
                else -> COLOR_OFF
            }
            views.setInt(R.id.volo_widget_state, "setColorFilter", statusColor)
            views.setContentDescription(R.id.volo_widget_state, context.getString(statusRes))
            views.setInt(
                R.id.volo_widget_vpn,
                "setColorFilter",
                when {
                    noConfig -> COLOR_OFF
                    runningAction == VOLO_ACTION_VPN -> statusColor
                    resultAction == VOLO_ACTION_VPN && !resultSuccess -> COLOR_ERROR
                    else -> statusColor
                }
            )
            views.setInt(
                R.id.volo_widget_refresh,
                "setColorFilter",
                actionColor(runningAction, resultAction, resultSuccess, VOLO_ACTION_REFRESH, COLOR_IDLE_ICON)
            )
            views.setInt(
                R.id.volo_widget_update,
                "setColorFilter",
                actionColor(
                    runningAction,
                    resultAction,
                    resultSuccess,
                    VOLO_ACTION_UPDATE,
                    if (hasUpdate(context)) COLOR_UPDATE else COLOR_IDLE_ICON
                )
            )
            views.setOnClickPendingIntent(R.id.volo_widget_vpn, broadcastIntent(context, ACTION_VOLO_TOGGLE_VPN, 1))
            views.setOnClickPendingIntent(R.id.volo_widget_refresh, broadcastIntent(context, ACTION_VOLO_REFRESH_CONFIGS, 2))
            views.setOnClickPendingIntent(R.id.volo_widget_update, broadcastIntent(context, ACTION_VOLO_UPDATE_APP, 3))
            return views
        }

        private fun actionColor(
            runningAction: String?,
            resultAction: String?,
            resultSuccess: Boolean,
            action: String,
            idleColor: Int
        ): Int = when {
            runningAction == action -> COLOR_CONNECTING
            resultAction == action -> if (resultSuccess) COLOR_CONNECTED else COLOR_ERROR
            else -> idleColor
        }

        private fun broadcastIntent(context: Context, action: String, requestCode: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, VoloWidgetProvider::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        private fun launchActivityAction(context: Context, action: String) {
            try {
                context.startActivity(
                    Intent(context, AmneziaActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra(VOLO_EXTRA_ACTION, action)
                    }
                )
            } catch (e: Exception) {
                Log.w(TAG, "Config refresh launch failed: ${e.message}")
                finishAction(context, action, false)
                showToast(context, R.string.volo_toast_config_failed)
            }
        }

        private fun openApp(context: Context) {
            context.startActivity(
                Intent(context, AmneziaActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }

        private fun showToast(context: Context, textRes: Int) {
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, textRes, Toast.LENGTH_LONG).show()
            }
        }
    }
}
