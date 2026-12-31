package com.solarwatch.bmspro.sync

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * GIGAPOWERBMS — Android Firebase Usage Tracking & Optimization Controls.
 *
 * Official Cloud Firestore free-tier references (verify actual DB edition & single-DB eligibility
 * in Firebase Console; client SDKs cannot read billing/edition eligibility):
 * - Standard Edition (1 eligible DB/project): 50,000 doc reads / 20,000 doc writes / 20,000 doc deletes per day.
 * - Enterprise Edition (1 eligible DB/project): 50,000 read units (4 KiB),
 *   40,000 write units (1 KiB; deletes count toward write units — NO separate 20k delete cap),
 *   50,000 real-time update units (4 KiB/push) per day.
 * - Unverified (DEFAULT): does NOT assume 40,000 free writes until explicitly selected.
 *
 * Safety guarantees:
 * - Zero service-account keys or privileged Cloud Monitoring calls in APK.
 * - Generates ZERO Firebase reads, writes, listeners, or background polling.
 * - Never affects physical JK BMS BLE scanning, GATT connection, Room queues, or 60% alarm.
 */

enum class FirestoreQuotaProfile(
    val id: String,
    val label: String,
    val readLimit: Long?,
    val writeLimit: Long?,
    /** Null in Enterprise (deletes count in write units) and Unverified. */
    val deleteLimit: Long?,
    val deletesCountInWrites: Boolean,
    val realtimeUpdateLimit: Long?,
    val unitLabel: String,
    val note: String
) {
    UNVERIFIED(
        id = "unverified",
        label = "Unverified (do not assume free quota)",
        readLimit = null,
        writeLimit = null,
        deleteLimit = null,
        deletesCountInWrites = false,
        realtimeUpdateLimit = null,
        unitLabel = "docs (app count)",
        note = "Named databases only receive free quota if eligible as the project's single free-tier DB. Select your verified edition in Optimization to show reference caps."
    ),
    STANDARD(
        id = "standard",
        label = "Standard Edition (eligible single DB)",
        readLimit = 50_000L,
        writeLimit = 20_000L,
        deleteLimit = 20_000L,
        deletesCountInWrites = false,
        realtimeUpdateLimit = null,
        unitLabel = "docs / day",
        note = "Official Standard free tier (midnight Pacific reset): 50,000 reads, 20,000 writes, 20,000 deletes/day for one eligible DB per project."
    ),
    ENTERPRISE(
        id = "enterprise",
        label = "Enterprise Edition (eligible single DB)",
        readLimit = 50_000L,
        writeLimit = 40_000L,
        deleteLimit = null,
        deletesCountInWrites = true,
        realtimeUpdateLimit = 50_000L,
        unitLabel = "units / day (approx.)",
        note = "Official Enterprise free tier (midnight Pacific reset): 50,000 read units (4 KiB), 40,000 write units (1 KiB; deletes included), 50,000 RT update units/day."
    );

    companion object {
        fun fromId(raw: String?): FirestoreQuotaProfile =
            values().firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: UNVERIFIED
    }
}

object FirebaseQuotaReferenceCaps {
    val WARNING_LEVELS: List<Int> = listOf(50, 70, 85, 95)
    val RTDB_INTERVAL_OPTIONS_MS: List<Long> = listOf(500L, 1_000L, 2_000L, 5_000L, 10_000L)
    val FIRESTORE_MIRROR_INTERVAL_OPTIONS_MS: List<Long> = listOf(60_000L, 300_000L, 600_000L, 900_000L, 1_800_000L)
    val HISTORY_BATCH_INTERVAL_OPTIONS_MS: List<Long> = listOf(60_000L, 300_000L, 600_000L, 900_000L, 1_800_000L)
    val HISTORY_LOAD_LIMIT_OPTIONS: List<Int> = listOf(20, 40, 80, 120)
    const val HOUR_MS = 3_600_000L
    const val MAX_BUCKETS = 720 // 30 days
}

enum class UsageRange(val label: String, val windowHours: Long) {
    H24("24H", 24L),
    D7("7D", 168L),
    D30("30D", 720L)
}

enum class QuotaSeverity {
    UNAVAILABLE,
    NORMAL,
    INFO,
    WARNING,
    HIGH,
    CRITICAL
}

