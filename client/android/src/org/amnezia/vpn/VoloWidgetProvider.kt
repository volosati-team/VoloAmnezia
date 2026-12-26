package org.amnezia.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import kotlinx.coroutines.runBlocking
import org.amnezia.vpn.protocol.ProtocolState
import org.amnezia.vpn.util.Log

private const val TAG = "VoloWidgetProvider"
const val ACTION_VOLO_TOGGLE_VPN = "org.amnezia.vpn.volo.action.TOGGLE_VPN"
const val ACTION_VOLO_REFRESH_CONFIGS = "org.amnezia.vpn.volo.action.REFRESH_CONFIGS"
const val ACTION_VOLO_UPDATE_APP = "org.amnezia.vpn.volo.action.UPDATE_APP"
const val VOLO_EXTRA_ACTION = "VOLO_ACTION"
const val VOLO_ACTION_REFRESH = "refresh"
const val VOLO_ACTION_UPDATE = "update"
private const val PREFS_NAME = "volo_widget"
private const val PREF_UPDATE_AVAILABLE = "update_available"
private const val COLOR_CONNECTED = 0xFF34C759.toInt()
private const val COLOR_CONNECTING = 0xFFFFB300.toInt()
private const val COLOR_DISCONNECTING = 0xFFFF9500.toInt()
private const val COLOR_OFF = 0xFF8E8E93.toInt()
private const val COLOR_NO_CONFIG = 0xFF48484A.toInt()
private const val COLOR_IDLE_ICON = 0xFFFFFFFF.toInt()
private const val COLOR_UPDATE = 0xFFFFB300.toInt()

class VoloWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        runBlocking { refreshAll(context.applicationContext, VpnStateStore.getVpnState()) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        when (intent.action) {
            ACTION_VOLO_TOGGLE_VPN -> runBlocking { toggleVpn(appContext) }

            ACTION_VOLO_REFRESH_CONFIGS -> launchActivityAction(appContext, VOLO_ACTION_REFRESH)
            ACTION_VOLO_UPDATE_APP -> launchActivityAction(appContext, VOLO_ACTION_UPDATE)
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
            val views = buildViews(context, state)
            for (id in ids) {
                manager.updateAppWidget(id, views)
            }
        }

        private suspend fun toggleVpn(context: Context) {
            val state = VpnStateStore.getVpnState()
            val proto = state.vpnProto
            if (state.serverName == null || proto == null) {
                openApp(context)
                return
            }
            when (state.protocolState) {
                ProtocolState.CONNECTED ->
                    context.sendBroadcast(Intent(ACTION_DISCONNECT).setPackage(context.packageName))
                ProtocolState.DISCONNECTED, ProtocolState.UNKNOWN -> startVpn(context, proto)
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
            }
        }

        fun setUpdateAvailable(context: Context, available: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_UPDATE_AVAILABLE, available)
                .apply()
        }

        fun hasUpdate(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_UPDATE_AVAILABLE, false)

        private fun buildViews(context: Context, state: VpnState): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.volo_widget)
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
            views.setInt(R.id.volo_widget_vpn, "setColorFilter", if (noConfig) COLOR_OFF else statusColor)
            views.setInt(R.id.volo_widget_refresh, "setColorFilter", COLOR_IDLE_ICON)
            views.setInt(
                R.id.volo_widget_update,
                "setColorFilter",
                if (hasUpdate(context)) COLOR_UPDATE else COLOR_IDLE_ICON
            )
            views.setOnClickPendingIntent(R.id.volo_widget_vpn, broadcastIntent(context, ACTION_VOLO_TOGGLE_VPN, 1))
            views.setOnClickPendingIntent(R.id.volo_widget_refresh, broadcastIntent(context, ACTION_VOLO_REFRESH_CONFIGS, 2))
            views.setOnClickPendingIntent(R.id.volo_widget_update, broadcastIntent(context, ACTION_VOLO_UPDATE_APP, 3))
            return views
        }

        private fun broadcastIntent(context: Context, action: String, requestCode: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                Intent(context, VoloWidgetProvider::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        private fun launchActivityAction(context: Context, action: String) {
            context.startActivity(
                Intent(context, AmneziaActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(VOLO_EXTRA_ACTION, action)
                }
            )
        }

        private fun openApp(context: Context) {
            context.startActivity(
                Intent(context, AmneziaActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
