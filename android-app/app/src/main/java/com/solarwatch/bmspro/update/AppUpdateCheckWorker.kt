package com.solarwatch.bmspro.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.solarwatch.bmspro.MainActivity
import java.util.concurrent.TimeUnit

/**
 * Battery-aware periodic WorkManager task checking GitHub Releases for newer GIGAPOWERBMS APKs.
 *
 * Strictly non-intrusive:
 * - Requires active network connectivity and non-low battery.
 * - Uses its own dedicated notification channel (never interferes with audible SOC battery alarms).
 * - Never touches, pauses, or restarts BLE, gateway, or Firebase services.
 * - Respects the user's "Automatic Update Checks & Notifications" toggle.
 */
class AppUpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val coordinator = AppUpdateCoordinator.getInstance(applicationContext)
        return try {
            val check = coordinator.checkForUpdatesBlocking(manual = false)
            if (check is UpdateCheckResult.UpdateAvailable) {
                val rel = check.release
                if (coordinator.shouldPostNotificationFor(rel.versionCode)) {
                    val posted = postUpdateNotification(rel)
                    if (posted) {
                        coordinator.markNotifiedVersion(rel.versionCode)
                    }
                }
            }
            Result.success()
        } catch (_: Throwable) {
            // Never hammer GitHub or impact battery/gateway operation on transient errors.
            Result.success()
        }
    }

    private fun postUpdateNotification(release: ReleaseUpdateInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }

        ensureNotificationChannel(applicationContext)

        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_UPDATE_CENTER, true)
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            NOTIFICATION_ID,
            openIntent,
            piFlags
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("NEW GIGAPOWERBMS UPDATE AVAILABLE")
            .setContentText("Version ${release.versionName} (code ${release.versionCode}) is ready to verify & install.")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "GIGAPOWERBMS v${release.versionName} (build ${release.versionCode}) is available on GitHub Releases. Tap to open Update Center."
                )
            )
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        return runCatching {
            NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)
    }

    companion object {
        const val UNIQUE_WORK_NAME = "gigapowerbms_periodic_update_check"
        const val CHANNEL_ID = "gigapowerbms_app_updates"
        const val NOTIFICATION_ID = 7104
        const val EXTRA_OPEN_UPDATE_CENTER = "com.solarwatch.bmspro.extra.OPEN_UPDATE_CENTER"

        private fun ensureNotificationChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "App Updates",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifications when a verified GIGAPOWERBMS update is published on GitHub Releases."
            }
            nm.createNotificationChannel(channel)
        }

        fun syncSchedule(context: Context, enabled: Boolean = AppUpdatePreferences(context).isAutoCheckEnabled()) {
            runCatching {
                val wm = WorkManager.getInstance(context.applicationContext)
                if (!enabled) {
                    wm.cancelUniqueWork(UNIQUE_WORK_NAME)
                    return@runCatching
                }
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
                val request = PeriodicWorkRequestBuilder<AppUpdateCheckWorker>(12, TimeUnit.HOURS)
                    .setConstraints(constraints)
                    .build()
                wm.enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            }
        }
    }
}
