package com.solarwatch.bmspro.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import com.solarwatch.bmspro.protocol.JkAckFrame
import com.solarwatch.bmspro.protocol.JkDeviceInfoFrame
import com.solarwatch.bmspro.protocol.JkSettingsFrame
import java.util.Locale

/**
 * Strict, single-attempt manual Bluetooth connection state machine:
 *   DISCONNECTED -> SCANNING -> DEVICE_SELECTED -> CONNECTING -> CONNECTED
 *
 * - RSSI NEVER drives state transitions, disconnects, or reconnects.
 * - Missing telemetry notifications NEVER change CONNECTED to DISCONNECTED.
 * - Only genuine Android GATT disconnect/failure or manual DISCONNECT leaves CONNECTED.
 */
enum class BleConnectionState {
    DISCONNECTED,
    SCANNING,
    DEVICE_SELECTED,
    CONNECTING,
    CONNECTED
}

/**
 * Diagnostic-only BLE signal quality classification.
 */
enum class BleSignalQuality {
    UNKNOWN,
    GOOD,
    WEAK
}

/**
 * Truthful CCCD notification subscription status.
 * ENABLED is set ONLY after onDescriptorWrite() returns GATT_SUCCESS.
 */
enum class NotificationStatus(val label: String) {
    DISABLED("Disabled"),
    ENABLING("Enabling..."),
    ENABLED("Enabled (GATT_SUCCESS)"),
    FAILED("Failed")
}

data class ScannedBleDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val advertisedServiceUuids: List<String> = emptyList(),
    val isLikelyJkBms: Boolean = false,
    val isUnnamed: Boolean = false,
    val lastSeenWallMs: Long = System.currentTimeMillis()
)

data class BleScanStatus(
    val isScanning: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val permissionsRequired: Boolean = false,
    val bluetoothDisabled: Boolean = false,
    val locationDisabled: Boolean = false
)

data class BleCharInfo(
    val uuid: String,
    val properties: List<String>,
    val hasCccd: Boolean
)

data class BleServiceInfo(
    val serviceUuid: String,
    val characteristics: List<BleCharInfo>
)

data class BleGattEvent(
    val timestampWallMs: Long,
    val operation: String,
    val ok: Boolean,
    val status: String,
    val detail: String
)

data class BleSnapshot(
    val connectionState: BleConnectionState = BleConnectionState.DISCONNECTED,
    val selectedDeviceName: String? = null,
    val selectedDeviceAddress: String? = null,
    val lastRssiDbm: Int? = null,
    val rssiUpdatedAtWallMs: Long? = null,
    val signalWarning: String? = null,
    val connectionAttemptCount: Int = 0,
    val servicesDiscovered: Boolean = false,
    val discoveredServices: List<BleServiceInfo> = emptyList(),
    val selectedServiceUuid: String? = null,
    val selectedCharUuid: String? = null,
    val selectedCharProperties: List<String> = emptyList(),
    val notificationStatus: NotificationStatus = NotificationStatus.DISABLED,
    val notificationDetail: String = "Disabled",
    val bytesReceived: Long = 0L,
    val notificationCount: Long = 0L,
    val validPacketCount: Long = 0L,
    val invalidPacketCount: Long = 0L,
    val checksumFailures: Long = 0L,
    val lastPacketWallMs: Long? = null,
    val lastPacketMonoMs: Long? = null,
    val lastRawHex: String? = null,
    val lastWriteHex: String? = null,
    val lastWriteResult: String = "None",
    val lastGattError: String? = null,
    val lastGattStatus: String? = null,
    val bleIntervalMs: Long? = null,
    val decodeDurationMs: Double? = null,
    val lastKnownCycleCount: Long? = null,
    val gattLog: List<BleGattEvent> = emptyList()
)

data class BleWriteResult(
    val ok: Boolean,
    val status: String, // "verified_readback" | "acknowledged" | "sent_to_bms" | "rejected" | "failed_offline" | "expired"
    val ack: JkAckFrame? = null,
    val settings: JkSettingsFrame? = null,
    val deviceInfo: JkDeviceInfoFrame? = null,
    val readbackValue: String? = null,
    val message: String
)

