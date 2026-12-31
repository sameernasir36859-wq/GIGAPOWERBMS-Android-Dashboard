package com.solarwatch.bmspro.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.solarwatch.bmspro.service.RemoteFirebaseMonitorService

/**
 * Resumes remote Firebase telemetry, FCM token sync, and audible low-battery/BMS alarm
 * monitoring after a device reboot or app update. Performs ZERO Bluetooth operations.
 */
class BootRecoveryReceiver : BroadcastReceiver() {
    companion object {
        private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
        private const val ACTION_HTC_QUICKBOOT_POWERON = "com.htc.intent.action.QUICKBOOT_POWERON"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val isBootEvent = action == Intent.ACTION_BOOT_COMPLETED ||
            action == ACTION_QUICKBOOT_POWERON ||
            action == ACTION_HTC_QUICKBOOT_POWERON
        if (!isBootEvent && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val appCtx = context.applicationContext
        runCatching {
            val repo = RemoteFirebaseDashboardRepository.getInstance(appCtx)
            if (isBootEvent && !repo.alarmManager.isAutoStartOnBootEnabled()) {
                return
            }
            repo.start()
            RemoteFirebaseMonitorService.ensureStarted(appCtx)
        }
    }
}