data class QuotaWarningResult(
    val used: Long,
    val limit: Long?,
    val percent: Double?,
    val remaining: Long?,
    val highestThresholdCrossed: Int?,
    val crossedThresholds: List<Int>,
    val severity: QuotaSeverity,
    val message: String
)

object QuotaWarningEvaluator {
    fun evaluate(
        used: Long,
        limit: Long?,
        enabledThresholds: List<Int> = FirebaseQuotaReferenceCaps.WARNING_LEVELS
    ): QuotaWarningResult {
        val safeUsed = max(0L, used)
        if (limit == null || limit <= 0L) {
            return QuotaWarningResult(
                used = safeUsed,
                limit = null,
                percent = null,
                remaining = null,
                highestThresholdCrossed = null,
                crossedThresholds = emptyList(),
                severity = QuotaSeverity.UNAVAILABLE,
                message = "Reference quota unavailable until database edition & eligibility are selected."
            )
        }

        val safeLimit = max(1L, limit)
        val pct = (safeUsed.toDouble() / safeLimit.toDouble()) * 100.0
        val remaining = max(0L, safeLimit - safeUsed)
        val sorted = enabledThresholds
            .filter { it in FirebaseQuotaReferenceCaps.WARNING_LEVELS }
            .distinct()
            .sorted()
        val crossed = sorted.filter { pct >= it.toDouble() }
        val highest = crossed.lastOrNull()

        val (severity, message) = when {
            highest == null -> QuotaSeverity.NORMAL to "Well within reference daily cap."
            highest >= 95 -> QuotaSeverity.CRITICAL to "Critical: >=95% of reference daily cap used."
            highest >= 85 -> QuotaSeverity.HIGH to "High usage: >=85% of reference daily cap used."
            highest >= 70 -> QuotaSeverity.WARNING to "Elevated usage: >=70% of reference daily cap used."
            else -> QuotaSeverity.INFO to "Halfway notice: >=50% of reference daily cap used."
        }

        return QuotaWarningResult(
            used = safeUsed,
            limit = safeLimit,
            percent = pct,
            remaining = remaining,
            highestThresholdCrossed = highest,
            crossedThresholds = crossed,
            severity = severity,
            message = message
        )
    }
}

data class FirebaseOptimizationConfig(
    val rtdbPublishIntervalMs: Long = 1_000L,
    val firestoreMirrorIntervalMs: Long = 300_000L,
    val historyBatchIntervalMs: Long = 300_000L,
    val firestoreSyncEnabled: Boolean = true,
    val historyLoadLimit: Int = 40,
    val autoUsageMonitoring: Boolean = true,
    val warningThresholds: List<Int> = FirebaseQuotaReferenceCaps.WARNING_LEVELS,
    val dedupeConfigWrites: Boolean = true,
    val dedupeTelemetryWrites: Boolean = true,
    val latestWinsLiveTelemetry: Boolean = true,
    val pruneInactiveListeners: Boolean = true,
    val referenceQuotaProfile: FirestoreQuotaProfile = FirestoreQuotaProfile.UNVERIFIED
) {
    fun normalized(): FirebaseOptimizationConfig = copy(
        rtdbPublishIntervalMs = pickNearestLong(rtdbPublishIntervalMs, FirebaseQuotaReferenceCaps.RTDB_INTERVAL_OPTIONS_MS, 1_000L),
        firestoreMirrorIntervalMs = pickNearestLong(firestoreMirrorIntervalMs, FirebaseQuotaReferenceCaps.FIRESTORE_MIRROR_INTERVAL_OPTIONS_MS, 300_000L),
        historyBatchIntervalMs = pickNearestLong(historyBatchIntervalMs, FirebaseQuotaReferenceCaps.HISTORY_BATCH_INTERVAL_OPTIONS_MS, 300_000L),
        historyLoadLimit = pickNearestInt(historyLoadLimit, FirebaseQuotaReferenceCaps.HISTORY_LOAD_LIMIT_OPTIONS, 40),
        warningThresholds = warningThresholds
            .filter { it in FirebaseQuotaReferenceCaps.WARNING_LEVELS }
            .distinct()
            .sorted()
    )

    companion object {
        private fun pickNearestLong(value: Long, options: List<Long>, fallback: Long): Long {
            if (value <= 0L) return fallback
            return options.minByOrNull { abs(it - value) } ?: fallback
        }

        private fun pickNearestInt(value: Int, options: List<Int>, fallback: Int): Int {
            if (value <= 0) return fallback
            return options.minByOrNull { abs(it - value) } ?: fallback
        }
    }
}

