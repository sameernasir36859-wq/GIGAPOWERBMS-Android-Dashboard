package com.solarwatch.bmspro.ui.components

import com.solarwatch.bmspro.sync.RemoteDashboardSnapshot
import com.solarwatch.bmspro.sync.RemoteFreshnessEvaluator
import com.solarwatch.bmspro.sync.RemoteFreshnessInfo
import com.solarwatch.bmspro.sync.RemoteGatewayHealth
import com.solarwatch.bmspro.ui.TelemetryFreshnessState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

enum class DataHealthLevel(val label: String) {
    LIVE("LIVE"),
    WARNING("STALE"),
    OFFLINE("OFFLINE"),
    ERROR("ERROR"),
    DISCONNECTED("DISCONNECTED"),
    UNAVAILABLE("UNAVAILABLE")
}

data class HealthMetricState(
    val title: String,
    val value: String,
    val detail: String,
    val level: DataHealthLevel
)

data class LiveDataHealthAssessment(
    val overallLevel: DataHealthLevel,
    val overallBadgeLabel: String,
    val overallSummary: String,
    val bmsConnection: HealthMetricState,
    val telemetryFreshness: HealthMetricState,
    val firebaseSync: HealthMetricState,
    val lastFirebaseUpload: HealthMetricState,
    val streamFrequency: HealthMetricState,
    val gatewayService: HealthMetricState,
    val lastBmsCommunication: HealthMetricState,
    val measuredFrequencyHz: Double?,
    val gatewayReportedHz: Double?,
    val packetsReceivedSession: Long,
    val firestoreStatus: String,
    val rtdbConnected: Boolean,
    val networkAvailable: Boolean,
    val syncErrorDetail: String?,
    val localReceiveTimeText: String
)

/**
 * Pure JVM evaluator for the Live Data Health Monitor.
 *
 * Strict real-data rules:
 * - Reuses existing RemoteDashboardSnapshot, RemoteGatewayHealth, and RemoteFreshnessInfo.
 * - Zero artificial refresh intervals, zero simulated metrics, zero fake timestamps.
 * - Safely handles null/zero timestamps, missing gateway status, offline networks, and sync errors.
 */
object LiveDataHealthEvaluator {
    const val DEFAULT_FREQUENCY_WINDOW_MS = 10_000L

    /**
     * Calculates actual data stream frequency (Hz) strictly from real telemetry event timestamps
     * inside [windowMs] relative to [nowMs]. Returns null when fewer than 2 distinct events exist
     * inside the active window (never invents a rate).
     */
    fun calculateStreamFrequencyHz(
        eventTimestampsMs: List<Long>,
        nowMs: Long,
        windowMs: Long = DEFAULT_FREQUENCY_WINDOW_MS
    ): Double? {
        if (windowMs <= 0L || eventTimestampsMs.size < 2) return null
        val minTs = nowMs - windowMs
        val valid = eventTimestampsMs
            .filter { it in minTs..nowMs && it > 0L }
            .sorted()
        if (valid.size < 2) return null
        val spanMs = valid.last() - valid.first()
        if (spanMs <= 0L) return null
        val hz = (valid.size - 1).toDouble() / (spanMs.toDouble() / 1000.0)
        return if (hz.isFinite() && hz > 0.0) (hz * 100.0).roundToInt() / 100.0 else null
    }

