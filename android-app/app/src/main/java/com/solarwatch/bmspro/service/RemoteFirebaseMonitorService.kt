package com.solarwatch.bmspro.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.solarwatch.bmspro.MainActivity
import com.solarwatch.bmspro.alarm.SocAlarmAudioController
import com.solarwatch.bmspro.sync.RemoteFirebaseDashboardRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Persistent foreground service keeping GIGAPOWERBMS Firebase RTDB & Firestore listeners active
 * even when MainActivity is minimized, screen-locked, or removed from Recent Apps.
 *
 * Uses `remoteMessaging` foregroundServiceType on Android 14/15+ so it is exempt from
 * Android 15 `dataSync` 6-hour timeouts and permitted on BOOT_COMPLETED recovery.
 * Performs ZERO direct Bluetooth scanning or GATT connections.
 */
class RemoteFirebaseMonitorService : Service() {
    companion object {
        private const val TAG = "RemoteMonitorSvc"
        const val CHANNEL_ID = "gigapowerbms_remote_monitor"
        const val NOTIFICATION_ID = 4201
        const val ACTION_START = "com.solarwatch.bmspro.action.START_REMOTE_MONITOR"
        const val ACTION_STOP = "com.solarwatch.bmspro.action.STOP_REMOTE_MONITOR"
        private const val WAKELOCK_RENEW_INTERVAL_MS = 60_000L
        private const val WAKELOCK_TIMEOUT_MS = 5 * 60_000L

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning

        fun ensureStarted(context: Context): Boolean {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, RemoteFirebaseMonitorService::class.java).apply {
                action = ACTION_START
            }
            return runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
                true
            }.onFailure { err ->
                Log.w(TAG, "Unable to start RemoteFirebaseMonitorService: ${err.message}")
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            runCatching {
                appCtx.stopService(Intent(appCtx, RemoteFirebaseMonitorService::class.java))
            }
        }

        fun isBatteryOptimizationExempt(context: Context): Boolean {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
            return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
        }

