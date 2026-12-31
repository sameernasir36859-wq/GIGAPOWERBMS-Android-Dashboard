package com.solarwatch.bmspro.ble

import android.content.Context
import com.solarwatch.bmspro.data.TelemetryRepository
import com.solarwatch.bmspro.sync.FirebaseSyncRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Application-scoped singleton locator connecting the decoupled layers:
 * - TelemetryRepository (pure Kotlin data streams; zero Bluetooth, zero Firebase, zero network)
 * - BleScanner & BleConnectionManager (pure manual BLE; zero Firebase, zero network)
 * - JkCommandDispatcher (pure JK02 register translation; zero Firebase, zero network)
 * - FirebaseSyncRepository (owns Firebase sync, Room offline persistence, and NetworkConnectivityMonitor)
 *
 * Note: This locator intentionally references FirebaseSyncRepository to provide a single instance
 * app-wide. None of the BLE or telemetry classes call back into FirebaseSyncRepository or read
 * network availability.
 */
object BleGatewayRuntime {
    @Volatile
    private var telemetryRepositoryInstance: TelemetryRepository? = null

    @Volatile
    private var scannerInstance: BleScanner? = null

    @Volatile
    private var connectionManagerInstance: BleConnectionManager? = null

    @Volatile
    private var commandDispatcherInstance: JkCommandDispatcher? = null

    @Volatile
    private var syncRepositoryInstance: FirebaseSyncRepository? = null

    @Volatile
    private var alarmManagerInstance: com.solarwatch.bmspro.alarm.LowBatteryAlarmManager? = null

    private val _gatewayServiceActive = MutableStateFlow(false)
    val gatewayServiceActive: StateFlow<Boolean> = _gatewayServiceActive

    private val _activeCloudDeviceId = MutableStateFlow<String?>(null)
    val activeCloudDeviceId: StateFlow<String?> = _activeCloudDeviceId

    private val _lastCloudError = MutableStateFlow<String?>(null)
    val lastCloudError: StateFlow<String?> = _lastCloudError

    private val _networkAvailable = MutableStateFlow(false)
    val networkAvailable: StateFlow<Boolean> = _networkAvailable

    fun telemetryRepository(): TelemetryRepository =
        telemetryRepositoryInstance ?: synchronized(this) {
            telemetryRepositoryInstance ?: TelemetryRepository().also {
                telemetryRepositoryInstance = it
            }
        }

    fun bleScanner(context: Context): BleScanner =
        scannerInstance ?: synchronized(this) {
            scannerInstance ?: BleScanner(context.applicationContext).also {
                scannerInstance = it
            }
        }

    fun bleConnectionManager(context: Context): BleConnectionManager =
        connectionManagerInstance ?: synchronized(this) {
            val appCtx = context.applicationContext
            connectionManagerInstance ?: BleConnectionManager(
                context = appCtx,
                scanner = bleScanner(appCtx),
                telemetryRepository = telemetryRepository()
            ).also {
                connectionManagerInstance = it
            }
        }

    fun commandDispatcher(context: Context): JkCommandDispatcher =
        commandDispatcherInstance ?: synchronized(this) {
            commandDispatcherInstance ?: JkCommandDispatcher(
                bleManager = bleConnectionManager(context.applicationContext)
            ).also {
                commandDispatcherInstance = it
            }
        }

    fun syncRepository(): FirebaseSyncRepository =
        syncRepositoryInstance ?: synchronized(this) {
            syncRepositoryInstance ?: FirebaseSyncRepository().also {
                syncRepositoryInstance = it
            }
        }

    fun lowBatteryAlarmManager(context: Context): com.solarwatch.bmspro.alarm.LowBatteryAlarmManager =
        alarmManagerInstance ?: synchronized(this) {
            alarmManagerInstance ?: com.solarwatch.bmspro.alarm.LowBatteryAlarmManager(
                context = context.applicationContext
            ).also {
                alarmManagerInstance = it
            }
        }

    /**
     * Initializes persistent Room offline storage, network monitoring, and independent
     * TelemetryRepository stream consumption inside FirebaseSyncRepository.
     *
     * Performs ZERO Bluetooth scans, connections, disconnections, or service restarts.
     */
    fun initializeCloudSync(context: Context) {
        val appCtx = context.applicationContext
        val ble = bleConnectionManager(appCtx)
        val repo = telemetryRepository()
        val sync = syncRepository()
        sync.attachPersistentStoreAndNetworkMonitor(
            context = appCtx,
            onMaxSequenceRecovered = { maxSeq -> ble.seedSequenceAtLeast(maxSeq) }
        )
        sync.bindTelemetryStreams(
            telemetryRepository = repo,
            connectionSnapshot = ble.snapshot,
            commandExecutor = commandDispatcher(appCtx),
            bleStateMapper = { state -> ble.toCloudBleState(state) }
        )
    }

    fun setGatewayServiceActive(active: Boolean) {
        _gatewayServiceActive.value = active
    }

    fun setActiveCloudDeviceId(deviceId: String?) {
        _activeCloudDeviceId.value = deviceId
    }

    fun setNetworkAvailable(available: Boolean) {
        _networkAvailable.value = available
    }

    fun isNetworkAvailable(): Boolean = _networkAvailable.value

    private val errorLock = Any()
    private val channelErrors = linkedMapOf<String, String>()

    fun setLastCloudError(error: String?, channel: String = "general") {
        synchronized(errorLock) {
            if (error.isNullOrBlank()) {
                if (channel == "general") {
                    channelErrors.clear()
                } else {
                    channelErrors.remove(channel)
                    channelErrors.remove("general")
                }
            } else {
                channelErrors[channel] = error.trim()
            }
            _lastCloudError.value = if (channelErrors.isEmpty()) {
                null
            } else {
                channelErrors.entries.joinToString(" | ") { (ch, msg) ->
                    if (ch == "general") msg else "[$ch] $msg"
                }
            }
        }
    }

    fun getChannelError(channel: String): String? = synchronized(errorLock) {
        channelErrors[channel]
    }
}