/**
 * Diagnostic-only RSSI evaluator.
 * NEVER triggers disconnect, reconnect, scan, retry, or state transition.
 */
object BleSignalEvaluator {
    const val FAIR_RSSI_THRESHOLD_DBM = -70
    const val WEAK_RSSI_THRESHOLD_DBM = -80
    const val VERY_WEAK_RSSI_THRESHOLD_DBM = -90
    const val WEAK_SIGNAL_WARNING = "Weak BLE signal — move phone closer to JK BMS (link remains active)"
    const val VERY_WEAK_SIGNAL_WARNING = "Very weak BLE signal — move phone closer to avoid packet stalls (link remains active)"

    fun qualityFor(rssiDbm: Int?): BleSignalQuality = when {
        rssiDbm == null -> BleSignalQuality.UNKNOWN
        rssiDbm < WEAK_RSSI_THRESHOLD_DBM -> BleSignalQuality.WEAK
        else -> BleSignalQuality.GOOD
    }

    fun warningFor(rssiDbm: Int?): String? = when {
        rssiDbm == null -> null
        rssiDbm <= VERY_WEAK_RSSI_THRESHOLD_DBM -> VERY_WEAK_SIGNAL_WARNING
        rssiDbm < WEAK_RSSI_THRESHOLD_DBM -> WEAK_SIGNAL_WARNING
        else -> null
    }

    fun formatConnectionStatusLabel(state: BleConnectionState, rssiDbm: Int?): String = when (state) {
        BleConnectionState.CONNECTED -> when {
            rssiDbm == null -> "CONNECTED — MEASURING SIGNAL"
            rssiDbm <= VERY_WEAK_RSSI_THRESHOLD_DBM -> "CONNECTED — VERY WEAK SIGNAL ($rssiDbm dBm)"
            rssiDbm < WEAK_RSSI_THRESHOLD_DBM -> "CONNECTED — WEAK SIGNAL ($rssiDbm dBm)"
            rssiDbm < FAIR_RSSI_THRESHOLD_DBM -> "CONNECTED — FAIR SIGNAL ($rssiDbm dBm)"
            else -> "CONNECTED — GOOD SIGNAL ($rssiDbm dBm)"
        }
        BleConnectionState.CONNECTING -> "CONNECTING — WAITING FOR ANDROID"
        BleConnectionState.DEVICE_SELECTED -> "DEVICE SELECTED — READY TO CONNECT"
        BleConnectionState.SCANNING -> "SCANNING — SELECT YOUR JK BMS"
        BleConnectionState.DISCONNECTED -> "DISCONNECTED — USER ACTION REQUIRED"
    }
}

/**
 * Pure Kotlin single-attempt BLE session guard shared by BleConnectionManager and unit tests.
 * Guarantees:
 * - Exactly one active connection attempt / GATT token at a time.
 * - Duplicate CONNECT calls while CONNECTING or CONNECTED are rejected.
 * - RSSI updates modify ONLY diagnostic fields (never state, never disconnect/reconnect).
 * - Timeouts and disconnect callbacks from stale sessions are ignored cleanly.
 * - Duplicate disconnect callbacks for the same session execute cleanup at most once.
 */
class SingleAttemptConnectGuard {
    private val lock = Any()

    var state: BleConnectionState = BleConnectionState.DISCONNECTED
        private set
    var selectedAddress: String? = null
        private set
    var activeAttemptId: Long = 0L
        private set
    var activeGattToken: Any? = null
        private set
    var connectionAttemptCount: Int = 0
        private set
    var lastRssiDbm: Int? = null
        private set
    var signalWarning: String? = null
        private set
    var connectGattCallCount: Int = 0
        private set
    var cleanupCount: Int = 0
        private set

    private var nextAttemptSeq: Long = 0L
    private var lastHandledDisconnectAttemptId: Long = -1L