data class UsageBucket(
    val hourStartMs: Long,
    val fsReads: Long = 0L,
    val fsWrites: Long = 0L,
    val fsDeletes: Long = 0L,
    val fsAvoided: Long = 0L,
    val rtdbReads: Long = 0L,
    val rtdbWrites: Long = 0L,
    val rtdbCallbacks: Long = 0L,
    val rtdbBytesEst: Long = 0L,
    val authEvents: Long = 0L,
    val authErrors: Long = 0L
)

data class UsageRangeSummary(
    val range: UsageRange,
    val timeZoneId: String,
    val buckets: List<UsageBucket>,
    val totalFsReads: Long,
    val totalFsWrites: Long,
    val totalFsDeletes: Long,
    val totalFsAvoided: Long,
    val totalRtdbRequests: Long,
    val totalRtdbCallbacks: Long,
    val totalRtdbBytesEst: Long,
    val totalAuthEvents: Long,
    val totalAuthErrors: Long
)

data class FirebaseUsageSnapshot(
    val fsReads: Long = 0L,
    val fsWrites: Long = 0L,
    val fsDeletes: Long = 0L,
    val fsReadsAvoided: Long = 0L,
    val fsWritesAvoided: Long = 0L,
    val rtdbReads: Long = 0L,
    val rtdbWrites: Long = 0L,
    val rtdbCallbacks: Long = 0L,
    val rtdbBytesEstimated: Long = 0L,
    val rtdbBytesMeasured: Boolean = false,
    val authEvents: Long = 0L,
    val authErrors: Long = 0L,
    val activeFirestoreListeners: Int = 0,
    val activeRtdbListeners: Int = 0,
    val duplicateListenersPrevented: Long = 0L,
    val buckets: List<UsageBucket> = emptyList()
) {
    val estimatedReadsSaved: Long
        get() = max(0L, fsReadsAvoided) + max(0L, duplicateListenersPrevented)
    val estimatedWritesSaved: Long
        get() = max(0L, fsWritesAvoided)
}

object ConfigWriteDeduplicator {
    fun computeSignature(entries: Map<String, String>): String {
        val canonical = entries.toSortedMap().entries.joinToString("|") { "${it.key}=${it.value}" }
        var hash = 0x811c9dc5u
        for (ch in canonical) {
            hash = hash xor ch.code.toUInt()
            hash *= 0x01000193u
        }
        return "cfg_${canonical.length}_${hash.toString(16)}"
    }

    fun shouldSkip(previousSignature: String?, nextSignature: String, dedupeEnabled: Boolean): Boolean {
        if (!dedupeEnabled) return false
        if (previousSignature.isNullOrBlank()) return false
        return previousSignature == nextSignature
    }
}

/**
 * Pure JVM-safe estimator for approximate UTF-8 serialized JSON payload bytes.
 * Never depends on Android org.json stubs so it runs cleanly in host JUnit tests.
 * Excludes TLS, HTTP/WebSocket framing, and Firebase protocol overhead.
 */