        fun buildIgnoreBatteryOptimizationIntent(context: Context): Intent =
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }

        fun buildAppBatterySettingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }

        fun isVivoDevice(): Boolean {
            val maker = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
            return maker.contains("vivo") || maker.contains("iqoo")
        }

        fun oemBackgroundGuidance(context: Context): String {
            val exempt = isBatteryOptimizationExempt(context)
            return if (isVivoDevice()) {
                if (exempt) {
                    "Vivo/iQOO detected: Battery optimization is Unrestricted. Also verify Settings > Apps > GIGAPOWERBMS > Battery > Background power consumption = Unrestricted, enable Autostart in iManager, and lock GIGAPOWERBMS in Recent Apps."
                } else {
                    "Vivo/iQOO detected: Tap 'Allow Unrestricted Battery' below, then enable Autostart & Background running in Vivo iManager / App Battery settings so alarms fire while locked or cleared from Recents."
                }
            } else {
                if (exempt) {
                    "Battery optimization is set to Unrestricted for continuous Firebase alarm monitoring."
                } else {
                    "Battery optimization may throttle background listeners when screen-locked. Tap 'Allow Unrestricted Battery' below for reliable alarms."
                }
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeLockJob: Job? = null
    private var snapshotJob: Job? = null
    private var lastNotifSummary: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        _isRunning.value = true
        ensureNotificationChannel()
        startForegroundCompat(
            buildNotification(
                title = "GIGAPOWERBMS Monitor Active",
                body = "Maintaining remote Firebase telemetry & alarm listener..."
            )
        )
        acquireAndRenewWakeLock()

        val repo = RemoteFirebaseDashboardRepository.getInstance(applicationContext)
        runCatching { repo.start() }

        // If the process restarted while an unacknowledged SOC/BMS alarm is active, resume audible playback.
        val unacked = repo.alarmManager.findUnacknowledgedActiveAlarm()
        if (unacked != null && !SocAlarmAudioController.playbackState.value.isPlaying) {
            val (devId, state, cfg) = unacked
            runCatching {
                repo.alarmManager.startAudibleSocAlarm(
                    deviceId = devId,
                    socPercent = state.lastTriggeredSoc ?: cfg.thresholdSoc,
                    packVoltageV = null,
                    config = cfg
                )
            }
        }

        snapshotJob = serviceScope.launch {
            repo.snapshot.collectLatest { snap ->
                val summary = buildStatusSummary(
                    signedIn = snap.auth.signedIn && snap.auth.emailVerified,
                    rtdbConnected = snap.rtdbConnected,
                    gatewayOnline = snap.gatewayHealth().isOnline,
                    deviceId = snap.selectedDeviceId,
                    socPercent = snap.latestTelemetry?.socPercent?.roundToInt(),
                    packVoltageV = snap.latestTelemetry?.packVoltageV
                )
                if (summary != lastNotifSummary) {
                    lastNotifSummary = summary
                    val (title, body) = summary.split("||", limit = 2).let { parts ->
                        parts.getOrElse(0) { "GIGAPOWERBMS Monitor Active" } to
                            parts.getOrElse(1) { "Listening on Firebase RTDB" }
                    }
                    updateNotification(title, body)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        _isRunning.value = true
        ensureNotificationChannel()
        startForegroundCompat(
            buildNotification(
                title = "GIGAPOWERBMS Monitor Active",
                body = lastNotifSummary.substringAfter("||", "Listening on Firebase RTDB")
            )
        )
        runCatching {
            RemoteFirebaseDashboardRepository.getInstance(applicationContext).start()
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Closing MainActivity or swiping from Recent Apps must NOT stop Firebase background monitoring.
        Log.i(TAG, "Task removed from Recents; keeping RemoteFirebaseMonitorService active.")
        runCatching {
            RemoteFirebaseDashboardRepository.getInstance(applicationContext).start()
            updateNotification(
                title = "GIGAPOWERBMS Background Guard",
                body = lastNotifSummary.substringAfter("||", "Active Firebase alarm monitoring in background")
            )
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        _isRunning.value = false
        snapshotJob?.cancel()
        snapshotJob = null
        wakeLockJob?.cancel()
        wakeLockJob = null
        wakeLock?.let { wl ->
            if (wl.isHeld) runCatching { wl.release() }
        }
        wakeLock = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun acquireAndRenewWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GigaPowerBMS:RemoteMonitorWakeLock").apply {
            setReferenceCounted(false)
            runCatching { acquire(WAKELOCK_TIMEOUT_MS) }
        }
        wakeLock = wl
        wakeLockJob?.cancel()
        wakeLockJob = serviceScope.launch {
            while (isActive) {
                delay(WAKELOCK_RENEW_INTERVAL_MS)
                runCatching { wl.acquire(WAKELOCK_TIMEOUT_MS) }
            }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildStatusSummary(
        signedIn: Boolean,
        rtdbConnected: Boolean,
        gatewayOnline: Boolean,
        deviceId: String?,
        socPercent: Int?,
        packVoltageV: Double?
    ): String {
        if (!signedIn) {
            return "GIGAPOWERBMS Monitor Waiting||Open app and sign in to monitor BMS alarms"
        }
        val linkText = when {
            rtdbConnected && gatewayOnline -> "Gateway LIVE"
            rtdbConnected -> "Firebase LIVE · Gateway offline"
            else -> "Reconnecting to Firebase..."
        }
        val socText = if (socPercent != null) {
            val vText = packVoltageV?.let { String.format(java.util.Locale.US, " (%.2fV)", it) } ?: ""
            "SOC $socPercent%$vText"
        } else {
            "Awaiting telemetry"
        }
        val devText = deviceId ?: "Selecting gateway"
        return "GIGAPOWERBMS · $linkText||$devText · $socText · Alarms armed"
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val existing = nm.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Remote BMS Background Monitor",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps Firebase telemetry & low-battery alarm listeners active in the background."
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    private fun updateNotification(title: String, body: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            nm.notify(NOTIFICATION_ID, buildNotification(title, body))
        }
    }

    private fun buildNotification(title: String, body: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            4201,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPending)
            .build()
    }
}
