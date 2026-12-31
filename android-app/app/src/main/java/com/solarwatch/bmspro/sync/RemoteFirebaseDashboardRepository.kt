package com.solarwatch.bmspro.sync

import android.content.Context
import android.os.Build
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.messaging.FirebaseMessaging
import com.solarwatch.bmspro.SolarWatchApplication
import com.solarwatch.bmspro.alarm.AlarmEvaluationAction
import com.solarwatch.bmspro.alarm.LowBatteryAlarmConfig
import com.solarwatch.bmspro.alarm.LowBatteryAlarmEvaluator
import com.solarwatch.bmspro.alarm.LowBatteryAlarmManager
import com.solarwatch.bmspro.alarm.SocAlarmAudioController
import com.solarwatch.bmspro.protocol.Jk02Protocol
import com.solarwatch.bmspro.service.RemoteFirebaseMonitorService
import com.solarwatch.bmspro.ui.BatteryCycleDisplayState
import com.solarwatch.bmspro.ui.BatteryCycleStatusKind
import com.solarwatch.bmspro.ui.CellDisplayCard
import com.solarwatch.bmspro.ui.DashboardPresentation
import com.solarwatch.bmspro.ui.TelemetryFreshnessState
import com.solarwatch.bmspro.ui.theme.GraphHistoryFilter
import com.solarwatch.bmspro.ui.theme.TelemetryHistorySample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Discovered remote BMS gateway device registered under the signed-in owner's UID.
 */
data class RemoteGatewayDevice(
    val deviceId: String,
    val deviceName: String,
    val chemistry: String,
    val cellCount: Int,
    val nominalCapacityAh: Double,
    val updatedAtMs: Long?
)

/**
 * Live gateway health reported by the existing Android Gateway phone at
 * `devices/{deviceId}/status/gateway`.
 */
data class RemoteGatewayStatus(
    val deviceId: String,
    val ownerUid: String,
    val bleState: String,
    val gatewayOnline: Boolean,
    val samplingHz: Double?,
    val updatedAtMs: Long?,
    val source: String
)

/**
 * Live JK BMS telemetry uploaded by the existing Android Gateway phone at
 * `devices/{deviceId}/telemetry/latest`.
 */
data class RemoteTelemetryFrame(
    val deviceId: String,
    val ownerUid: String,
    val sourceMode: String,
    val socPercent: Double,
    val sohPercent: Double?,
    val packVoltageV: Double,
    val packCurrentA: Double,
    val packPowerW: Double,
    val remainingCapacityAh: Double?,
    val nominalCapacityAh: Double?,
    val cycleCount: Long?,
    val mosfetTempC: Double?,
    val batteryTemp1C: Double?,
    val batteryTemp2C: Double?,
    val cellAvgV: Double?,
    val cellMaxV: Double?,
    val cellMinV: Double?,
    val cellDiffMv: Double?,
    val balancingCurrentA: Double?,
    val chargeMosfetOn: Boolean?,
    val dischargeMosfetOn: Boolean?,
    val balancerEnabled: Boolean?,
    val isBalancingActive: Boolean?,
    val alarmCount: Int,
    val cellVoltagesV: List<Double>,
    val updatedAtMs: Long?,
    val receivedAtLocalMs: Long,
    val source: String
)

/**
 * Active JK BMS configuration read back by the gateway phone and mirrored at
 * `devices/{deviceId}/configuration/active`.
 */
data class RemoteActiveConfig(
    val deviceId: String,
    val chemistry: String,
    val cellCount: Int,
    val nominalCapacityAh: Double?,
    val parameters: Map<String, String>,
    val updatedAtMs: Long?,
    val source: String
)

/**
 * Authenticated remote command record stored at `devices/{deviceId}/commands/{commandId}`.
 * Only the gateway phone (with `auth.token.gateway == true`) may confirm `verified_readback`.
 */
data class RemoteCommandRecord(
    val commandId: String,
    val deviceId: String,
    val paramId: String,
    val targetName: String,
    val previousValue: String,
    val requestedValue: String,
    val verifiedValue: String?,
    val status: String,
    val errorMessage: String?,
    val updatedAtMs: Long?,
    val expiresAtMs: Long?
) {
    val isTerminal: Boolean
        get() = status in setOf("verified_readback", "rejected", "failed_offline", "expired")
}

data class RemoteAuthState(
    val signedIn: Boolean = false,
    val uid: String? = null,
    val email: String? = null,
    val emailVerified: Boolean = false,
    val isBusy: Boolean = false,
    val error: String? = null
)

data class RemoteGatewayHealth(
    val isOnline: Boolean,
    val label: String,
    val heartbeatAgeSec: Double?,
    val bmsLinkLabel: String,
    val isBmsConnected: Boolean
)

data class RemoteFreshnessInfo(
    val state: TelemetryFreshnessState,
    val label: String,
    val ageSeconds: Double?
)

/**
 * Pure JVM-testable evaluator for remote Firebase gateway health, telemetry freshness,
 * and command lifecycle rules. Zero Android / Firebase dependencies.
 */
object RemoteFreshnessEvaluator {
    const val GATEWAY_STALE_MS = 65_000L
    const val TELEMETRY_LIVE_MS = 45_000L
    const val TELEMETRY_DELAYED_MS = 120_000L

    fun isDemoOrPlaceholderId(sourceMode: String?, deviceId: String?): Boolean {
        val src = sourceMode?.trim()?.lowercase().orEmpty()
        if (src == "demo_sim" || src == "demo" || src == "simulated") return true
        val id = deviceId?.trim()?.lowercase().orEmpty()
        return id.startsWith("demo") || id.contains("mock") || id.contains("placeholder") || id.contains("sim-")
    }

    fun evaluateGatewayHealth(
        status: RemoteGatewayStatus?,
        serverNowMs: Long,
        fallbackLastTelemetryAtMs: Long? = null
    ): RemoteGatewayHealth {
        if (status == null) {
            return RemoteGatewayHealth(
                isOnline = false,
                label = "WAITING FOR GATEWAY",
                heartbeatAgeSec = null,
                bmsLinkLabel = "Unknown",
                isBmsConnected = false
            )
        }
        val effectiveTs = listOfNotNull(status.updatedAtMs, fallbackLastTelemetryAtMs).maxOrNull()
        val ageMs = effectiveTs?.let { (serverNowMs - it).coerceAtLeast(0L) }
        val ageSec = ageMs?.let { (it / 100.0).roundToInt() / 10.0 }
        val freshHeartbeat = ageMs != null && ageMs <= GATEWAY_STALE_MS
        val isOnline = status.gatewayOnline && freshHeartbeat

        val bmsConnected = isOnline && status.bleState == "connected_verified"
        val bmsLabel = when (status.bleState) {
            "connected_verified" -> if (isOnline) "Connected (Live JK BMS)" else "Last known: Connected"
            "connecting" -> "Gateway connecting to BMS"
            "reconnecting" -> "Gateway reconnecting to BMS"
            "scanning" -> "Gateway scanning for BMS"
            "demo_sim" -> "Demo Simulation (Rejected)"
            "error" -> "BMS Communication Error"
            "disconnected" -> "BMS Disconnected on Gateway"
            else -> status.bleState.ifBlank { "Unknown" }
        }
        val label = when {
            isOnline -> "GATEWAY ONLINE"
            status.gatewayOnline && !freshHeartbeat -> "GATEWAY STALE (${ageSec?.toInt() ?: 0}s)"
            else -> "GATEWAY OFFLINE"
        }
        return RemoteGatewayHealth(
            isOnline = isOnline,
            label = label,
            heartbeatAgeSec = ageSec,
            bmsLinkLabel = bmsLabel,
            isBmsConnected = bmsConnected
        )
    }

    fun evaluateTelemetryFreshness(
        authenticated: Boolean,
        gatewayHealth: RemoteGatewayHealth,
        telemetry: RemoteTelemetryFrame?,
        serverNowMs: Long
    ): RemoteFreshnessInfo {
        if (!authenticated) {
            return RemoteFreshnessInfo(
                state = TelemetryFreshnessState.DISCONNECTED,
                label = "SIGN IN REQUIRED",
                ageSeconds = null
            )
        }
        if (telemetry == null) {
            return RemoteFreshnessInfo(
                state = if (gatewayHealth.isOnline) TelemetryFreshnessState.WAITING else TelemetryFreshnessState.DISCONNECTED,
                label = if (gatewayHealth.isOnline) "WAITING FOR TELEMETRY" else "NO CLOUD DATA YET",
                ageSeconds = null
            )
        }
        if (isDemoOrPlaceholderId(telemetry.sourceMode, telemetry.deviceId)) {
            return RemoteFreshnessInfo(
                state = TelemetryFreshnessState.DISCONNECTED,
                label = "DEMO PACKET BLOCKED",
                ageSeconds = null
            )
        }
        val ts = telemetry.updatedAtMs
        if (ts == null || ts <= 0L) {
            return RemoteFreshnessInfo(
                state = TelemetryFreshnessState.WAITING,
                label = "MISSING TIMESTAMP",
                ageSeconds = null
            )
        }
        val ageMs = (serverNowMs - ts).coerceAtLeast(0L)
        val ageSec = (ageMs / 100.0).roundToInt() / 10.0
        return when {
            ageMs <= TELEMETRY_LIVE_MS && gatewayHealth.isOnline ->
                RemoteFreshnessInfo(TelemetryFreshnessState.LIVE_DATA, "LIVE CLOUD STREAM", ageSec)
            ageMs <= TELEMETRY_LIVE_MS ->
                RemoteFreshnessInfo(TelemetryFreshnessState.LIVE_DATA, "RECENT PACKET (${ageSec}s)", ageSec)
            ageMs <= TELEMETRY_DELAYED_MS ->
                RemoteFreshnessInfo(TelemetryFreshnessState.STALE, "STALE (${ageSec}s ago)", ageSec)
            else ->
                RemoteFreshnessInfo(TelemetryFreshnessState.STALE, "OLD (${formatAge(ageMs)} ago)", ageSec)
        }
    }

    fun formatAge(ageMs: Long): String {
        val sec = (ageMs / 1000L).coerceAtLeast(0L)
        return when {
            sec < 60L -> "${sec}s"
            sec < 3600L -> "${sec / 60L}m ${sec % 60L}s"
            else -> "${sec / 3600L}h ${(sec % 3600L) / 60L}m"
        }
    }