    fun setScanning(scanning: Boolean): BleConnectionState = synchronized(lock) {
        if (state == BleConnectionState.CONNECTING || state == BleConnectionState.CONNECTED || activeGattToken != null) {
            return@synchronized state
        }
        state = if (scanning) BleConnectionState.SCANNING else BleStateLogic.idleStateForSelection(selectedAddress)
        state
    }

    fun selectDevice(address: String, rssiDbm: Int? = null): BleConnectionState = synchronized(lock) {
        selectedAddress = address
        if (rssiDbm != null) {
            lastRssiDbm = rssiDbm
            signalWarning = BleSignalEvaluator.warningFor(rssiDbm)
        }
        if (state != BleConnectionState.CONNECTING && state != BleConnectionState.CONNECTED) {
            state = BleConnectionState.DEVICE_SELECTED
        }
        state
    }

    /**
     * Atomically reserves a single connection attempt. Returns the unique positive attemptId if
     * allowed, or null if rejected (duplicate tap, already CONNECTING/CONNECTED, or no selection).
     */
    fun tryBeginConnect(requestedAddress: String?): Long? = synchronized(lock) {
        val allowed = BleStateLogic.canInitiateConnect(
            connectionState = state,
            hasActiveGatt = activeGattToken != null,
            requestedAddress = requestedAddress,
            activeAddress = selectedAddress
        )
        if (!allowed) return@synchronized null
        selectedAddress = requestedAddress?.trim()?.uppercase(Locale.US)
        val attemptId = ++nextAttemptSeq
        activeAttemptId = attemptId
        activeGattToken = null
        connectionAttemptCount += 1
        connectGattCallCount += 1
        state = BleConnectionState.CONNECTING
        attemptId
    }

    fun attachGatt(attemptId: Long, gattToken: Any): Boolean = synchronized(lock) {
        if (activeAttemptId != attemptId || state != BleConnectionState.CONNECTING) {
            return@synchronized false
        }
        activeGattToken = gattToken
        true
    }

    fun isCurrentSession(gattToken: Any): Boolean = synchronized(lock) {
        activeGattToken != null && activeGattToken === gattToken
    }

    fun isCurrentAttempt(attemptId: Long): Boolean = synchronized(lock) {
        activeAttemptId == attemptId && attemptId > 0L
    }

    fun onConnected(gattToken: Any): Boolean = synchronized(lock) {
        if (!isCurrentSession(gattToken)) return@synchronized false
        state = BleConnectionState.CONNECTED
        true
    }

    /**
     * Diagnostic-only RSSI update. NEVER changes state, NEVER disconnects, NEVER triggers retries.
     */
    fun onRssiUpdated(rssiDbm: Int): Pair<Int, String?> = synchronized(lock) {
        lastRssiDbm = rssiDbm
        signalWarning = BleSignalEvaluator.warningFor(rssiDbm)
        lastRssiDbm!! to signalWarning
    }

    /**
     * Claims cleanup for a timed-out pending connection attempt.
     * Returns the stale GATT token to close (if created), or null if the timeout is obsolete.
     */
    fun tryClaimConnectTimeout(attemptId: Long): Pair<Boolean, Any?> = synchronized(lock) {
        if (activeAttemptId != attemptId || state != BleConnectionState.CONNECTING) {
            return@synchronized false to null
        }
        if (lastHandledDisconnectAttemptId == attemptId) {
            return@synchronized false to null
        }
        lastHandledDisconnectAttemptId = attemptId
        val tokenToClose = activeGattToken
        activeGattToken = null
        activeAttemptId = 0L
        cleanupCount += 1
        state = BleStateLogic.idleStateForSelection(selectedAddress)
        true to tokenToClose
    }

