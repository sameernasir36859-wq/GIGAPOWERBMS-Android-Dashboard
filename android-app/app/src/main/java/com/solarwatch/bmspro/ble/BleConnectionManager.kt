package com.solarwatch.bmspro.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.solarwatch.bmspro.data.TelemetryRepository
import com.solarwatch.bmspro.protocol.JkAckFrame
import com.solarwatch.bmspro.protocol.JkBmsProtocol
import com.solarwatch.bmspro.protocol.JkDeviceInfoFrame
import com.solarwatch.bmspro.protocol.JkFrameAssembler
import com.solarwatch.bmspro.protocol.JkParsedPacket
import com.solarwatch.bmspro.protocol.JkProtocolVersion
import com.solarwatch.bmspro.protocol.JkSettingsFrame
import com.solarwatch.bmspro.protocol.JkTelemetryFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Single owner of the native Android BluetoothGatt connection for GIGAPOWERBMS.
 *
 * Strictly manual workflow:
 *   SCAN -> SELECT DEVICE -> CONNECT -> DISCOVER FFE0/FFE1 -> ENABLE CCCD -> RECEIVE DATA -> MANUAL DISCONNECT
 *
 * Design guarantees:
 * - Only ONE active BluetoothGatt instance at a time.
 * - Zero auto-scan, zero auto-connect, zero auto-reconnect loops, zero retry timers.
 * - Zero arbitrary disconnect timers (never closes a live GATT because data hasn't arrived).
 * - Zero MTU negotiation changes, zero FFE2 switching, zero probe loops.
 * - All GATT operations (discoverServices, writeDescriptor, writeCharacteristic) are serialized via gattOpMutex.
 */
class BleConnectionManager(
    private val context: Context,
    val scanner: BleScanner,
    val telemetryRepository: TelemetryRepository = TelemetryRepository()
) {
    companion object {
        private const val TAG = "BleConnectionMgr"
    }

    private val bleExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        runCatching {
            Log.e(TAG, "Unhandled BLE coroutine exception: ${throwable.message}", throwable)
        }
        recordEvent("COROUTINE", false, "EXCEPTION", throwable.message ?: throwable.javaClass.simpleName)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + bleExceptionHandler)
    private val gattOpMutex = Mutex()
    private val registerOpMutex = Mutex()
    private val stateLock = Any()
    private val gattLifecycleLock = Any()
    private val assembler = JkFrameAssembler()

    private val prefs by lazy {
        context.getSharedPreferences("solarwatch_manual_ble_prefs", Context.MODE_PRIVATE)
    }

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        mgr?.adapter
    }

    @Volatile
    private var activeGatt: BluetoothGatt? = null
    @Volatile
    private var ffe1Characteristic: BluetoothGattCharacteristic? = null
    @Volatile
    private var lastDisconnectDiagnostic: String? = null
    private val connectGuard = SingleAttemptConnectGuard()
    private var connectTimeoutJob: Job? = null
    private var rssiPollJob: Job? = null
    private var ffe1WriteType: Int = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
    private val discoveryStarted = AtomicBoolean(false)
    private val initCommandsSent = AtomicBoolean(false)
    private val userDisconnectRequested = AtomicBoolean(false)

    private var pendingDescriptorWrite: CompletableDeferred<Int>? = null
    private var pendingCharWrite: CompletableDeferred<Int>? = null

    private val ackWaiters = CopyOnWriteArrayList<CompletableDeferred<JkAckFrame>>()
    private val settingsWaiters = CopyOnWriteArrayList<CompletableDeferred<JkSettingsFrame>>()
    private val deviceInfoWaiters = CopyOnWriteArrayList<CompletableDeferred<JkDeviceInfoFrame>>()

    private val lastFrameMonoMs = AtomicLong(0L)
    private val packetSequence = AtomicLong(0L)
    private val sequencePersistLock = Any()

    /**
     * Ensures packet sequence numbers remain strictly monotonic even if SharedPreferences was
     * cleared or a crash occurred between persisting Room rows and committing prefs.
     */
    fun seedSequenceAtLeast(minSequence: Long) {
        if (minSequence <= 0L) return
        synchronized(sequencePersistLock) {
            var current = packetSequence.get()
            while (current < minSequence) {
                if (packetSequence.compareAndSet(current, minSequence)) break
                current = packetSequence.get()
            }
            val saved = runCatching { prefs.getLong("last_packet_seq", 0L) }.getOrDefault(0L)
            if (minSequence > saved) {
                runCatching { prefs.edit().putLong("last_packet_seq", minSequence).commit() }
            }
        }
    }

    private fun nextPersistentSequence(): Long = synchronized(sequencePersistLock) {
        val next = packetSequence.incrementAndGet()
        runCatching { prefs.edit().putLong("last_packet_seq", next).apply() }
        next
    }

    private val _snapshot = MutableStateFlow(BleSnapshot())
    val snapshot: StateFlow<BleSnapshot> = _snapshot

    private val _connectionState = MutableStateFlow(BleConnectionState.DISCONNECTED)
    val connectionState: StateFlow<BleConnectionState> = _connectionState

    private val _latestTelemetry = MutableStateFlow<JkTelemetryFrame?>(null)
    val latestTelemetry: StateFlow<JkTelemetryFrame?> = _latestTelemetry

    private val _telemetryEvents = MutableSharedFlow<JkTelemetryFrame>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val telemetryEvents: SharedFlow<JkTelemetryFrame> = _telemetryEvents

    private val _latestSettings = MutableStateFlow<JkSettingsFrame?>(null)
    val latestSettings: StateFlow<JkSettingsFrame?> = _latestSettings

    private val _settingsEvents = MutableSharedFlow<JkSettingsFrame>(
        replay = 1,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val settingsEvents: SharedFlow<JkSettingsFrame> = _settingsEvents

    private val _deviceInfo = MutableStateFlow<JkDeviceInfoFrame?>(null)
    val deviceInfo: StateFlow<JkDeviceInfoFrame?> = _deviceInfo

    private val _detectedProtocolVersion = MutableStateFlow(JkProtocolVersion.JK02_32S)
    val detectedProtocolVersion: StateFlow<JkProtocolVersion> = _detectedProtocolVersion

    private val _protocolOverride = MutableStateFlow<JkProtocolVersion?>(null)
    val protocolOverride: StateFlow<JkProtocolVersion?> = _protocolOverride

    private val _samplingHz = MutableStateFlow(0.0)
    val samplingHz: StateFlow<Double> = _samplingHz

    init {
        // Reflect manual scanner state changes without initiating any Bluetooth operation.
        scanner.setScanStateListener { scanning ->
            val next = connectGuard.setScanning(scanning)
            if (activeGatt == null && next != BleConnectionState.CONNECTING && next != BleConnectionState.CONNECTED) {
                setConnectionState(next)
            }
        }
        // Restore persisted monotonic sequence number so restarts/reboots never reset or collide.
        val savedSeq = runCatching { prefs.getLong("last_packet_seq", 0L) }.getOrDefault(0L)
        if (savedSeq > 0L) {
            packetSequence.set(savedSeq)
        }
        // Restore previously saved selection for display only — NEVER auto-connect!
        val savedMac = runCatching { prefs.getString("selected_mac", null) }.getOrNull()
        val savedName = runCatching { prefs.getString("selected_name", null) }.getOrNull()
        val normalized = savedMac?.let { BleHelpers.normalizeMacAddress(it) }
        if (normalized != null) {
            val idleState = connectGuard.selectDevice(normalized, rssiDbm = null)
            _connectionState.value = idleState
            val savedCycles = loadLastKnownCycleCount(normalized)
            updateSnapshot {
                it.copy(
                    connectionState = idleState,
                    selectedDeviceAddress = normalized,
                    selectedDeviceName = savedName?.trim()?.ifEmpty { null },
                    lastKnownCycleCount = savedCycles
                )
            }
        }
    }

    private fun cyclePrefsKey(mac: String): String =
        "last_cycle_count_${mac.trim().uppercase(Locale.US)}"

    private fun loadLastKnownCycleCount(mac: String?): Long? {
        val clean = mac?.let { BleHelpers.normalizeMacAddress(it) } ?: return null
        val stored = runCatching { prefs.getLong(cyclePrefsKey(clean), -1L) }.getOrDefault(-1L)
        return com.solarwatch.bmspro.protocol.Jk02Protocol.parseValidatedCycleCount(stored)
    }

    private fun persistLastKnownCycleCount(mac: String?, cycleCount: Long?) {
        val clean = mac?.let { BleHelpers.normalizeMacAddress(it) } ?: return
        val valid = cycleCount?.let { com.solarwatch.bmspro.protocol.Jk02Protocol.parseValidatedCycleCount(it) }
            ?: return
        runCatching {
            prefs.edit().putLong(cyclePrefsKey(clean), valid).apply()
        }
    }

    private fun updateSnapshot(transform: (BleSnapshot) -> BleSnapshot) {
        synchronized(stateLock) {
            _snapshot.value = transform(_snapshot.value)
        }
    }

    private fun setConnectionState(newState: BleConnectionState) {
        _connectionState.value = newState
        updateSnapshot { it.copy(connectionState = newState) }
    }

    private fun recordEvent(operation: String, ok: Boolean, status: String, detail: String) {
        val ev = BleGattEvent(
            timestampWallMs = System.currentTimeMillis(),
            operation = operation,
            ok = ok,
            status = status,
            detail = detail
        )
        updateSnapshot { cur ->
            cur.copy(
                lastGattStatus = "$operation: $status",
                gattLog = (listOf(ev) + cur.gattLog).take(60)
            )
        }
    }

    fun activeProtocolVersion(): JkProtocolVersion =
        _protocolOverride.value ?: _detectedProtocolVersion.value

    fun setProtocolOverride(overrideVersion: JkProtocolVersion?) {
        _protocolOverride.value = overrideVersion
    }

    fun toCloudBleState(snap: BleSnapshot): String = when (snap.connectionState) {
        BleConnectionState.CONNECTED ->
            if (snap.notificationStatus == NotificationStatus.ENABLED || snap.lastPacketMonoMs != null) {
                "connected_verified"
            } else {
                "connecting"
            }
        BleConnectionState.CONNECTING -> "connecting"
        BleConnectionState.SCANNING -> "scanning"
        BleConnectionState.DEVICE_SELECTED,
        BleConnectionState.DISCONNECTED -> "disconnected"
    }

    fun toCloudBleState(state: BleConnectionState = _connectionState.value): String = when (state) {
        BleConnectionState.CONNECTED -> {
            val snap = _snapshot.value
            if (snap.notificationStatus == NotificationStatus.ENABLED || snap.lastPacketMonoMs != null) {
                "connected_verified"
            } else {
                "connecting"
            }
        }
        BleConnectionState.CONNECTING -> "connecting"
        BleConnectionState.SCANNING -> "scanning"
        BleConnectionState.DEVICE_SELECTED,
        BleConnectionState.DISCONNECTED -> "disconnected"
    }

    private fun promoteNotificationEnabledIfConnected(cur: BleSnapshot): BleSnapshot =
        if (cur.connectionState == BleConnectionState.CONNECTED &&
            cur.notificationStatus != NotificationStatus.ENABLED
        ) {
            cur.copy(
                notificationStatus = NotificationStatus.ENABLED,
                notificationDetail = "Enabled (verified JK02 frames)"
            )
        } else {
            cur
        }

    /**
     * Manual SCAN button action. Never runs while CONNECTING or CONNECTED.
     */
    fun startManualScan(): Boolean {
        if (!BleStateLogic.canStartScan(_connectionState.value)) {
            if (_connectionState.value == BleConnectionState.SCANNING) {
                return true
            }
            recordEvent("SCAN", false, "BLOCKED", "Stop or disconnect active BLE session before scanning.")
            return false
        }
        return scanner.startScan()
    }

    fun stopManualScan() {
        scanner.stopScan()
    }

    /**
     * Saves the user's manually selected device and stops scanning immediately.
     * Moves idle state to DEVICE_SELECTED. Does NOT connect automatically — user must press CONNECT.
     */
    fun selectDevice(address: String, name: String?, rssiDbm: Int? = null) {
        val normalized = BleHelpers.normalizeMacAddress(address) ?: run {
            updateSnapshot { it.copy(lastGattError = "Invalid BLE MAC address: $address") }
            return
        }
        scanner.stopScan()
        val cleanName = name?.trim()?.ifEmpty { null }
        runCatching {
            prefs.edit()
                .putString("selected_mac", normalized)
                .apply {
                    if (cleanName != null) putString("selected_name", cleanName) else remove("selected_name")
                }
                .apply()
        }
        val nextState = connectGuard.selectDevice(normalized, rssiDbm)
        _connectionState.value = nextState
        val nowWall = System.currentTimeMillis()
        val persistedCycles = loadLastKnownCycleCount(normalized)
        updateSnapshot {
            val base = it.copy(
                connectionState = nextState,
                selectedDeviceAddress = normalized,
                selectedDeviceName = cleanName ?: it.selectedDeviceName?.takeIf { _ ->
                    it.selectedDeviceAddress.equals(normalized, ignoreCase = true)
                },
                lastKnownCycleCount = persistedCycles,
                lastGattError = null
            )
            if (rssiDbm != null) BleStateLogic.onRssiRead(base, rssiDbm, nowWall) else base
        }
        val rssiNote = rssiDbm?.let { " ($it dBm)" } ?: ""
        recordEvent("SELECT", true, "DEVICE_SELECTED", "${cleanName ?: "BLE Device"} ($normalized)$rssiNote")
    }

    private fun cancelConnectTimeout() {
        connectTimeoutJob?.cancel()
        connectTimeoutJob = null
    }

    private fun stopRssiPolling() {
        rssiPollJob?.cancel()
        rssiPollJob = null
    }

    /**
     * Diagnostic-only RSSI polling while CONNECTED.
     * NEVER disconnects, reconnects, scans, or changes connection state regardless of RSSI value.
     */
    @SuppressLint("MissingPermission")
    private fun startRssiPolling(gatt: BluetoothGatt) {
        stopRssiPolling()
        rssiPollJob = scope.launch {
            // Brief delay so initial discoverServices/CCCD setup finishes before diagnostic RSSI reads.
            delay(2_500L)
            while (isActive && isCurrentGatt(gatt) && _connectionState.value == BleConnectionState.CONNECTED) {
                gattOpMutex.withLock {
                    if (isCurrentGatt(gatt) && _connectionState.value == BleConnectionState.CONNECTED) {
                        runCatching { gatt.readRemoteRssi() }
                    }
                }
                delay(BleStateLogic.RSSI_POLL_INTERVAL_MS)
            }
        }
    }

    private fun startConnectTimeout(attemptId: Long, selectedMac: String) {
        cancelConnectTimeout()
        connectTimeoutJob = scope.launch {
            delay(BleStateLogic.CONNECT_TIMEOUT_MS)
            handleConnectTimeout(attemptId, selectedMac)
        }
    }

    private fun handleConnectTimeout(attemptId: Long, selectedMac: String) {
        val (claimed, tokenToClose) = connectGuard.tryClaimConnectTimeout(attemptId)
        if (!claimed) {
            return
        }
        val gattToClose = tokenToClose as? BluetoothGatt
        synchronized(gattLifecycleLock) {
            if (gattToClose != null && activeGatt === gattToClose) {
                activeGatt = null
                ffe1Characteristic = null
            }
        }
        cancelAllPendingWaiters()
        stopRssiPolling()
        discoveryStarted.set(false)
        initCommandsSent.set(false)
        if (gattToClose != null) {
            closeGattHandle(gattToClose, sendDisconnect = false)
        }

        val lastRssi = connectGuard.lastRssiDbm
        val msg = "Connection attempt timed out after ${BleStateLogic.CONNECT_TIMEOUT_MS / 1000L}s for $selectedMac (last RSSI=${lastRssi?.let { "$it dBm" } ?: "unknown"}). No automatic retry."
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        lastDisconnectDiagnostic = "time=${fmt.format(Date())}, status=TIMEOUT, device=$selectedMac, lastRssi=${lastRssi?.let { "$it dBm" } ?: "unknown"}, initiator=connect_timeout (no auto-retry)"
        runCatching { Log.w(TAG, msg) }

        val idleState = connectGuard.state
        _connectionState.value = idleState
        updateSnapshot { prev ->
            BleStateLogic.onGenuineDisconnect(prev).copy(
                connectionState = idleState,
                lastGattError = msg,
                notificationDetail = "Connection timed out — press CONNECT to try again"
            )
        }
        recordEvent("CONNECT_TIMEOUT", false, "TIMEOUT", msg)
    }

    /**
     * Manual CONNECT button action. Connects ONLY to the user's selected MAC address.
     * Strictly single-attempt: returns true ONLY when a fresh connectGatt() attempt was started.
     * Rejects duplicate taps while SCANNING, CONNECTING, or CONNECTED.
     */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun connect(): Boolean {
        val selectedMac = _snapshot.value.selectedDeviceAddress
        val selectedName = _snapshot.value.selectedDeviceName
        if (selectedMac.isNullOrBlank()) {
            val msg = "No device selected. Press SCAN and manually select your JK BMS first."
            updateSnapshot { it.copy(lastGattError = msg) }
            recordEvent("CONNECT", false, "NO_TARGET", msg)
            return false
        }
        if (!scanner.isBluetoothEnabled()) {
            scanner.reportBluetoothDisabled("Cannot connect: Bluetooth is turned OFF.")
            updateSnapshot { it.copy(lastGattError = "Bluetooth is turned OFF.") }
            return false
        }
        if (!scanner.hasBleConnectPermission()) {
            val msg = "Missing BLUETOOTH_CONNECT permission. Grant Nearby Devices permission."
            scanner.reportPermissionDenied(msg)
            updateSnapshot { it.copy(lastGattError = msg) }
            return false
        }

        // Stop scanning cleanly before reserving the single connection attempt so SCANNING doesn't block CONNECT.
        val wasScanning = scanner.isScanning()
        scanner.stopScan()

        val attemptId = connectGuard.tryBeginConnect(selectedMac)
        if (attemptId == null) {
            recordEvent(
                "CONNECT",
                true,
                "IGNORED_DUPLICATE",
                "Rejected duplicate CONNECT while state=${connectGuard.state} (attempts=${connectGuard.connectionAttemptCount})"
            )
            return false
        }

        val device = runCatching { bluetoothAdapter?.getRemoteDevice(selectedMac) }.getOrNull() ?: run {
            connectGuard.tryClaimConnectTimeout(attemptId)
            val idle = connectGuard.state
            val msg = "Unable to resolve BluetoothDevice for MAC $selectedMac"
            _connectionState.value = idle
            updateSnapshot { it.copy(connectionState = idle, lastGattError = msg) }
            recordEvent("CONNECT", false, "INVALID_DEVICE", msg)
            return false
        }

        userDisconnectRequested.set(false)
        discoveryStarted.set(false)
        initCommandsSent.set(false)
        ffe1Characteristic = null
        assembler.resetStats()
        _latestTelemetry.value = null
        _latestSettings.value = null
        _deviceInfo.value = null
        _samplingHz.value = 0.0
        lastFrameMonoMs.set(0L)

        setConnectionState(BleConnectionState.CONNECTING)
        updateSnapshot {
            it.copy(
                selectedDeviceName = selectedName ?: it.selectedDeviceName,
                connectionAttemptCount = connectGuard.connectionAttemptCount,
                servicesDiscovered = false,
                discoveredServices = emptyList(),
                selectedServiceUuid = null,
                selectedCharUuid = null,
                selectedCharProperties = emptyList(),
                notificationStatus = NotificationStatus.DISABLED,
                notificationDetail = "CONNECTING — WAITING FOR ANDROID",
                bytesReceived = 0L,
                notificationCount = 0L,
                validPacketCount = 0L,
                invalidPacketCount = 0L,
                checksumFailures = 0L,
                lastPacketWallMs = null,
                lastPacketMonoMs = null,
                lastRawHex = null,
                lastGattError = null
            )
        }
        startConnectTimeout(attemptId, selectedMac)

        scope.launch {
            // Brief settle after stopping an active BLE scan reduces OEM status 133 errors on connectGatt().
            if (wasScanning) {
                delay(BleStateLogic.SCAN_SETTLE_BEFORE_CONNECT_MS)
                if (!connectGuard.isCurrentAttempt(attemptId) || userDisconnectRequested.get()) {
                    return@launch
                }
            }
            val result = withContext(Dispatchers.Main.immediate) {
                runCatching {
                    // Hold gattLifecycleLock across connectGatt() + attachGatt() + activeGatt assignment
                    // so immediate Binder callbacks (e.g. status 133) can never race ahead and get dropped.
                    synchronized(gattLifecycleLock) {
                        if (!connectGuard.isCurrentAttempt(attemptId) || userDisconnectRequested.get()) {
                            return@synchronized null
                        }
                        val created = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                        if (created != null) {
                            val attached = connectGuard.attachGatt(attemptId, created)
                            if (attached && !userDisconnectRequested.get()) {
                                activeGatt = created
                                created
                            } else {
                                // Timed out or manually disconnected while connectGatt() was returning — close safely.
                                closeGattHandle(created, sendDisconnect = false)
                                null
                            }
                        } else {
                            null
                        }
                    }
                }
            }
            result.onSuccess { gatt ->
                if (!connectGuard.isCurrentAttempt(attemptId)) {
                    if (gatt != null) closeGattHandle(gatt, sendDisconnect = false)
                    return@onSuccess
                }
                if (gatt == null) {
                    cancelConnectTimeout()
                    connectGuard.tryClaimConnectTimeout(attemptId)
                    val idle = connectGuard.state
                    val msg = "connectGatt() returned null (attempt #$attemptId)."
                    updateSnapshot { it.copy(connectionState = idle, lastGattError = msg, notificationDetail = "Connection failed") }
                    recordEvent("CONNECT_GATT", false, "NULL", msg)
                    setConnectionState(idle)
                } else {
                    recordEvent("CONNECT_GATT", true, "INITIATED", "attempt=#${connectGuard.connectionAttemptCount} TRANSPORT_LE autoConnect=false -> $selectedMac")
                }
            }.onFailure { ex ->
                if (!connectGuard.isCurrentAttempt(attemptId)) return@onFailure
                cancelConnectTimeout()
                connectGuard.tryClaimConnectTimeout(attemptId)
                val idle = connectGuard.state
                val msg = "connectGatt() failed: ${ex.message ?: ex.javaClass.simpleName}"
                updateSnapshot { it.copy(connectionState = idle, lastGattError = msg, notificationDetail = "Connection failed") }
                recordEvent("CONNECT_GATT", false, "EXCEPTION", msg)
                setConnectionState(idle)
            }
        }
        return true
    }

    private fun cancelAllPendingWaiters() {
        pendingDescriptorWrite?.cancel()
        pendingCharWrite?.cancel()
        pendingDescriptorWrite = null
        pendingCharWrite = null

        ackWaiters.toList().forEach { it.cancel() }
        ackWaiters.clear()
        settingsWaiters.toList().forEach { it.cancel() }
        settingsWaiters.clear()
        deviceInfoWaiters.toList().forEach { it.cancel() }
        deviceInfoWaiters.clear()
    }

    /**
     * Manual DISCONNECT button action.
     * Stops notifications, closes the active BluetoothGatt safely, preserves selected MAC,
     * and returns to DISCONNECTED.
     */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun disconnect() {
        userDisconnectRequested.set(true)
        cancelConnectTimeout()
        stopRssiPolling()
        scanner.stopScan()
        discoveryStarted.set(false)
        initCommandsSent.set(false)
        cancelAllPendingWaiters()

        val claimedToken = connectGuard.claimManualDisconnect() as? BluetoothGatt
        val gattToClose: BluetoothGatt?
        val ch: BluetoothGattCharacteristic?
        synchronized(gattLifecycleLock) {
            gattToClose = claimedToken ?: activeGatt
            ch = ffe1Characteristic
            activeGatt = null
            ffe1Characteristic = null
        }

        if (gattToClose != null) {
            if (ch != null) {
                runCatching { gattToClose.setCharacteristicNotification(ch, false) }
            }
            runCatching { gattToClose.disconnect() }
            runCatching { gattToClose.close() }
        }

        _latestTelemetry.value = null
        _latestSettings.value = null
        _deviceInfo.value = null
        _samplingHz.value = 0.0
        telemetryRepository.clearSessionData()
        lastFrameMonoMs.set(0L)

        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val nowWall = System.currentTimeMillis()
        val lastRssi = connectGuard.lastRssiDbm?.let { "$it dBm" } ?: "unknown"
        val diag = "time=${fmt.format(Date(nowWall))}, status=0 (manual), lastRssi=$lastRssi, initiator=local_app_manual"
        lastDisconnectDiagnostic = diag
        runCatching { Log.i(TAG, "Manual BLE disconnect: $diag") }

        val idleState = connectGuard.state
        _connectionState.value = idleState
        updateSnapshot { BleStateLogic.onManualDisconnect(it).copy(connectionState = idleState) }
        recordEvent("DISCONNECT", true, "MANUAL", "Disconnected by user; selected MAC preserved ($diag).")
    }

    @SuppressLint("MissingPermission")
    private fun closeGattHandle(gatt: BluetoothGatt, sendDisconnect: Boolean) {
        synchronized(gattLifecycleLock) {
            if (activeGatt === gatt) {
                activeGatt = null
                ffe1Characteristic = null
            }
        }
        if (sendDisconnect) {
            runCatching { gatt.disconnect() }
        }
        runCatching { gatt.close() }
    }

    private fun handleGenuineDisconnect(gatt: BluetoothGatt, status: Int, reason: String) {
        if (!connectGuard.tryClaimGenuineDisconnect(gatt)) {
            runCatching {
                Log.i(TAG, "Ignoring duplicate/stale disconnect callback (status=$status, reason=$reason)")
            }
            runCatching { gatt.close() }
            return
        }
        cancelConnectTimeout()
        stopRssiPolling()

        val disconnectWallMs = System.currentTimeMillis()
        val snapBefore = _snapshot.value
        val lastPktWallMs = snapBefore.lastPacketWallMs
        val lastPktAgeMs = lastPktWallMs?.let { (disconnectWallMs - it).coerceAtLeast(0L) }
        val lastRssiText = snapBefore.lastRssiDbm?.let { "$it dBm" } ?: "unknown"
        val targetAddr = snapBefore.selectedDeviceAddress ?: runCatching { gatt.device?.address }.getOrNull() ?: "unknown"
        val isManual = userDisconnectRequested.get()
        val initiatedBy = when {
            isManual -> "local_app_manual"
            status == 22 -> "local_android_stack"
            status == 19 -> "remote_bms_peer"
            else -> "bluetooth_stack_callback"
        }
        val statusDesc = BleHelpers.decodeGattStatus(status)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val lastPktText = if (lastPktWallMs != null) {
            "${fmt.format(Date(lastPktWallMs))} (age=${lastPktAgeMs}ms)"
        } else {
            "none"
        }
        val diagSummary = "time=${fmt.format(Date(disconnectWallMs))}, device=$targetAddr, status=$status ($statusDesc), " +
            "reason=$reason, lastRssi=$lastRssiText, initiator=$initiatedBy, lastPacket=$lastPktText"
        lastDisconnectDiagnostic = diagSummary

        cancelAllPendingWaiters()
        discoveryStarted.set(false)
        initCommandsSent.set(false)
        // Avoid redundant disconnect() calls on already-terminated link error statuses (e.g. 8, 34, 133).
        val shouldSendDisconnect = isManual && status !in setOf(8, 34, 133)
        closeGattHandle(gatt, sendDisconnect = shouldSendDisconnect)

        runCatching {
            if (isManual) {
                Log.i(TAG, "BLE disconnect callback: $diagSummary")
            } else {
                Log.w(TAG, "Genuine BLE disconnect (no auto-reconnect): $diagSummary")
            }
        }

        if (!isManual) {
            _latestTelemetry.value = null
            _latestSettings.value = null
            _deviceInfo.value = null
            _samplingHz.value = 0.0
            telemetryRepository.clearSessionData()
            lastFrameMonoMs.set(0L)
        }
        val idleState = connectGuard.state
        _connectionState.value = idleState
        updateSnapshot { prev ->
            val next = if (isManual) BleStateLogic.onManualDisconnect(prev) else BleStateLogic.onGenuineDisconnect(prev)
            next.copy(
                connectionState = idleState,
                lastGattError = if (isManual) null else "$reason: $statusDesc (last RSSI=$lastRssiText)"
            )
        }
        recordEvent(
            "DISCONNECT",
            isManual,
            "status=$status",
            "$reason — $statusDesc | device=$targetAddr | lastRssi=$lastRssiText | initiator=$initiatedBy | lastPkt=$lastPktText (no auto-reconnect)"
        )
    }

    private fun propertyLabels(properties: Int): List<String> = buildList {
        if ((properties and BluetoothGattCharacteristic.PROPERTY_READ) != 0) add("READ")
        if ((properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) add("WRITE_NO_RESPONSE")
        if ((properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) add("WRITE")
        if ((properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) add("NOTIFY")
        if ((properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) add("INDICATE")
    }

    private fun isCurrentGatt(gatt: BluetoothGatt): Boolean =
        BleStateLogic.isValidGattCallback(activeGatt != null, activeGatt === gatt) &&
            connectGuard.isCurrentSession(gatt)

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            val isCurrent = synchronized(gattLifecycleLock) { isCurrentGatt(gatt) }
            if (!isCurrent) {
                runCatching {
                    Log.i(TAG, "Ignoring stale GATT callback handle (status=$status, newState=$newState)")
                }
                runCatching { gatt.close() }
                return
            }

            when (BleStateLogic.resolveConnectionStateEvent(status, newState)) {
                ConnectionStateDecision.ERROR_DISCONNECT -> {
                    handleGenuineDisconnect(gatt, status, "onConnectionStateChange error")
                }
                ConnectionStateDecision.CONNECTED -> {
                    if (!connectGuard.onConnected(gatt)) return
                    cancelConnectTimeout()
                    setConnectionState(BleConnectionState.CONNECTED)
                    updateSnapshot {
                        it.copy(
                            selectedDeviceAddress = gatt.device?.address ?: it.selectedDeviceAddress,
                            selectedDeviceName = it.selectedDeviceName ?: runCatching { gatt.device?.name }.getOrNull(),
                            notificationDetail = "Connected — discovering GATT services...",
                            lastGattError = null
                        )
                    }
                    recordEvent("STATE_CONNECTED", true, "GATT_SUCCESS", "Connected to ${gatt.device?.address}")
                    startRssiPolling(gatt)

                    // Call discoverServices() exactly ONCE after a brief radio-settle delay.
                    if (discoveryStarted.compareAndSet(false, true)) {
                        scope.launch {
                            delay(BleStateLogic.DISCOVER_SERVICES_SETTLE_MS)
                            gattOpMutex.withLock {
                                if (!isCurrentGatt(gatt)) return@withLock
                                val started = runCatching { gatt.discoverServices() }.getOrDefault(false)
                                if (started) {
                                    recordEvent("DISCOVER_SERVICES", true, "STARTED", "Waiting for onServicesDiscovered()")
                                } else {
                                    val msg = "discoverServices() returned false."
                                    updateSnapshot { it.copy(lastGattError = msg, notificationDetail = msg) }
                                    recordEvent("DISCOVER_SERVICES", false, "FALSE", msg)
                                }
                            }
                        }
                    }
                }
                ConnectionStateDecision.DISCONNECTED -> {
                    handleGenuineDisconnect(gatt, status, "STATE_DISCONNECTED")
                }
                ConnectionStateDecision.IGNORE -> Unit
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (!isCurrentGatt(gatt)) return
            val services = gatt.services ?: emptyList()
            val serviceInfos = services.map { svc ->
                BleServiceInfo(
                    serviceUuid = svc.uuid.toString(),
                    characteristics = svc.characteristics.map { ch ->
                        BleCharInfo(
                            uuid = ch.uuid.toString(),
                            properties = propertyLabels(ch.properties),
                            hasCccd = ch.getDescriptor(JkBmsProtocol.CCCD_DESCRIPTOR) != null
                        )
                    }
                )
            }

            if (status != BluetoothGatt.GATT_SUCCESS) {
                val msg = "Service discovery failed: ${BleHelpers.decodeGattStatus(status)}"
                updateSnapshot {
                    it.copy(
                        servicesDiscovered = false,
                        discoveredServices = serviceInfos,
                        lastGattError = msg,
                        notificationDetail = msg
                    )
                }
                recordEvent("ON_SERVICES_DISCOVERED", false, "status=$status", msg)
                return
            }

            val ffe0 = gatt.getService(JkBmsProtocol.SERVICE_FFE0)
            val ffe1 = ffe0?.getCharacteristic(JkBmsProtocol.CHAR_FFE1)
            if (ffe0 == null || ffe1 == null) {
                val msg = "Required JK BMS service FFE0 / characteristic FFE1 not found (${services.size} service(s))."
                updateSnapshot {
                    it.copy(
                        servicesDiscovered = true,
                        discoveredServices = serviceInfos,
                        lastGattError = msg,
                        notificationDetail = "FFE0/FFE1 missing"
                    )
                }
                recordEvent("ON_SERVICES_DISCOVERED", false, "FFE1_MISSING", msg)
                return
            }

            val props = propertyLabels(ffe1.properties)
            val canNotify = (ffe1.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
            val canIndicate = (ffe1.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
            val canWriteNoResp = (ffe1.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            ffe1Characteristic = ffe1
            ffe1WriteType = if (canWriteNoResp) {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            }

            updateSnapshot {
                it.copy(
                    servicesDiscovered = true,
                    discoveredServices = serviceInfos,
                    selectedServiceUuid = ffe0.uuid.toString(),
                    selectedCharUuid = ffe1.uuid.toString(),
                    selectedCharProperties = props,
                    lastGattError = null
                )
            }
            recordEvent(
                "ON_SERVICES_DISCOVERED",
                true,
                "GATT_SUCCESS",
                "Found FFE0/FFE1 [${props.joinToString(", ")}] (${services.size} service(s))"
            )

            if (!canNotify && !canIndicate) {
                val msg = "FFE1 lacks NOTIFY/INDICATE property."
                updateSnapshot {
                    it.copy(
                        notificationStatus = NotificationStatus.FAILED,
                        notificationDetail = msg,
                        lastGattError = msg
                    )
                }
                recordEvent("ENABLE_NOTIFICATIONS", false, "NO_NOTIFY_PROP", msg)
                return
            }

            // Enable notifications strictly via serialized GATT queue; wait for onDescriptorWrite(GATT_SUCCESS).
            scope.launch {
                enableFfe1NotificationsLocked(gatt, ffe1, canNotify)
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (!isCurrentGatt(gatt)) return
            if (descriptor.uuid != JkBmsProtocol.CCCD_DESCRIPTOR) return
            pendingDescriptorWrite?.complete(status)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (!isCurrentGatt(gatt)) return
            pendingCharWrite?.complete(status)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (!isCurrentGatt(gatt)) return
            handleIncomingBytes(value)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (!isCurrentGatt(gatt)) return
            @Suppress("DEPRECATION")
            characteristic.value?.let { handleIncomingBytes(it) }
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
            if (!isCurrentGatt(gatt)) return
            if (status != BluetoothGatt.GATT_SUCCESS) return
            // Diagnostic-only RSSI update: NEVER disconnects, reconnects, or changes connection state.
            connectGuard.onRssiUpdated(rssi)
            val nowWall = System.currentTimeMillis()
            updateSnapshot { BleStateLogic.onRssiRead(it, rssi, nowWall) }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun enableFfe1NotificationsLocked(
        gatt: BluetoothGatt,
        ffe1: BluetoothGattCharacteristic,
        preferNotify: Boolean
    ) {
        if (!BleStateLogic.canEnableNotifications(
                connectionState = _connectionState.value,
                notificationStatus = _snapshot.value.notificationStatus,
                servicesDiscovered = _snapshot.value.servicesDiscovered
            )
        ) {
            return
        }

        val succeeded = gattOpMutex.withLock {
            if (!isCurrentGatt(gatt)) return@withLock false
            updateSnapshot {
                it.copy(
                    notificationStatus = NotificationStatus.ENABLING,
                    notificationDetail = "Enabling FFE1 notifications..."
                )
            }

            val localOk = runCatching { gatt.setCharacteristicNotification(ffe1, true) }.getOrDefault(false)
            if (!localOk) {
                val msg = "setCharacteristicNotification(FFE1, true) returned false."
                updateSnapshot {
                    it.copy(
                        notificationStatus = NotificationStatus.FAILED,
                        notificationDetail = msg,
                        lastGattError = msg
                    )
                }
                recordEvent("SET_NOTIFICATION", false, "FALSE", msg)
                return@withLock false
            }

            val cccd = ffe1.getDescriptor(JkBmsProtocol.CCCD_DESCRIPTOR)
            if (cccd == null) {
                val msg = "CCCD descriptor (0x2902) not found on FFE1."
                updateSnapshot {
                    it.copy(
                        notificationStatus = NotificationStatus.FAILED,
                        notificationDetail = msg,
                        lastGattError = msg
                    )
                }
                recordEvent("WRITE_CCCD", false, "MISSING_2902", msg)
                return@withLock false
            }

            val enableBytes = if (preferNotify) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            }

            val deferred = CompletableDeferred<Int>()
            pendingDescriptorWrite = deferred
            var writeInitDetail: String? = null
            val initiated = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val code = gatt.writeDescriptor(cccd, enableBytes)
                    if (code != BluetoothStatusCodes.SUCCESS) {
                        writeInitDetail = BleHelpers.decodeBluetoothStatusCode(code)
                    }
                    code == BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = enableBytes
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(cccd)
                }
            }.onFailure { err ->
                writeInitDetail = err.message ?: err.javaClass.simpleName
            }.getOrDefault(false)

            if (!initiated) {
                pendingDescriptorWrite = null
                val reason = writeInitDetail?.let { " ($it)" } ?: ""
                val msg = "writeDescriptor(CCCD) failed to initiate$reason."
                updateSnapshot {
                    it.copy(
                        notificationStatus = NotificationStatus.FAILED,
                        notificationDetail = msg,
                        lastGattError = msg
                    )
                }
                recordEvent("WRITE_CCCD", false, writeInitDetail ?: "INIT_FALSE", msg)
                return@withLock false
            }

            val writeStatus = withTimeoutOrNull(5000L) { deferred.await() }
            pendingDescriptorWrite = null

            if (writeStatus == BluetoothGatt.GATT_SUCCESS) {
                updateSnapshot {
                    it.copy(
                        notificationStatus = NotificationStatus.ENABLED,
                        notificationDetail = "Notifications enabled (GATT_SUCCESS)",
                        lastGattError = null
                    )
                }
                recordEvent("WRITE_CCCD", true, "GATT_SUCCESS", "FFE1 CCCD enabled successfully.")
                true
            } else {
                val detail = if (writeStatus == null) {
                    "onDescriptorWrite() timed out after 5s."
                } else {
                    BleHelpers.decodeGattStatus(writeStatus)
                }
                updateSnapshot {
                    it.copy(
                        notificationStatus = NotificationStatus.FAILED,
                        notificationDetail = "CCCD failed: $detail",
                        lastGattError = "CCCD write failed: $detail"
                    )
                }
                recordEvent("WRITE_CCCD", false, if (writeStatus == null) "TIMEOUT" else "status=$writeStatus", detail)
                false
            }
        }

        // Send initial JK02 requests ONCE only after CCCD GATT_SUCCESS — zero probe loops or repeats.
        if (succeeded && initCommandsSent.compareAndSet(false, true)) {
            sendCommand(JkBmsProtocol.buildDeviceInfoRequest())
            delay(300L)
            if (isCurrentGatt(gatt) && _snapshot.value.notificationStatus == NotificationStatus.ENABLED) {
                sendCommand(JkBmsProtocol.buildCellInfoRequest())
            }
        }
    }

    private fun handleIncomingBytes(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val rxMono = SystemClock.elapsedRealtime()
        val rxWall = System.currentTimeMillis()
        val hex = BleHelpers.formatHex(bytes)

        updateSnapshot { cur ->
            cur.copy(
                bytesReceived = cur.bytesReceived + bytes.size,
                notificationCount = cur.notificationCount + 1,
                lastRawHex = hex
            )
        }

        val packets = assembler.pushChunkWithAcks(bytes)
        updateSnapshot { it.copy(checksumFailures = assembler.checksumFailureCount) }

        for (pkt in packets) {
            if (pkt is JkParsedPacket.Ack) {
                val waiters = ackWaiters.toList()
                ackWaiters.clear()
                for (w in waiters) w.complete(pkt.ack)
                continue
            }

            val frame = (pkt as JkParsedPacket.Frame).data
            val frameType = frame[4].toInt() and 0xFF
            when (frameType) {
                JkBmsProtocol.FRAME_TYPE_DEVICE_INFO -> {
                    runCatching { JkBmsProtocol.decodeDeviceInfo(frame) }
                        .onSuccess { info ->
                            _detectedProtocolVersion.value = info.inferredProtocolVersion
                            _deviceInfo.value = info
                            telemetryRepository.updateDetectedProtocolVersion(info.inferredProtocolVersion)
                            telemetryRepository.publishDeviceInfo(info)
                            updateSnapshot {
                                promoteNotificationEnabledIfConnected(it)
                                    .copy(validPacketCount = it.validPacketCount + 1)
                            }
                            val waiters = deviceInfoWaiters.toList()
                            deviceInfoWaiters.clear()
                            for (w in waiters) w.complete(info)
                        }
                        .onFailure { err ->
                            updateSnapshot {
                                it.copy(
                                    invalidPacketCount = it.invalidPacketCount + 1,
                                    lastGattError = "0x03 decode error: ${err.message}"
                                )
                            }
                        }
                }
                JkBmsProtocol.FRAME_TYPE_SETTINGS -> {
                    runCatching { JkBmsProtocol.decodeSettings(frame, activeProtocolVersion()) }
                        .onSuccess { settings ->
                            _latestSettings.value = settings
                            _settingsEvents.tryEmit(settings)
                            telemetryRepository.publishSettings(settings)
                            updateSnapshot {
                                promoteNotificationEnabledIfConnected(it)
                                    .copy(validPacketCount = it.validPacketCount + 1)
                            }
                            val waiters = settingsWaiters.toList()
                            settingsWaiters.clear()
                            for (w in waiters) w.complete(settings)
                        }
                        .onFailure { err ->
                            updateSnapshot {
                                it.copy(
                                    invalidPacketCount = it.invalidPacketCount + 1,
                                    lastGattError = "0x01 decode error: ${err.message}"
                                )
                            }
                        }
                }
                JkBmsProtocol.FRAME_TYPE_CELL_INFO -> {
                    val decodeStartNs = SystemClock.elapsedRealtimeNanos()
                    if (_protocolOverride.value == null && _deviceInfo.value == null) {
                        JkBmsProtocol.detectTelemetryLayout(frame)?.let { inferred ->
                            _detectedProtocolVersion.value = inferred
                            telemetryRepository.updateDetectedProtocolVersion(inferred)
                        }
                    }
                    runCatching { JkBmsProtocol.decodeTelemetry(frame, activeProtocolVersion()) }
                        .onSuccess { decoded ->
                            val decodeMs = (SystemClock.elapsedRealtimeNanos() - decodeStartNs) / 1_000_000.0
                            val roundedDecodeMs = kotlin.math.round(decodeMs * 100.0) / 100.0
                            val prevMono = lastFrameMonoMs.getAndSet(rxMono)
                            val deltaMs = if (prevMono > 0L) (rxMono - prevMono).coerceAtLeast(1L) else null
                            if (deltaMs != null) {
                                val hz = kotlin.math.round((1000.0 / deltaMs.coerceAtLeast(20L)) * 10.0) / 10.0
                                _samplingHz.value = hz
                                telemetryRepository.updateSamplingHz(hz)
                            }
                            val seq = nextPersistentSequence()
                            val stamped = decoded.copy(
                                receivedAtMonoMs = rxMono,
                                receivedAtWallMs = rxWall,
                                decodeDurationMs = roundedDecodeMs,
                                sequenceNumber = seq
                            )
                            _latestTelemetry.value = stamped
                            _telemetryEvents.tryEmit(stamped)
                            telemetryRepository.publishTelemetry(stamped)
                            val validCycleCount = stamped.cycleCount
                            if (validCycleCount != null) {
                                persistLastKnownCycleCount(_snapshot.value.selectedDeviceAddress, validCycleCount)
                            }
                            updateSnapshot {
                                promoteNotificationEnabledIfConnected(it).copy(
                                    validPacketCount = it.validPacketCount + 1,
                                    lastPacketWallMs = rxWall,
                                    lastPacketMonoMs = rxMono,
                                    bleIntervalMs = deltaMs,
                                    decodeDurationMs = roundedDecodeMs,
                                    lastKnownCycleCount = validCycleCount ?: it.lastKnownCycleCount
                                )
                            }
                        }
                        .onFailure { err ->
                            updateSnapshot {
                                it.copy(
                                    invalidPacketCount = it.invalidPacketCount + 1,
                                    lastGattError = "0x02 decode error: ${err.message}"
                                )
                            }
                        }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun sendCommand(frame: ByteArray): Boolean = gattOpMutex.withLock {
        val gatt = activeGatt
        val ch = ffe1Characteristic
        if (!BleStateLogic.canSendJkCommand(
                connectionState = _connectionState.value,
                hasActiveGatt = gatt != null,
                hasFfe1Characteristic = ch != null,
                notificationStatus = _snapshot.value.notificationStatus
            )
        ) {
            recordEvent("TX", false, "NOT_READY", "Blocked write while state=${_connectionState.value}, notify=${_snapshot.value.notificationStatus}")
            return@withLock false
        }
        val activeGattRef = gatt!!
        val activeCh = ch!!
        val hex = BleHelpers.formatHex(frame)

        val deferred = CompletableDeferred<Int>()
        pendingCharWrite = deferred
        var txInitDetail: String? = null
        val initiated = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val code = activeGattRef.writeCharacteristic(activeCh, frame, ffe1WriteType)
                if (code != BluetoothStatusCodes.SUCCESS) {
                    txInitDetail = BleHelpers.decodeBluetoothStatusCode(code)
                }
                code == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                activeCh.value = frame
                @Suppress("DEPRECATION")
                activeCh.writeType = ffe1WriteType
                @Suppress("DEPRECATION")
                activeGattRef.writeCharacteristic(activeCh)
            }
        }.onFailure { err ->
            txInitDetail = err.message ?: err.javaClass.simpleName
        }.getOrDefault(false)

        if (!initiated) {
            pendingCharWrite = null
            val reason = txInitDetail?.let { " ($it)" } ?: ""
            updateSnapshot { it.copy(lastWriteHex = hex, lastWriteResult = "writeCharacteristic() failed$reason") }
            recordEvent("TX", false, txInitDetail ?: "INIT_FALSE", hex)
            return@withLock false
        }

        val status = withTimeoutOrNull(3000L) { deferred.await() }
        pendingCharWrite = null
        val ok = status == BluetoothGatt.GATT_SUCCESS
        val statusLabel = when (status) {
            null -> "Callback timeout"
            BluetoothGatt.GATT_SUCCESS -> "GATT_SUCCESS"
            else -> BleHelpers.decodeGattStatus(status)
        }
        updateSnapshot { it.copy(lastWriteHex = hex, lastWriteResult = statusLabel) }
        recordEvent("TX", ok, statusLabel, "${frame.size}B -> FFE1")
        ok
    }

    suspend fun requestSettingsAndDeviceInfo() {
        sendCommand(JkBmsProtocol.buildDeviceInfoRequest())
        delay(300L)
        sendCommand(JkBmsProtocol.buildSettingsRequest())
    }

    suspend fun writeRegisterAndVerify(
        register: Int,
        dataLength: Int = 4,
        valueInt32: Int = 0,
        label: String,
        verifySource: String = "settings",
        expectedRawValue: String? = null
    ): BleWriteResult = registerOpMutex.withLock {
        if (!BleStateLogic.canSendJkCommand(
                connectionState = _connectionState.value,
                hasActiveGatt = activeGatt != null,
                hasFfe1Characteristic = ffe1Characteristic != null,
                notificationStatus = _snapshot.value.notificationStatus
            )
        ) {
            return@withLock BleWriteResult(
                ok = false,
                status = "failed_offline",
                message = "Not connected / notifications not enabled."
            )
        }

        val writeStartMono = SystemClock.elapsedRealtime()
        ackWaiters.clear()
        val ackDef = CompletableDeferred<JkAckFrame>()
        ackWaiters.add(ackDef)

        val sent = sendCommand(JkBmsProtocol.buildCommandFrame(register, dataLength, valueInt32))
        if (!sent) {
            ackWaiters.remove(ackDef)
            return@withLock BleWriteResult(ok = false, status = "failed_offline", message = "Failed to transmit $label over FFE1.")
        }

        val ack = withTimeoutOrNull(1500L) { ackDef.await() }
        ackWaiters.remove(ackDef)

        if (ack != null && ack.rejected) {
            return@withLock BleWriteResult(ok = false, status = "rejected", ack = ack, message = "BMS rejected $label.")
        }
        if (verifySource == "ack_only") {
            return@withLock BleWriteResult(
                ok = ack?.accepted == true,
                status = if (ack?.accepted == true) "acknowledged" else "expired",
                ack = ack,
                message = if (ack?.accepted == true) "$label acknowledged (0xC8 OK)." else "No 0xC8 ACK received for $label."
            )
        }

        delay(250L)
        if (_connectionState.value != BleConnectionState.CONNECTED) {
            return@withLock BleWriteResult(ok = false, status = "failed_offline", ack = ack, message = "Disconnected before read-back for $label.")
        }

        if (verifySource == "device_info") {
            deviceInfoWaiters.clear()
            val infoDef = CompletableDeferred<JkDeviceInfoFrame>()
            deviceInfoWaiters.add(infoDef)
            sendCommand(JkBmsProtocol.buildDeviceInfoRequest())
            val info = withTimeoutOrNull(2000L) { infoDef.await() }
            deviceInfoWaiters.remove(infoDef)
            if (info == null) {
                return@withLock BleWriteResult(ok = false, status = "expired", ack = ack, message = "Timed out waiting for 0x03 read-back for $label.")
            }
            val actual = when (label) {
                "uart1_protocol" -> info.uart1Protocol
                "can_bus_protocol" -> info.canProtocol
                else -> null
            }
            val matched = expectedRawValue != null && actual != null && actual.equals(expectedRawValue, ignoreCase = true)
            return@withLock BleWriteResult(
                ok = matched,
                status = if (matched) "verified_readback" else "rejected",
                ack = ack,
                deviceInfo = info,
                readbackValue = actual,
                message = if (matched) "$label verified ($actual)." else "Read-back mismatch for $label: expected '$expectedRawValue', got '$actual'."
            )
        }

        settingsWaiters.clear()
        val settingsDef = CompletableDeferred<JkSettingsFrame>()
        settingsWaiters.add(settingsDef)
        sendCommand(JkBmsProtocol.buildSettingsRequest())
        val settings = withTimeoutOrNull(2000L) { settingsDef.await() }
        settingsWaiters.remove(settingsDef)
        if (settings == null) {
            return@withLock BleWriteResult(ok = false, status = "expired", ack = ack, message = "Timed out waiting for 0x01 read-back for $label.")
        }

        if (label == "battery_chemistry") {
            val deadline = SystemClock.elapsedRealtime() + 700L
            while ((_latestTelemetry.value?.receivedAtMonoMs ?: 0L) < writeStartMono &&
                SystemClock.elapsedRealtime() < deadline &&
                _connectionState.value == BleConnectionState.CONNECTED
            ) {
                delay(60L)
            }
        }

        val actual = readSettingsField(settings, label)
        val matched = expectedRawValue != null && actual != null && readbackValuesMatch(actual, expectedRawValue)
        BleWriteResult(
            ok = matched,
            status = if (matched) "verified_readback" else "rejected",
            ack = ack,
            settings = settings,
            readbackValue = actual,
            message = if (matched) "$label verified ($actual)." else "Read-back mismatch for $label: expected '$expectedRawValue', got '${actual ?: "missing"}'."
        )
    }

    private fun readSettingsField(settings: JkSettingsFrame, paramId: String): String? = when (paramId) {
        "battery_chemistry" -> when (_latestTelemetry.value?.batteryTypeCode) {
            0 -> "LFP"
            1 -> "NCM"
            2 -> "LTO"
            else -> when {
                settings.cellOvpV <= 2.95 -> "LTO"
                settings.cellOvpV >= 4.00 -> "NCM"
                settings.cellOvpV in 3.30..3.85 -> "LFP"
                else -> null
            }
        }
        "charge_mosfet" -> settings.chargeSwitchOn.toString()
        "discharge_mosfet" -> settings.dischargeSwitchOn.toString()
        "balancer_enabled" -> settings.balancerSwitchOn.toString()
        "cell_count" -> settings.cellCount.toString()
        "battery_capacity" -> settings.nominalCapacityAh.toString()
        "balance_trigger_diff" -> settings.balanceTriggerVoltageV.toString()
        "balance_start_voltage" -> settings.balanceStartVoltageV.toString()
        "max_balance_current" -> settings.maxBalanceCurrentA.toString()
        "smart_sleep_voltage" -> settings.smartSleepVoltageV.toString()
        "cell_uvp" -> settings.cellUvpV.toString()
        "cell_uvpr" -> settings.cellUvprV.toString()
        "cell_ovp" -> settings.cellOvpV.toString()
        "cell_ovpr" -> settings.cellOvprV.toString()
        "soc_100_voltage" -> settings.soc100VoltageV.toString()
        "soc_0_voltage" -> settings.soc0VoltageV.toString()
        "cell_rcv" -> settings.cellRequestChargeVoltageV.toString()
        "cell_rfv" -> settings.cellRequestFloatVoltageV.toString()
        "power_off_voltage" -> settings.powerOffVoltageV.toString()
        "cont_charge_current" -> settings.maxChargeCurrentA.toString()
        "charge_ocp_delay" -> settings.chargeOcpDelayS.toString()
        "charge_ocp_recovery" -> settings.chargeOcpRecoveryTimeS.toString()
        "cont_discharge_current" -> settings.maxDischargeCurrentA.toString()
        "discharge_ocp_delay" -> settings.dischargeOcpDelayS.toString()
        "discharge_ocp_recovery" -> settings.dischargeOcpRecoveryTimeS.toString()
        "scp_recovery_time" -> settings.scpRecoveryTimeS.toString()
        "scp_delay" -> settings.scpDelayUs.toString()
        "charge_otp" -> settings.chargeOtpC.toString()
        "charge_otp_recovery" -> settings.chargeOtpRecoveryC.toString()
        "discharge_otp" -> settings.dischargeOtpC.toString()
        "discharge_otp_recovery" -> settings.dischargeOtpRecoveryC.toString()
        "charge_utp" -> settings.chargeUtpC.toString()
        "charge_utp_recovery" -> settings.chargeUtpRecoveryC.toString()
        "discharge_utp" -> settings.dischargeUtpC?.toString()
        "discharge_utp_recovery" -> settings.dischargeUtpRecoveryC?.toString()
        "mosfet_otp" -> settings.mosfetOtpC.toString()
        "mosfet_otp_recovery" -> settings.mosfetOtpRecoveryC.toString()
        "heating_enabled" -> settings.heatingEnabled?.toString()
        "lcd_always_on" -> settings.displayAlwaysOn?.toString()
        "smart_sleep_enabled" -> settings.smartSleepEnabled?.toString()
        "disable_pcl_module" -> settings.disablePclModule?.toString()
        "intermittent_alarm" -> settings.dryAlarmIntermittent?.toString()
        "smart_sleep_hours" -> settings.smartSleepDelayH?.toString()
        else -> null
    }

    private fun readbackValuesMatch(actual: String, expected: String): Boolean {
        val a = actual.trim().lowercase(Locale.US)
        val e = expected.trim().lowercase(Locale.US)
        if (a == e) return true
        val ba = when (a) { "true", "on", "1" -> true; "false", "off", "0" -> false; else -> null }
        val be = when (e) { "true", "on", "1" -> true; "false", "off", "0" -> false; else -> null }
        if (ba != null && be != null) return ba == be
        val na = a.toDoubleOrNull()
        val ne = e.toDoubleOrNull()
        return na != null && ne != null && kotlin.math.abs(na - ne) <= 0.05
    }

    fun exportDiagnosticReport(
        firebaseInitialized: Boolean,
        rtdbConfigured: Boolean,
        cloudUploadMs: Long?,
        cloudError: String?,
        networkAvailable: Boolean? = null,
        cloudStatusLabel: String? = null,
        offlineBufferedCount: Int? = null,
        durableQueueSummary: String? = null,
        storageWarning: String? = null,
        firebaseUid: String? = null,
        firebaseEmail: String? = null,
        emailVerified: Boolean? = null,
        lastHeartbeatRtdbWallMs: Long? = null,
        lastHeartbeatFsWallMs: Long? = null
    ): String {
        val s = _snapshot.value
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return buildString {
            appendLine("=== GIGAPOWERBMS Manual BLE Report ===")
            appendLine("Generated: ${fmt.format(Date())}")
            appendLine("Bluetooth State: ${BleSignalEvaluator.formatConnectionStatusLabel(s.connectionState, s.lastRssiDbm)}")
            appendLine("Raw State: ${s.connectionState} | Connection Attempts: ${s.connectionAttemptCount}")
            appendLine("Selected Device: ${s.selectedDeviceName ?: "None"} (${s.selectedDeviceAddress ?: "N/A"})")
            appendLine("RSSI: ${s.lastRssiDbm?.let { "$it dBm" } ?: "Unknown"} | Signal Warning: ${s.signalWarning ?: "None"}")
            appendLine("Service / Char: ${s.selectedServiceUuid ?: "None"} / ${s.selectedCharUuid ?: "None"} [${s.selectedCharProperties.joinToString(", ")}]")
            appendLine("Notifications: ${s.notificationStatus.label} (${s.notificationDetail})")
            appendLine("Bytes RX: ${s.bytesReceived} | Notifications RX: ${s.notificationCount}")
            appendLine("Valid Packets: ${s.validPacketCount} | Invalid: ${s.invalidPacketCount} | Checksum Fails: ${s.checksumFailures}")
            appendLine("Last Successful Notification: ${s.lastPacketWallMs?.let { fmt.format(Date(it)) } ?: "None"}")
            appendLine("Last Write TX: ${s.lastWriteHex ?: "None"} -> ${s.lastWriteResult}")
            appendLine("Last GATT Status: ${s.lastGattStatus ?: "None"}")
            appendLine("Last GATT Error: ${s.lastGattError ?: "None"}")
            appendLine("Last Disconnect Context: ${lastDisconnectDiagnostic ?: "None"}")
            appendLine("Cloud Status: ${cloudStatusLabel ?: "Unknown"} | Network Available: ${networkAvailable?.toString() ?: "Unknown"} | Room Cached Packets: ${offlineBufferedCount ?: 0}")
            appendLine("Firebase Auth: uid=${firebaseUid ?: "none"} | email=${firebaseEmail ?: "none"} | verified=${emailVerified?.toString() ?: "unknown"}")
            appendLine("Gateway Heartbeats: RTDB=${lastHeartbeatRtdbWallMs?.let { fmt.format(Date(it)) } ?: "None"} | Firestore=${lastHeartbeatFsWallMs?.let { fmt.format(Date(it)) } ?: "None"}")
            if (!durableQueueSummary.isNullOrBlank()) {
                appendLine("Durable Queue: $durableQueueSummary")
            }
            if (!storageWarning.isNullOrBlank()) {
                appendLine("Storage Warning: $storageWarning")
            }
            appendLine("Firebase Init: $firebaseInitialized | RTDB: $rtdbConfigured | Upload: ${cloudUploadMs ?: -1} ms | Error: ${cloudError ?: "None"}")
            appendLine()
            appendLine("--- Discovered Services (${s.discoveredServices.size}) ---")
            s.discoveredServices.forEach { svc ->
                appendLine("Service ${svc.serviceUuid}")
                svc.characteristics.forEach { ch ->
                    appendLine("  ${ch.uuid} [${ch.properties.joinToString(", ")}] CCCD=${ch.hasCccd}")
                }
            }
            appendLine()
            appendLine("--- GATT Event Log (${s.gattLog.size}) ---")
            s.gattLog.forEach { ev ->
                appendLine("${fmt.format(Date(ev.timestampWallMs))} [${if (ev.ok) "OK" else "FAIL"}] ${ev.operation} (${ev.status}) — ${ev.detail}")
            }
        }
    }
}