    fun commandStatusLabel(status: String): String = when (status) {
        "pending_validation" -> "Validating"
        "pending_gateway" -> "Queued for Gateway"
        "sent_to_bms" -> "Sent to JK BMS"
        "acknowledged" -> "BMS Acknowledged"
        "verified_readback" -> "Verified Readback"
        "rejected" -> "Rejected"
        "failed_offline" -> "Failed (Offline)"
        "expired" -> "Expired"
        else -> status
    }

    fun isCommandConfirmedSuccess(status: String, verifiedValue: String?): Boolean =
        status == "verified_readback" && !verifiedValue.isNullOrBlank()
}

data class RemoteDashboardSnapshot(
    val auth: RemoteAuthState = RemoteAuthState(),
    val rtdbConnected: Boolean = false,
    val rtdbServerOffsetMs: Long = 0L,
    val rtdbOffsetInitialized: Boolean = false,
    val firestoreStatus: String = "Idle",
    val discoveredDevices: List<RemoteGatewayDevice> = emptyList(),
    val isDiscoveringDevices: Boolean = false,
    val selectedDeviceId: String? = null,
    val selectedDeviceName: String? = null,
    val gatewayStatus: RemoteGatewayStatus? = null,
    val latestTelemetry: RemoteTelemetryFrame? = null,
    val activeConfig: RemoteActiveConfig? = null,
    val remoteCommands: List<RemoteCommandRecord> = emptyList(),
    val historySamples: List<TelemetryHistorySample> = emptyList(),
    val isLoadingHistory: Boolean = false,
    val historyError: String? = null,
    val lastPacketLocalMs: Long? = null,
    val streamHz: Double = 0.0,
    val packetsReceivedSession: Long = 0L,
    val lastKnownCycleCount: Long? = null,
    val lastError: String? = null,
    val lastRtdbError: String? = null,
    val lastFirestoreError: String? = null,
    val commandDispatchBusy: Boolean = false,
    val lastCommandMessage: String? = null,
    val networkAvailable: Boolean = false,
    val fcmRegisteredToken: String? = null,
    val fcmStatusMessage: String = "Pending"
) {
    val serverNowMs: Long
        get() = System.currentTimeMillis() + rtdbServerOffsetMs

    fun gatewayHealth(nowMs: Long = serverNowMs): RemoteGatewayHealth =
        RemoteFreshnessEvaluator.evaluateGatewayHealth(
            status = gatewayStatus,
            serverNowMs = nowMs,
            fallbackLastTelemetryAtMs = latestTelemetry?.updatedAtMs
        )

    fun freshness(nowMs: Long = serverNowMs): RemoteFreshnessInfo =
        RemoteFreshnessEvaluator.evaluateTelemetryFreshness(
            authenticated = auth.signedIn && auth.emailVerified,
            gatewayHealth = gatewayHealth(nowMs),
            telemetry = latestTelemetry,
            serverNowMs = nowMs
        )

    fun cycleDisplay(nowMs: Long = serverNowMs): BatteryCycleDisplayState {
        val f = freshness(nowMs)
        val isLive = f.state == TelemetryFreshnessState.LIVE_DATA
        val hasCommFailure = !lastError.isNullOrBlank() && f.state != TelemetryFreshnessState.LIVE_DATA
        return DashboardPresentation.resolveBatteryCycleDisplay(
            isLiveTelemetry = isLive,
            liveCycleCount = latestTelemetry?.cycleCount,
            lastKnownCycleCount = lastKnownCycleCount,
            hasCommunicationFailure = hasCommFailure
        )
    }

    fun cellCards(nowMs: Long = serverNowMs): List<CellDisplayCard> {
        val t = latestTelemetry
        if (t == null || t.cellVoltagesV.isEmpty()) {
            return (1..8).map { num ->
                CellDisplayCard(num, "-- V", "Waiting", "--", false, false, false)
            }
        }
        val maxV = t.cellVoltagesV.maxOrNull() ?: 0.0
        val minV = t.cellVoltagesV.minOrNull() ?: 0.0
        val avgV = t.cellAvgV ?: t.cellVoltagesV.average()
        val isBalActive = t.isBalancingActive == true
        return t.cellVoltagesV.mapIndexed { idx, v ->
            val deltaMv = ((v - avgV) * 1000.0).roundToInt()
            val isHigh = abs(v - maxV) < 0.0005 && t.cellVoltagesV.size > 1
            val isLow = abs(v - minV) < 0.0005 && t.cellVoltagesV.size > 1 && !isHigh
            CellDisplayCard(
                cellNumber = idx + 1,
                voltageText = String.format(Locale.US, "%.3f V", v),
                deltaText = if (deltaMv >= 0) "+${deltaMv} mV" else "${deltaMv} mV",
                wireResText = "Remote",
                isHighest = isHigh,
                isLowest = isLow,
                isBalancing = isBalActive && (isHigh || isLow)
            )
        }
    }
}

/**
 * Pure Remote BMS Dashboard repository.
 *
 * Connects strictly to the existing Android Gateway mobile phone via Firebase RTDB + Firestore:
 *   JK BMS → BLE → Existing Gateway Android App → Firebase RTDB + Firestore → THIS Dashboard App
 *
 * Remote configuration/control writes authenticated `pending_gateway` commands to Firebase;
 * it NEVER opens a Bluetooth connection and NEVER reports success before the gateway writes
 * `verified_readback` with a non-empty `verifiedValue`.
 */
class RemoteFirebaseDashboardRepository(context: Context) {
    companion object {
        private const val TAG = "RemoteBmsRepo"
        const val FIRESTORE_DATABASE_ID = FirebaseSyncRepository.FIRESTORE_DATABASE_ID
        const val RTDB_URL = FirebaseSyncRepository.RTDB_URL
        private const val PREFS_NAME = "gigapowerbms_remote_dashboard_prefs"
        private const val KEY_SELECTED_DEVICE_ID = "selected_gateway_device_id"
        private const val KEY_SELECTED_DEVICE_NAME = "selected_gateway_device_name"
        private const val KEY_LAST_CYCLE_PREFIX = "last_cycle_"
        private const val KEY_OWNER_UID_PREFIX = "owner_uid_"
        private const val KEY_FCM_TOKEN = "fcm_registration_token"
        private const val KEY_FCM_DEVICE_PREFIX = "fcm_synced_device_"
        private const val COMMAND_EXPIRY_MS = 90_000L
        private const val HISTORY_PAGE_SIZE = 60L

        @Volatile
        private var instance: RemoteFirebaseDashboardRepository? = null

        fun getInstance(context: Context): RemoteFirebaseDashboardRepository =
            instance ?: synchronized(this) {
                instance ?: RemoteFirebaseDashboardRepository(context.applicationContext).also {
                    instance = it
                }
            }
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val usageTracker: FirebaseUsageTracker = FirebaseUsageTracker(appContext)
    val alarmManager: LowBatteryAlarmManager = com.solarwatch.bmspro.ble.BleGatewayRuntime.lowBatteryAlarmManager(appContext)

    private val _snapshot = MutableStateFlow(
        RemoteDashboardSnapshot(
            selectedDeviceId = prefs.getString(KEY_SELECTED_DEVICE_ID, null)?.takeIf { it.isNotBlank() },
            selectedDeviceName = prefs.getString(KEY_SELECTED_DEVICE_NAME, null)?.takeIf { it.isNotBlank() },
            fcmRegisteredToken = prefs.getString(KEY_FCM_TOKEN, null)?.takeIf { it.isNotBlank() },
            fcmStatusMessage = if (prefs.getString(KEY_FCM_TOKEN, null).isNullOrBlank()) "Awaiting FCM token" else "Cached token ready"
        )
    )
    val snapshot: StateFlow<RemoteDashboardSnapshot> = _snapshot

    private val networkMonitor = NetworkConnectivityMonitor(appContext) { available ->
        scope.launch {
            val prev = _snapshot.value.networkAvailable
            _snapshot.value = _snapshot.value.copy(networkAvailable = available)
            if (available && !prev) {
                runCatching { rtdb?.goOnline() }
                val user = auth?.currentUser
                if (user != null && user.isEmailVerified) {
                    val devId = _snapshot.value.selectedDeviceId
                    if (!devId.isNullOrBlank()) {
                        syncFcmTokenForDevice(user.uid, devId)
                    }
                }
            }
        }
    }

    private val auth: FirebaseAuth? = if (SolarWatchApplication.firebaseInitialized) {
        runCatching { FirebaseAuth.getInstance() }.getOrNull()
    } else null

    private val firestore: FirebaseFirestore? = if (SolarWatchApplication.firebaseInitialized) {
        runCatching {
            FirebaseFirestore.getInstance(FirebaseApp.getInstance(), FIRESTORE_DATABASE_ID)
        }.onFailure { err ->
            Log.e(TAG, "Firestore named DB init error: ${err.message}", err)
        }.getOrNull()
    } else null

    private val rtdb: FirebaseDatabase? = if (SolarWatchApplication.firebaseInitialized) {
        runCatching {
            FirebaseDatabase.getInstance(RTDB_URL)
        }.onFailure { err ->
            Log.e(TAG, "RTDB init error: ${err.message}", err)
        }.getOrNull()
    } else null

    private var authStateListener: FirebaseAuth.AuthStateListener? = null
    private var rtdbConnectedListener: ValueEventListener? = null
    private var rtdbOffsetListener: ValueEventListener? = null
    private var deviceListRegistration: ListenerRegistration? = null
    private var gatewayStatusListener: ValueEventListener? = null
    private var gatewayStatusPath: String? = null
    private var telemetryListener: ValueEventListener? = null
    private var telemetryPath: String? = null
    private var activeConfigListener: ValueEventListener? = null
    private var activeConfigPath: String? = null
    private var commandsListener: ValueEventListener? = null
    private var commandsPath: String? = null
    private var alarmConfigListener: ValueEventListener? = null
    private var alarmConfigPath: String? = null
    private var alarmStateListener: ValueEventListener? = null
    private var alarmStatePath: String? = null
    private var fsAlarmsListenerReg: ListenerRegistration? = null
    private var fsTelemetryFallbackReg: ListenerRegistration? = null
    private var fsStatusFallbackReg: ListenerRegistration? = null
    private var fsConfigFallbackReg: ListenerRegistration? = null
    private var fsCommandsFallbackReg: ListenerRegistration? = null
    private var tickerJob: Job? = null

    private val packetTimestampsMs = ArrayDeque<Long>()
    private var liveHistorySeq: Long = 1L
    private var attachedDeviceUidKey: String? = null
    private var activeFsListeners = 0
    private var activeRtdbListeners = 0
    private var started = false

    fun start() {
        if (started) return
        started = true

        networkMonitor.start()

        if (!SolarWatchApplication.firebaseInitialized) {
            updateError(
                SolarWatchApplication.firebaseConfigError
                    ?: "Firebase is not initialized. Add genuine app/google-services.json."
            )
            return
        }

        attachRtdbSystemListeners()

        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            handleAuthUserChanged(firebaseAuth.currentUser)
        }
        authStateListener = listener
        auth?.addAuthStateListener(listener)
        handleAuthUserChanged(auth?.currentUser)

        // Periodic UI freshness tick + alarm stale-check awareness (zero network traffic).
        tickerJob = scope.launch {
            while (isActive) {
                delay(15_000L)
                // Re-emit copy only if packet window changed Hz so idle CPU stays tiny.
                val now = System.currentTimeMillis()
                pruneTimestamps(now)
                val hz = computeHzLocked()
                if (abs(hz - _snapshot.value.streamHz) > 0.05) {
                    _snapshot.value = _snapshot.value.copy(streamHz = hz)
                }
            }
        }
    }