object Utf8PayloadEstimator {
    private fun jsonStringBytes(raw: String): Long {
        // Account for surrounding quotes plus JSON escapes for quotes/backslashes/control chars.
        var bytes = 2L + raw.toByteArray(Charsets.UTF_8).size.toLong()
        for (ch in raw) {
            if (ch == '"' || ch == '\\' || ch == '\n' || ch == '\r' || ch == '\t' || ch.code < 0x20) {
                bytes += if (ch.code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t') 5L else 1L
            }
        }
        return bytes
    }

    private fun estimateInternal(value: Any?, depth: Int): Long {
        if (depth > 8) return 4L
        return when (value) {
            null -> 4L
            is Boolean -> if (value) 4L else 5L
            is Number -> value.toString().length.toLong()
            is String -> jsonStringBytes(value)
            is Map<*, *> -> {
                var total = 2L // {}
                var first = true
                for ((k, v) in value.entries) {
                    if (!first) total += 1L // ,
                    first = false
                    total += jsonStringBytes(k?.toString() ?: "null")
                    total += 1L // :
                    total += estimateInternal(v, depth + 1)
                }
                total
            }
            is Iterable<*> -> {
                var total = 2L // []
                var first = true
                for (item in value) {
                    if (!first) total += 1L // ,
                    first = false
                    total += estimateInternal(item, depth + 1)
                }
                total
            }
            is Array<*> -> {
                var total = 2L // []
                var first = true
                for (item in value) {
                    if (!first) total += 1L
                    first = false
                    total += estimateInternal(item, depth + 1)
                }
                total
            }
            else -> jsonStringBytes(value.toString())
        }
    }

    fun estimateBytes(value: Any?): Long? {
        return try {
            estimateInternal(value, 0).coerceAtLeast(0L)
        } catch (_: Throwable) {
            null
        }
    }
}

object RtdbPublishThrottle {
    fun shouldThrottle(lastPublishedMs: Long, nowMs: Long, intervalMs: Long): Boolean {
        if (intervalMs <= 0L || lastPublishedMs <= 0L) return false
        if (nowMs < lastPublishedMs) return false
        return (nowMs - lastPublishedMs) < intervalMs
    }
}

object TelemetryMirrorDeduplicator {
    fun computeDigest(
        socPercent: Int,
        packVoltageV: Double,
        packCurrentA: Double,
        packPowerW: Double,
        mosfetTempC: Double,
        batteryTemp1C: Double,
        batteryTemp2C: Double?,
        chargeMosfetOn: Boolean,
        dischargeMosfetOn: Boolean,
        alarmMask: Int
    ): String {
        fun fmt(v: Double?, decimals: Int): String {
            if (v == null || !v.isFinite()) return "na"
            val factor = when (decimals) {
                1 -> 10.0
                2 -> 100.0
                else -> 1.0
            }
            return (kotlin.math.round(v * factor) / factor).toString()
        }
        return listOf(
            socPercent.coerceIn(0, 100).toString(),
            fmt(packVoltageV, 2),
            fmt(packCurrentA, 2),
            fmt(packPowerW, 1),
            fmt(mosfetTempC, 1),
            fmt(batteryTemp1C, 1),
            fmt(batteryTemp2C, 1),
            if (chargeMosfetOn) "C1" else "C0",
            if (dischargeMosfetOn) "D1" else "D0",
            alarmMask.toString()
        ).joinToString("|")
    }