    /**
     * Claims cleanup for a genuine GATT disconnect callback.
     * Guarantees duplicate callbacks or stale handles never perform double cleanup or disturb a newer session.
     */
    fun tryClaimGenuineDisconnect(gattToken: Any): Boolean = synchronized(lock) {
        if (activeGattToken == null || activeGattToken !== gattToken) {
            return@synchronized false
        }
        val attemptId = activeAttemptId
        if (attemptId > 0L && lastHandledDisconnectAttemptId == attemptId) {
            return@synchronized false
        }
        lastHandledDisconnectAttemptId = attemptId
        activeGattToken = null
        activeAttemptId = 0L
        cleanupCount += 1
        state = BleStateLogic.idleStateForSelection(selectedAddress)
        true
    }

    /**
     * Authoritative manual disconnect. Returns the GATT token to close (if any).
     */
    fun claimManualDisconnect(): Any? = synchronized(lock) {
        val attemptId = activeAttemptId
        if (attemptId > 0L) {
            lastHandledDisconnectAttemptId = attemptId
        }
        val tokenToClose = activeGattToken
        activeGattToken = null
        activeAttemptId = 0L
        if (tokenToClose != null || state == BleConnectionState.CONNECTING || state == BleConnectionState.CONNECTED) {
            cleanupCount += 1
        }
        state = BleStateLogic.idleStateForSelection(selectedAddress)
        tokenToClose
    }
}

/**
 * Pure Kotlin decision for an incoming BluetoothGattCallback.onConnectionStateChange(status, newState).
 * Never reports CONNECTED when status != GATT_SUCCESS (e.g. status 133 alongside STATE_CONNECTED).
 */
enum class ConnectionStateDecision {
    CONNECTED,
    DISCONNECTED,
    ERROR_DISCONNECT,
    IGNORE
}

/**
 * Pure Kotlin state-guard rules for strictly manual, single-GATT BLE control.
 */
object BleStateLogic {
    const val CONNECT_TIMEOUT_MS = 15_000L
    const val RSSI_POLL_INTERVAL_MS = 5_000L
    const val SCAN_SETTLE_BEFORE_CONNECT_MS = 200L
    const val DISCOVER_SERVICES_SETTLE_MS = 300L

    fun resolveConnectionStateEvent(status: Int, newState: Int): ConnectionStateDecision = when {
        status != BluetoothGatt.GATT_SUCCESS -> ConnectionStateDecision.ERROR_DISCONNECT
        newState == BluetoothProfile.STATE_CONNECTED -> ConnectionStateDecision.CONNECTED
        newState == BluetoothProfile.STATE_DISCONNECTED -> ConnectionStateDecision.DISCONNECTED
        else -> ConnectionStateDecision.IGNORE
    }

    fun idleStateForSelection(selectedAddress: String?): BleConnectionState =
        if (!selectedAddress.isNullOrBlank()) BleConnectionState.DEVICE_SELECTED else BleConnectionState.DISCONNECTED

    fun canStartScan(connectionState: BleConnectionState): Boolean =
        connectionState == BleConnectionState.DISCONNECTED ||
            connectionState == BleConnectionState.DEVICE_SELECTED

    /**
     * Allows connect() ONLY when idle (DISCONNECTED / DEVICE_SELECTED) with no active GATT session.
     * Unconditionally blocks duplicate attempts while SCANNING, CONNECTING, or CONNECTED.
     */
    fun canInitiateConnect(
        connectionState: BleConnectionState,
        hasActiveGatt: Boolean,
        requestedAddress: String?,
        activeAddress: String?
    ): Boolean {
        val normReq = requestedAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (hasActiveGatt) return false
        if (connectionState == BleConnectionState.CONNECTING ||
            connectionState == BleConnectionState.CONNECTED ||
            connectionState == BleConnectionState.SCANNING
        ) {
            return false
        }
        return true
    }

    fun isValidGattCallback(
        activeGattPresent: Boolean,
        sameInstance: Boolean
    ): Boolean = activeGattPresent && sameInstance