    fun dispose() {
        tickerJob?.cancel()
        tickerJob = null
        detachDeviceListeners()
        detachDiscoveryListener()
        detachRtdbSystemListeners()
        authStateListener?.let { auth?.removeAuthStateListener(it) }
        authStateListener = null
        networkMonitor.stop()
        started = false
    }

    private fun handleAuthUserChanged(user: FirebaseUser?) {
        if (user == null) {
            detachDeviceListeners()
            detachDiscoveryListener()
            attachedDeviceUidKey = null
            packetTimestampsMs.clear()
            _snapshot.value = RemoteDashboardSnapshot(
                auth = RemoteAuthState(signedIn = false),
                rtdbConnected = _snapshot.value.rtdbConnected,
                rtdbServerOffsetMs = _snapshot.value.rtdbServerOffsetMs,
                rtdbOffsetInitialized = _snapshot.value.rtdbOffsetInitialized,
                selectedDeviceId = prefs.getString(KEY_SELECTED_DEVICE_ID, null)?.takeIf { it.isNotBlank() },
                selectedDeviceName = prefs.getString(KEY_SELECTED_DEVICE_NAME, null)?.takeIf { it.isNotBlank() },
                networkAvailable = _snapshot.value.networkAvailable,
                fcmRegisteredToken = _snapshot.value.fcmRegisteredToken,
                fcmStatusMessage = "Sign in to register Android push alerts"
            )
            return
        }

        val emailVerified = user.isEmailVerified
        _snapshot.value = _snapshot.value.copy(
            auth = RemoteAuthState(
                signedIn = true,
                uid = user.uid,
                email = user.email,
                emailVerified = emailVerified,
                isBusy = false,
                error = if (!emailVerified) "Email is not verified. Firebase rules require a verified Google account." else null
            )
        )
        usageTracker.recordAuthEvent(isError = !emailVerified)

        if (!emailVerified) {
            detachDeviceListeners()
            detachDiscoveryListener()
            return
        }

        attachDeviceDiscovery(user.uid)

        val savedId = _snapshot.value.selectedDeviceId
        if (!savedId.isNullOrBlank()) {
            attachToDevice(user.uid, savedId, _snapshot.value.selectedDeviceName)
        }
    }

    fun setAuthBusy(busy: Boolean, error: String? = null) {
        val cur = _snapshot.value.auth
        _snapshot.value = _snapshot.value.copy(auth = cur.copy(isBusy = busy, error = error))
    }

    fun refreshAuthVerification() {
        val user = auth?.currentUser ?: return
        scope.launch {
            runCatching { user.reload().await() }
                .onSuccess { handleAuthUserChanged(auth.currentUser) }
                .onFailure { err ->
                    setAuthBusy(false, "Unable to refresh account: ${err.message}")
                }
        }
    }

    fun getPersistedSelectedDeviceId(): String? =
        prefs.getString(KEY_SELECTED_DEVICE_ID, null)?.takeIf { it.isNotBlank() }

    fun getCachedVerifiedOwnerUid(deviceId: String): String? =
        prefs.getString("$KEY_OWNER_UID_PREFIX$deviceId", null)?.takeIf { it.isNotBlank() }

    fun onFcmTokenRefreshed(token: String) {
        val clean = token.trim()
        if (clean.length !in 16..512) return
        prefs.edit().putString(KEY_FCM_TOKEN, clean).apply()
        _snapshot.value = _snapshot.value.copy(
            fcmRegisteredToken = clean,
            fcmStatusMessage = "Token obtained; syncing with Firebase..."
        )
        scope.launch {
            val user = auth?.currentUser
            val devId = _snapshot.value.selectedDeviceId ?: getPersistedSelectedDeviceId()
            if (user != null && user.isEmailVerified && !devId.isNullOrBlank()) {
                uploadFcmTokenToRtdb(user.uid, devId, clean)
            }
        }
    }

    private fun syncFcmTokenForDevice(uid: String, deviceId: String) {
        if (!SolarWatchApplication.firebaseInitialized) return
        scope.launch {
            val tokenResult = runCatching {
                FirebaseMessaging.getInstance().token.await()
            }
            val token = tokenResult.getOrNull()?.trim()
            if (token != null && token.length in 16..512) {
                prefs.edit().putString(KEY_FCM_TOKEN, token).apply()
                _snapshot.value = _snapshot.value.copy(fcmRegisteredToken = token)
                uploadFcmTokenToRtdb(uid, deviceId, token)
            } else {
                val cached = prefs.getString(KEY_FCM_TOKEN, null)?.trim()
                if (!cached.isNullOrBlank() && cached.length in 16..512) {
                    uploadFcmTokenToRtdb(uid, deviceId, cached)
                } else {
                    val err = tokenResult.exceptionOrNull()?.message ?: "FCM unavailable"
                    _snapshot.value = _snapshot.value.copy(fcmStatusMessage = "FCM token pending ($err)")
                }
            }
        }
    }

    private suspend fun uploadFcmTokenToRtdb(uid: String, deviceId: String, token: String) {
        val db = rtdb ?: return
        val tokenId = buildAndroidFcmTokenId(token)
        val deviceLabel = ("${Build.MANUFACTURER} ${Build.MODEL}").trim()
            .ifBlank { "Android Dashboard" }
            .take(80)
        val payload = mapOf<String, Any>(
            "token" to token,
            "ownerUid" to uid,
            "platform" to "android",
            "deviceLabel" to deviceLabel,
            "updatedAt" to ServerValue.TIMESTAMP
        )
        runCatching {
            db.getReference("devices/$deviceId/alarms/lowBattery/fcmTokens/$tokenId")
                .setValue(payload).await()
            usageTracker.recordRtdbWrite(payload.toString().length.toLong())
            prefs.edit().putString("$KEY_FCM_DEVICE_PREFIX$deviceId", tokenId).apply()
            _snapshot.value = _snapshot.value.copy(
                fcmRegisteredToken = token,
                fcmStatusMessage = "Registered on $deviceId ($tokenId)"
            )
        }.onFailure { err ->
            Log.w(TAG, "Failed to register Android FCM token: ${err.message}")
            _snapshot.value = _snapshot.value.copy(
                fcmStatusMessage = "Sync retry needed (${err.message ?: "error"})"
            )
        }
    }

    private fun buildAndroidFcmTokenId(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { b -> "%02x".format(b) }
        return "and_${hex.take(24)}"
    }

    fun selectGatewayDevice(deviceId: String, deviceName: String? = null) {
        val cleaned = deviceId.trim().replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        if (cleaned.isEmpty() || RemoteFreshnessEvaluator.isDemoOrPlaceholderId(null, cleaned)) {
            updateError("Invalid or demo gateway device ID rejected.")
            return
        }
        val name = deviceName?.trim()?.takeIf { it.isNotBlank() } ?: cleaned
        prefs.edit()
            .putString(KEY_SELECTED_DEVICE_ID, cleaned)
            .putString(KEY_SELECTED_DEVICE_NAME, name)
            .apply()

        val lastCycle = prefs.getLong("$KEY_LAST_CYCLE_PREFIX$cleaned", -1L).takeIf { it >= 0L }
        _snapshot.value = _snapshot.value.copy(
            selectedDeviceId = cleaned,
            selectedDeviceName = name,
            gatewayStatus = null,
            latestTelemetry = null,
            activeConfig = null,
            remoteCommands = emptyList(),
            historySamples = emptyList(),
            lastError = null,
            lastRtdbError = null,
            lastFirestoreError = null,
            lastCommandMessage = null,
            lastKnownCycleCount = lastCycle,
            packetsReceivedSession = 0L,
            streamHz = 0.0
        )
        packetTimestampsMs.clear()
        alarmManager.refreshActiveDevice(cleaned)

        val user = auth?.currentUser
        if (user != null && user.isEmailVerified) {
            attachToDevice(user.uid, cleaned, name)
        }
    }

    fun refreshDiscoveryAndHistory() {
        val user = auth?.currentUser ?: return
        if (!user.isEmailVerified) return
        scope.launch {
            fetchDevicesOnce(user.uid)
            val devId = _snapshot.value.selectedDeviceId
            if (!devId.isNullOrBlank()) {
                loadFirestoreHistory(user.uid, devId)
            }
        }
    }

    fun loadHistoryNow() {
        val user = auth?.currentUser ?: return
        val devId = _snapshot.value.selectedDeviceId ?: return
        if (!user.isEmailVerified) return
        scope.launch {
            loadFirestoreHistory(user.uid, devId)
        }
    }