    fun shouldSkip(previousDigest: String?, nextDigest: String, dedupeEnabled: Boolean): Boolean {
        if (!dedupeEnabled) return false
        if (previousDigest.isNullOrBlank()) return false
        return previousDigest == nextDigest
    }
}

/**
 * Thread-safe batching accumulator for historical telemetry uploads.
 * Failed uploads remain queued — never discards unuploaded records.
 */
class HistoryUploadBatcher<T>(
    private val maxBatchSize: Int = 25
) {
    private val pending = mutableListOf<T>()
    private var lastFlushAtMs: Long = 0L

    @Synchronized
    fun enqueue(item: T) {
        pending.add(item)
    }

    @Synchronized
    fun pendingCount(): Int = pending.size

    @Synchronized
    fun shouldFlush(nowMs: Long, intervalMs: Long): Boolean {
        if (pending.isEmpty()) return false
        if (pending.size >= maxBatchSize) return true
        if (lastFlushAtMs == 0L) return nowMs >= intervalMs
        return (nowMs - lastFlushAtMs) >= max(1_000L, intervalMs)
    }

    suspend fun flush(nowMs: Long, uploader: suspend (List<T>) -> Boolean): Boolean {
        val batch: List<T>
        synchronized(this) {
            if (pending.isEmpty()) return true
            batch = pending.take(maxBatchSize)
        }
        return try {
            val ok = uploader(batch)
            if (ok) {
                synchronized(this) {
                    repeat(min(batch.size, pending.size)) { pending.removeAt(0) }
                    lastFlushAtMs = nowMs
                }
            }
            ok
        } catch (_: Throwable) {
            false
        }
    }
}

class FirebaseUsageTracker(
    private val context: Context? = null
) {
    private val prefs = context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<FirebaseOptimizationConfig> = _config.asStateFlow()

    private val bucketsByHour = ConcurrentHashMap<Long, UsageBucket>()
    private val configSignatures = ConcurrentHashMap<String, String>()

    @Volatile private var fsReads = 0L
    @Volatile private var fsWrites = 0L
    @Volatile private var fsDeletes = 0L
    @Volatile private var fsReadsAvoided = 0L
    @Volatile private var fsWritesAvoided = 0L
    @Volatile private var rtdbReads = 0L
    @Volatile private var rtdbWrites = 0L
    @Volatile private var rtdbCallbacks = 0L
    @Volatile private var rtdbBytesEstimated = 0L
    @Volatile private var rtdbBytesMeasured = false
    @Volatile private var authEvents = 0L
    @Volatile private var authErrors = 0L
    @Volatile private var activeFsListeners = 0
    @Volatile private var activeRtdbListeners = 0
    @Volatile private var duplicateListenersPrevented = 0L
    @Volatile private var lastPersistMs = 0L
    @Volatile private var bucketsDirty = false

    private val _snapshot = MutableStateFlow(FirebaseUsageSnapshot())
    val snapshot: StateFlow<FirebaseUsageSnapshot> = _snapshot.asStateFlow()

    init {
        loadBuckets()
        emitSnapshot()
    }

    fun updateConfig(transform: (FirebaseOptimizationConfig) -> FirebaseOptimizationConfig): FirebaseOptimizationConfig {
        val next = transform(_config.value).normalized()
        _config.value = next
        persistConfig(next)
        flushNow()
        return next
    }

    fun resetConfig(): FirebaseOptimizationConfig = updateConfig { FirebaseOptimizationConfig() }

    fun shouldSkipConfigUpload(key: String, signature: String): Boolean {
        val prev = configSignatures[key]
        return ConfigWriteDeduplicator.shouldSkip(prev, signature, _config.value.dedupeConfigWrites)
    }

    fun markConfigUploaded(key: String, signature: String) {
        configSignatures[key] = signature
    }

    @Synchronized
    fun recordFirestoreRead(count: Long = 1L, nowMs: Long = System.currentTimeMillis()) {
        if (!_config.value.autoUsageMonitoring) return
        val safe = max(1L, count)
        fsReads += safe
        updateBucket(nowMs) { it.copy(fsReads = it.fsReads + safe) }
        emitSnapshot()
    }

    @Synchronized
    fun recordFirestoreWrite(count: Long = 1L, nowMs: Long = System.currentTimeMillis()) {
        if (!_config.value.autoUsageMonitoring) return
        val safe = max(1L, count)
        fsWrites += safe
        updateBucket(nowMs) { it.copy(fsWrites = it.fsWrites + safe) }
        emitSnapshot()
    }

    @Synchronized
    fun recordFirestoreDelete(count: Long = 1L, nowMs: Long = System.currentTimeMillis()) {
        if (!_config.value.autoUsageMonitoring) return
        val safe = max(1L, count)
        fsDeletes += safe
        updateBucket(nowMs) { it.copy(fsDeletes = it.fsDeletes + safe) }
        emitSnapshot()
    }

    @Synchronized
    fun recordReadAvoided(count: Long = 1L, nowMs: Long = System.currentTimeMillis()) {
        if (!_config.value.autoUsageMonitoring) return
        val safe = max(1L, count)
        fsReadsAvoided += safe
        updateBucket(nowMs) { it.copy(fsAvoided = it.fsAvoided + safe) }
        emitSnapshot()
    }

    @Synchronized
    fun recordWriteAvoided(count: Long = 1L, nowMs: Long = System.currentTimeMillis()) {
        if (!_config.value.autoUsageMonitoring) return
        val safe = max(1L, count)
        fsWritesAvoided += safe
        updateBucket(nowMs) { it.copy(fsAvoided = it.fsAvoided + safe) }
        emitSnapshot()
    }

    @Synchronized
    fun recordRtdbRead(bytesEst: Long? = null, nowMs: Long = System.currentTimeMillis()) {
        if (!_config.value.autoUsageMonitoring) return
        val safeBytes = if (bytesEst != null && bytesEst >= 0L) {
            rtdbBytesMeasured = true
            rtdbBytesEstimated += bytesEst
            bytesEst
        } else 0L
        rtdbReads += 1L
        updateBucket(nowMs) { it.copy(rtdbReads = it.rtdbReads + 1L, rtdbBytesEst = it.rtdbBytesEst + safeBytes) }
        emitSnapshot()
    }

    @Synchronized
    fun recordRtdbWrite(bytesEst: Long? = null, nowMs: Long = System.currentTimeMillis()) {
        if (!_config.value.autoUsageMonitoring) return
        val safeBytes = if (bytesEst != null && bytesEst >= 0L) {
            rtdbBytesMeasured = true
            rtdbBytesEstimated += bytesEst
            bytesEst
        } else 0L
        rtdbWrites += 1L
        updateBucket(nowMs) { it.copy(rtdbWrites = it.rtdbWrites + 1L, rtdbBytesEst = it.rtdbBytesEst + safeBytes) }
        emitSnapshot()
    }

    @Synchronized
    fun recordRtdbListenerCallback(bytesEst: Long? = null, nowMs: Long = System.currentTimeMillis()) {
        if (!_config.value.autoUsageMonitoring) return
        val safeBytes = if (bytesEst != null && bytesEst >= 0L) {
            rtdbBytesMeasured = true
            rtdbBytesEstimated += bytesEst
            bytesEst
        } else 0L
        rtdbCallbacks += 1L
        updateBucket(nowMs) { it.copy(rtdbCallbacks = it.rtdbCallbacks + 1L, rtdbBytesEst = it.rtdbBytesEst + safeBytes) }
        emitSnapshot()
    }

    @Synchronized
    fun recordAuthEvent(isError: Boolean = false, nowMs: Long = System.currentTimeMillis()) {
        if (!_config.value.autoUsageMonitoring) return
        authEvents += 1L
        if (isError) authErrors += 1L
        updateBucket(nowMs, forcePersist = true) {
            it.copy(
                authEvents = it.authEvents + 1L,
                authErrors = it.authErrors + if (isError) 1L else 0L
            )
        }
        emitSnapshot()
    }

    @Synchronized
    fun setListenerCounts(firestoreCount: Int, rtdbCount: Int, duplicatesPreventedDelta: Long = 0L) {
        activeFsListeners = max(0, firestoreCount)
        activeRtdbListeners = max(0, rtdbCount)
        if (duplicatesPreventedDelta > 0L) {
            duplicateListenersPrevented += duplicatesPreventedDelta
        }
        emitSnapshot()
    }

    @Synchronized
    fun flushNow() {
        if (!bucketsDirty) return
        persistBuckets(System.currentTimeMillis(), force = true)
    }

    fun aggregate(
        range: UsageRange,
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): UsageRangeSummary {
        val windowMs = range.windowHours * FirebaseQuotaReferenceCaps.HOUR_MS
        val cutoff = nowMs - windowMs

        val grouped = sortedMapOf<Long, UsageBucket>()
        for (bucket in bucketsByHour.values) {
            if (bucket.hourStartMs < cutoff || bucket.hourStartMs > nowMs + FirebaseQuotaReferenceCaps.HOUR_MS) {
                continue
            }
            val key = if (range == UsageRange.H24) {
                (bucket.hourStartMs / FirebaseQuotaReferenceCaps.HOUR_MS) * FirebaseQuotaReferenceCaps.HOUR_MS
            } else {
                localDayStartMs(bucket.hourStartMs, timeZone)
            }
            val existing = grouped[key] ?: UsageBucket(hourStartMs = key)
            grouped[key] = existing.copy(
                fsReads = existing.fsReads + bucket.fsReads,
                fsWrites = existing.fsWrites + bucket.fsWrites,
                fsDeletes = existing.fsDeletes + bucket.fsDeletes,
                fsAvoided = existing.fsAvoided + bucket.fsAvoided,
                rtdbReads = existing.rtdbReads + bucket.rtdbReads,
                rtdbWrites = existing.rtdbWrites + bucket.rtdbWrites,
                rtdbCallbacks = existing.rtdbCallbacks + bucket.rtdbCallbacks,
                rtdbBytesEst = existing.rtdbBytesEst + bucket.rtdbBytesEst,
                authEvents = existing.authEvents + bucket.authEvents,
                authErrors = existing.authErrors + bucket.authErrors
            )
        }

        val list = grouped.values.toList()
        return UsageRangeSummary(
            range = range,
            timeZoneId = timeZone.id,
            buckets = list,
            totalFsReads = list.sumOf { it.fsReads },
            totalFsWrites = list.sumOf { it.fsWrites },
            totalFsDeletes = list.sumOf { it.fsDeletes },
            totalFsAvoided = list.sumOf { it.fsAvoided },
            totalRtdbRequests = list.sumOf { it.rtdbReads + it.rtdbWrites },
            totalRtdbCallbacks = list.sumOf { it.rtdbCallbacks },
            totalRtdbBytesEst = list.sumOf { it.rtdbBytesEst },
            totalAuthEvents = list.sumOf { it.authEvents },
            totalAuthErrors = list.sumOf { it.authErrors }
        )
    }

    private fun updateBucket(
        nowMs: Long,
        forcePersist: Boolean = false,
        mutator: (UsageBucket) -> UsageBucket
    ) {
        if (!_config.value.autoUsageMonitoring) return
        val hourStart = (nowMs / FirebaseQuotaReferenceCaps.HOUR_MS) * FirebaseQuotaReferenceCaps.HOUR_MS
        val prev = bucketsByHour[hourStart] ?: UsageBucket(hourStartMs = hourStart)
        bucketsByHour[hourStart] = mutator(prev)
        if (bucketsByHour.size > FirebaseQuotaReferenceCaps.MAX_BUCKETS) {
            val oldest = bucketsByHour.keys.minOrNull()
            if (oldest != null) bucketsByHour.remove(oldest)
        }
        bucketsDirty = true
        persistBuckets(nowMs, force = forcePersist)
    }

    private fun emitSnapshot() {
        _snapshot.value = FirebaseUsageSnapshot(
            fsReads = fsReads,
            fsWrites = fsWrites,
            fsDeletes = fsDeletes,
            fsReadsAvoided = fsReadsAvoided,
            fsWritesAvoided = fsWritesAvoided,
            rtdbReads = rtdbReads,
            rtdbWrites = rtdbWrites,
            rtdbCallbacks = rtdbCallbacks,
            rtdbBytesEstimated = rtdbBytesEstimated,
            rtdbBytesMeasured = rtdbBytesMeasured,
            authEvents = authEvents,
            authErrors = authErrors,
            activeFirestoreListeners = activeFsListeners,
            activeRtdbListeners = activeRtdbListeners,
            duplicateListenersPrevented = duplicateListenersPrevented,
            buckets = bucketsByHour.values.sortedBy { it.hourStartMs }
        )
    }

    private fun loadConfig(): FirebaseOptimizationConfig {
        val raw = prefs?.getString(KEY_OPT_CONFIG, null) ?: return FirebaseOptimizationConfig()
        return try {
            val obj = JSONObject(raw)
            val thresholdsArr = obj.optJSONArray("warningThresholds")
            val thresholds = if (thresholdsArr != null) {
                (0 until thresholdsArr.length()).map { thresholdsArr.getInt(it) }
            } else {
                FirebaseQuotaReferenceCaps.WARNING_LEVELS
            }
            FirebaseOptimizationConfig(
                rtdbPublishIntervalMs = obj.optLong("rtdbPublishIntervalMs", 1_000L),
                firestoreMirrorIntervalMs = obj.optLong("firestoreMirrorIntervalMs", 300_000L),
                historyBatchIntervalMs = obj.optLong("historyBatchIntervalMs", 300_000L),
                firestoreSyncEnabled = obj.optBoolean("firestoreSyncEnabled", true),
                historyLoadLimit = obj.optInt("historyLoadLimit", 40),
                autoUsageMonitoring = obj.optBoolean("autoUsageMonitoring", true),
                warningThresholds = thresholds,
                dedupeConfigWrites = obj.optBoolean("dedupeConfigWrites", true),
                dedupeTelemetryWrites = obj.optBoolean("dedupeTelemetryWrites", true),
                latestWinsLiveTelemetry = obj.optBoolean("latestWinsLiveTelemetry", true),
                pruneInactiveListeners = obj.optBoolean("pruneInactiveListeners", true),
                referenceQuotaProfile = FirestoreQuotaProfile.fromId(obj.optString("referenceQuotaProfile", "unverified"))
            ).normalized()
        } catch (_: Throwable) {
            FirebaseOptimizationConfig()
        }
    }

    private fun persistConfig(cfg: FirebaseOptimizationConfig) {
        val p = prefs ?: return
        try {
            val obj = JSONObject().apply {
                put("rtdbPublishIntervalMs", cfg.rtdbPublishIntervalMs)
                put("firestoreMirrorIntervalMs", cfg.firestoreMirrorIntervalMs)
                put("historyBatchIntervalMs", cfg.historyBatchIntervalMs)
                put("firestoreSyncEnabled", cfg.firestoreSyncEnabled)
                put("historyLoadLimit", cfg.historyLoadLimit)
                put("autoUsageMonitoring", cfg.autoUsageMonitoring)
                put("warningThresholds", JSONArray(cfg.warningThresholds))
                put("dedupeConfigWrites", cfg.dedupeConfigWrites)
                put("dedupeTelemetryWrites", cfg.dedupeTelemetryWrites)
                put("latestWinsLiveTelemetry", cfg.latestWinsLiveTelemetry)
                put("pruneInactiveListeners", cfg.pruneInactiveListeners)
                put("referenceQuotaProfile", cfg.referenceQuotaProfile.id)
            }
            p.edit().putString(KEY_OPT_CONFIG, obj.toString()).apply()
        } catch (_: Throwable) {
            // Do not crash live BMS flow
        }
    }

    private fun loadBuckets() {
        val raw = prefs?.getString(KEY_USAGE_BUCKETS, null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val hourStart = obj.optLong("hourStartMs", -1L)
                if (hourStart <= 0L) continue
                bucketsByHour[hourStart] = UsageBucket(
                    hourStartMs = hourStart,
                    fsReads = obj.optLong("fsReads", 0L),
                    fsWrites = obj.optLong("fsWrites", 0L),
                    fsDeletes = obj.optLong("fsDeletes", 0L),
                    fsAvoided = obj.optLong("fsAvoided", 0L),
                    rtdbReads = obj.optLong("rtdbReads", 0L),
                    rtdbWrites = obj.optLong("rtdbWrites", 0L),
                    rtdbCallbacks = obj.optLong("rtdbCallbacks", 0L),
                    rtdbBytesEst = obj.optLong("rtdbBytesEst", 0L),
                    authEvents = obj.optLong("authEvents", 0L),
                    authErrors = obj.optLong("authErrors", 0L)
                )
            }
            bucketsDirty = false
        } catch (_: Throwable) {
            // Keep empty safely
        }
    }