    fun evaluate(
        snap: RemoteDashboardSnapshot,
        serverNowMs: Long = snap.serverNowMs,
        recentTelemetryEventTimestampsMs: List<Long> = emptyList(),
        gatewayHealth: RemoteGatewayHealth = snap.gatewayHealth(serverNowMs),
        freshness: RemoteFreshnessInfo = snap.freshness(serverNowMs),
        timeZone: TimeZone = TimeZone.getDefault()
    ): LiveDataHealthAssessment {
        val authenticated = snap.auth.signedIn && snap.auth.emailVerified
        val telemetry = snap.latestTelemetry
        val gwStatus = snap.gatewayStatus

        // 1. JK BMS Connection Status
        val isDemoBlocked = telemetry != null &&
            RemoteFreshnessEvaluator.isDemoOrPlaceholderId(telemetry.sourceMode, telemetry.deviceId)
        val bmsLevel = when {
            !authenticated -> DataHealthLevel.DISCONNECTED
            isDemoBlocked || gwStatus?.bleState == "demo_sim" -> DataHealthLevel.ERROR
            gwStatus == null -> DataHealthLevel.UNAVAILABLE
            gatewayHealth.isBmsConnected -> DataHealthLevel.LIVE
            gwStatus.bleState == "error" -> DataHealthLevel.ERROR
            gwStatus.bleState == "connecting" ||
                gwStatus.bleState == "reconnecting" ||
                gwStatus.bleState == "scanning" -> DataHealthLevel.WARNING
            gwStatus.bleState == "connected_verified" && !gatewayHealth.isOnline -> DataHealthLevel.WARNING
            gwStatus.bleState == "disconnected" -> DataHealthLevel.OFFLINE
            else -> DataHealthLevel.UNAVAILABLE
        }
        val bmsValue = when {
            !authenticated -> "Sign In Required"
            isDemoBlocked -> "Blocked (Demo)"
            gwStatus == null -> "Unavailable"
            gatewayHealth.isBmsConnected -> "Connected"
            gwStatus.bleState == "error" -> "Comm Error"
            gwStatus.bleState == "connecting" -> "Connecting"
            gwStatus.bleState == "reconnecting" -> "Reconnecting"
            gwStatus.bleState == "scanning" -> "Scanning"
            gwStatus.bleState == "connected_verified" -> "Last: Connected"
            gwStatus.bleState == "disconnected" -> "Disconnected"
            gwStatus.bleState == "demo_sim" -> "Blocked (Demo)"
            else -> "Unknown"
        }
        val bmsConnection = HealthMetricState(
            title = "JK BMS Link",
            value = bmsValue,
            detail = if (authenticated) gatewayHealth.bmsLinkLabel else "Authenticate to read gateway status",
            level = bmsLevel
        )

        // 2. Live Telemetry Freshness (derived strictly from actual last received BMS timestamp)
        val bmsTsMs = telemetry?.updatedAtMs?.takeIf { it > 0L }
        val freshnessLevel = when (freshness.state) {
            TelemetryFreshnessState.LIVE_DATA -> DataHealthLevel.LIVE
            TelemetryFreshnessState.STALE -> DataHealthLevel.WARNING
            TelemetryFreshnessState.WAITING -> DataHealthLevel.UNAVAILABLE
            TelemetryFreshnessState.DISCONNECTED -> if (!authenticated) DataHealthLevel.DISCONNECTED else DataHealthLevel.OFFLINE
        }
        val freshnessValue = when {
            freshness.state == TelemetryFreshnessState.LIVE_DATA && freshness.ageSeconds != null ->
                "${formatSeconds(freshness.ageSeconds)} ago"
            freshness.state == TelemetryFreshnessState.STALE && bmsTsMs != null ->
                "${RemoteFreshnessEvaluator.formatAge((serverNowMs - bmsTsMs).coerceAtLeast(0L))} ago"
            freshness.state == TelemetryFreshnessState.WAITING && telemetry != null && bmsTsMs == null ->
                "Missing Timestamp"
            freshness.state == TelemetryFreshnessState.WAITING ->
                "Waiting"
            !authenticated -> "Signed Out"
            else -> "No Data"
        }
        val telemetryFreshness = HealthMetricState(
            title = "Telemetry Freshness",
            value = freshnessValue,
            detail = freshness.label,
            level = freshnessLevel
        )

        // 3. Firebase Synchronization Status (RTDB + Firestore + Network + Errors)
        val syncError = listOfNotNull(
            snap.lastRtdbError?.takeIf { it.isNotBlank() }?.let { "RTDB: $it" },
            snap.lastFirestoreError?.takeIf { it.isNotBlank() }?.let { "Firestore: $it" },
            snap.lastError?.takeIf { it.isNotBlank() }
        ).firstOrNull()
        val firebaseLevel = when {
            !authenticated -> DataHealthLevel.DISCONNECTED
            syncError != null -> DataHealthLevel.ERROR
            !snap.networkAvailable -> DataHealthLevel.OFFLINE
            snap.rtdbConnected -> DataHealthLevel.LIVE
            else -> DataHealthLevel.OFFLINE
        }
        val firebaseValue = when {
            !authenticated -> "Signed Out"
            syncError != null -> "Sync Error"
            !snap.networkAvailable -> "No Network"
            snap.rtdbConnected -> "Synced"
            else -> "Disconnected"
        }
        val firebaseDetail = when {
            !authenticated -> "Firebase Auth required"
            syncError != null -> syncError
            !snap.networkAvailable -> "Device offline"
            snap.rtdbConnected -> "RTDB live · FS: ${snap.firestoreStatus}"
            else -> "RTDB offline · FS: ${snap.firestoreStatus}"
        }
        val firebaseSync = HealthMetricState(
            title = "Firebase Sync",
            value = firebaseValue,
            detail = firebaseDetail,
            level = firebaseLevel
        )

        // 4. Last Successful Firebase Upload Timestamp
        val uploadTsMs = listOfNotNull(
            bmsTsMs,
            gwStatus?.updatedAtMs?.takeIf { it > 0L }
        ).maxOrNull()
        val uploadAgeMs = uploadTsMs?.let { (serverNowMs - it).coerceAtLeast(0L) }
        val uploadLevel = when {
            !authenticated -> DataHealthLevel.DISCONNECTED
            uploadTsMs == null -> DataHealthLevel.UNAVAILABLE
            uploadAgeMs != null && uploadAgeMs <= RemoteFreshnessEvaluator.TELEMETRY_LIVE_MS -> DataHealthLevel.LIVE
            uploadAgeMs != null && uploadAgeMs <= RemoteFreshnessEvaluator.GATEWAY_STALE_MS -> DataHealthLevel.WARNING
            else -> DataHealthLevel.OFFLINE
        }
        val uploadSource = when {
            uploadTsMs == null -> "No cloud upload recorded"
            bmsTsMs == uploadTsMs -> "Source: ${telemetry?.source?.uppercase(Locale.US) ?: "CLOUD"} (${RemoteFreshnessEvaluator.formatAge(uploadAgeMs ?: 0L)} ago)"
            else -> "Source: ${gwStatus?.source?.uppercase(Locale.US) ?: "CLOUD"} (${RemoteFreshnessEvaluator.formatAge(uploadAgeMs ?: 0L)} ago)"
        }
        val lastFirebaseUpload = HealthMetricState(
            title = "Last Firebase Upload",
            value = uploadTsMs?.let { formatTimestamp(it, timeZone) } ?: "Unavailable",
            detail = uploadSource,
            level = uploadLevel
        )

        // 5. Actual Data Stream Frequency (Hz) from real telemetry events
        val computedHz = calculateStreamFrequencyHz(recentTelemetryEventTimestampsMs, serverNowMs)
        val repoHz = snap.streamHz.takeIf { it.isFinite() && it > 0.0 }
            ?.let { (it * 100.0).roundToInt() / 100.0 }
        val effectiveHz = if (freshness.state == TelemetryFreshnessState.LIVE_DATA ||
            computedHz != null
        ) {
            computedHz ?: repoHz
        } else {
            null
        }
        val gwReportedHz = gwStatus?.samplingHz?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { (it * 100.0).roundToInt() / 100.0 }
        val freqLevel = when {
            !authenticated -> DataHealthLevel.DISCONNECTED
            effectiveHz != null && freshness.state == TelemetryFreshnessState.LIVE_DATA -> DataHealthLevel.LIVE
            freshness.state == TelemetryFreshnessState.STALE -> DataHealthLevel.WARNING
            telemetry == null -> DataHealthLevel.UNAVAILABLE
            else -> DataHealthLevel.OFFLINE
        }
        val freqValue = when {
            effectiveHz != null -> String.format(Locale.US, "%.2f Hz", effectiveHz)
            telemetry != null && freshness.state == TelemetryFreshnessState.STALE -> "0.00 Hz"
            else -> "Unavailable"
        }
        val freqDetail = buildString {
            when {
                computedHz != null -> append("Measured from live packets")
                repoHz != null && effectiveHz != null -> append("Session stream rate")
                freshness.state == TelemetryFreshnessState.STALE -> append("No live packets in window")
                else -> append("Awaiting telemetry events")
            }
            if (gwReportedHz != null) {
                append(" · GW: ").append(String.format(Locale.US, "%.2f Hz", gwReportedHz))
            }
        }
        val streamFrequency = HealthMetricState(
            title = "Data Stream Rate",
            value = freqValue,
            detail = freqDetail,
            level = freqLevel
        )

        // 6. Gateway Service Status
        val gwLevel = when {
            !authenticated -> DataHealthLevel.DISCONNECTED
            gwStatus == null -> DataHealthLevel.UNAVAILABLE
            gatewayHealth.isOnline -> DataHealthLevel.LIVE
            gwStatus.gatewayOnline && !gatewayHealth.isOnline -> DataHealthLevel.WARNING
            else -> DataHealthLevel.OFFLINE
        }
        val gwValue = when {
            !authenticated -> "Signed Out"
            gwStatus == null -> "Unavailable"
            gatewayHealth.isOnline -> "Online"
            gwStatus.gatewayOnline -> "Stale"
            else -> "Offline"
        }
        val gwDetail = when {
            !authenticated -> "Sign in to monitor gateway"
            gwStatus == null -> "No gateway heartbeat received"
            gatewayHealth.heartbeatAgeSec != null ->
                "${gatewayHealth.label} (${formatSeconds(gatewayHealth.heartbeatAgeSec)} ago)"
            else -> gatewayHealth.label
        }
        val gatewayService = HealthMetricState(
            title = "Gateway Service",
            value = gwValue,
            detail = gwDetail,
            level = gwLevel
        )

        // 7. Last Successful BMS Communication Time
        val localRxText = snap.lastPacketLocalMs?.takeIf { it > 0L }
            ?.let { formatTimestamp(it, timeZone) } ?: "Unavailable"
        val bmsCommLevel = when {
            !authenticated -> DataHealthLevel.DISCONNECTED
            bmsTsMs == null -> DataHealthLevel.UNAVAILABLE
            freshness.state == TelemetryFreshnessState.LIVE_DATA -> DataHealthLevel.LIVE
            freshness.state == TelemetryFreshnessState.STALE -> DataHealthLevel.WARNING
            else -> DataHealthLevel.OFFLINE
        }
        val bmsCommDetail = when {
            bmsTsMs == null -> "No valid BMS timestamp yet"
            else -> "${RemoteFreshnessEvaluator.formatAge((serverNowMs - bmsTsMs).coerceAtLeast(0L))} ago · ${telemetry?.sourceMode ?: "unknown"}"
        }
        val lastBmsCommunication = HealthMetricState(
            title = "Last BMS Comm",
            value = bmsTsMs?.let { formatTimestamp(it, timeZone) } ?: "Unavailable",
            detail = bmsCommDetail,
            level = bmsCommLevel
        )

        // Overall health rollup
        val overallLevel = when {
            !authenticated -> DataHealthLevel.DISCONNECTED
            firebaseLevel == DataHealthLevel.ERROR || bmsLevel == DataHealthLevel.ERROR -> DataHealthLevel.ERROR
            !snap.networkAvailable || (!snap.rtdbConnected && !gatewayHealth.isOnline) -> DataHealthLevel.OFFLINE
            gwLevel == DataHealthLevel.OFFLINE || bmsLevel == DataHealthLevel.OFFLINE -> DataHealthLevel.OFFLINE
            freshnessLevel == DataHealthLevel.WARNING || gwLevel == DataHealthLevel.WARNING || bmsLevel == DataHealthLevel.WARNING -> DataHealthLevel.WARNING
            telemetry == null || bmsTsMs == null -> DataHealthLevel.UNAVAILABLE
            freshnessLevel == DataHealthLevel.LIVE && gwLevel == DataHealthLevel.LIVE && firebaseLevel == DataHealthLevel.LIVE -> DataHealthLevel.LIVE
            else -> DataHealthLevel.WARNING
        }
        val overallBadgeLabel = when (overallLevel) {
            DataHealthLevel.LIVE -> "LIVE"
            DataHealthLevel.WARNING -> "STALE"
            DataHealthLevel.OFFLINE -> "OFFLINE"
            DataHealthLevel.ERROR -> "SYNC ERROR"
            DataHealthLevel.DISCONNECTED -> "SIGNED OUT"
            DataHealthLevel.UNAVAILABLE -> "WAITING"
        }
        val overallSummary = when (overallLevel) {
            DataHealthLevel.LIVE -> "JK BMS, gateway service, and Firebase stream active"
            DataHealthLevel.WARNING -> "Connection active but telemetry or heartbeat is delayed"
            DataHealthLevel.OFFLINE -> if (!snap.networkAvailable) "Device has no active network connection" else "Gateway or JK BMS link is offline"
            DataHealthLevel.ERROR -> syncError ?: "BMS communication or Firebase sync error detected"
            DataHealthLevel.DISCONNECTED -> "Sign in with Google to monitor live telemetry health"
            DataHealthLevel.UNAVAILABLE -> if (telemetry != null && bmsTsMs == null) "Received packet missing valid timestamp" else "Waiting for first real JK BMS telemetry packet"
        }

        return LiveDataHealthAssessment(
            overallLevel = overallLevel,
            overallBadgeLabel = overallBadgeLabel,
            overallSummary = overallSummary,
            bmsConnection = bmsConnection,
            telemetryFreshness = telemetryFreshness,
            firebaseSync = firebaseSync,
            lastFirebaseUpload = lastFirebaseUpload,
            streamFrequency = streamFrequency,
            gatewayService = gatewayService,
            lastBmsCommunication = lastBmsCommunication,
            measuredFrequencyHz = effectiveHz,
            gatewayReportedHz = gwReportedHz,
            packetsReceivedSession = snap.packetsReceivedSession,
            firestoreStatus = snap.firestoreStatus,
            rtdbConnected = snap.rtdbConnected,
            networkAvailable = snap.networkAvailable,
            syncErrorDetail = syncError,
            localReceiveTimeText = localRxText
        )
    }

    fun formatTimestamp(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        fmt.timeZone = timeZone
        return fmt.format(Date(epochMs))
    }

    private fun formatSeconds(sec: Double): String =
        if (sec < 10.0) String.format(Locale.US, "%.1fs", sec) else "${sec.roundToInt()}s"
}