    private fun attachRtdbSystemListeners() {
        val db = rtdb ?: return
        if (rtdbConnectedListener == null) {
            val l = object : ValueEventListener {
                override fun onDataChange(snap: DataSnapshot) {
                    val connected = snap.getValue(Boolean::class.java) == true
                    _snapshot.value = _snapshot.value.copy(rtdbConnected = connected)
                }
                override fun onCancelled(error: DatabaseError) {
                    Log.w(TAG, ".info/connected cancelled: ${error.message}")
                }
            }
            rtdbConnectedListener = l
            db.getReference(".info/connected").addValueEventListener(l)
        }
        if (rtdbOffsetListener == null) {
            val l = object : ValueEventListener {
                override fun onDataChange(snap: DataSnapshot) {
                    val offset = snap.getValue(Long::class.java) ?: 0L
                    _snapshot.value = _snapshot.value.copy(
                        rtdbServerOffsetMs = offset,
                        rtdbOffsetInitialized = true
                    )
                }
                override fun onCancelled(error: DatabaseError) {
                    Log.w(TAG, ".info/serverTimeOffset cancelled: ${error.message}")
                }
            }
            rtdbOffsetListener = l
            db.getReference(".info/serverTimeOffset").addValueEventListener(l)
        }
    }

    private fun detachRtdbSystemListeners() {
        val db = rtdb ?: return
        rtdbConnectedListener?.let { db.getReference(".info/connected").removeEventListener(it) }
        rtdbConnectedListener = null
        rtdbOffsetListener?.let { db.getReference(".info/serverTimeOffset").removeEventListener(it) }
        rtdbOffsetListener = null
    }

    private fun attachDeviceDiscovery(uid: String) {
        detachDiscoveryListener()
        val fs = firestore ?: run {
            _snapshot.value = _snapshot.value.copy(firestoreStatus = "Unavailable")
            return
        }
        _snapshot.value = _snapshot.value.copy(isDiscoveringDevices = true, firestoreStatus = "Connecting")
        activeFsListeners += 1
        updateListenerCounts()
        deviceListRegistration = fs.collection("devices")
            .whereEqualTo("ownerUid", uid)
            .limit(20)
            .addSnapshotListener { snap, error ->
                if (error != null) {
                    val msg = "Device discovery error: ${error.message ?: error.code}"
                    Log.w(TAG, msg)
                    _snapshot.value = _snapshot.value.copy(
                        isDiscoveringDevices = false,
                        firestoreStatus = error.code.name,
                        lastFirestoreError = msg
                    )
                    return@addSnapshotListener
                }
                usageTracker.recordFirestoreRead(maxOf(1L, (snap?.documentChanges?.size ?: 1).toLong()))
                val devices = snap?.documents.orEmpty()
                    .mapNotNull { mapFirestoreDevice(it) }
                    .sortedByDescending { it.updatedAtMs ?: 0L }
                _snapshot.value = _snapshot.value.copy(
                    discoveredDevices = devices,
                    isDiscoveringDevices = false,
                    firestoreStatus = "Connected",
                    lastFirestoreError = null
                )
                // Auto-select first real gateway device if none is currently selected.
                val curSelected = _snapshot.value.selectedDeviceId
                if (curSelected.isNullOrBlank() && devices.isNotEmpty()) {
                    val first = devices.first()
                    selectGatewayDevice(first.deviceId, first.deviceName)
                } else if (!curSelected.isNullOrBlank()) {
                    devices.firstOrNull { it.deviceId == curSelected }?.let { match ->
                        if (match.deviceName != _snapshot.value.selectedDeviceName) {
                            _snapshot.value = _snapshot.value.copy(selectedDeviceName = match.deviceName)
                        }
                    }
                }
            }
    }

    private suspend fun fetchDevicesOnce(uid: String) {
        val fs = firestore ?: return
        _snapshot.value = _snapshot.value.copy(isDiscoveringDevices = true)
        runCatching {
            val snap = fs.collection("devices")
                .whereEqualTo("ownerUid", uid)
                .limit(20)
                .get()
                .await()
            usageTracker.recordFirestoreRead(maxOf(1L, snap.size().toLong()))
            val devices = snap.documents.mapNotNull { mapFirestoreDevice(it) }
                .sortedByDescending { it.updatedAtMs ?: 0L }
            _snapshot.value = _snapshot.value.copy(
                discoveredDevices = devices,
                isDiscoveringDevices = false,
                firestoreStatus = "Connected",
                lastFirestoreError = null
            )
            if (_snapshot.value.selectedDeviceId.isNullOrBlank() && devices.isNotEmpty()) {
                selectGatewayDevice(devices.first().deviceId, devices.first().deviceName)
            }
        }.onFailure { err ->
            _snapshot.value = _snapshot.value.copy(
                isDiscoveringDevices = false,
                lastFirestoreError = "Refresh failed: ${err.message}"
            )
        }
    }

    private fun detachDiscoveryListener() {
        deviceListRegistration?.let {
            it.remove()
            activeFsListeners = (activeFsListeners - 1).coerceAtLeast(0)
            updateListenerCounts()
        }
        deviceListRegistration = null
    }

    private fun attachToDevice(uid: String, deviceId: String, deviceName: String?) {
        val key = "$uid::$deviceId"
        if (attachedDeviceUidKey == key) return
        detachDeviceListeners()
        attachedDeviceUidKey = key
        prefs.edit().putString("$KEY_OWNER_UID_PREFIX$deviceId", uid).apply()
        alarmManager.refreshActiveDevice(deviceId)

        val db = rtdb
        if (db != null) {
            attachRtdbDeviceListeners(db, uid, deviceId)
        } else {
            attachFirestoreFallbackListeners(uid, deviceId)
        }
        attachFirestoreAlarmListener(uid, deviceId)
        syncFcmTokenForDevice(uid, deviceId)

        // Load genuine Firestore historical samples once per device switch.
        scope.launch {
            loadFirestoreHistory(uid, deviceId)
        }
    }