    fun canEnableNotifications(
        connectionState: BleConnectionState,
        notificationStatus: NotificationStatus,
        servicesDiscovered: Boolean
    ): Boolean = connectionState == BleConnectionState.CONNECTED &&
        servicesDiscovered &&
        notificationStatus != NotificationStatus.ENABLED &&
        notificationStatus != NotificationStatus.ENABLING

    fun canSendJkCommand(
        connectionState: BleConnectionState,
        hasActiveGatt: Boolean,
        hasFfe1Characteristic: Boolean,
        notificationStatus: NotificationStatus
    ): Boolean = connectionState == BleConnectionState.CONNECTED &&
        hasActiveGatt &&
        hasFfe1Characteristic &&
        notificationStatus == NotificationStatus.ENABLED

    /**
     * Updates RSSI diagnostic fields ONLY. Never changes connectionState or disconnects.
     */
    fun onRssiRead(previous: BleSnapshot, rssiDbm: Int, wallMs: Long): BleSnapshot = previous.copy(
        lastRssiDbm = rssiDbm,
        rssiUpdatedAtWallMs = wallMs,
        signalWarning = BleSignalEvaluator.warningFor(rssiDbm)
    )

    fun onGenuineDisconnect(previous: BleSnapshot): BleSnapshot = previous.copy(
        connectionState = idleStateForSelection(previous.selectedDeviceAddress),
        servicesDiscovered = false,
        notificationStatus = NotificationStatus.DISABLED,
        notificationDetail = "Disconnected — press CONNECT to retry manually",
        lastPacketWallMs = null,
        lastPacketMonoMs = null
    )

    fun onManualDisconnect(previous: BleSnapshot): BleSnapshot = previous.copy(
        connectionState = idleStateForSelection(previous.selectedDeviceAddress),
        servicesDiscovered = false,
        notificationStatus = NotificationStatus.DISABLED,
        notificationDetail = "Disconnected by user",
        lastGattError = null,
        lastPacketWallMs = null,
        lastPacketMonoMs = null
    )
}

/**
 * Pure Kotlin helpers for MAC normalization, BLE advertisement naming, device sorting,
 * hex formatting, and human-readable Android BLE error decoding.
 */
object BleHelpers {
    private const val FFE0_SHORT = "FFE0"

    fun normalizeMacAddress(raw: String): String? {
        val cleaned = raw.trim().uppercase(Locale.US)
        val sepRegex = Regex("^([0-9A-F]{2}[:_-]){5}[0-9A-F]{2}$")
        if (sepRegex.matches(cleaned)) {
            return cleaned.replace('-', ':').replace('_', ':')
        }
        val compactRegex = Regex("^[0-9A-F]{12}$")
        if (compactRegex.matches(cleaned)) {
            return cleaned.chunked(2).joinToString(":")
        }
        return null
    }

    fun isClassicOnlyDeviceType(deviceType: Int): Boolean =
        deviceType == BluetoothDevice.DEVICE_TYPE_CLASSIC

    fun isLikelyJkBms(name: String, serviceUuids: List<String> = emptyList()): Boolean {
        val upper = name.uppercase(Locale.US)
        if (upper.contains("JK") || upper.contains("JIKONG") || upper.contains("BMS") ||
            upper.contains("B1A") || upper.contains("B2A") || upper.contains("BD4A") || upper.contains("BD6A")
        ) {
            return true
        }
        return serviceUuids.any { it.uppercase(Locale.US).contains(FFE0_SHORT) }
    }

    fun resolveDisplayName(
        deviceName: String?,
        scanRecordName: String?,
        serviceUuids: List<String> = emptyList()
    ): Pair<String, Boolean> {
        val cleaned = scanRecordName?.trim()?.ifEmpty { null }
            ?: deviceName?.trim()?.ifEmpty { null }
        if (cleaned != null) return cleaned to false
        return if (serviceUuids.any { it.uppercase(Locale.US).contains(FFE0_SHORT) }) {
            "Unnamed JK-BMS (FFE0)" to true
        } else {
            "Unnamed BLE Device" to true
        }
    }

