package com.solarwatch.bmspro.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.solarwatch.bmspro.ble.BleConnectionManager
import com.solarwatch.bmspro.ble.BleConnectionState
import com.solarwatch.bmspro.ble.BleGatewayRuntime
import com.solarwatch.bmspro.ble.NotificationStatus
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Dedicated foreground service whose SOLE responsibility is keeping an active, user-initiated
 * Bluetooth Low Energy session alive while the screen is off or the app is backgrounded.
 *
 * Strict Bluetooth/Wi-Fi independence guarantees:
 * - ZERO Firebase imports.
 * - ZERO NetworkConnectivityMonitor or Wi-Fi/network-state reads.
 * - Wi-Fi loss, internet outages, or Firebase failures NEVER stop, restart, or alter this service.
 * - NEVER scans, connects, reconnects, or disconnects BluetoothGatt.
 * - Partial WakeLock is renewed atomically without releasing first to avoid an unheld gap.
 */
class BleGatewayService : Service() {
    companion object {
        private const val TAG = "BleGatewayService"
        const val CHANNEL_ID = "solarwatch_ble_keepalive"
        const val NOTIFICATION_ID = 1042
        const val ACTION_START = "com.solarwatch.bmspro.START_BLE_KEEPALIVE"
        const val ACTION_STOP = "com.solarwatch.bmspro.STOP_BLE_KEEPALIVE"
        const val EXTRA_DEVICE_ID = "device_id"
        private const val WAKELOCK_RENEW_MS = 15 * 60 * 1000L
        private const val WAKELOCK_TICK_MS = 60 * 1000L
    }

    private val serviceExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        runCatching {
            Log.e(TAG, "Unhandled BLE keep-alive service exception: ${throwable.message}", throwable)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + serviceExceptionHandler)
    private lateinit var bleManager: BleConnectionManager
    private var wakeLock: PowerManager.WakeLock? = null

    private fun renewWakeLock() {
        runCatching {
            val wl = wakeLock ?: return
            wl.setReferenceCounted(false)
            // Extend timeout directly without releasing first to avoid an unheld wake-lock gap.
            wl.acquire(WAKELOCK_RENEW_MS)
        }.onFailure { err ->
            runCatching { Log.w(TAG, "WakeLock renew failed: ${err.message}") }
        }
    }

    private fun buildNotification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("GIGAPOWERBMS — Bluetooth")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun updateNotification() {
        if (!::bleManager.isInitialized) return
        val snap = bleManager.snapshot.value
        val target = snap.selectedDeviceName ?: snap.selectedDeviceAddress ?: "JK BMS"
        val text = when (snap.connectionState) {
            BleConnectionState.CONNECTED -> {
                val sigSuffix = snap.lastRssiDbm?.let { rssi ->
                    if (rssi < -80) " [WEAK ${rssi} dBm]" else " [${rssi} dBm]"
                } ?: ""
                if (snap.notificationStatus == NotificationStatus.ENABLED) {
                    "Bluetooth CONNECTED: $target$sigSuffix (receiving FFE1 notifications)"
                } else {
                    "Bluetooth CONNECTED: $target$sigSuffix (notifications: ${snap.notificationStatus.label})"
                }
            }
            BleConnectionState.CONNECTING -> "Bluetooth CONNECTING — WAITING FOR ANDROID: $target"
            BleConnectionState.DEVICE_SELECTED -> "Bluetooth DEVICE SELECTED: $target (press CONNECT)"
            BleConnectionState.SCANNING -> "Bluetooth SCANNING for BLE devices..."
            BleConnectionState.DISCONNECTED -> "Bluetooth DISCONNECTED — USER ACTION REQUIRED"
        }
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    override fun onCreate() {
        super.onCreate()
        bleManager = BleGatewayRuntime.bleConnectionManager(applicationContext)
        BleGatewayRuntime.setGatewayServiceActive(true)
        createNotificationChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SolarWatch::BmsBleWakeLock").apply {
            setReferenceCounted(false)
        }
        renewWakeLock()

        serviceScope.launch {
            var lastKey = ""
            bleManager.snapshot.collect { snap ->
                val key = "${snap.connectionState}|${snap.notificationStatus}|${snap.selectedDeviceAddress}"
                if (key != lastKey) {
                    lastKey = key
                    updateNotification()
                }
            }
        }

        // Renew partial WakeLock periodically for uninterrupted screen-off BLE frame reception.
        serviceScope.launch {
            while (isActive) {
                delay(WAKELOCK_TICK_MS)
                renewWakeLock()
            }
        }

        // Evaluate native low-battery alarm strictly on fresh live BLE hardware frames.
        // Completely independent of Wi-Fi, Internet, Firebase, and Auth.
        val alarmManager = BleGatewayRuntime.lowBatteryAlarmManager(applicationContext)
        val telemetryRepo = BleGatewayRuntime.telemetryRepository()
        serviceScope.launch {
            telemetryRepo.telemetryEvents.collect { frame ->
                val snap = bleManager.snapshot.value
                val deviceId = snap.selectedDeviceAddress
                    ?.replace(":", "_")
                    ?.trim()
                    ?.ifEmpty { null }
                    ?: "jk_bms_unit"
                val frameTs = if (frame.receivedAtWallMs > 0L) frame.receivedAtWallMs else System.currentTimeMillis()
                val result = alarmManager.evaluateLiveTelemetry(
                    deviceId = deviceId,
                    socPercent = frame.socPercent,
                    packVoltageV = frame.packVoltageV,
                    frameTimestampWallMs = frameTs,
                    bleConnected = snap.connectionState == BleConnectionState.CONNECTED
                )
                when (result.action) {
                    com.solarwatch.bmspro.alarm.AlarmEvaluationAction.TRIGGER -> {
                        val cfg = alarmManager.loadConfig(deviceId)
                        alarmManager.saveState(deviceId, result.nextState)
                        alarmManager.startAudibleSocAlarm(
                            deviceId = deviceId,
                            socPercent = frame.socPercent,
                            packVoltageV = frame.packVoltageV,
                            config = cfg
                        )
                    }
                    com.solarwatch.bmspro.alarm.AlarmEvaluationAction.REARM -> {
                        alarmManager.saveState(deviceId, result.nextState)
                        if (alarmManager.playbackState.value.isPlaying && !alarmManager.playbackState.value.isTest) {
                            alarmManager.stopActiveAlarm(deviceId, markAcknowledged = false)
                        }
                    }
                    com.solarwatch.bmspro.alarm.AlarmEvaluationAction.NONE -> Unit
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        renewWakeLock()
        val startedForeground = runCatching {
            startForeground(NOTIFICATION_ID, buildNotification("Keeping active Bluetooth link alive..."))
            true
        }.onFailure { err ->
            // On Android 14/15 background restarts without foreground eligibility, exit safely without touching BLE.
            runCatching { Log.e(TAG, "Unable to enter foreground mode: ${err.message}", err) }
            stopSelf()
        }.getOrDefault(false)
        if (!startedForeground) {
            return START_NOT_STICKY
        }
        updateNotification()
        // START_STICKY keeps the BLE keep-alive service eligible to resume without auto-scanning or auto-connecting.
        return START_STICKY
    }

    override fun onDestroy() {
        BleGatewayRuntime.setGatewayServiceActive(false)
        if (wakeLock?.isHeld == true) runCatching { wakeLock?.release() }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "GIGAPOWERBMS BLE Keep-Alive Service",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }
}