    private fun attachRtdbDeviceListeners(db: FirebaseDatabase, uid: String, deviceId: String) {
        // 1. Gateway status listener
        val sPath = "devices/$deviceId/status/gateway"
        val sListener = object : ValueEventListener {
            override fun onDataChange(snap: DataSnapshot) {
                usageTracker.recordRtdbListenerCallback(snap.value?.toString()?.length?.toLong())
                val status = parseRtdbGatewayStatus(deviceId, snap)
                if (status != null && status.ownerUid.isNotBlank() && status.ownerUid != uid) {
                    updateRtdbError("Owner UID mismatch on $sPath")
                    return
                }
                _snapshot.value = _snapshot.value.copy(
                    gatewayStatus = status,
                    lastRtdbError = null
                )
            }
            override fun onCancelled(error: DatabaseError) {
                val msg = "RTDB status error ($sPath): ${error.message}"
                Log.w(TAG, msg)
                updateRtdbError(msg)
                if (error.code == DatabaseError.PERMISSION_DENIED) {
                    attachFirestoreFallbackListeners(uid, deviceId)
                }
            }
        }
        gatewayStatusPath = sPath
        gatewayStatusListener = sListener
        db.getReference(sPath).addValueEventListener(sListener)
        activeRtdbListeners += 1

        // 2. Live telemetry listener
        val tPath = "devices/$deviceId/telemetry/latest"
        val tListener = object : ValueEventListener {
            override fun onDataChange(snap: DataSnapshot) {
                usageTracker.recordRtdbListenerCallback(snap.value?.toString()?.length?.toLong())
                val frame = parseRtdbTelemetry(deviceId, snap, "RTDB")
                if (frame != null) {
                    if (frame.ownerUid.isNotBlank() && frame.ownerUid != uid) {
                        updateRtdbError("Owner UID mismatch on $tPath")
                        return
                    }
                    handleIncomingTelemetry(uid, deviceId, frame)
                }
            }
            override fun onCancelled(error: DatabaseError) {
                val msg = "RTDB telemetry error ($tPath): ${error.message}"
                Log.w(TAG, msg)
                updateRtdbError(msg)
                if (error.code == DatabaseError.PERMISSION_DENIED) {
                    attachFirestoreFallbackListeners(uid, deviceId)
                }
            }
        }
        telemetryPath = tPath
        telemetryListener = tListener
        db.getReference(tPath).addValueEventListener(tListener)
        activeRtdbListeners += 1

        // 3. Active BMS configuration listener
        val cPath = "devices/$deviceId/configuration/active"
        val cListener = object : ValueEventListener {
            override fun onDataChange(snap: DataSnapshot) {
                usageTracker.recordRtdbListenerCallback(snap.value?.toString()?.length?.toLong())
                val cfg = parseRtdbActiveConfig(deviceId, snap, "RTDB")
                if (cfg != null) {
                    _snapshot.value = _snapshot.value.copy(activeConfig = cfg)
                }
            }
            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "RTDB config cancelled ($cPath): ${error.message}")
            }
        }
        activeConfigPath = cPath
        activeConfigListener = cListener
        db.getReference(cPath).addValueEventListener(cListener)
        activeRtdbListeners += 1

        // 4. Remote command queue listener (observe gateway acknowledgements & readbacks)
        val cmdPath = "devices/$deviceId/commands"
        val cmdListener = object : ValueEventListener {
            override fun onDataChange(snap: DataSnapshot) {
                usageTracker.recordRtdbListenerCallback(snap.value?.toString()?.length?.toLong())
                val cmds = parseRtdbCommands(deviceId, uid, snap)
                val latestMsg = cmds.firstOrNull()?.let { c ->
                    when {
                        RemoteFreshnessEvaluator.isCommandConfirmedSuccess(c.status, c.verifiedValue) ->
                            "Verified on JK BMS: ${c.paramId} = ${c.verifiedValue}"
                        c.status == "rejected" || c.status == "failed_offline" || c.status == "expired" ->
                            "${RemoteFreshnessEvaluator.commandStatusLabel(c.status)}: ${c.errorMessage ?: c.paramId}"
                        else ->
                            "${c.paramId}: ${RemoteFreshnessEvaluator.commandStatusLabel(c.status)}"
                    }
                }
                _snapshot.value = _snapshot.value.copy(
                    remoteCommands = cmds,
                    lastCommandMessage = latestMsg ?: _snapshot.value.lastCommandMessage
                )
            }
            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "RTDB commands cancelled ($cmdPath): ${error.message}")
            }
        }
        commandsPath = cmdPath
        commandsListener = cmdListener
        db.getReference(cmdPath).addValueEventListener(cmdListener)
        activeRtdbListeners += 1

        // 5. Low-battery alarm config sync listener
        val aPath = "devices/$deviceId/alarms/lowBattery/config"
        val aListener = object : ValueEventListener {
            override fun onDataChange(snap: DataSnapshot) {
                if (!snap.exists()) return
                val owner = snap.child("ownerUid").getValue(String::class.java).orEmpty()
                if (owner.isNotBlank() && owner != uid) return
                val enabled = snap.child("enabled").getValue(Boolean::class.java) ?: return
                val threshold = snap.child("thresholdSoc").getValue(Long::class.java)?.toInt() ?: return
                val rearm = snap.child("rearmAboveSoc").getValue(Long::class.java)?.toInt() ?: threshold
                val sound = snap.child("soundEnabled").getValue(Boolean::class.java) ?: true
                val vib = snap.child("vibrationEnabled").getValue(Boolean::class.java) ?: true
                val updatedAt = snap.child("updatedAt").getValue(Long::class.java) ?: 0L
                alarmManager.applyCloudConfig(
                    deviceId,
                    LowBatteryAlarmConfig.normalized(
                        enabled = enabled,
                        thresholdSoc = threshold,
                        rearmAboveSoc = rearm,
                        soundEnabled = sound,
                        vibrationEnabled = vib,
                        updatedAtMs = updatedAt
                    )
                )
            }
            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "RTDB alarm config cancelled: ${error.message}")
            }
        }
        alarmConfigPath = aPath
        alarmConfigListener = aListener
        db.getReference(aPath).addValueEventListener(aListener)
        activeRtdbListeners += 1

        // 6. Low-battery cloud alarm state listener (receives cloud_function / gateway triggers directly)
        val aStatePath = "devices/$deviceId/alarms/lowBattery/state"
        val aStateListener = object : ValueEventListener {
            override fun onDataChange(snap: DataSnapshot) {
                if (!snap.exists()) return
                val owner = snap.child("ownerUid").getValue(String::class.java).orEmpty()
                if (owner.isNotBlank() && owner != uid) return
                val triggered = snap.child("triggered").getValue(Boolean::class.java) == true
                val eventId = snap.child("lastEventId").getValue(String::class.java).orEmpty()
                val triggeredSoc = snap.child("lastTriggeredSoc").getValue(Long::class.java)?.toInt()
                    ?: snap.child("lastTriggeredSoc").getValue(Double::class.java)?.roundToInt()
                val triggeredAtMs = snap.child("lastTriggeredAtMs").getValue(Long::class.java)
                    ?: parseCloudTimestampMs(snap.child("updatedAt").value)
                handleCloudAlarmStateUpdate(
                    uid = uid,
                    deviceId = deviceId,
                    triggered = triggered,
                    eventId = eventId,
                    triggeredSoc = triggeredSoc,
                    triggeredAtMs = triggeredAtMs
                )
            }
            override fun onCancelled(error: DatabaseError) {
                Log.w(TAG, "RTDB alarm state cancelled: ${error.message}")
            }
        }
        alarmStatePath = aStatePath
        alarmStateListener = aStateListener
        db.getReference(aStatePath).addValueEventListener(aStateListener)
        activeRtdbListeners += 1

        updateListenerCounts()
    }

    private fun handleCloudAlarmStateUpdate(
        uid: String,
        deviceId: String,
        triggered: Boolean,
        eventId: String,
        triggeredSoc: Int?,
        triggeredAtMs: Long?
    ) {
        val cfg = alarmManager.loadConfig(deviceId)
        val cur = alarmManager.loadState(deviceId)
        if (!triggered) {
            if (cur.triggered) {
                // Re-arm persisted state for future episodes without silencing any manual-stop active alarm.
                alarmManager.saveState(
                    deviceId,
                    cur.copy(
                        triggered = false,
                        acknowledged = false,
                        lastRearmedAtMs = _snapshot.value.serverNowMs
                    )
                )
            }
            return
        }

        if (!cfg.enabled) return

        // If this discharge episode is already triggered (either ringing or user-acknowledged), do not re-sound.
        if (cur.triggered) {
            if (eventId.isNotBlank()) {
                alarmManager.markEventIdProcessed(deviceId, eventId)
            }
            if (!cur.acknowledged && !SocAlarmAudioController.playbackState.value.isPlaying) {
                alarmManager.startAudibleSocAlarm(
                    deviceId = deviceId,
                    socPercent = triggeredSoc ?: cur.lastTriggeredSoc ?: cfg.thresholdSoc,
                    packVoltageV = _snapshot.value.latestTelemetry?.packVoltageV,
                    config = cfg
                )
            }
            return
        }

        val effectiveId = eventId.ifBlank { "rtdb_state_${deviceId}_${triggeredAtMs ?: 0L}" }
        val decision = alarmManager.tryClaimCloudAlarmTrigger(
            deviceId = deviceId,
            eventId = effectiveId,
            eventTimestampMs = triggeredAtMs,
            nowMs = _snapshot.value.serverNowMs,
            expectedOwnerUid = uid,
            actualOwnerUid = uid,
            socPercent = triggeredSoc,
            sourceLabel = "rtdb_alarm_state"
        )
        if (decision.accept) {
            alarmManager.startAudibleSocAlarm(
                deviceId = deviceId,
                socPercent = triggeredSoc ?: cfg.thresholdSoc,
                packVoltageV = _snapshot.value.latestTelemetry?.packVoltageV,
                config = cfg
            )
        }
    }

    private fun attachFirestoreAlarmListener(uid: String, deviceId: String) {
        val fs = firestore ?: return
        if (fsAlarmsListenerReg != null) return
        fsAlarmsListenerReg = fs.collection("devices").document(deviceId)
            .collection("alarms")
            .whereEqualTo("ownerUid", uid)
            .limit(25)
            .addSnapshotListener { snap, err ->
                if (err != null) {
                    Log.w(TAG, "Firestore alarms listener error: ${err.message}")
                    return@addSnapshotListener
                }
                if (snap == null) return@addSnapshotListener
                val nowServerMs = _snapshot.value.serverNowMs
                for (doc in snap.documents) {
                    val d = doc.data ?: continue
                    val active = d["active"] as? Boolean ?: false
                    if (!active) continue
                    val docOwner = d["ownerUid"] as? String ?: ""
                    val alarmId = (d["alarmId"] as? String)?.ifBlank { doc.id } ?: doc.id
                    val alarmType = (d["alarmType"] as? String)?.ifBlank { "BMS Alarm" } ?: "BMS Alarm"
                    val severity = (d["severity"] as? String)?.uppercase(Locale.US) ?: "WARNING"
                    val message = (d["message"] as? String)?.takeIf { it.isNotBlank() }
                        ?: "Active $alarmType detected on $deviceId"
                    val createdAtMs = parseCloudTimestampMs(d["createdAt"])
                    val cfg = alarmManager.loadConfig(deviceId)
                    val decision = alarmManager.tryClaimCloudAlarmTrigger(
                        deviceId = deviceId,
                        eventId = alarmId,
                        eventTimestampMs = createdAtMs,
                        nowMs = nowServerMs,
                        expectedOwnerUid = uid,
                        actualOwnerUid = docOwner,
                        socPercent = _snapshot.value.latestTelemetry?.socPercent?.roundToInt(),
                        sourceLabel = "firestore_alarm"
                    )
                    if (decision.accept) {
                        alarmManager.startBmsCloudAlarm(
                            deviceId = deviceId,
                            alarmTitle = "GIGAPOWERBMS [$severity] — $alarmType",
                            alarmBody = message,
                            socPercent = _snapshot.value.latestTelemetry?.socPercent?.roundToInt(),
                            config = cfg
                        )
                    }
                }
            }
        activeFsListeners += 1
        updateListenerCounts()
    }

    private fun attachFirestoreFallbackListeners(uid: String, deviceId: String) {
        val fs = firestore ?: return
        if (fsTelemetryFallbackReg != null) return

        fsStatusFallbackReg = fs.collection("devices").document(deviceId)
            .collection("status").document("gateway")
            .addSnapshotListener { snap, err ->
                if (err != null) {
                    _snapshot.value = _snapshot.value.copy(lastFirestoreError = "FS status fallback: ${err.message}")
                    return@addSnapshotListener
                }
                if (snap != null && snap.exists()) {
                    val d = snap.data ?: return@addSnapshotListener
                    val status = RemoteGatewayStatus(
                        deviceId = d["deviceId"] as? String ?: deviceId,
                        ownerUid = d["ownerUid"] as? String ?: "",
                        bleState = d["bleState"] as? String ?: "disconnected",
                        gatewayOnline = d["gatewayOnline"] as? Boolean ?: false,
                        samplingHz = (d["samplingHz"] as? Number)?.toDouble(),
                        updatedAtMs = parseCloudTimestampMs(d["updatedAt"]),
                        source = "Firestore"
                    )
                    _snapshot.value = _snapshot.value.copy(
                        gatewayStatus = status,
                        firestoreStatus = "Fallback Active"
                    )
                }
            }
        activeFsListeners += 1

        fsTelemetryFallbackReg = fs.collection("devices").document(deviceId)
            .collection("telemetry").document("latest")
            .addSnapshotListener { snap, err ->
                if (err != null) {
                    _snapshot.value = _snapshot.value.copy(lastFirestoreError = "FS telemetry fallback: ${err.message}")
                    return@addSnapshotListener
                }
                if (snap != null && snap.exists()) {
                    val d = snap.data ?: return@addSnapshotListener
                    val frame = parseMapTelemetry(deviceId, d, "Firestore")
                    if (frame != null && (frame.ownerUid.isBlank() || frame.ownerUid == uid)) {
                        handleIncomingTelemetry(uid, deviceId, frame)
                    }
                }
            }
        activeFsListeners += 1

        fsConfigFallbackReg = fs.collection("devices").document(deviceId)
            .collection("configuration").document("active")
            .addSnapshotListener { snap, _ ->
                if (snap != null && snap.exists()) {
                    val d = snap.data ?: return@addSnapshotListener
                    val paramsMap = (d["parameters"] as? Map<*, *>)?.entries
                        ?.mapNotNull { (k, v) ->
                            val ks = k?.toString() ?: return@mapNotNull null
                            val vs = v?.toString() ?: return@mapNotNull null
                            ks to vs
                        }?.toMap().orEmpty()
                    _snapshot.value = _snapshot.value.copy(
                        activeConfig = RemoteActiveConfig(
                            deviceId = deviceId,
                            chemistry = d["chemistry"] as? String ?: "LFP",
                            cellCount = (d["cellCount"] as? Number)?.toInt() ?: 8,
                            nominalCapacityAh = (d["nominalCapacityAh"] as? Number)?.toDouble(),
                            parameters = paramsMap,
                            updatedAtMs = parseCloudTimestampMs(d["updatedAt"]),
                            source = "Firestore"
                        )
                    )
                }
            }
        activeFsListeners += 1

        fsCommandsFallbackReg = fs.collection("devices").document(deviceId)
            .collection("commands")
            .whereEqualTo("ownerUid", uid)
            .limit(25)
            .addSnapshotListener { snap, _ ->
                if (snap != null) {
                    val cmds = snap.documents.mapNotNull { doc ->
                        val d = doc.data ?: return@mapNotNull null
                        RemoteCommandRecord(
                            commandId = d["commandId"] as? String ?: doc.id,
                            deviceId = d["deviceId"] as? String ?: deviceId,
                            paramId = d["paramId"] as? String ?: "",
                            targetName = d["targetName"] as? String ?: (d["paramId"] as? String ?: "Command"),
                            previousValue = d["previousValue"] as? String ?: "",
                            requestedValue = d["requestedValue"] as? String ?: "",
                            verifiedValue = (d["verifiedValue"] as? String)?.takeIf { it.isNotBlank() },
                            status = d["status"] as? String ?: "pending_gateway",
                            errorMessage = (d["errorMessage"] as? String)?.takeIf { it.isNotBlank() },
                            updatedAtMs = parseCloudTimestampMs(d["updatedAt"]),
                            expiresAtMs = (d["expiresAtMs"] as? Number)?.toLong()
                        )
                    }.sortedByDescending { it.updatedAtMs ?: 0L }
                    _snapshot.value = _snapshot.value.copy(remoteCommands = cmds)
                }
            }
        activeFsListeners += 1
        updateListenerCounts()
    }

    private fun detachDeviceListeners() {
        val db = rtdb
        if (db != null) {
            gatewayStatusListener?.let { l -> gatewayStatusPath?.let { db.getReference(it).removeEventListener(l) } }
            telemetryListener?.let { l -> telemetryPath?.let { db.getReference(it).removeEventListener(l) } }
            activeConfigListener?.let { l -> activeConfigPath?.let { db.getReference(it).removeEventListener(l) } }
            commandsListener?.let { l -> commandsPath?.let { db.getReference(it).removeEventListener(l) } }
            alarmConfigListener?.let { l -> alarmConfigPath?.let { db.getReference(it).removeEventListener(l) } }
            alarmStateListener?.let { l -> alarmStatePath?.let { db.getReference(it).removeEventListener(l) } }
        }
        if (gatewayStatusListener != null) activeRtdbListeners = (activeRtdbListeners - 1).coerceAtLeast(0)
        if (telemetryListener != null) activeRtdbListeners = (activeRtdbListeners - 1).coerceAtLeast(0)
        if (activeConfigListener != null) activeRtdbListeners = (activeRtdbListeners - 1).coerceAtLeast(0)
        if (commandsListener != null) activeRtdbListeners = (activeRtdbListeners - 1).coerceAtLeast(0)
        if (alarmConfigListener != null) activeRtdbListeners = (activeRtdbListeners - 1).coerceAtLeast(0)
        if (alarmStateListener != null) activeRtdbListeners = (activeRtdbListeners - 1).coerceAtLeast(0)
        gatewayStatusListener = null; gatewayStatusPath = null
        telemetryListener = null; telemetryPath = null
        activeConfigListener = null; activeConfigPath = null
        commandsListener = null; commandsPath = null
        alarmConfigListener = null; alarmConfigPath = null
        alarmStateListener = null; alarmStatePath = null

        fsAlarmsListenerReg?.let { it.remove(); activeFsListeners = (activeFsListeners - 1).coerceAtLeast(0) }
        fsStatusFallbackReg?.let { it.remove(); activeFsListeners = (activeFsListeners - 1).coerceAtLeast(0) }
        fsTelemetryFallbackReg?.let { it.remove(); activeFsListeners = (activeFsListeners - 1).coerceAtLeast(0) }
        fsConfigFallbackReg?.let { it.remove(); activeFsListeners = (activeFsListeners - 1).coerceAtLeast(0) }
        fsCommandsFallbackReg?.let { it.remove(); activeFsListeners = (activeFsListeners - 1).coerceAtLeast(0) }
        fsAlarmsListenerReg = null
        fsStatusFallbackReg = null
        fsTelemetryFallbackReg = null
        fsConfigFallbackReg = null
        fsCommandsFallbackReg = null

        attachedDeviceUidKey = null
        updateListenerCounts()
    }

    private fun handleIncomingTelemetry(uid: String, deviceId: String, frame: RemoteTelemetryFrame) {
        // Strictly ignore demo or placeholder telemetry packets.
        if (RemoteFreshnessEvaluator.isDemoOrPlaceholderId(frame.sourceMode, frame.deviceId)) {
            Log.w(TAG, "Ignoring non-hardware packet from ${frame.deviceId} (${frame.sourceMode})")
            return
        }

        val nowLocal = System.currentTimeMillis()
        packetTimestampsMs.addLast(nowLocal)
        pruneTimestamps(nowLocal)
        val hz = computeHzLocked()

        val validCycle = frame.cycleCount?.let { Jk02Protocol.parseValidatedCycleCount(it) }
        if (validCycle != null) {
            prefs.edit().putLong("$KEY_LAST_CYCLE_PREFIX$deviceId", validCycle).apply()
        }

        // Append genuine sample into in-memory graph series.
        val sampleTs = frame.updatedAtMs ?: nowLocal
        val updatedHistory = GraphHistoryFilter.appendGenuineSample(
            _snapshot.value.historySamples,
            TelemetryHistorySample(
                timestampMs = sampleTs,
                sequenceNumber = liveHistorySeq++,
                socPercent = frame.socPercent,
                packVoltageV = frame.packVoltageV,
                packCurrentA = frame.packCurrentA,
                packPowerW = frame.packPowerW,
                cellDiffMv = frame.cellDiffMv ?: 0.0,
                cellVoltagesV = frame.cellVoltagesV
            )
        )

        _snapshot.value = _snapshot.value.copy(
            latestTelemetry = frame,
            historySamples = updatedHistory,
            lastPacketLocalMs = nowLocal,
            streamHz = hz,
            packetsReceivedSession = _snapshot.value.packetsReceivedSession + 1L,
            lastKnownCycleCount = validCycle ?: _snapshot.value.lastKnownCycleCount,
            lastError = null
        )

        // Evaluate native audible SOC alarm strictly on fresh, genuine hardware_ble telemetry
        // from an ONLINE gateway over an active RTDB/cloud connection.
        evaluateRemoteSocAlarm(uid, deviceId, frame)
    }

    private fun evaluateRemoteSocAlarm(uid: String, deviceId: String, frame: RemoteTelemetryFrame) {
        val snap = _snapshot.value
        val serverNow = snap.serverNowMs
        val gwHealth = snap.gatewayHealth(serverNow)
        val currentConfig = alarmManager.loadConfig(deviceId)
        val currentState = alarmManager.loadState(deviceId)

        val result = LowBatteryAlarmEvaluator.evaluateRemoteGateway(
            config = currentConfig,
            currentState = currentState,
            socPercent = frame.socPercent.roundToInt().coerceIn(0, 100),
            frameTimestampServerMs = frame.updatedAtMs,
            serverNowMs = serverNow,
            sourceMode = frame.sourceMode,
            gatewayOnline = gwHealth.isOnline && frame.source == "RTDB",
            rtdbConnected = snap.rtdbConnected,
            expectedOwnerUid = uid,
            actualOwnerUid = frame.ownerUid.ifBlank { null },
            eventIdFactory = { "low_remote_${serverNow}_${frame.socPercent.roundToInt()}" }
        )

        when (result.action) {
            AlarmEvaluationAction.TRIGGER -> {
                alarmManager.markEventIdProcessed(deviceId, result.nextState.lastEventId)
                alarmManager.saveState(deviceId, result.nextState)
                alarmManager.startAudibleSocAlarm(
                    deviceId = deviceId,
                    socPercent = frame.socPercent.roundToInt().coerceIn(0, 100),
                    packVoltageV = frame.packVoltageV,
                    config = currentConfig
                )
            }
            AlarmEvaluationAction.REARM -> {
                // Re-arm state for future episodes without silencing an unacknowledged playing alarm.
                alarmManager.saveState(deviceId, result.nextState)
            }
            AlarmEvaluationAction.NONE -> {
                // Keep state synced cleanly without overwriting acknowledgement.
            }
        }
    }

    private suspend fun loadFirestoreHistory(uid: String, deviceId: String) {
        val fs = firestore ?: return
        _snapshot.value = _snapshot.value.copy(isLoadingHistory = true, historyError = null)
        runCatching {
            val snap = try {
                fs.collection("devices").document(deviceId).collection("telemetry")
                    .whereEqualTo("ownerUid", uid)
                    .orderBy("updatedAt", Query.Direction.DESCENDING)
                    .limit(HISTORY_PAGE_SIZE)
                    .get()
                    .await()
            } catch (e: FirebaseFirestoreException) {
                if (e.code != FirebaseFirestoreException.Code.FAILED_PRECONDITION) throw e
                fs.collection("devices").document(deviceId).collection("telemetry")
                    .whereEqualTo("ownerUid", uid)
                    .limit(HISTORY_PAGE_SIZE)
                    .get()
                    .await()
            }
            usageTracker.recordFirestoreRead(maxOf(1L, snap.size().toLong()))
            val loaded = ArrayList<TelemetryHistorySample>()
            var seq = 1L
            for (doc in snap.documents) {
                if (doc.id == "latest") continue
                val d = doc.data ?: continue
                val ts = parseCloudTimestampMs(d["updatedAt"]) ?: continue
                val frame = parseMapTelemetry(deviceId, d, "FirestoreHistory") ?: continue
                if (RemoteFreshnessEvaluator.isDemoOrPlaceholderId(frame.sourceMode, frame.deviceId)) continue
                loaded.add(
                    TelemetryHistorySample(
                        timestampMs = ts,
                        sequenceNumber = seq++,
                        socPercent = frame.socPercent,
                        packVoltageV = frame.packVoltageV,
                        packCurrentA = frame.packCurrentA,
                        packPowerW = frame.packPowerW,
                        cellDiffMv = frame.cellDiffMv ?: 0.0,
                        cellVoltagesV = frame.cellVoltagesV
                    )
                )
            }
            val merged = (loaded + _snapshot.value.historySamples)
                .distinctBy { it.timestampMs }
                .sortedBy { it.timestampMs }
                .takeLast(GraphHistoryFilter.MAX_MEMORY_SAMPLES)
            liveHistorySeq = (merged.maxOfOrNull { it.sequenceNumber } ?: 0L) + 1L
            _snapshot.value = _snapshot.value.copy(
                historySamples = merged,
                isLoadingHistory = false,
                historyError = null
            )
        }.onFailure { err ->
            _snapshot.value = _snapshot.value.copy(
                isLoadingHistory = false,
                historyError = "History fetch unavailable: ${err.message}"
            )
        }
    }

    /**
     * Queues an authenticated remote command to Firebase for the existing Android Gateway mobile
     * phone to execute on the JK BMS and verify via physical read-back.
     *
     * Never reports success before the gateway writes `status = "verified_readback"` with a
     * non-empty `verifiedValue`.
     */
    suspend fun submitRemoteCommand(
        paramId: String,
        targetName: String,
        previousValue: String,
        requestedValue: String
    ): Result<String> {
        val user = auth?.currentUser
            ?: return Result.failure(IllegalStateException("Sign in with Google before sending remote commands."))
        if (!user.isEmailVerified) {
            return Result.failure(IllegalStateException("Verified Google account required to send remote commands."))
        }
        val snap = _snapshot.value
        val deviceId = snap.selectedDeviceId?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Select a gateway BMS device first."))
        if (RemoteFreshnessEvaluator.isDemoOrPlaceholderId(snap.latestTelemetry?.sourceMode, deviceId)) {
            return Result.failure(IllegalStateException("Remote commands are blocked on demo devices."))
        }
        val gwHealth = snap.gatewayHealth()
        if (!gwHealth.isOnline) {
            return Result.failure(IllegalStateException("Gateway mobile is offline. Commands require an online gateway connected to the JK BMS."))
        }
        val cleanParam = paramId.trim().take(80)
        val cleanReq = requestedValue.trim().take(120)
        if (cleanParam.isEmpty() || cleanReq.isEmpty()) {
            return Result.failure(IllegalArgumentException("Parameter ID and requested value cannot be empty."))
        }

        val cmdId = "CMD-${System.currentTimeMillis().toString(36).uppercase(Locale.US)}-${UUID.randomUUID().toString().take(4).uppercase(Locale.US)}"
        val expiresAtMs = snap.serverNowMs + COMMAND_EXPIRY_MS

        _snapshot.value = _snapshot.value.copy(
            commandDispatchBusy = true,
            lastCommandMessage = "Queuing $targetName ($cleanReq) for gateway..."
        )

        var rtdbOk = false
        val db = rtdb
        if (db != null) {
            val basePayload = mutableMapOf<String, Any>(
                "commandId" to cmdId,
                "deviceId" to deviceId,
                "ownerUid" to user.uid,
                "paramId" to cleanParam,
                "requestedValue" to cleanReq,
                "verifiedValue" to "",
                "status" to "pending_gateway",
                "updatedAt" to ServerValue.TIMESTAMP
            )
            val withExpiry = HashMap(basePayload).apply {
                put("expiresAtMs", expiresAtMs)
            }
            val ref = db.getReference("devices/$deviceId/commands/$cmdId")
            val attempt = runCatching {
                ref.setValue(withExpiry).await()
                usageTracker.recordRtdbWrite(withExpiry.toString().length.toLong())
            }
            if (attempt.isSuccess) {
                rtdbOk = true
            } else {
                // Compatibility retry without expiresAtMs if deployed rules haven't added it yet.
                val retry = runCatching {
                    ref.setValue(basePayload).await()
                    usageTracker.recordRtdbWrite(basePayload.toString().length.toLong())
                }
                if (retry.isSuccess) {
                    rtdbOk = true
                } else {
                    Log.e(TAG, "RTDB command write failed: ${retry.exceptionOrNull()?.message}")
                }
            }
        }

        val fs = firestore
        var fsOk = false
        if (fs != null) {
            val fsPayload = mapOf(
                "commandId" to cmdId,
                "deviceId" to deviceId,
                "ownerUid" to user.uid,
                "createdByUid" to user.uid,
                "paramId" to cleanParam,
                "targetName" to targetName.take(80),
                "previousValue" to previousValue.take(120),
                "requestedValue" to cleanReq,
                "verifiedValue" to "",
                "status" to "pending_gateway",
                "expiresAtMs" to expiresAtMs,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            runCatching {
                fs.collection("devices").document(deviceId)
                    .collection("commands").document(cmdId)
                    .set(fsPayload).await()
                usageTracker.recordFirestoreWrite(1L)
                fsOk = true
            }.onFailure { err ->
                Log.w(TAG, "Firestore command mirror failed: ${err.message}")
            }
        }

        return if (rtdbOk || fsOk) {
            _snapshot.value = _snapshot.value.copy(
                commandDispatchBusy = false,
                lastCommandMessage = "Queued ($cmdId) — awaiting gateway execution & JK BMS read-back verification."
            )
            Result.success(cmdId)
        } else {
            val msg = "Failed to queue remote command. Check Firebase auth, network, and RTDB/Firestore rules."
            _snapshot.value = _snapshot.value.copy(
                commandDispatchBusy = false,
                lastCommandMessage = msg,
                lastError = msg
            )
            Result.failure(IllegalStateException(msg))
        }
    }

    /**
     * Syncs low-battery alarm thresholds to `devices/{deviceId}/alarms/lowBattery/config`.
     * Phone alarm sound URI remains strictly local to this device.
     */
    fun syncLowBatteryAlarmConfig(deviceId: String, config: LowBatteryAlarmConfig) {
        val user = auth?.currentUser ?: return
        if (!user.isEmailVerified || deviceId.isBlank()) return
        val db = rtdb ?: return
        scope.launch {
            val normalized = LowBatteryAlarmConfig.normalized(
                enabled = config.enabled,
                thresholdSoc = config.thresholdSoc,
                rearmAboveSoc = config.rearmAboveSoc,
                soundEnabled = config.soundEnabled,
                vibrationEnabled = config.vibrationEnabled,
                updatedAtMs = config.updatedAtMs
            )
            val payload = mapOf<String, Any>(
                "deviceId" to deviceId,
                "ownerUid" to user.uid,
                "enabled" to normalized.enabled,
                "thresholdSoc" to normalized.thresholdSoc,
                "rearmAboveSoc" to normalized.rearmAboveSoc,
                "soundEnabled" to normalized.soundEnabled,
                "vibrationEnabled" to normalized.vibrationEnabled,
                "updatedAt" to ServerValue.TIMESTAMP
            )
            runCatching {
                db.getReference("devices/$deviceId/alarms/lowBattery/config")
                    .setValue(payload).await()
                usageTracker.recordRtdbWrite(payload.toString().length.toLong())
                alarmManager.setSyncStatus("Synced with Firebase RTDB")
            }.onFailure { err ->
                alarmManager.setSyncStatus("Local only (${err.message ?: "sync failed"})")
            }
        }
    }

    fun buildDiagnosticReport(): String {
        val s = _snapshot.value
        val serverNow = s.serverNowMs
        val gw = s.gatewayHealth(serverNow)
        val fresh = s.freshness(serverNow)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        fun ts(ms: Long?) = if (ms != null && ms > 0L) fmt.format(Date(ms)) else "None"
        val lastCmd = s.remoteCommands.firstOrNull()
        return buildString {
            appendLine("GIGAPOWERBMS Remote Dashboard Diagnostics")
            appendLine("Architecture: Remote Firebase Client (No Direct BLE)")
            appendLine("Project ID: gen-lang-client-0588372091")
            appendLine("Firestore DB: $FIRESTORE_DATABASE_ID")
            appendLine("RTDB URL: $RTDB_URL")
            appendLine("----------------------------------------")
            appendLine("Auth Signed In: ${s.auth.signedIn}")
            appendLine("Auth Email: ${s.auth.email ?: "None"}")
            appendLine("Auth Verified: ${s.auth.emailVerified}")
            appendLine("Auth UID: ${s.auth.uid ?: "None"}")
            appendLine("Network Available: ${s.networkAvailable}")
            appendLine("RTDB Connected (.info/connected): ${s.rtdbConnected}")
            appendLine("RTDB Server Time Offset: ${s.rtdbServerOffsetMs} ms (init=${s.rtdbOffsetInitialized})")
            appendLine("Firestore Status: ${s.firestoreStatus}")
            appendLine("----------------------------------------")
            appendLine("Selected Gateway Device: ${s.selectedDeviceId ?: "None"} (${s.selectedDeviceName ?: "--"})")
            appendLine("Discovered Devices: ${s.discoveredDevices.size}")
            appendLine("Gateway Health: ${gw.label}")
            appendLine("Gateway Reported BMS Link: ${gw.bmsLinkLabel}")
            appendLine("Gateway Last Heartbeat: ${ts(s.gatewayStatus?.updatedAtMs)}")
            appendLine("Data Freshness: ${fresh.label}")
            appendLine("Last Telemetry Packet: ${ts(s.latestTelemetry?.updatedAtMs)} (source=${s.latestTelemetry?.source ?: "None"})")
            appendLine("Telemetry Source Mode: ${s.latestTelemetry?.sourceMode ?: "None"}")
            appendLine("Packets Received (Session): ${s.packetsReceivedSession}")
            appendLine("Measured Stream Rate: ${String.format(Locale.US, "%.2f", s.streamHz)} Hz")
            appendLine("----------------------------------------")
            appendLine("Remote Commands Tracked: ${s.remoteCommands.size}")
            if (lastCmd != null) {
                appendLine("Latest Command: ${lastCmd.commandId} | ${lastCmd.paramId}=${lastCmd.requestedValue} | status=${lastCmd.status} | verified=${lastCmd.verifiedValue ?: "--"}")
            }
            appendLine("Last Error: ${s.lastError ?: "None"}")
            appendLine("Last RTDB Error: ${s.lastRtdbError ?: "None"}")
            appendLine("Last Firestore Error: ${s.lastFirestoreError ?: "None"}")
            appendLine("Alarm Sound: ${alarmManager.selectedSoundTitle.value}")
            appendLine("Alarm Threshold: <= ${alarmManager.config.value.thresholdSoc}% (re-arm > ${alarmManager.config.value.rearmAboveSoc}%)")
            appendLine("Alarm Volume: ${alarmManager.resolveAlarmVolumeInfo().guidanceText}")
            appendLine("----------------------------------------")
            appendLine("Background Monitor Service: ${if (RemoteFirebaseMonitorService.isRunning.value) "RUNNING (remoteMessaging FGS)" else "STOPPED"}")
            appendLine("Battery Optimization Exempt: ${RemoteFirebaseMonitorService.isBatteryOptimizationExempt(appContext)}")
            appendLine("Auto-Start on Reboot: ${alarmManager.isAutoStartOnBootEnabled()}")
            appendLine("FCM Push Status: ${s.fcmStatusMessage}")
            appendLine("FCM Token Present: ${!s.fcmRegisteredToken.isNullOrBlank()}")
        }
    }

    private fun updateListenerCounts() {
        usageTracker.setListenerCounts(activeFsListeners, activeRtdbListeners)
    }

    private fun updateError(msg: String) {
        _snapshot.value = _snapshot.value.copy(lastError = msg)
    }

    private fun updateRtdbError(msg: String) {
        _snapshot.value = _snapshot.value.copy(lastRtdbError = msg, lastError = msg)
    }

    private fun pruneTimestamps(nowLocalMs: Long) {
        val cutoff = nowLocalMs - 30_000L
        while (packetTimestampsMs.isNotEmpty() && packetTimestampsMs.first() < cutoff) {
            packetTimestampsMs.removeFirst()
        }
    }

    private fun computeHzLocked(): Double {
        if (packetTimestampsMs.size < 2) return 0.0
        val spanSec = ((packetTimestampsMs.last() - packetTimestampsMs.first()).coerceAtLeast(1000L)) / 1000.0
        return (packetTimestampsMs.size - 1) / spanSec
    }

    private fun mapFirestoreDevice(doc: DocumentSnapshot): RemoteGatewayDevice? {
        val d = doc.data ?: return null
        val id = (d["deviceId"] as? String)?.trim().orEmpty().ifBlank { doc.id }
        if (RemoteFreshnessEvaluator.isDemoOrPlaceholderId(d["sourceMode"] as? String, id)) return null
        return RemoteGatewayDevice(
            deviceId = id,
            deviceName = (d["deviceName"] as? String)?.trim().orEmpty().ifBlank { id },
            chemistry = (d["chemistry"] as? String)?.ifBlank { "LFP" } ?: "LFP",
            cellCount = (d["cellCount"] as? Number)?.toInt() ?: 8,
            nominalCapacityAh = (d["nominalCapacityAh"] as? Number)?.toDouble() ?: 100.0,
            updatedAtMs = parseCloudTimestampMs(d["updatedAt"])
        )
    }

    private fun parseRtdbGatewayStatus(deviceId: String, snap: DataSnapshot): RemoteGatewayStatus? {
        if (!snap.exists()) return null
        return RemoteGatewayStatus(
            deviceId = snap.child("deviceId").getValue(String::class.java) ?: deviceId,
            ownerUid = snap.child("ownerUid").getValue(String::class.java).orEmpty(),
            bleState = snap.child("bleState").getValue(String::class.java) ?: "disconnected",
            gatewayOnline = snap.child("gatewayOnline").getValue(Boolean::class.java) == true,
            samplingHz = snap.child("samplingHz").getValue(Double::class.java)
                ?: snap.child("samplingHz").getValue(Long::class.java)?.toDouble(),
            updatedAtMs = parseCloudTimestampMs(snap.child("updatedAt").value),
            source = "RTDB"
        )
    }

    private fun parseRtdbTelemetry(deviceId: String, snap: DataSnapshot, source: String): RemoteTelemetryFrame? {
        if (!snap.exists()) return null
        val map = snap.value as? Map<*, *> ?: return null
        return parseMapTelemetry(deviceId, map, source)
    }

    private fun parseMapTelemetry(deviceId: String, d: Map<*, *>, source: String): RemoteTelemetryFrame? {
        fun dbl(k: String): Double? = (d[k] as? Number)?.toDouble()?.takeIf { it.isFinite() }
        val soc = dbl("socPercent") ?: return null
        val voltage = dbl("packVoltageV") ?: return null
        val current = dbl("packCurrentA") ?: 0.0
        val power = dbl("packPowerW") ?: (voltage * current)
        val rawCells = d["cellVoltagesV"]
        val cells = when (rawCells) {
            is List<*> -> rawCells.mapNotNull { (it as? Number)?.toDouble()?.takeIf { v -> v in 0.1..6.0 } }
            is Map<*, *> -> rawCells.entries
                .sortedBy { it.key?.toString()?.toIntOrNull() ?: 999 }
                .mapNotNull { (it.value as? Number)?.toDouble()?.takeIf { v -> v in 0.1..6.0 } }
            else -> emptyList()
        }
        return RemoteTelemetryFrame(
            deviceId = (d["deviceId"] as? String)?.ifBlank { deviceId } ?: deviceId,
            ownerUid = (d["ownerUid"] as? String).orEmpty(),
            sourceMode = (d["sourceMode"] as? String) ?: "hardware_ble",
            socPercent = soc.coerceIn(0.0, 100.0),
            sohPercent = dbl("sohPercent"),
            packVoltageV = voltage,
            packCurrentA = current,
            packPowerW = power,
            remainingCapacityAh = dbl("remainingCapacityAh"),
            nominalCapacityAh = dbl("nominalCapacityAh"),
            cycleCount = (d["cycleCount"] as? Number)?.toLong(),
            mosfetTempC = dbl("mosfetTempC"),
            batteryTemp1C = dbl("batteryTemp1C"),
            batteryTemp2C = dbl("batteryTemp2C"),
            cellAvgV = dbl("cellAvgV"),
            cellMaxV = dbl("cellMaxV"),
            cellMinV = dbl("cellMinV"),
            cellDiffMv = dbl("cellDiffMv"),
            balancingCurrentA = dbl("balancingCurrentA"),
            chargeMosfetOn = d["chargeMosfetOn"] as? Boolean,
            dischargeMosfetOn = d["dischargeMosfetOn"] as? Boolean,
            balancerEnabled = d["balancerEnabled"] as? Boolean,
            isBalancingActive = d["isBalancingActive"] as? Boolean,
            alarmCount = (d["alarmCount"] as? Number)?.toInt() ?: 0,
            cellVoltagesV = cells,
            updatedAtMs = parseCloudTimestampMs(d["updatedAt"]),
            receivedAtLocalMs = System.currentTimeMillis(),
            source = source
        )
    }

    private fun parseRtdbActiveConfig(deviceId: String, snap: DataSnapshot, source: String): RemoteActiveConfig? {
        if (!snap.exists()) return null
        val params = mutableMapOf<String, String>()
        snap.child("parameters").children.forEach { child ->
            val key = child.key ?: return@forEach
            val value = child.value?.toString() ?: return@forEach
            params[key] = value
        }
        return RemoteActiveConfig(
            deviceId = snap.child("deviceId").getValue(String::class.java) ?: deviceId,
            chemistry = snap.child("chemistry").getValue(String::class.java) ?: "LFP",
            cellCount = snap.child("cellCount").getValue(Long::class.java)?.toInt() ?: 8,
            nominalCapacityAh = snap.child("nominalCapacityAh").getValue(Double::class.java)
                ?: snap.child("nominalCapacityAh").getValue(Long::class.java)?.toDouble(),
            parameters = params,
            updatedAtMs = parseCloudTimestampMs(snap.child("updatedAt").value),
            source = source
        )
    }

    private fun parseRtdbCommands(deviceId: String, uid: String, snap: DataSnapshot): List<RemoteCommandRecord> {
        if (!snap.exists()) return emptyList()
        val list = ArrayList<RemoteCommandRecord>()
        snap.children.forEach { child ->
            val owner = child.child("ownerUid").getValue(String::class.java).orEmpty()
            if (owner.isNotBlank() && owner != uid) return@forEach
            val paramId = child.child("paramId").getValue(String::class.java).orEmpty()
            list.add(
                RemoteCommandRecord(
                    commandId = child.child("commandId").getValue(String::class.java) ?: (child.key ?: ""),
                    deviceId = child.child("deviceId").getValue(String::class.java) ?: deviceId,
                    paramId = paramId,
                    targetName = paramId.ifBlank { "Command" },
                    previousValue = "",
                    requestedValue = child.child("requestedValue").getValue(String::class.java).orEmpty(),
                    verifiedValue = child.child("verifiedValue").getValue(String::class.java)?.takeIf { it.isNotBlank() },
                    status = child.child("status").getValue(String::class.java) ?: "pending_gateway",
                    errorMessage = child.child("errorMessage").getValue(String::class.java)?.takeIf { it.isNotBlank() },
                    updatedAtMs = parseCloudTimestampMs(child.child("updatedAt").value),
                    expiresAtMs = child.child("expiresAtMs").getValue(Long::class.java)
                )
            )
        }
        return list.sortedByDescending { it.updatedAtMs ?: 0L }.take(30)
    }

    private fun parseCloudTimestampMs(raw: Any?): Long? = when (raw) {
        is Long -> raw.takeIf { it > 0L }
        is Double -> raw.toLong().takeIf { it > 0L }
        is Number -> raw.toLong().takeIf { it > 0L }
        is com.google.firebase.Timestamp -> raw.toDate().time
        is Date -> raw.time
        is String -> raw.toLongOrNull()?.takeIf { it > 0L }
        else -> null
    }
}