    fun upsertDevice(
        current: List<ScannedBleDevice>,
        incoming: ScannedBleDevice
    ): List<ScannedBleDevice> {
        val addr = incoming.address.trim().uppercase(Locale.US)
        val normalized = incoming.copy(address = addr)
        val list = current.toMutableList()
        val idx = list.indexOfFirst { it.address.equals(addr, ignoreCase = true) }
        if (idx >= 0) {
            val prev = list[idx]
            val mergedUuids = (prev.advertisedServiceUuids + normalized.advertisedServiceUuids)
                .map { it.uppercase(Locale.US) }
                .distinct()
            val keepPrevName = !prev.isUnnamed && normalized.isUnnamed
            val finalName = if (keepPrevName) prev.name else normalized.name
            val finalUnnamed = if (keepPrevName) false else normalized.isUnnamed
            list[idx] = normalized.copy(
                name = finalName,
                isUnnamed = finalUnnamed,
                advertisedServiceUuids = mergedUuids,
                isLikelyJkBms = prev.isLikelyJkBms || normalized.isLikelyJkBms || isLikelyJkBms(finalName, mergedUuids)
            )
        } else {
            list.add(normalized)
        }
        return list.sortedWith(
            compareByDescending<ScannedBleDevice> { it.isLikelyJkBms }
                .thenByDescending { !it.isUnnamed }
                .thenByDescending { it.rssi }
                .thenBy { it.address }
        )
    }

    fun decodeGattStatus(status: Int): String = when (status) {
        BluetoothGatt.GATT_SUCCESS -> "GATT_SUCCESS (0)"
        8 -> "GATT_CONN_TIMEOUT (8) — link timeout / device out of range"
        19 -> "GATT_CONN_TERMINATE_PEER_USER (19) — BMS closed connection"
        22 -> "GATT_CONN_TERMINATE_LOCAL_HOST (22) — phone closed connection"
        34 -> "GATT_CONN_LMP_TIMEOUT (34)"
        62 -> "GATT_CONN_FAIL_ESTABLISH (62) — connection failed to establish"
        133 -> "GATT_ERROR (133) — Android BLE stack error/busy"
        257 -> "GATT_FAILURE (257)"
        else -> "GATT status $status"
    }

    /**
     * Decodes Android 13+ (API 33+) BluetoothStatusCodes return values from writeDescriptor/writeCharacteristic.
     * Uses exact SDK integer constants so JVM unit tests work cleanly across all Android stubs.
     */
    fun decodeBluetoothStatusCode(code: Int): String = when (code) {
        0 -> "SUCCESS (0)"
        2 -> "ERROR_PROFILE_SERVICE_NOT_BOUND (2)"
        6 -> "ERROR_MISSING_BLUETOOTH_CONNECT_PERMISSION (6)"
        9 -> "ERROR_DEVICE_NOT_CONNECTED (9)"
        10 -> "ERROR_DEVICE_NOT_BONDED (10)"
        11 -> "ERROR_BLUETOOTH_NOT_ALLOWED (11)"
        200 -> "ERROR_GATT_WRITE_NOT_ALLOWED (200)"
        201 -> "ERROR_GATT_WRITE_REQUEST_BUSY (201)"
        else -> "BluetoothStatusCode $code"
    }

    fun decodeScanFailure(errorCode: Int): String = when (errorCode) {
        ScanCallback.SCAN_FAILED_ALREADY_STARTED -> "BLE scan already started (code 1)."
        ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "Scanner registration failed (code 2). Toggle Bluetooth OFF/ON."
        ScanCallback.SCAN_FAILED_INTERNAL_ERROR -> "Bluetooth internal error (code 3). Toggle Bluetooth OFF/ON."
        ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> "BLE scan unsupported (code 4)."
        ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES -> "Out of BLE scan resources (code 5)."
        6 -> "Android BLE scan throttle (code 6). Wait 30s before scanning again."
        else -> "BLE scan failed (code $errorCode)."
    }

    fun formatHex(bytes: ByteArray): String =
        bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
}
