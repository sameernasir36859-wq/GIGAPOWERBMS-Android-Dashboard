package com.solarwatch.bmspro.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.solarwatch.bmspro.ble.BleGatewayRuntime

/**
 * Reliable notification action receiver for STOP ALARM / ACKNOWLEDGE.
 *
 * BroadcastReceivers execute directly from notification actions on Android 10-15 even
 * when MainActivity is closed/destroyed or the phone screen is locked, ensuring the
 * user can always stop the sounding alarm without opening the dashboard.
 */
class SocAlarmActionReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "SocAlarmActionRx"
        const val ACTION_STOP_ALARM = "com.solarwatch.bmspro.action.RECEIVER_STOP_SOC_ALARM"
        const val ACTION_ACKNOWLEDGE_ALARM = "com.solarwatch.bmspro.action.RECEIVER_ACK_SOC_ALARM"
        const val EXTRA_DEVICE_ID = "extra_device_id"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != ACTION_STOP_ALARM && action != ACTION_ACKNOWLEDGE_ALARM) return
        val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID)?.takeIf { it.isNotBlank() }
        Log.i(TAG, "Received $action from notification for device=${deviceId ?: "active"}")
        runCatching {
            BleGatewayRuntime.lowBatteryAlarmManager(context.applicationContext)
                .stopActiveAlarm(deviceId, markAcknowledged = true)
        }.onFailure { err ->
            Log.e(TAG, "Failed handling $action: ${err.message}", err)
        }
    }
}