    private fun persistBuckets(nowMs: Long, force: Boolean = false) {
        val p = prefs ?: return
        if (!force && (nowMs - lastPersistMs) < 1_000L) return
        lastPersistMs = nowMs
        try {
            val arr = JSONArray()
            bucketsByHour.values
                .sortedBy { it.hourStartMs }
                .takeLast(FirebaseQuotaReferenceCaps.MAX_BUCKETS)
                .forEach { b ->
                    arr.put(JSONObject().apply {
                        put("hourStartMs", b.hourStartMs)
                        put("fsReads", b.fsReads)
                        put("fsWrites", b.fsWrites)
                        put("fsDeletes", b.fsDeletes)
                        put("fsAvoided", b.fsAvoided)
                        put("rtdbReads", b.rtdbReads)
                        put("rtdbWrites", b.rtdbWrites)
                        put("rtdbCallbacks", b.rtdbCallbacks)
                        put("rtdbBytesEst", b.rtdbBytesEst)
                        put("authEvents", b.authEvents)
                        put("authErrors", b.authErrors)
                    })
                }
            p.edit().putString(KEY_USAGE_BUCKETS, arr.toString()).apply()
            bucketsDirty = false
        } catch (_: Throwable) {
            // Safe no-op
        }
    }

    companion object {
        private const val PREFS_NAME = "gigapowerbms_firebase_opt_prefs"
        private const val KEY_OPT_CONFIG = "optimization_config_v1"
        private const val KEY_USAGE_BUCKETS = "usage_buckets_v1"

        fun localDayStartMs(timestampMs: Long, timeZone: TimeZone = TimeZone.getDefault()): Long {
            val cal = Calendar.getInstance(timeZone)
            cal.timeInMillis = timestampMs
            cal.set(Calendar.HOUR_OF_DAY, 0)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            return cal.timeInMillis
        }
    }
}
