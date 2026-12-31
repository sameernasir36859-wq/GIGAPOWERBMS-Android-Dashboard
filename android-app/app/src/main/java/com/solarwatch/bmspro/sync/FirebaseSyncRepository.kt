package com.solarwatch.bmspro.sync

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.solarwatch.bmspro.ble.BleConnectionState
import com.solarwatch.bmspro.ble.BleGatewayRuntime
import com.solarwatch.bmspro.ble.BleSnapshot
import com.solarwatch.bmspro.ble.NotificationStatus
import com.solarwatch.bmspro.data.TelemetryRepository
import com.solarwatch.bmspro.data.offline.DurableQueueStats
import com.solarwatch.bmspro.data.offline.OfflineRetentionPolicy
import com.solarwatch.bmspro.data.offline.OfflineTelemetryDatabase
import com.solarwatch.bmspro.data.offline.OfflineTelemetryStore
import com.solarwatch.bmspro.data.offline.RoomOfflineTelemetryStore
import com.solarwatch.bmspro.data.offline.StorageWarningPolicy
import com.solarwatch.bmspro.alarm.LowBatteryAlarmConfig
import com.solarwatch.bmspro.protocol.Jk02Protocol
import com.solarwatch.bmspro.protocol.JkDeviceInfoFrame
import com.solarwatch.bmspro.protocol.JkProtocolVersion
import com.solarwatch.bmspro.protocol.JkSettingsFrame
import com.solarwatch.bmspro.protocol.JkTelemetryFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

enum class CloudSyncState(val label: String) {
    ONLINE("ONLINE"),
    OFFLINE("OFFLINE"),
    SYNCING("SYNCING"),
    BUFFERING("BUFFERING"),
    AUTH_REQUIRED("AUTHENTICATION REQUIRED"),
    ERROR("ERROR")
}

object CloudSyncStateResolver {
    fun resolve(
        networkAvailable: Boolean,
        hasSignedInUser: Boolean,
        emailVerified: Boolean,
        bufferedCount: Int,
        isDraining: Boolean,
        hasError: Boolean
    ): CloudSyncState = when {
        !networkAvailable && bufferedCount > 0 -> CloudSyncState.BUFFERING
        !networkAvailable -> CloudSyncState.OFFLINE
        !hasSignedInUser || !emailVerified -> CloudSyncState.AUTH_REQUIRED
        isDraining -> CloudSyncState.SYNCING
        hasError -> CloudSyncState.ERROR
        bufferedCount > 0 -> CloudSyncState.SYNCING
        else -> CloudSyncState.ONLINE
    }
}

object GatewayStatusLogic {
    fun sanitizeBleState(rawState: String?): String =
        when (rawState?.trim()?.lowercase()) {
            "connected_verified", "disconnected", "scanning", "connecting", "reconnecting", "error" ->
                rawState.trim().lowercase()
            else -> "disconnected"
        }

    fun sanitizeSamplingHz(samplingHz: Double): Double =
        if (samplingHz.isFinite()) samplingHz.coerceIn(0.0, 100.0) else 0.0

    fun resolveCloudBleState(
        connectionState: BleConnectionState,
        notificationStatus: NotificationStatus,
        lastPacketMonoMs: Long?,
        mappedState: String? = null
    ): String {
        if (connectionState == BleConnectionState.CONNECTED &&
            (notificationStatus == NotificationStatus.ENABLED || lastPacketMonoMs != null)
        ) {
            return "connected_verified"
        }
        val fallback = when (connectionState) {
            BleConnectionState.CONNECTED ->
                if (notificationStatus == NotificationStatus.ENABLED || lastPacketMonoMs != null) {
                    "connected_verified"
                } else {
                    "connecting"
                }
            BleConnectionState.CONNECTING -> "connecting"
            BleConnectionState.SCANNING -> "scanning"
            BleConnectionState.DEVICE_SELECTED,
            BleConnectionState.DISCONNECTED -> "disconnected"
        }
        return if (!mappedState.isNullOrBlank()) sanitizeBleState(mappedState) else fallback
    }
}

internal data class PendingTelemetryPayload(
    val rawDeviceId: String,
    val frame: JkTelemetryFrame,
    val deviceInfo: JkDeviceInfoFrame?,
    val deviceInfoProvider: (() -> JkDeviceInfoFrame?)? = null,
    val onSuccess: ((JkTelemetryFrame) -> Unit)? = null,
    val onFailure: ((JkTelemetryFrame) -> Unit)? = null,
    val onChannelResult: ((channel: String, frame: JkTelemetryFrame, ok: Boolean) -> Unit)? = null,
    val isRetry: Boolean = false,
    val ownerUid: String? = null,
    val onChannelFailure: ((channel: String, frame: JkTelemetryFrame) -> Unit)? = null
)

internal data class BufferedTelemetryEntry(
    val rawDeviceId: String,
    val frame: JkTelemetryFrame,
    val deviceInfo: JkDeviceInfoFrame?,
    val bufferedAtWallMs: Long,
    val ownerUid: String? = null,
    val needsRtdb: Boolean = true,
    val needsFirestore: Boolean = true
)

internal data class OfflineDrainPlan(
    val rtdbEntry: BufferedTelemetryEntry?,
    val firestoreEntry: BufferedTelemetryEntry?,
    val totalBuffered: Int,
    val coalescedOlder: Int,
    val droppedWhileFull: Long,
    val droppedMismatchedOwner: Int,
    val hasBufferedStateChange: Boolean,
    val forceFirestoreDispatch: Boolean,
    val droppedUnowned: Int = 0
)

/**
 * Bounded, sequence-ordered, strictly owner-scoped offline telemetry buffer.
 *
 * Guarantees:
 * - Bounded strictly to [maxFrames] (default 60).
 * - Always kept sorted ascending by sequenceNumber per device so the newest frame is last().
 * - Never allows an older interrupted frame to overwrite a newer reading in telemetry/latest.
 * - Tracks per-channel flags (needsRtdb / needsFirestore) so interrupted single-channel writes
 *   are preserved without redundant writes on the channel that already succeeded.
 * - Preserves critical state-change detection across buffer evictions for Firestore recovery.
 * - Enforces strict non-null ownerUid isolation: unowned (null/blank) telemetry is rejected and
 *   never uploaded under an arbitrary subsequently signed-in account.
 */
internal class OfflineTelemetryBuffer(
    private val maxFrames: Int = FirebaseSyncRepository.MAX_OFFLINE_BUFFER_FRAMES
) {
    data class BufferStats(
        val size: Int,
        val droppedTotal: Long,
        val inserted: Boolean,
        val rejectedUnownedTotal: Long = 0L,
        val rejectedOwnerConflictTotal: Long = 0L
    )

    private val lock = Any()
    private val entries = ArrayDeque<BufferedTelemetryEntry>(maxFrames.coerceAtLeast(1))
    private var dropCount: Long = 0L
    private var unownedRejectedCount: Long = 0L
    private var ownerConflictRejectedCount: Long = 0L
    private var preservedStateChangeFlag: Boolean = false
    private var preservedStateChangeDeviceId: String? = null
    private var preservedStateChangeOwnerUid: String? = null

    fun size(): Int = synchronized(lock) { entries.size }

    fun isEmpty(): Boolean = synchronized(lock) { entries.isEmpty() && !preservedStateChangeFlag }

    fun snapshotEntries(): List<BufferedTelemetryEntry> = synchronized(lock) { entries.toList() }

    fun rejectedUnownedCount(): Long = synchronized(lock) { unownedRejectedCount }

    fun rejectedOwnerConflictCount(): Long = synchronized(lock) { ownerConflictRejectedCount }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            dropCount = 0L
            preservedStateChangeFlag = false
            preservedStateChangeDeviceId = null
            preservedStateChangeOwnerUid = null
        }
    }

    /**
     * Retains ONLY entries whose ownerUid strictly matches non-blank [verifiedUid].
     * Drops both mismatched UIDs and any unowned (null/blank) entries.
     */
    fun clearForDifferentOwner(verifiedUid: String): Int = synchronized(lock) {
        val targetUid = verifiedUid.trim()
        val before = entries.size
        if (targetUid.isEmpty()) {
            entries.clear()
            preservedStateChangeFlag = false
            preservedStateChangeDeviceId = null
            preservedStateChangeOwnerUid = null
            return before
        }
        if (before > 0) {
            val retained = entries.filter { !it.ownerUid.isNullOrBlank() && it.ownerUid == targetUid }
            entries.clear()
            retained.forEach { entries.addLast(it) }
        }
        if (preservedStateChangeOwnerUid != targetUid) {
            preservedStateChangeFlag = false
            preservedStateChangeDeviceId = null
            preservedStateChangeOwnerUid = null
        }
        before - entries.size
    }

    private fun hasStateChangeBetween(a: JkTelemetryFrame, b: JkTelemetryFrame): Boolean =
        a.alarmMask != b.alarmMask ||
            a.chargeMosfetOn != b.chargeMosfetOn ||
            a.dischargeMosfetOn != b.dischargeMosfetOn ||
            a.balancerEnabled != b.balancerEnabled ||
            a.heatingActive != b.heatingActive ||
            a.chargerPlugged != b.chargerPlugged

    private fun hasBufferedStateChange(
        older: List<BufferedTelemetryEntry>,
        latest: BufferedTelemetryEntry
    ): Boolean {
        if (older.isEmpty()) return false
        val refFrame = older.first().frame
        return older.any { hasStateChangeBetween(refFrame, it.frame) } ||
            hasStateChangeBetween(refFrame, latest.frame)
    }

    private fun markPreservedStateChangeLocked(deviceId: String, ownerUid: String) {
        preservedStateChangeFlag = true
        preservedStateChangeDeviceId = deviceId
        preservedStateChangeOwnerUid = ownerUid
    }

    fun buffer(
        rawDeviceId: String,
        frame: JkTelemetryFrame,
        deviceInfo: JkDeviceInfoFrame?,
        ownerUid: String? = null,
        bufferedAtWallMs: Long = System.currentTimeMillis(),
        needsRtdb: Boolean = true,
        needsFirestore: Boolean = true
    ): BufferStats = synchronized(lock) {
        if (!needsRtdb && !needsFirestore) {
            return BufferStats(entries.size, dropCount, inserted = false, unownedRejectedCount, ownerConflictRejectedCount)
        }

        val normalizedOwner = ownerUid?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedOwner == null) {
            unownedRejectedCount += 1L
            return BufferStats(entries.size, dropCount, inserted = false, unownedRejectedCount, ownerConflictRejectedCount)
        }

        val last = entries.lastOrNull()
        if (last != null && last.rawDeviceId != rawDeviceId) {
            entries.clear()
            dropCount = 0L
            preservedStateChangeFlag = false
            preservedStateChangeDeviceId = null
            preservedStateChangeOwnerUid = null
        }

        // Deduplicate and merge channel flags ONLY when ownerUid matches strictly.
        if (frame.sequenceNumber > 0L) {
            val existingIdx = entries.indexOfFirst {
                it.rawDeviceId == rawDeviceId && it.frame.sequenceNumber == frame.sequenceNumber
            }
            if (existingIdx >= 0) {
                val existing = entries[existingIdx]
                if (existing.ownerUid != normalizedOwner) {
                    ownerConflictRejectedCount += 1L
                    return BufferStats(entries.size, dropCount, inserted = false, unownedRejectedCount, ownerConflictRejectedCount)
                }
                entries[existingIdx] = existing.copy(
                    deviceInfo = existing.deviceInfo ?: deviceInfo,
                    needsRtdb = existing.needsRtdb || needsRtdb,
                    needsFirestore = existing.needsFirestore || needsFirestore
                )
                return BufferStats(entries.size, dropCount, inserted = false, unownedRejectedCount, ownerConflictRejectedCount)
            }
        }

        val entry = BufferedTelemetryEntry(
            rawDeviceId = rawDeviceId,
            frame = frame,
            deviceInfo = deviceInfo,
            bufferedAtWallMs = bufferedAtWallMs,
            ownerUid = normalizedOwner,
            needsRtdb = needsRtdb,
            needsFirestore = needsFirestore
        )

        val currentTail = entries.lastOrNull()
        val isOlderThanTail = currentTail != null &&
            frame.sequenceNumber > 0L &&
            currentTail.frame.sequenceNumber > 0L &&
            frame.sequenceNumber < currentTail.frame.sequenceNumber

        if (isOlderThanTail) {
            if (entries.size >= maxFrames) {
                // Buffer already holds maxFrames newer readings: never evict a newer frame.
                dropCount += 1L
                val head = entries.first()
                if (needsFirestore || hasStateChangeBetween(frame, head.frame)) {
                    markPreservedStateChangeLocked(rawDeviceId, normalizedOwner)
                }
                return BufferStats(entries.size, dropCount, inserted = false, unownedRejectedCount, ownerConflictRejectedCount)
            }
            // Insert older interrupted frame in ascending sequence order so last() stays newest.
            val insertIdx = entries.indexOfFirst {
                it.frame.sequenceNumber > 0L && it.frame.sequenceNumber > frame.sequenceNumber
            }
            if (insertIdx >= 0) {
                val list = entries.toMutableList()
                list.add(insertIdx, entry)
                entries.clear()
                list.forEach { entries.addLast(it) }
            } else {
                entries.addLast(entry)
            }
            return BufferStats(entries.size, dropCount, inserted = true, unownedRejectedCount, ownerConflictRejectedCount)
        }

        while (entries.size >= maxFrames) {
            val evicted = entries.removeFirst()
            dropCount += 1L
            val nextHead = entries.firstOrNull()
            val evictedOwner = evicted.ownerUid?.takeIf { it.isNotBlank() }
            if (evictedOwner != null) {
                if (nextHead != null && hasStateChangeBetween(evicted.frame, nextHead.frame)) {
                    markPreservedStateChangeLocked(rawDeviceId, evictedOwner)
                } else if (evicted.needsFirestore && !evicted.needsRtdb) {
                    markPreservedStateChangeLocked(rawDeviceId, evictedOwner)
                }
            }
        }
        entries.addLast(entry)
        BufferStats(entries.size, dropCount, inserted = true, unownedRejectedCount, ownerConflictRejectedCount)
    }

    /**
     * Drains buffered telemetry strictly for an authenticated, email-verified [verifiedUid].
     * Unowned (null/blank) entries and mismatched-UID entries are strictly excluded and never
     * uploaded under [verifiedUid].
     */
    fun drainForVerifiedOwner(
        verifiedUid: String,
        shouldDispatchFirestore: (rawDeviceId: String, latestFrame: JkTelemetryFrame) -> Boolean
    ): OfflineDrainPlan? = synchronized(lock) {
        val targetUid = verifiedUid.trim()
        if (targetUid.isEmpty()) {
            return null
        }
        if (entries.isEmpty() && !preservedStateChangeFlag) {
            return null
        }

        val allEntries = entries.toList()
        val droppedCount = dropCount
        val hadPreservedFlag = preservedStateChangeFlag && preservedStateChangeOwnerUid == targetUid
        val preservedDevice = preservedStateChangeDeviceId

        entries.clear()
        dropCount = 0L
        preservedStateChangeFlag = false
        preservedStateChangeDeviceId = null
        preservedStateChangeOwnerUid = null

        val unownedCount = allEntries.count { it.ownerUid.isNullOrBlank() }
        val eligible = allEntries.filter { !it.ownerUid.isNullOrBlank() && it.ownerUid == targetUid }
        val mismatchedCount = allEntries.size - eligible.size - unownedCount

        if (eligible.isEmpty()) {
            return OfflineDrainPlan(
                rtdbEntry = null,
                firestoreEntry = null,
                totalBuffered = 0,
                coalescedOlder = 0,
                droppedWhileFull = droppedCount,
                droppedMismatchedOwner = mismatchedCount,
                hasBufferedStateChange = false,
                forceFirestoreDispatch = false,
                droppedUnowned = unownedCount
            )
        }

        val latest = eligible.last()
        val older = if (eligible.size > 1) eligible.dropLast(1) else emptyList()
        val anyNeedsRtdb = eligible.any { it.needsRtdb }
        val anyNeedsFs = eligible.any { it.needsFirestore }
        val hasInterruptedFsOnly = eligible.any { it.needsFirestore && !it.needsRtdb }
        val stateChanged = (hadPreservedFlag && (preservedDevice == null || preservedDevice == latest.rawDeviceId)) ||
            hasBufferedStateChange(older, latest)

        val rtdbTarget = if (anyNeedsRtdb) latest else null
        val forceFs = if (anyNeedsFs) {
            stateChanged || hasInterruptedFsOnly || shouldDispatchFirestore(latest.rawDeviceId, latest.frame)
        } else {
            false
        }
        val fsTarget = if (forceFs) latest else null

        OfflineDrainPlan(
            rtdbEntry = rtdbTarget,
            firestoreEntry = fsTarget,
            totalBuffered = eligible.size,
            coalescedOlder = older.size,
            droppedWhileFull = droppedCount,
            droppedMismatchedOwner = mismatchedCount,
            hasBufferedStateChange = stateChanged,
            forceFirestoreDispatch = forceFs,
            droppedUnowned = unownedCount
        )
    }
}

internal class TelemetryChannelWorker(
    private val scope: CoroutineScope,
    private val channelName: String,
    private val maxRetries: Int,
    private val baseRetryDelayMs: Long,
    private val maxRetryDelayMs: Long,
    private val fastFailureCooldownMs: Long,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val isNetworkAvailable: () -> Boolean = { true },
    private val pushAction: suspend (rawDeviceId: String, frame: JkTelemetryFrame, deviceInfo: JkDeviceInfoFrame?) -> Boolean
) {
    private val lock = Any()
    private var pending: PendingTelemetryPayload? = null
    private var activeInFlightPayload: PendingTelemetryPayload? = null
    private var activeJob: Job? = null
    private var workerRunning: Boolean = false
    private var workerToken: Long = 0L
    private var latestAcceptedDeviceId: String? = null
    private var latestAcceptedSeq: Long = Long.MIN_VALUE
    private var activeInFlightSeq: Long = Long.MIN_VALUE
    private var lastSucceededDeviceId: String? = null
    private var lastSucceededSeq: Long = Long.MIN_VALUE

    fun enqueue(payload: PendingTelemetryPayload) {
        synchronized(lock) {
            val sameDevice = latestAcceptedDeviceId == payload.rawDeviceId
            val sameSucceededDevice = lastSucceededDeviceId == payload.rawDeviceId
            if (payload.isRetry) {
                // Never allow a delayed/keep-alive retry to overwrite a newer pending, active, or succeeded frame.
                if (pending != null) return
                if (sameDevice && (payload.frame.sequenceNumber < latestAcceptedSeq || payload.frame.sequenceNumber < activeInFlightSeq)) {
                    return
                }
                if (sameSucceededDevice && payload.frame.sequenceNumber > 0L && payload.frame.sequenceNumber <= lastSucceededSeq) {
                    return
                }
            } else if (sameDevice && payload.frame.sequenceNumber > 0L && payload.frame.sequenceNumber < latestAcceptedSeq) {
                return
            }

            if (!sameDevice) {
                latestAcceptedDeviceId = payload.rawDeviceId
                latestAcceptedSeq = payload.frame.sequenceNumber
                activeInFlightSeq = Long.MIN_VALUE
            } else if (payload.frame.sequenceNumber > latestAcceptedSeq) {
                latestAcceptedSeq = payload.frame.sequenceNumber
            }

            pending = payload
            if (!workerRunning) {
                workerRunning = true
                val token = ++workerToken
                activeJob = scope.launch {
                    runLoop(token)
                }
            }
        }
    }

    /**
     * Pauses this worker for offline/verification-pending conditions without discarding unuploaded
     * telemetry. Returns any in-flight (not yet succeeded) and pending payloads sorted ascending
     * by sequenceNumber so the caller can preserve them safely in the bounded offline buffer.
     */
    fun pauseAndDrainInterrupted(): List<PendingTelemetryPayload> {
        val captured = mutableListOf<PendingTelemetryPayload>()
        val jobToCancel = synchronized(lock) {
            val inFlight = activeInFlightPayload
            val queued = pending
            if (inFlight != null) {
                val alreadySucceeded = lastSucceededDeviceId == inFlight.rawDeviceId &&
                    inFlight.frame.sequenceNumber > 0L &&
                    inFlight.frame.sequenceNumber <= lastSucceededSeq
                if (!alreadySucceeded) {
                    captured.add(inFlight)
                }
            }
            if (queued != null) {
                val alreadySucceeded = lastSucceededDeviceId == queued.rawDeviceId &&
                    queued.frame.sequenceNumber > 0L &&
                    queued.frame.sequenceNumber <= lastSucceededSeq
                if (!alreadySucceeded) {
                    captured.add(queued)
                }
            }
            pending = null
            activeInFlightPayload = null
            activeInFlightSeq = Long.MIN_VALUE
            workerRunning = false
            ++workerToken
            val job = activeJob
            activeJob = null
            job
        }
        jobToCancel?.cancel()

        if (captured.size <= 1) return captured
        val deduped = linkedMapOf<Pair<String, Long>, PendingTelemetryPayload>()
        for (p in captured) {
            deduped[p.rawDeviceId to p.frame.sequenceNumber] = p
        }
        return deduped.values.sortedBy { it.frame.sequenceNumber }
    }

    /**
     * Full destructive cancel used for sign-out, account switch, or service shutdown.
     * Clears all pending, in-flight, and sequence history so no previous-account state leaks.
     */
    fun cancel() {
        val jobToCancel = synchronized(lock) {
            pending = null
            activeInFlightPayload = null
            workerRunning = false
            ++workerToken
            latestAcceptedDeviceId = null
            latestAcceptedSeq = Long.MIN_VALUE
            activeInFlightSeq = Long.MIN_VALUE
            lastSucceededDeviceId = null
            lastSucceededSeq = Long.MIN_VALUE
            val job = activeJob
            activeJob = null
            job
        }
        jobToCancel?.cancel()
    }

    private fun retryDelayMs(failedAttemptIndex: Int): Long =
        (baseRetryDelayMs * (failedAttemptIndex + 1)).coerceAtMost(maxRetryDelayMs)

    private suspend fun runLoop(token: Long) {
        var stoppedByCancellation = false
        try {
            var retryItem: PendingTelemetryPayload? = null
            var retryAttempt = 0
            while (currentCoroutineContext().isActive) {
                val item = synchronized(lock) {
                    if (workerToken != token) {
                        null
                    } else {
                        val newer = pending
                        if (newer != null) {
                            pending = null
                            retryItem = null
                            retryAttempt = 0
                            activeInFlightPayload = newer
                            activeInFlightSeq = newer.frame.sequenceNumber
                            newer
                        } else if (retryItem != null) {
                            activeInFlightPayload = retryItem
                            activeInFlightSeq = retryItem!!.frame.sequenceNumber
                            retryItem!!
                        } else {
                            workerRunning = false
                            activeJob = null
                            activeInFlightPayload = null
                            activeInFlightSeq = Long.MIN_VALUE
                            null
                        }
                    }
                } ?: break

                val resolvedInfo = item.deviceInfoProvider?.invoke() ?: item.deviceInfo
                val attemptStartMs = nowMs()
                val ok = try {
                    pushAction(item.rawDeviceId, item.frame, resolvedInfo)
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    runCatching {
                        Log.e("FirebaseSyncRepo", "[$channelName] Unexpected telemetry worker error: ${t.message}", t)
                    }
                    false
                }

                if (ok) {
                    val stillCurrent = synchronized(lock) {
                        if (workerToken != token) {
                            false
                        } else {
                            activeInFlightPayload = null
                            activeInFlightSeq = Long.MIN_VALUE
                            if (lastSucceededDeviceId != item.rawDeviceId || item.frame.sequenceNumber > lastSucceededSeq) {
                                lastSucceededDeviceId = item.rawDeviceId
                                lastSucceededSeq = item.frame.sequenceNumber
                            }
                            true
                        }
                    }
                    if (!stillCurrent) break
                    retryItem = null
                    retryAttempt = 0
                    item.onSuccess?.invoke(item.frame)
                    item.onChannelResult?.invoke(channelName, item.frame, true)
                    continue
                }

                val elapsedMs = (nowMs() - attemptStartMs).coerceAtLeast(0L)
                val (stillCurrent, hasNewerQueued) = synchronized(lock) {
                    if (workerToken != token) {
                        false to false
                    } else {
                        true to (pending != null)
                    }
                }
                if (!stillCurrent) break

                if (hasNewerQueued) {
                    // Latest-wins: drop failed stale frame so the newly arrived BLE frame runs next.
                    synchronized(lock) {
                        if (workerToken == token) {
                            activeInFlightPayload = null
                            activeInFlightSeq = Long.MIN_VALUE
                        }
                    }
                    retryItem = null
                    retryAttempt = 0
                    if (elapsedMs < fastFailureCooldownMs) {
                        delay(fastFailureCooldownMs)
                    }
                    continue
                }

                if (!isNetworkAvailable()) {
                    val shouldNotify = synchronized(lock) {
                        if (workerToken != token) {
                            false
                        } else {
                            activeInFlightPayload = null
                            activeInFlightSeq = Long.MIN_VALUE
                            true
                        }
                    }
                    if (!shouldNotify) break
                    retryItem = null
                    retryAttempt = 0
                    item.onChannelFailure?.invoke(channelName, item.frame)
                    item.onFailure?.invoke(item.frame)
                    item.onChannelResult?.invoke(channelName, item.frame, false)
                    continue
                }

                if (retryAttempt < maxRetries) {
                    // Keep activeInFlightPayload set during retry backoff so pauseAndDrainInterrupted() preserves it.
                    retryItem = item
                    val waitMs = retryDelayMs(retryAttempt)
                    retryAttempt += 1
                    delay(waitMs)
                } else {
                    val shouldNotify = synchronized(lock) {
                        if (workerToken != token) {
                            false
                        } else {
                            activeInFlightPayload = null
                            activeInFlightSeq = Long.MIN_VALUE
                            true
                        }
                    }
                    if (!shouldNotify) break
                    retryItem = null
                    retryAttempt = 0
                    item.onChannelFailure?.invoke(channelName, item.frame)
                    item.onFailure?.invoke(item.frame)
                    item.onChannelResult?.invoke(channelName, item.frame, false)
                }
            }
        } catch (c: CancellationException) {
            stoppedByCancellation = true
            throw c
        } finally {
            synchronized(lock) {
                if (workerToken == token) {
                    workerRunning = false
                    activeJob = null
                    if (!stoppedByCancellation && scope.coroutineContext.isActive && pending != null) {
                        workerRunning = true
                        val nextToken = ++workerToken
                        activeJob = scope.launch {
                            runLoop(nextToken)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Unthrottled, event-driven Cloud Firestore + Firebase Realtime Database synchronization.
 *
 * Uses non-blocking latest-wins coalescing so BLE frame collection never stalls behind slow networks:
 * - Pushes every valid telemetry frame immediately if idle.
 * - If a network write is already in flight, retains only the newest reading and dispatches it the
 *   microsecond the active write finishes (zero fixed intervals, zero artificial timers).
 * - Bounds every Firebase RTDB / Firestore network call with a 6-second timeout and controlled
 *   single-slot retry so stalled networks never freeze telemetry updates or flood uploads.
 * - Mirrors telemetry, configuration settings & commands concurrently to Firestore (named DB) and RTDB.
 *
 * Firebase Project ID: gen-lang-client-0588372091
 * Named Firestore DB: ai-studio-solarwatchbmspro-758a013b-10e9-4f0e-9361-a3234f18a38a
 */
class FirebaseSyncRepository {
    companion object {
        private const val TAG = "FirebaseSyncRepo"
        const val PROJECT_ID = "gen-lang-client-0588372091"
        const val FIRESTORE_DATABASE_ID = "ai-studio-solarwatchbmspro-758a013b-10e9-4f0e-9361-a3234f18a38a"
        const val RTDB_URL = "https://gen-lang-client-0588372091-default-rtdb.asia-southeast1.firebasedatabase.app"

        const val WRITE_TIMEOUT_MS = 6_000L
        const val FIRESTORE_TELEMETRY_INTERVAL_MS = 15_000L
        const val FIRESTORE_MIRROR_TELEMETRY_INTERVAL_MS = 300_000L
        const val MAX_OFFLINE_BUFFER_FRAMES = 60
        const val MAX_TELEMETRY_RETRIES = 2
        const val RETRY_BASE_DELAY_MS = 1_500L
        const val RETRY_MAX_DELAY_MS = 3_000L
        const val FAST_FAILURE_COOLDOWN_MS = 500L
        const val DEFAULT_COMMAND_TTL_MS = 90_000L
        const val GATEWAY_HEARTBEAT_INTERVAL_MS = 15_000L
        const val FIRESTORE_HEARTBEAT_INTERVAL_MS = 300_000L
        const val FIRESTORE_QUOTA_COOLDOWN_MS = 600_000L
        const val AUTO_TOKEN_REFRESH_COOLDOWN_MS = 30_000L

        private const val CHANNEL_AUTH = "auth"
        private const val CHANNEL_NETWORK = "network"
        private const val CHANNEL_RTDB = "rtdb"
        private const val CHANNEL_FIRESTORE = "firestore"
        private const val CHANNEL_COMMANDS_FIRESTORE = "commands_firestore"
        private const val CHANNEL_COMMANDS_RTDB = "commands_rtdb"
        private val TERMINAL_COMMAND_STATUSES = setOf(
            "verified_readback",
            "rejected",
            "failed_offline",
            "expired"
        )
    }

    data class CommandMarkSentResult(
        val firestoreOk: Boolean,
        val rtdbOk: Boolean,
        val rtdbMissing: Boolean = false,
        val alreadyTerminal: Boolean = false,
        val terminalStatus: String? = null
    )

    private val syncExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        logError(
            "Uncaught coroutine error in FirebaseSyncRepo (BLE unaffected): " +
                (throwable.message ?: throwable::class.java.simpleName),
            throwable
        )
    }

    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + syncExceptionHandler)

    private fun isFirebaseReady(): Boolean =
        runCatching { FirebaseApp.getApps(FirebaseApp.getInstance().applicationContext).isNotEmpty() }
            .getOrDefault(false)

    private val auth: FirebaseAuth?
        get() = runCatching { FirebaseAuth.getInstance() }.getOrNull()

    private val db: FirebaseFirestore?
        get() = runCatching {
            FirebaseFirestore.getInstance(FirebaseApp.getInstance(), FIRESTORE_DATABASE_ID)
        }.getOrNull()

    private val rtdb: FirebaseDatabase?
        get() = runCatching {
            val app = FirebaseApp.getInstance()
            val dbUrl = app.options.databaseUrl?.takeIf { it.isNotBlank() } ?: RTDB_URL
            FirebaseDatabase.getInstance(app, dbUrl)
        }.getOrNull()

    private val authStateLock = Any()
    private var attachedAuthInstance: FirebaseAuth? = null
    private var attachedAuthListener: FirebaseAuth.AuthStateListener? = null
    private var attachedIdTokenListener: FirebaseAuth.IdTokenListener? = null
    @Volatile
    private var lastObservedAuthUid: String? = null
    @Volatile
    private var lastObservedVerified: Boolean = false
    @Volatile
    private var authCacheGeneration: Long = 0L
    private val _authStateVersion = MutableStateFlow(0L)
    val authStateVersion: StateFlow<Long> = _authStateVersion

    private val fsRegMutex = Mutex()
    private val rtdbRegMutex = Mutex()
    private val statusSyncMutex = Mutex()
    private var fsCacheUid: String? = null
    private var rtdbCacheUid: String? = null
    private var lastFsRegisteredKey: String? = null
    private var lastRtdbRegisteredKey: String? = null
    private var lastFsDevicePrefix: String? = null
    private var lastRtdbDevicePrefix: String? = null
    private val rtdbTelemetryRegisteredPrefixes = mutableSetOf<String>()
    private val rtdbOwnerWrittenPrefixes = mutableSetOf<String>()
    private val rtdbRegisteredDeviceNames = mutableMapOf<String, String>()
    private val fsShellRegisteredKeys = mutableSetOf<String>()
    private val rtdbShellRegisteredKeys = mutableSetOf<String>()
    private val latestDeviceInfoByDevice = ConcurrentHashMap<String, JkDeviceInfoFrame>()

    private data class FsTelemetrySignature(
        val deviceId: String,
        val alarmMask: Int,
        val chargeMosfetOn: Boolean,
        val dischargeMosfetOn: Boolean,
        val balancerEnabled: Boolean,
        val heatingActive: Boolean,
        val chargerPlugged: Boolean?,
        val socPercent: Int
    )

    private val fsThrottleLock = Any()
    private var lastFsThrottleKeyPrefix: String? = null
    private var lastFsAttemptMonoMs: Long = 0L
    private var lastFsAttemptSig: FsTelemetrySignature? = null
    private var lastFsTelemetryDigest: String? = null
    @Volatile
    private var lastRtdbPublishMonoMs: Long = 0L
    @Volatile
    private var firestoreQuotaCooldownUntilMonoMs: Long = 0L

    private fun isFirestoreQuotaError(message: String?): Boolean {
        if (message.isNullOrBlank()) return false
        val upper = message.uppercase()
        return upper.contains("RESOURCE_EXHAUSTED") ||
            upper.contains("QUOTA EXCEEDED") ||
            upper.contains("DAILY QUOTA")
    }

    private fun isFirestoreInQuotaCooldown(): Boolean =
        SystemClock.elapsedRealtime() < firestoreQuotaCooldownUntilMonoMs

    private fun recordFirestoreQuotaExhaustion(reason: String) {
        firestoreQuotaCooldownUntilMonoMs = SystemClock.elapsedRealtime() + FIRESTORE_QUOTA_COOLDOWN_MS
        logWarn("Entering Android Firestore quota cooldown for ${FIRESTORE_QUOTA_COOLDOWN_MS / 1000L}s (RTDB & Room unaffected): $reason")
    }

    private data class PendingStatusSync(
        val rawDeviceId: String,
        val bleState: String,
        val gatewayOnline: Boolean,
        val samplingHz: Double,
        val deviceName: String?,
        val ownerUid: String? = null
    )

    private data class PendingConfigSync(
        val rawDeviceId: String,
        val settings: JkSettingsFrame,
        val deviceInfo: JkDeviceInfoFrame?,
        val batteryTypeCode: Int?,
        val ownerUid: String? = null
    )

    @Volatile
    private var networkAvailable: Boolean = BleGatewayRuntime.isNetworkAvailable()
    private var networkMonitor: NetworkConnectivityMonitor? = null
    @Volatile
    private var offlineStore: OfflineTelemetryStore? = null
    @Volatile
    private var durableDrainer: DurableQueueDrainer? = null
    @Volatile
    private var freeStorageBytesProvider: () -> Long? = { null }
    private val statsRefreshCounter = AtomicInteger(0)
    private val retentionPruneCounter = AtomicInteger(0)
    private val offlineBufferLock = Any()
    private val offlineBuffer = OfflineTelemetryBuffer(MAX_OFFLINE_BUFFER_FRAMES)
    private val offlineDrainLock = Any()
    private var offlineDrainJob: Job? = null
    private var offlineDrainRetryJob: Job? = null
    private var offlineDrainRerunRequested: Boolean = false
    @Volatile
    private var isDrainingOfflineQueue: Boolean = false
    private var pendingGatewayStatus: PendingStatusSync? = null
    private var pendingConfigSync: PendingConfigSync? = null

    private val _cloudSyncState = MutableStateFlow(CloudSyncState.OFFLINE)
    val cloudSyncState: StateFlow<CloudSyncState> = _cloudSyncState

    private val _drainStatusMessage = MutableStateFlow("Live-only sync — local retention (no historical replay)")
    val drainStatusMessage: StateFlow<String> = _drainStatusMessage

    private val _offlineCacheCount = MutableStateFlow(0)
    val offlineCacheCount: StateFlow<Int> = _offlineCacheCount

    private val _queueStats = MutableStateFlow(DurableQueueStats())
    val queueStats: StateFlow<DurableQueueStats> = _queueStats

    private val _storageWarning = MutableStateFlow<String?>(null)
    val storageWarning: StateFlow<String?> = _storageWarning

    val usageTracker: FirebaseUsageTracker by lazy {
        FirebaseUsageTracker(runCatching { FirebaseApp.getInstance().applicationContext }.getOrNull())
    }

    private val _lastSyncedWallMs = MutableStateFlow<Long?>(null)
    val lastSyncedWallMs: StateFlow<Long?> = _lastSyncedWallMs

    private val streamBindLock = Any()
    private var streamBindJob: Job? = null
    private var maintenanceJob: Job? = null
    @Volatile
    private var activeBoundDeviceId: String = ""
    @Volatile
    private var subscribedBoundCommandKey: String? = null
    @Volatile
    private var latestBoundSnapshot: BleSnapshot = BleSnapshot()
    @Volatile
    private var latestBoundConnectionSnapshotFlow: StateFlow<BleSnapshot>? = null
    @Volatile
    private var latestBoundBleStateMapper: (BleConnectionState) -> String = { it.name.lowercase() }
    @Volatile
    private var latestBoundTelemetryRepo: TelemetryRepository? = null

    private var firestoreCommandListener: ListenerRegistration? = null
    private var rtdbCommandListener: ChildEventListener? = null
    private var rtdbCommandPath: String? = null
    private var registeredCommandRawDeviceId: String? = null
    private var registeredCommandCallback: ((commandId: String, paramId: String, requestedValue: String, expiresAtMs: Long?) -> Unit)? = null
    @Volatile
    private var attachedCommandUid: String? = null
    @Volatile
    private var attachedCommandDeviceId: String? = null
    private var rtdbServerOffsetListener: ValueEventListener? = null
    @Volatile
    private var rtdbServerTimeOffsetMs: Long = 0L
    @Volatile
    private var rtdbOffsetInitialized: Boolean = false
    private var rtdbAlarmConfigListener: ValueEventListener? = null
    private var rtdbAlarmConfigPath: String? = null
    private val seenCommands = Collections.synchronizedSet(mutableSetOf<String>())
    private val commandExpiresAtMs = ConcurrentHashMap<String, Long>()

    @Volatile
    private var lastUploadLatencyMs: Long? = null
    @Volatile
    private var lastRtdbUploadLatencyMs: Long? = null
    @Volatile
    private var lastFirestoreUploadLatencyMs: Long? = null
    @Volatile
    private var lastPublishedWallMs: Long? = null
    @Volatile
    private var lastHeartbeatRtdbWallMs: Long? = null
    @Volatile
    private var lastHeartbeatFsWallMs: Long? = null
    @Volatile
    private var lastGatewayStatusSyncedMonoMs: Long = 0L
    @Volatile
    private var lastFsStatusSyncedMonoMs: Long = 0L
    @Volatile
    private var lastRtdbStatusSyncedMonoMs: Long = 0L
    @Volatile
    private var lastRtdbSyncedBleState: String? = null
    @Volatile
    private var lastRtdbSyncedGatewayOnline: Boolean? = null
    @Volatile
    private var lastTelemetrySelfHealAttemptMonoMs: Long = 0L
    @Volatile
    private var lastAutoTokenRefreshMonoMs: Long = 0L
    @Volatile
    private var needsAuthRecoveryRefresh: Boolean = false

    private fun currentLiveBleSnapshot(): BleSnapshot =
        latestBoundConnectionSnapshotFlow?.value ?: latestBoundSnapshot

    private fun resolveCloudBleState(snap: BleSnapshot): String =
        GatewayStatusLogic.resolveCloudBleState(
            connectionState = snap.connectionState,
            notificationStatus = snap.notificationStatus,
            lastPacketMonoMs = snap.lastPacketMonoMs,
            mappedState = latestBoundBleStateMapper(snap.connectionState)
        )

    init {
        ensureAuthStateListener()
        updateCloudSyncState()
    }

    private fun hasRealTargetDevice(snap: BleSnapshot): Boolean {
        val candidate = snap.selectedDeviceAddress?.trim()?.takeIf { it.isNotEmpty() }
            ?: activeBoundDeviceId.trim()
        return !isPlaceholderOrDemoDeviceId(candidate)
    }

    private suspend fun attemptAutoAuthRecoveryIfNeeded(
        reason: String,
        force: Boolean = false
    ): Boolean {
        if (!networkAvailable || !isFirebaseReady()) return false
        val user = auth?.currentUser ?: return false
        val nowMono = SystemClock.elapsedRealtime()
        val elapsedSinceLast = nowMono - lastAutoTokenRefreshMonoMs
        if (!force && lastAutoTokenRefreshMonoMs > 0L && elapsedSinceLast < AUTO_TOKEN_REFRESH_COOLDOWN_MS) {
            return user.isEmailVerified
        }
        if (force && lastAutoTokenRefreshMonoMs > 0L && elapsedSinceLast < 10_000L) {
            return user.isEmailVerified
        }
        lastAutoTokenRefreshMonoMs = nowMono
        logWarn("Attempting automatic Firebase token/session refresh ($reason)")
        val ok = runCatching { refreshAuthToken(forceRefresh = true) }.getOrDefault(false)
        if (ok) {
            needsAuthRecoveryRefresh = false
            ensureCommandListenersAttachedAfterReconnect()
        }
        return ok
    }

    /**
     * Attaches the persistent Room offline telemetry database and starts the dedicated
     * NetworkConnectivityMonitor exclusively owned by FirebaseSyncRepository.
     *
     * Never interacts with Bluetooth, BluetoothGatt, or BleGatewayService.
     */
    fun attachPersistentStoreAndNetworkMonitor(
        context: Context,
        onMaxSequenceRecovered: ((Long) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        freeStorageBytesProvider = { runCatching { appCtx.filesDir.usableSpace }.getOrNull() }
        var createdStore: OfflineTelemetryStore? = null
        if (offlineStore == null) {
            synchronized(offlineBufferLock) {
                if (offlineStore == null) {
                    val dao = OfflineTelemetryDatabase.getInstance(appCtx).offlineTelemetryDao()
                    val store = RoomOfflineTelemetryStore(dao)
                    offlineStore = store
                    durableDrainer = DurableQueueDrainer(store)
                    createdStore = store
                }
            }
        }
        val activeStore = createdStore ?: offlineStore
        val activeDrainer = durableDrainer
        if (activeStore != null && activeDrainer != null) {
            syncScope.launch {
                val summary = runCatching { activeDrainer.reconcileLocalRetention() }.getOrNull()
                if (summary != null && (summary.recoveredStuckCount > 0 || summary.retiredHistoricalCount > 0 || summary.retentionPrunedCount > 0)) {
                    logWarn(
                        "Startup local retention reconciliation: recovered=${summary.recoveredStuckCount}, " +
                            "retiredHistorical=${summary.retiredHistoricalCount}, pruned=${summary.retentionPrunedCount}"
                    )
                }
                val maxSeq = runCatching { activeStore.maxSequenceNumber() }.getOrDefault(0L)
                if (maxSeq > 0L) {
                    onMaxSequenceRecovered?.invoke(maxSeq)
                }
                refreshQueueStatsNow()
                if (networkAvailable) {
                    resumeLiveSyncOnReconnect("startup")
                }
            }
        } else {
            refreshQueueStatsAsync()
        }

        synchronized(streamBindLock) {
            if (networkMonitor == null) {
                networkMonitor = NetworkConnectivityMonitor(appCtx) { available ->
                    onNetworkAvailabilityChanged(available)
                }.also { it.start() }
            }
            if (maintenanceJob?.isActive != true) {
                maintenanceJob = syncScope.launch {
                    while (isActive) {
                        delay(GATEWAY_HEARTBEAT_INTERVAL_MS)
                        try {
                            refreshQueueStatsNow()
                            if (!networkAvailable) {
                                updateCloudSyncState()
                                continue
                            }
                            if (needsAuthRecoveryRefresh) {
                                attemptAutoAuthRecoveryIfNeeded("periodic auth recovery")
                            }
                            ensureCommandListenersAttachedAfterReconnect()
                            latestBoundTelemetryRepo?.let { repo ->
                                val snap = currentLiveBleSnapshot()
                                latestBoundSnapshot = snap
                                val liveBleState = resolveCloudBleState(snap)
                                val nowMono = SystemClock.elapsedRealtime()
                                val elapsedFs = nowMono - lastFsStatusSyncedMonoMs
                                val elapsedRtdb = nowMono - lastRtdbStatusSyncedMonoMs
                                val fsHeartbeatInterval = if (rtdb != null) FIRESTORE_HEARTBEAT_INTERVAL_MS else GATEWAY_HEARTBEAT_INTERVAL_MS
                                val fsDue = !isFirestoreInQuotaCooldown() &&
                                    (lastFsStatusSyncedMonoMs == 0L || elapsedFs >= fsHeartbeatInterval)
                                val rtdbStateMismatch = lastRtdbSyncedBleState != liveBleState ||
                                    lastRtdbSyncedGatewayOnline != true
                                val rtdbDue = rtdb != null &&
                                    (lastRtdbStatusSyncedMonoMs == 0L || elapsedRtdb >= GATEWAY_HEARTBEAT_INTERVAL_MS || rtdbStateMismatch)
                                val targetId = resolveActiveTargetDeviceId()
                                if (!isPlaceholderOrDemoDeviceId(targetId) && (fsDue || rtdbDue)) {
                                    syncGatewayStatus(
                                        rawDeviceId = targetId,
                                        bleState = liveBleState,
                                        gatewayOnline = true,
                                        samplingHz = repo.samplingHz.value,
                                        deviceName = repo.deviceInfo.value?.deviceName ?: snap.selectedDeviceName,
                                        syncFirestore = fsDue
                                    )
                                }
                            }
                            if (hasPendingOfflineData() || needsAuthRecoveryRefresh) {
                                flushOfflineBufferIfReady()
                            }
                            updateCloudSyncState()
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            logError("Maintenance heartbeat loop error (recovering next tick): ${t.message}", t)
                        }
                    }
                }
            }
        }
    }

    /**
     * Binds FirebaseSyncRepository to TelemetryRepository on its own independent coroutine scope.
     * Registers a synchronous zero-loss durable sink into Room WAL BEFORE SharedFlow dispatch.
     * Wi-Fi drops, Firebase failures, or auth changes NEVER interrupt BLE or BleGatewayService.
     */
    private fun resolveActiveTargetDeviceId(): String {
        val bound = activeBoundDeviceId.trim()
        if (!isPlaceholderOrDemoDeviceId(bound)) return bound
        val liveSnap = currentLiveBleSnapshot()
        val fromSnap = liveSnap.selectedDeviceAddress?.replace(":", "_")?.trim().orEmpty()
        if (!isPlaceholderOrDemoDeviceId(fromSnap)) {
            activeBoundDeviceId = fromSnap
            BleGatewayRuntime.setActiveCloudDeviceId(fromSnap)
            return fromSnap
        }
        return ""
    }

    fun bindTelemetryStreams(
        telemetryRepository: TelemetryRepository,
        connectionSnapshot: StateFlow<BleSnapshot>,
        commandExecutor: BmsCommandExecutor,
        bleStateMapper: (BleConnectionState) -> String
    ) {
        synchronized(streamBindLock) {
            latestBoundTelemetryRepo = telemetryRepository
            latestBoundBleStateMapper = bleStateMapper
            latestBoundConnectionSnapshotFlow = connectionSnapshot
            telemetryRepository.setDurablePacketSink { frame, deviceInfo ->
                persistPacketToDurableQueueSync(frame, deviceInfo)
            }
            latestBoundSnapshot = connectionSnapshot.value
            val initialAddrId = connectionSnapshot.value.selectedDeviceAddress?.replace(":", "_")?.trim().orEmpty()
            if (!isPlaceholderOrDemoDeviceId(initialAddrId) && isPlaceholderOrDemoDeviceId(activeBoundDeviceId)) {
                activeBoundDeviceId = initialAddrId
                BleGatewayRuntime.setActiveCloudDeviceId(initialAddrId)
            }
            if (streamBindJob?.isActive == true) return
            streamBindJob = syncScope.launch {
                launch {
                    telemetryRepository.telemetryEvents.collect { frame ->
                        try {
                            val targetDeviceId = resolveActiveTargetDeviceId()
                            if (isPlaceholderOrDemoDeviceId(targetDeviceId)) return@collect
                            if (offlineStore != null) {
                                // Packet was persisted locally under OfflineRetentionPolicy (LOCAL_RETAINED).
                                // Live connected BMS telemetry goes straight to RTDB telemetry/latest and
                                // throttled Firestore telemetry/latest without historical queue replay.
                                val verifiedUid = auth?.currentUser?.uid?.takeIf { auth?.currentUser?.isEmailVerified == true }
                                if (networkAvailable && verifiedUid != null) {
                                    val info = telemetryRepository.deviceInfo.value
                                    val payload = PendingTelemetryPayload(
                                        rawDeviceId = targetDeviceId,
                                        frame = frame,
                                        deviceInfo = info,
                                        deviceInfoProvider = { telemetryRepository.deviceInfo.value },
                                        ownerUid = verifiedUid,
                                        onSuccess = { _lastSyncedWallMs.value = System.currentTimeMillis() }
                                    )
                                    if (rtdb != null) {
                                        rtdbWorker.enqueue(payload)
                                    }
                                    if (shouldDispatchFirestoreTelemetry(verifiedUid, targetDeviceId, frame, isRetry = false)) {
                                        recordFirestoreDispatchAttempt(verifiedUid, targetDeviceId, frame)
                                        fsWorker.enqueue(payload)
                                    }
                                    // Self-heal RTDB status/gateway if heartbeat is missing, overdue (>=15s),
                                    // or out of sync with live BLE state while valid hardware telemetry streams.
                                    if (rtdb != null) {
                                        val snap = currentLiveBleSnapshot()
                                        val liveBleState = resolveCloudBleState(snap)
                                        val nowMono = SystemClock.elapsedRealtime()
                                        val elapsedRtdb = nowMono - lastRtdbStatusSyncedMonoMs
                                        val statusOverdueOrMismatched =
                                            lastRtdbStatusSyncedMonoMs == 0L ||
                                                elapsedRtdb >= GATEWAY_HEARTBEAT_INTERVAL_MS ||
                                                lastRtdbSyncedBleState != liveBleState ||
                                                lastRtdbSyncedGatewayOnline != true
                                        if (statusOverdueOrMismatched &&
                                            nowMono - lastTelemetrySelfHealAttemptMonoMs >= 3_000L
                                        ) {
                                            lastTelemetrySelfHealAttemptMonoMs = nowMono
                                            val hz = telemetryRepository.samplingHz.value
                                            val devName = info?.deviceName ?: snap.selectedDeviceName
                                            syncScope.launch {
                                                syncGatewayStatus(
                                                    rawDeviceId = targetDeviceId,
                                                    bleState = liveBleState,
                                                    gatewayOnline = true,
                                                    samplingHz = hz,
                                                    deviceName = devName,
                                                    syncFirestore = false
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    if (statsRefreshCounter.incrementAndGet() % 5 == 1) {
                                        refreshQueueStatsAsync()
                                    }
                                }
                            } else {
                                enqueueTelemetrySync(
                                    rawDeviceId = targetDeviceId,
                                    frame = frame,
                                    deviceInfo = telemetryRepository.deviceInfo.value,
                                    deviceInfoProvider = { telemetryRepository.deviceInfo.value }
                                )
                            }
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            logError("Telemetry stream collector error: ${t.message}", t)
                        }
                    }
                }
                launch {
                    telemetryRepository.settingsEvents.collect { settings ->
                        try {
                            val targetDeviceId = resolveActiveTargetDeviceId()
                            if (isPlaceholderOrDemoDeviceId(targetDeviceId)) return@collect
                            syncConfigurationSettings(
                                rawDeviceId = targetDeviceId,
                                settings = settings,
                                deviceInfo = telemetryRepository.deviceInfo.value,
                                batteryTypeCode = telemetryRepository.latestTelemetry.value?.batteryTypeCode
                            )
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            logError("Settings stream collector error: ${t.message}", t)
                        }
                    }
                }
                launch {
                    telemetryRepository.deviceInfo.drop(1).collect { info ->
                        try {
                            if (info == null) return@collect
                            val targetDeviceId = resolveActiveTargetDeviceId()
                            if (isPlaceholderOrDemoDeviceId(targetDeviceId)) return@collect
                            latestDeviceInfoByDevice[targetDeviceId] = info
                            val latestSettings = telemetryRepository.latestSettings.value
                            if (latestSettings != null) {
                                syncConfigurationSettings(
                                    rawDeviceId = targetDeviceId,
                                    settings = latestSettings,
                                    deviceInfo = info,
                                    batteryTypeCode = telemetryRepository.latestTelemetry.value?.batteryTypeCode
                                )
                            }
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            logError("DeviceInfo stream collector error: ${t.message}", t)
                        }
                    }
                }
                launch {
                    authStateVersion.drop(1).collect {
                        try {
                            val targetDeviceId = resolveActiveTargetDeviceId()
                            if (!isPlaceholderOrDemoDeviceId(targetDeviceId)) {
                                attachBoundCommandListener(targetDeviceId, commandExecutor, forceRefresh = false)
                                if (networkAvailable && currentUserUid() != null && isCurrentUserEmailVerified() == true) {
                                    val snap = currentLiveBleSnapshot()
                                    syncGatewayStatus(
                                        rawDeviceId = targetDeviceId,
                                        bleState = resolveCloudBleState(snap),
                                        gatewayOnline = true,
                                        samplingHz = telemetryRepository.samplingHz.value,
                                        deviceName = telemetryRepository.deviceInfo.value?.deviceName ?: snap.selectedDeviceName
                                    )
                                }
                                telemetryRepository.latestSettings.value?.let { currentSettings ->
                                    syncConfigurationSettings(
                                        rawDeviceId = targetDeviceId,
                                        settings = currentSettings,
                                        deviceInfo = telemetryRepository.deviceInfo.value,
                                        batteryTypeCode = telemetryRepository.latestTelemetry.value?.batteryTypeCode
                                    )
                                }
                            }
                            updateCloudSyncState()
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            logError("Auth state stream collector error: ${t.message}", t)
                        }
                    }
                }
                launch {
                    BleGatewayRuntime.gatewayServiceActive.drop(1).collect {
                        try {
                            val targetDeviceId = resolveActiveTargetDeviceId()
                            if (!isPlaceholderOrDemoDeviceId(targetDeviceId) &&
                                networkAvailable &&
                                currentUserUid() != null &&
                                isCurrentUserEmailVerified() == true
                            ) {
                                val snap = currentLiveBleSnapshot()
                                syncGatewayStatus(
                                    rawDeviceId = targetDeviceId,
                                    bleState = resolveCloudBleState(snap),
                                    gatewayOnline = true,
                                    samplingHz = telemetryRepository.samplingHz.value,
                                    deviceName = telemetryRepository.deviceInfo.value?.deviceName ?: snap.selectedDeviceName
                                )
                            }
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            logError("Gateway service state collector error: ${t.message}", t)
                        }
                    }
                }
                launch {
                    var lastKey = ""
                    connectionSnapshot.collect { snap ->
                        try {
                            latestBoundSnapshot = snap
                            val addrId = snap.selectedDeviceAddress?.replace(":", "_")?.trim()
                            val deviceChanged = !addrId.isNullOrBlank() &&
                                !isPlaceholderOrDemoDeviceId(addrId) &&
                                addrId != activeBoundDeviceId
                            if (deviceChanged && addrId != null) {
                                activeBoundDeviceId = addrId
                                BleGatewayRuntime.setActiveCloudDeviceId(addrId)
                                attachBoundCommandListener(addrId, commandExecutor, forceRefresh = false)
                                val currentSettings = telemetryRepository.latestSettings.value
                                if (currentSettings != null) {
                                    syncScope.launch {
                                        syncConfigurationSettings(
                                            rawDeviceId = addrId,
                                            settings = currentSettings,
                                            deviceInfo = telemetryRepository.deviceInfo.value,
                                            batteryTypeCode = telemetryRepository.latestTelemetry.value?.batteryTypeCode
                                        )
                                    }
                                }
                            }
                            val liveBleState = resolveCloudBleState(snap)
                            val key = "$liveBleState|${snap.selectedDeviceAddress}"
                            if (key != lastKey) {
                                lastKey = key
                                val targetId = resolveActiveTargetDeviceId()
                                if (!isPlaceholderOrDemoDeviceId(targetId)) {
                                    val hz = telemetryRepository.samplingHz.value
                                    val devName = telemetryRepository.deviceInfo.value?.deviceName ?: snap.selectedDeviceName
                                    val shouldMirrorFs = rtdb == null ||
                                        liveBleState == "connected_verified" ||
                                        liveBleState == "disconnected"
                                    syncScope.launch {
                                        syncGatewayStatus(
                                            rawDeviceId = targetId,
                                            bleState = liveBleState,
                                            gatewayOnline = true,
                                            samplingHz = hz,
                                            deviceName = devName,
                                            syncFirestore = shouldMirrorFs
                                        )
                                    }
                                }
                            }
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            logError("BLE snapshot collector error: ${t.message}", t)
                        }
                    }
                }
            }
            if (!isPlaceholderOrDemoDeviceId(activeBoundDeviceId)) {
                attachBoundCommandListener(activeBoundDeviceId, commandExecutor, forceRefresh = false)
            }
        }
    }

    private fun attachBoundCommandListener(
        targetDeviceId: String,
        commandExecutor: BmsCommandExecutor,
        forceRefresh: Boolean
    ) {
        if (isPlaceholderOrDemoDeviceId(targetDeviceId)) return
        val verifiedUid = currentUserUid()?.takeIf { isCurrentUserEmailVerified() == true }
        val targetKey = "$targetDeviceId|${verifiedUid ?: "unverified"}"
        if (!forceRefresh && subscribedBoundCommandKey == targetKey && verifiedUid != null) return
        subscribedBoundCommandKey = targetKey
        val cmdDeviceId = targetDeviceId
        listenForRemoteCommands(cmdDeviceId) { cmdId, paramId, reqVal, expiresAtMs ->
            syncScope.launch {
                if (isCommandExpired(expiresAtMs)) {
                    expireCommandConsistently(cmdDeviceId, cmdId)
                    return@launch
                }
                if (paramId == "ble_scan" || paramId == "ble_connect" || paramId == "ble_disconnect") {
                    acknowledgeCommand(
                        rawDeviceId = cmdDeviceId,
                        commandId = cmdId,
                        verifiedValue = null,
                        succeeded = false,
                        errorMessage = "Remote BLE control ($paramId) is disabled. Use manual SCAN/CONNECT/DISCONNECT buttons on the Android app.",
                        explicitStatus = "rejected"
                    )
                    return@launch
                }
                if (cmdDeviceId != activeBoundDeviceId) {
                    acknowledgeCommand(
                        rawDeviceId = cmdDeviceId,
                        commandId = cmdId,
                        verifiedValue = null,
                        succeeded = false,
                        errorMessage = "Gateway active device changed from $cmdDeviceId to $activeBoundDeviceId before BLE write.",
                        explicitStatus = "failed_offline"
                    )
                    return@launch
                }
                val markRes = markCommandSentToBms(cmdDeviceId, cmdId)
                if (markRes.alreadyTerminal) {
                    return@launch
                }
                val execResult = commandExecutor.executeRegisterCommand(paramId, reqVal)
                val verified = execResult.ok && execResult.status == "verified_readback" && !execResult.readbackValue.isNullOrBlank()
                val canCertify = verified && hasTrustedGatewayClaim()
                acknowledgeCommand(
                    rawDeviceId = cmdDeviceId,
                    commandId = cmdId,
                    verifiedValue = if (canCertify) execResult.readbackValue else null,
                    succeeded = canCertify,
                    errorMessage = if (canCertify) null else execResult.errorMessage,
                    explicitStatus = execResult.status
                )
                execResult.updatedSettings?.let { updated ->
                    syncConfigurationSettings(
                        rawDeviceId = cmdDeviceId,
                        settings = updated,
                        deviceInfo = execResult.updatedDeviceInfo ?: latestBoundTelemetryRepo?.deviceInfo?.value,
                        batteryTypeCode = latestBoundTelemetryRepo?.latestTelemetry?.value?.batteryTypeCode
                    )
                }
            }
        }
    }

    internal fun setOfflineStoreForTesting(store: OfflineTelemetryStore?) {
        offlineStore = store
        durableDrainer = store?.let { DurableQueueDrainer(it) }
        refreshQueueStatsAsync()
    }

    /**
     * Synchronously persists every valid incoming BLE telemetry packet into Room WAL storage
     * as LOCAL_RETAINED under [OfflineRetentionPolicy]. Never queues historical packets for cloud
     * replay, never drops on network/auth loss, and never propagates exceptions to Bluetooth.
     */
    private fun persistPacketToDurableQueueSync(
        frame: JkTelemetryFrame,
        deviceInfo: JkDeviceInfoFrame?
    ) {
        val store = offlineStore ?: return
        val targetDeviceId = resolveActiveTargetDeviceId()
        if (isPlaceholderOrDemoDeviceId(targetDeviceId)) return
        if (deviceInfo != null) {
            latestDeviceInfoByDevice[targetDeviceId] = deviceInfo
        }
        val resolvedInfo = deviceInfo ?: latestDeviceInfoByDevice[targetDeviceId]
        val ownerUid = auth?.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: lastObservedAuthUid?.takeIf { it.isNotBlank() }
        val inserted = runCatching {
            store.persistIncomingPacketSync(
                ownerUid = ownerUid,
                rawDeviceId = targetDeviceId,
                frame = frame,
                deviceInfo = resolvedInfo,
                nowWallMs = System.currentTimeMillis(),
                localRetainedOnly = true
            )
        }.onFailure { err ->
            logError("Local Room packet persist failed (seq=${frame.sequenceNumber}): ${err.message}", err)
            _storageWarning.value = "Storage write error while saving local packet seq=${frame.sequenceNumber}. Bluetooth stays active."
        }.getOrDefault(false)

        if (inserted) {
            val seqCounter = statsRefreshCounter.incrementAndGet()
            val pruneCount = retentionPruneCounter.incrementAndGet()
            if (pruneCount % OfflineRetentionPolicy.PRUNE_CADENCE_PACKETS == 0) {
                syncScope.launch {
                    runCatching { store.applyLocalRetentionPolicy() }
                    refreshQueueStatsNow()
                }
            } else if (seqCounter % 10 == 0 || !networkAvailable) {
                refreshQueueStatsAsync()
            }
        }
    }

    private suspend fun refreshQueueStatsNow() {
        val store = offlineStore
        if (store == null) {
            val memCount = offlineBuffer.size()
            _offlineCacheCount.value = 0
            _queueStats.value = DurableQueueStats(pendingCount = 0, localRetainedCount = memCount, totalStoredCount = memCount)
            _storageWarning.value = StorageWarningPolicy.evaluate(memCount, freeStorageBytesProvider())
            updateCloudSyncState()
            return
        }
        val uid = auth?.currentUser?.uid?.takeIf { it.isNotBlank() } ?: lastObservedAuthUid?.takeIf { it.isNotBlank() }
        val activeDev = resolveActiveTargetDeviceId().takeIf { !isPlaceholderOrDemoDeviceId(it) }
        val stats = runCatching { store.getQueueStats(uid, activeDev) }.getOrDefault(_queueStats.value)
        _queueStats.value = stats
        // Never count LOCAL_RETAINED history as pending cloud upload so CloudSyncState transitions
        // straight to ONLINE once connectivity & verified auth return.
        _offlineCacheCount.value = stats.pendingCount
        _storageWarning.value = StorageWarningPolicy.evaluate(
            pendingCount = stats.totalStoredCount,
            freeBytes = freeStorageBytesProvider()
        )
        updateCloudSyncState()
    }

    /**
     * Explicit operator-triggered action to claim OWNER_UNASSIGNED packets captured before
     * FirebaseAuth hydrated on startup for local retention under the verified account.
     * Never uploads historical packets to cloud and never deletes other accounts' rows.
     */
    suspend fun claimUnassignedOwnerPacketsForCurrentDevice(): Int {
        val store = offlineStore ?: return 0
        val verifiedUid = requireVerifiedUid("claim unassigned offline packets") ?: return 0
        val targetDeviceId = resolveActiveTargetDeviceId()
        if (isPlaceholderOrDemoDeviceId(targetDeviceId)) return 0
        val claimed = runCatching {
            store.claimUnassignedForVerifiedDevice(verifiedUid, targetDeviceId)
        }.onFailure { err ->
            logError("Failed to claim unassigned packets for $targetDeviceId: ${err.message}", err)
        }.getOrDefault(0)
        if (claimed > 0) {
            logWarn("Assigned $claimed OWNER_UNASSIGNED local packet(s) to verified owner $verifiedUid on $targetDeviceId (LOCAL_RETAINED)")
            refreshQueueStatsNow()
        }
        return claimed
    }

    private fun refreshQueueStatsAsync() {
        val store = offlineStore
        if (store == null) {
            val memCount = offlineBuffer.size()
            _offlineCacheCount.value = memCount
            _queueStats.value = DurableQueueStats(pendingCount = memCount, totalStoredCount = memCount)
            _storageWarning.value = StorageWarningPolicy.evaluate(memCount, freeStorageBytesProvider())
            updateCloudSyncState()
            return
        }
        syncScope.launch {
            refreshQueueStatsNow()
        }
    }

    private fun refreshOfflineCacheCountAsync() = refreshQueueStatsAsync()

    private fun updateCloudSyncState(hasError: Boolean = !BleGatewayRuntime.lastCloudError.value.isNullOrBlank() && networkAvailable) {
        val user = auth?.currentUser
        val next = CloudSyncStateResolver.resolve(
            networkAvailable = networkAvailable,
            hasSignedInUser = user != null,
            emailVerified = user?.isEmailVerified == true,
            bufferedCount = maxOf(_queueStats.value.pendingCount, _offlineCacheCount.value, offlineBuffer.size()),
            isDraining = isDrainingOfflineQueue,
            hasError = hasError
        )
        _cloudSyncState.value = next
    }

    private val rtdbWorker = TelemetryChannelWorker(
        scope = syncScope,
        channelName = CHANNEL_RTDB,
        maxRetries = MAX_TELEMETRY_RETRIES,
        baseRetryDelayMs = RETRY_BASE_DELAY_MS,
        maxRetryDelayMs = RETRY_MAX_DELAY_MS,
        fastFailureCooldownMs = FAST_FAILURE_COOLDOWN_MS,
        isNetworkAvailable = { networkAvailable }
    ) { rawDeviceId, frame, deviceInfo ->
        val regOk = ensureRtdbDeviceRegisteredIfNeeded(rawDeviceId, frame, deviceInfo)
        if (!regOk) {
            false
        } else {
            val intervalMs = usageTracker.config.value.rtdbPublishIntervalMs
            val nowMono = SystemClock.elapsedRealtime()
            if (RtdbPublishThrottle.shouldThrottle(lastRtdbPublishMonoMs, nowMono, intervalMs)) {
                val waitMs = (intervalMs - (nowMono - lastRtdbPublishMonoMs)).coerceIn(50L, intervalMs)
                kotlinx.coroutines.delay(waitMs)
            }
            if (!networkAvailable) {
                false
            } else {
                pushTelemetryRtdbImmediate(rawDeviceId, frame)
            }
        }
    }

    private val fsWorker = TelemetryChannelWorker(
        scope = syncScope,
        channelName = CHANNEL_FIRESTORE,
        maxRetries = MAX_TELEMETRY_RETRIES,
        baseRetryDelayMs = RETRY_BASE_DELAY_MS,
        maxRetryDelayMs = RETRY_MAX_DELAY_MS,
        fastFailureCooldownMs = FAST_FAILURE_COOLDOWN_MS,
        isNetworkAvailable = { networkAvailable }
    ) { rawDeviceId, frame, deviceInfo ->
        val regOk = ensureFirestoreDeviceRegisteredIfNeeded(rawDeviceId, frame, deviceInfo)
        if (!regOk) {
            false
        } else {
            pushTelemetryFirestoreImmediate(rawDeviceId, frame)
        }
    }

    fun sanitizeId(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(128).ifEmpty { "jk_bms_unit" }

    fun resolveCloudDeviceId(
        @Suppress("UNUSED_PARAMETER") uid: String,
        rawDeviceId: String,
        @Suppress("UNUSED_PARAMETER") sourceMode: String? = null
    ): String {
        val base = rawDeviceId.trim().ifEmpty { "jk_bms_unit" }
        return sanitizeId(base)
    }

    private fun isPlaceholderOrDemoDeviceId(rawDeviceId: String?): Boolean {
        val trimmed = rawDeviceId?.trim()?.lowercase().orEmpty()
        return trimmed.isEmpty() ||
            trimmed == "jk_bms_unit" ||
            trimmed == "default_jk_bms" ||
            trimmed.startsWith("demo-")
    }

    private fun isDemoDeviceId(rawDeviceId: String): Boolean =
        rawDeviceId.trim().uppercase().startsWith("DEMO-")

    fun getLastUploadLatencyMs(): Long? = lastUploadLatencyMs
    fun getLastRtdbUploadLatencyMs(): Long? = lastRtdbUploadLatencyMs
    fun getLastFirestoreUploadLatencyMs(): Long? = lastFirestoreUploadLatencyMs
    fun getLastPublishedWallMs(): Long? = lastPublishedWallMs
    fun getLastHeartbeatRtdbWallMs(): Long? = lastHeartbeatRtdbWallMs
    fun getLastHeartbeatFsWallMs(): Long? = lastHeartbeatFsWallMs

    fun isRtdbConfigured(): Boolean = rtdb != null

    fun isNetworkAvailable(): Boolean = networkAvailable

    fun offlineBufferSize(): Int = offlineBuffer.size()

    private fun hasPendingOfflineData(): Boolean = synchronized(offlineBufferLock) {
        !offlineBuffer.isEmpty() || _queueStats.value.pendingCount > 0 || pendingGatewayStatus != null || pendingConfigSync != null
    }

    fun flushOfflineBufferIfReady() {
        if (!networkAvailable) return
        val user = auth?.currentUser ?: return
        if (!user.isEmailVerified) return
        ensureCommandListenersAttachedAfterReconnect()
        resumeLiveSyncOnReconnect("manual_or_periodic_sync")
    }

    fun currentUserEmail(): String? = auth?.currentUser?.email

    fun currentUserUid(): String? = auth?.currentUser?.uid

    fun isCurrentUserEmailVerified(): Boolean? = auth?.currentUser?.isEmailVerified

    /**
     * Clears ONLY volatile in-memory transient buffers on sign-out / account switch.
     * NEVER deletes, clears, or overwrites persisted Room telemetry packets.
     */
    private fun clearOfflineBuffer() {
        offlineBuffer.clear()
        synchronized(offlineBufferLock) {
            pendingGatewayStatus = null
            pendingConfigSync = null
        }
        refreshQueueStatsAsync()
    }

    /**
     * Removes ONLY mismatched-owner entries from volatile in-memory buffers.
     * Persisted Room telemetry packets are NEVER deleted; they remain safely isolated under their
     * original ownerUid (or UNASSIGNED_OWNER_UID) for strict owner separation.
     */
    private fun clearMismatchedOwnerPendingData(verifiedUid: String) {
        val droppedTelemetry = offlineBuffer.clearForDifferentOwner(verifiedUid)
        var droppedStatus = false
        var droppedConfig = false
        synchronized(offlineBufferLock) {
            pendingGatewayStatus?.let {
                if (it.ownerUid.isNullOrBlank() || it.ownerUid != verifiedUid) {
                    pendingGatewayStatus = null
                    droppedStatus = true
                }
            }
            pendingConfigSync?.let {
                if (it.ownerUid.isNullOrBlank() || it.ownerUid != verifiedUid) {
                    pendingConfigSync = null
                    droppedConfig = true
                }
            }
        }
        refreshQueueStatsAsync()
        if (droppedTelemetry > 0 || droppedStatus || droppedConfig) {
            logWarn(
                "Cleared mismatched-owner volatile in-memory pending data (Room queue preserved intact) " +
                    "(telemetry=$droppedTelemetry, status=$droppedStatus, config=$droppedConfig)"
            )
        }
    }

    private fun bufferTelemetryFrameOffline(
        rawDeviceId: String,
        frame: JkTelemetryFrame,
        deviceInfo: JkDeviceInfoFrame?,
        ownerUid: String? = null,
        @Suppress("UNUSED_PARAMETER") needsRtdb: Boolean = true,
        @Suppress("UNUSED_PARAMETER") needsFirestore: Boolean = true
    ) {
        val store = offlineStore ?: return
        // Retain locally under OfflineRetentionPolicy (LOCAL_RETAINED) — never replayed to cloud on reconnect.
        val inserted = runCatching {
            store.persistIncomingPacketSync(
                ownerUid = ownerUid,
                rawDeviceId = rawDeviceId,
                frame = frame,
                deviceInfo = deviceInfo,
                nowWallMs = System.currentTimeMillis(),
                localRetainedOnly = true
            )
        }.getOrDefault(false)
        if (inserted) {
            refreshQueueStatsAsync()
        }
    }

    private fun pauseWorkersAndPreserveInterrupted(fallbackOwnerUid: String?) {
        val interruptedRtdb = rtdbWorker.pauseAndDrainInterrupted()
        val interruptedFs = fsWorker.pauseAndDrainInterrupted()
        offlineBuffer.clear()
        var retainedCount = 0
        val safeFallback = fallbackOwnerUid?.trim()?.takeIf { it.isNotEmpty() }
        for (p in (interruptedRtdb + interruptedFs)) {
            val owner = p.ownerUid?.trim()?.takeIf { it.isNotEmpty() } ?: safeFallback
            val resolvedInfo = p.deviceInfoProvider?.invoke() ?: p.deviceInfo ?: latestDeviceInfoByDevice[p.rawDeviceId]
            bufferTelemetryFrameOffline(
                rawDeviceId = p.rawDeviceId,
                frame = p.frame,
                deviceInfo = resolvedInfo,
                ownerUid = owner
            )
            retainedCount += 1
        }
        if (retainedCount > 0) {
            logWarn("Paused cloud workers while offline (BLE untouched; retained=$retainedCount local frame(s) without cloud replay)")
        }
    }

    private fun cancelOfflineDrain() {
        val jobToCancel = synchronized(offlineDrainLock) {
            offlineDrainRerunRequested = false
            val job = offlineDrainJob
            offlineDrainJob = null
            job
        }
        jobToCancel?.cancel()
    }

    private fun ensureCommandListenersAttachedAfterReconnect() {
        val user = auth?.currentUser ?: return
        if (!user.isEmailVerified) return
        val pendingTarget = synchronized(authStateLock) {
            val dev = registeredCommandRawDeviceId
            val cb = registeredCommandCallback
            if (dev != null && cb != null) {
                val resolved = resolveCloudDeviceId(user.uid, dev, "hardware_ble")
                if (attachedCommandUid != user.uid ||
                    attachedCommandDeviceId != resolved ||
                    (firestoreCommandListener == null && (!isFirestoreInQuotaCooldown() || rtdb == null)) ||
                    (rtdb != null && rtdbCommandListener == null)
                ) {
                    dev to cb
                } else {
                    null
                }
            } else {
                null
            }
        }
        pendingTarget?.let { (rawDeviceId, callback) ->
            ensureRtdbServerOffsetListener()
            synchronized(authStateLock) {
                if (auth?.currentUser?.uid == user.uid && auth?.currentUser?.isEmailVerified == true) {
                    attachCommandListenersLocked(user.uid, rawDeviceId, callback)
                }
            }
        }
    }

    fun onNetworkAvailabilityChanged(available: Boolean) {
        val previous = networkAvailable
        networkAvailable = available
        BleGatewayRuntime.setNetworkAvailable(available)

        if (!available) {
            cancelOfflineDrain()
            pauseWorkersAndPreserveInterrupted(auth?.currentUser?.uid ?: lastObservedAuthUid)
            _drainStatusMessage.value = "Offline — BLE active; telemetry retained locally (no replay)"
            BleGatewayRuntime.setLastCloudError(
                "Offline — BLE stays connected; cloud sync resumes with latest live BMS frame on reconnect",
                channel = CHANNEL_NETWORK
            )
            updateCloudSyncState(hasError = false)
            if (previous) {
                logWarn("Network unavailable — pausing Firebase writes while keeping BLE active")
            }
            return
        }

        BleGatewayRuntime.setLastCloudError(null, channel = CHANNEL_NETWORK)
        updateCloudSyncState()
        if (!previous || needsAuthRecoveryRefresh || hasPendingOfflineData()) {
            logWarn("Network restored — resuming Firebase RTDB sync with latest live BMS telemetry only")
            resumeLiveSyncOnReconnect("network_restored", forceAuthCheck = !previous || needsAuthRecoveryRefresh)
        }
    }

    /**
     * Resumes Firebase RTDB sync after connectivity or auth recovery using ONLY live connected BMS
     * telemetry. Historical Room/offline-buffer packets are NEVER replayed to Firestore or RTDB;
     * they are retired to LOCAL_RETAINED and bounded by [OfflineRetentionPolicy].
     */
    private fun resumeLiveSyncOnReconnect(
        reason: String,
        forceAuthCheck: Boolean = false
    ) {
        if (!networkAvailable) {
            _drainStatusMessage.value = "Offline — BLE active; telemetry retained locally"
            return
        }
        syncScope.launch {
            if (forceAuthCheck) {
                attemptAutoAuthRecoveryIfNeeded(reason)
            }
            ensureRtdbServerOffsetListener()
            ensureCommandListenersAttachedAfterReconnect()
            startOfflineBufferDrain()
        }
    }

    private fun startOfflineBufferDrain() {
        synchronized(offlineDrainLock) {
            if (!networkAvailable) {
                _drainStatusMessage.value = "Offline — BLE active; telemetry retained locally"
                return
            }
            if (offlineDrainJob?.isActive == true) {
                offlineDrainRerunRequested = true
                return
            }
            offlineDrainRetryJob?.cancel()
            offlineDrainRetryJob = null
            offlineDrainRerunRequested = false
            isDrainingOfflineQueue = true
            updateCloudSyncState()
            offlineDrainJob = syncScope.launch {
                try {
                    runOfflineDrainLoop()
                } finally {
                    val restart = synchronized(offlineDrainLock) {
                        offlineDrainJob = null
                        val shouldRestart = offlineDrainRerunRequested && networkAvailable
                        offlineDrainRerunRequested = false
                        isDrainingOfflineQueue = shouldRestart
                        shouldRestart
                    }
                    updateCloudSyncState()
                    if (restart) {
                        startOfflineBufferDrain()
                    }
                }
            }
        }
    }

    private suspend fun runOfflineDrainLoop() {
        while (currentCoroutineContext().isActive && networkAvailable) {
            // 1. Discard volatile stale frames & retire any historical Room packets under retention policy.
            offlineBuffer.clear()
            val currentUid = auth?.currentUser?.uid
            val drainer = durableDrainer
            if (drainer != null) {
                val retentionSummary = runCatching {
                    drainer.reconcileLocalRetention(ownerUid = currentUid) {
                        refreshQueueStatsNow()
                    }
                }.getOrNull()
                if (retentionSummary != null &&
                    (retentionSummary.retiredHistoricalCount > 0 || retentionSummary.retentionPrunedCount > 0)
                ) {
                    logWarn(
                        "Local retention applied on reconnect (historical replay skipped): " +
                            "retired=${retentionSummary.retiredHistoricalCount}, pruned=${retentionSummary.retentionPrunedCount}"
                    )
                }
                refreshQueueStatsNow()
            }

            // 2. Verify authenticated + email-verified owner before publishing live RTDB/Firestore state.
            val verifiedUid = requireVerifiedUid("live sync resume", reportError = false) ?: run {
                _drainStatusMessage.value = "Paused — verified Firebase sign-in required"
                return
            }
            if (!networkAvailable) {
                _drainStatusMessage.value = "Offline — BLE active; telemetry retained locally"
                return
            }

            currentCoroutineContext().ensureActive()

            // 3. Flush current gateway connection status & active config snapshot first.
            flushPendingStatusAndConfigSync(verifiedUid)

            val repo = latestBoundTelemetryRepo
            val snap = currentLiveBleSnapshot()
            latestBoundSnapshot = snap
            val targetId = resolveActiveTargetDeviceId()
            var statusPushedOk = false
            if (!isPlaceholderOrDemoDeviceId(targetId)) {
                val beforeStatusMono = lastRtdbStatusSyncedMonoMs
                syncGatewayStatus(
                    rawDeviceId = targetId,
                    bleState = resolveCloudBleState(snap),
                    gatewayOnline = true,
                    samplingHz = repo?.samplingHz?.value ?: 0.0,
                    deviceName = repo?.deviceInfo?.value?.deviceName ?: snap.selectedDeviceName
                )
                statusPushedOk = lastRtdbStatusSyncedMonoMs > beforeStatusMono

                // 4. Push ONLY the live connected BMS telemetry frame to RTDB (never old queued packets).
                val bleConnected = snap.connectionState == BleConnectionState.CONNECTED
                val liveFrame = if (bleConnected) repo?.latestTelemetry?.value else null
                if (liveFrame != null && networkAvailable) {
                    val liveInfo = repo?.deviceInfo?.value ?: latestDeviceInfoByDevice[targetId]
                    val payload = PendingTelemetryPayload(
                        rawDeviceId = targetId,
                        frame = liveFrame,
                        deviceInfo = liveInfo,
                        deviceInfoProvider = { repo?.deviceInfo?.value ?: liveInfo },
                        ownerUid = verifiedUid,
                        isRetry = false,
                        onSuccess = { _lastSyncedWallMs.value = System.currentTimeMillis() }
                    )
                    if (rtdb != null) {
                        rtdbWorker.enqueue(payload)
                    }
                    if (shouldDispatchFirestoreTelemetry(verifiedUid, targetId, liveFrame, isRetry = false)) {
                        recordFirestoreDispatchAttempt(verifiedUid, targetId, liveFrame)
                        fsWorker.enqueue(payload)
                    }
                    _drainStatusMessage.value = "Live-only RTDB sync active (seq=${liveFrame.sequenceNumber}; historical replay disabled)"
                    logWarn("Resumed RTDB live sync with active BMS frame seq=${liveFrame.sequenceNumber} on $targetId")
                } else {
                    _drainStatusMessage.value = if (bleConnected) {
                        "Live-only sync ready — waiting for fresh BMS frame"
                    } else {
                        "Online (BLE disconnected) — historical Room replay disabled"
                    }
                }
            } else {
                _drainStatusMessage.value = "Online — historical Room replay disabled"
            }

            // If Wi-Fi DNS/socket failed right at reconnect ms=0, schedule one quick 2s re-sync.
            if (!statusPushedOk && networkAvailable && rtdb != null && !isPlaceholderOrDemoDeviceId(targetId)) {
                synchronized(offlineDrainLock) {
                    offlineDrainRetryJob?.cancel()
                    offlineDrainRetryJob = syncScope.launch {
                        delay(2_000L)
                        if (networkAvailable) {
                            startOfflineBufferDrain()
                        }
                    }
                }
            }

            val rerun = synchronized(offlineDrainLock) {
                if (offlineDrainRerunRequested && networkAvailable) {
                    offlineDrainRerunRequested = false
                    true
                } else {
                    false
                }
            }
            if (!rerun) break
        }
    }

    private suspend fun flushPendingStatusAndConfigSync(verifiedUid: String) {
        if (!networkAvailable) return
        var discardedStatusReason: String? = null
        val statusToSync = synchronized(offlineBufferLock) {
            val cur = pendingGatewayStatus
            when {
                cur == null -> null
                cur.ownerUid == verifiedUid -> {
                    pendingGatewayStatus = null
                    cur
                }
                cur.ownerUid.isNullOrBlank() -> {
                    pendingGatewayStatus = null
                    discardedStatusReason = "ownerUid missing"
                    null
                }
                else -> {
                    pendingGatewayStatus = null
                    discardedStatusReason = "ownerUid mismatch"
                    null
                }
            }
        }
        discardedStatusReason?.let { reason ->
            logWarn("Discarded pending gateway status sync on drain: $reason")
        }
        if (statusToSync != null) {
            syncGatewayStatus(
                rawDeviceId = statusToSync.rawDeviceId,
                bleState = statusToSync.bleState,
                gatewayOnline = statusToSync.gatewayOnline,
                samplingHz = statusToSync.samplingHz,
                deviceName = statusToSync.deviceName
            )
        }

        if (!networkAvailable) return
        var discardedConfigReason: String? = null
        val configToSync = synchronized(offlineBufferLock) {
            val cur = pendingConfigSync
            when {
                cur == null -> null
                cur.ownerUid == verifiedUid -> {
                    pendingConfigSync = null
                    cur
                }
                cur.ownerUid.isNullOrBlank() -> {
                    pendingConfigSync = null
                    discardedConfigReason = "ownerUid missing"
                    null
                }
                else -> {
                    pendingConfigSync = null
                    discardedConfigReason = "ownerUid mismatch"
                    null
                }
            }
        }
        discardedConfigReason?.let { reason ->
            logWarn("Discarded pending configuration sync on drain: $reason")
        }
        if (configToSync != null) {
            syncConfigurationSettings(
                rawDeviceId = configToSync.rawDeviceId,
                settings = configToSync.settings,
                deviceInfo = configToSync.deviceInfo,
                batteryTypeCode = configToSync.batteryTypeCode
            )
        }
    }

    private fun syncActiveListenerCounts() {
        val fsCount = if (firestoreCommandListener != null) 1 else 0
        val rtdbCount = (if (rtdbCommandListener != null) 1 else 0) +
            (if (rtdbAlarmConfigListener != null) 1 else 0)
        usageTracker.setListenerCounts(fsCount, rtdbCount)
    }

    private fun detachCommandListenersLocked() {
        firestoreCommandListener?.remove()
        firestoreCommandListener = null
        rtdbCommandListener?.let { listener ->
            rtdbCommandPath?.let { path ->
                runCatching { rtdb?.reference?.child(path)?.removeEventListener(listener) }
            }
        }
        rtdbCommandListener = null
        rtdbCommandPath = null
        attachedCommandUid = null
        attachedCommandDeviceId = null
        syncActiveListenerCounts()
    }

    private fun resetFirestoreThrottleState() {
        synchronized(fsThrottleLock) {
            lastFsThrottleKeyPrefix = null
            lastFsAttemptMonoMs = 0L
            lastFsAttemptSig = null
            lastFsTelemetryDigest = null
        }
    }

    private fun recordFirestoreDispatchAttempt(
        uid: String,
        rawDeviceId: String,
        frame: JkTelemetryFrame
    ) {
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val keyPrefix = "$uid:$deviceId"
        val sig = FsTelemetrySignature(
            deviceId = deviceId,
            alarmMask = frame.alarmMask,
            chargeMosfetOn = frame.chargeMosfetOn,
            dischargeMosfetOn = frame.dischargeMosfetOn,
            balancerEnabled = frame.balancerEnabled,
            heatingActive = frame.heatingActive,
            chargerPlugged = frame.chargerPlugged,
            socPercent = frame.socPercent.coerceIn(0, 100)
        )
        val nowMono = SystemClock.elapsedRealtime()
        synchronized(fsThrottleLock) {
            lastFsThrottleKeyPrefix = keyPrefix
            lastFsAttemptMonoMs = nowMono
            lastFsAttemptSig = sig
        }
    }

    private fun shouldDispatchFirestoreTelemetry(
        uid: String,
        rawDeviceId: String,
        frame: JkTelemetryFrame,
        isRetry: Boolean
    ): Boolean {
        if (isFirestoreInQuotaCooldown()) return false
        if (isRetry) return true
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val keyPrefix = "$uid:$deviceId"
        val sig = FsTelemetrySignature(
            deviceId = deviceId,
            alarmMask = frame.alarmMask,
            chargeMosfetOn = frame.chargeMosfetOn,
            dischargeMosfetOn = frame.dischargeMosfetOn,
            balancerEnabled = frame.balancerEnabled,
            heatingActive = frame.heatingActive,
            chargerPlugged = frame.chargerPlugged,
            socPercent = frame.socPercent.coerceIn(0, 100)
        )
        val nowMono = SystemClock.elapsedRealtime()
        val digest = TelemetryMirrorDeduplicator.computeDigest(
            socPercent = frame.socPercent,
            packVoltageV = frame.packVoltageV,
            packCurrentA = frame.packCurrentA,
            packPowerW = frame.packPowerW,
            mosfetTempC = frame.mosfetTempC,
            batteryTemp1C = frame.batteryTemp1C,
            batteryTemp2C = frame.batteryTemp2C,
            chargeMosfetOn = frame.chargeMosfetOn,
            dischargeMosfetOn = frame.dischargeMosfetOn,
            alarmMask = frame.alarmMask
        )
        val opt = usageTracker.config.value
        if (!opt.firestoreSyncEnabled) {
            usageTracker.recordWriteAvoided(1L)
            return false
        }
        val baseIntervalMs = if (rtdb != null) FIRESTORE_MIRROR_TELEMETRY_INTERVAL_MS else FIRESTORE_TELEMETRY_INTERVAL_MS
        val fsIntervalMs = maxOf(baseIntervalMs, opt.firestoreMirrorIntervalMs)
        synchronized(fsThrottleLock) {
            if (lastFsThrottleKeyPrefix != keyPrefix) {
                lastFsThrottleKeyPrefix = keyPrefix
                lastFsAttemptMonoMs = nowMono
                lastFsAttemptSig = sig
                lastFsTelemetryDigest = digest
                return true
            }
            val prev = lastFsAttemptSig
            val significantChange = prev == null ||
                sig.alarmMask != prev.alarmMask ||
                sig.chargeMosfetOn != prev.chargeMosfetOn ||
                sig.dischargeMosfetOn != prev.dischargeMosfetOn ||
                sig.balancerEnabled != prev.balancerEnabled ||
                sig.heatingActive != prev.heatingActive ||
                sig.chargerPlugged != prev.chargerPlugged ||
                kotlin.math.abs(sig.socPercent - prev.socPercent) >= 5 ||
                (sig.socPercent <= 10 && prev.socPercent > 10)
            if (significantChange) {
                lastFsAttemptMonoMs = nowMono
                lastFsAttemptSig = sig
                lastFsTelemetryDigest = digest
                return true
            }
            val intervalElapsed = (nowMono - lastFsAttemptMonoMs) >= fsIntervalMs
            if (!intervalElapsed) {
                usageTracker.recordWriteAvoided(1L)
                return false
            }
            if (TelemetryMirrorDeduplicator.shouldSkip(lastFsTelemetryDigest, digest, opt.dedupeTelemetryWrites)) {
                usageTracker.recordWriteAvoided(1L)
                return false
            }
            lastFsAttemptMonoMs = nowMono
            lastFsAttemptSig = sig
            lastFsTelemetryDigest = digest
            return true
        }
    }

    private fun resetFsRegistrationCacheLocked(newUid: String?) {
        fsCacheUid = newUid
        lastFsRegisteredKey = null
        lastFsDevicePrefix = null
        fsShellRegisteredKeys.clear()
    }

    private fun resetRtdbRegistrationCacheLocked(newUid: String?) {
        rtdbCacheUid = newUid
        lastRtdbRegisteredKey = null
        lastRtdbDevicePrefix = null
        rtdbTelemetryRegisteredPrefixes.clear()
        rtdbOwnerWrittenPrefixes.clear()
        rtdbRegisteredDeviceNames.clear()
        rtdbShellRegisteredKeys.clear()
    }

    private suspend fun clearRegistrationCaches(expectedGeneration: Long, nextUid: String?) {
        fsRegMutex.withLock {
            if (authCacheGeneration == expectedGeneration || fsCacheUid != nextUid) {
                resetFsRegistrationCacheLocked(nextUid)
            }
        }
        rtdbRegMutex.withLock {
            if (authCacheGeneration == expectedGeneration || rtdbCacheUid != nextUid) {
                resetRtdbRegistrationCacheLocked(nextUid)
            }
        }
    }

    private fun handleAuthStateChanged(firebaseAuth: FirebaseAuth) {
        val user = firebaseAuth.currentUser
        val nextUid = user?.uid
        val nextVerified = user?.isEmailVerified == true
        var uidChanged = false
        var verificationJustEnabled = false
        var previousUid: String? = null
        var nextGeneration = 0L
        var pendingTarget: Pair<String, ((String, String, String, Long?) -> Unit)>? = null

        synchronized(authStateLock) {
            if (nextUid != lastObservedAuthUid) {
                uidChanged = true
                previousUid = lastObservedAuthUid
                lastObservedAuthUid = nextUid
                lastObservedVerified = nextVerified
                nextGeneration = ++authCacheGeneration
                detachCommandListenersLocked()
                seenCommands.clear()
                commandExpiresAtMs.clear()
            } else if (!lastObservedVerified && nextVerified) {
                verificationJustEnabled = true
                lastObservedVerified = true
            } else {
                lastObservedVerified = nextVerified
            }

            if (nextVerified && nextUid != null) {
                val targetDevice = registeredCommandRawDeviceId
                val targetCb = registeredCommandCallback
                val resolvedTargetId = targetDevice?.let { resolveCloudDeviceId(nextUid, it, "hardware_ble") }
                if (targetDevice != null && targetCb != null &&
                    (attachedCommandUid != nextUid ||
                        attachedCommandDeviceId != resolvedTargetId ||
                        (firestoreCommandListener == null && (!isFirestoreInQuotaCooldown() || rtdb == null)) ||
                        (rtdb != null && rtdbCommandListener == null))
                ) {
                    pendingTarget = targetDevice to targetCb
                }
            } else if (!nextVerified) {
                detachCommandListenersLocked()
            }
        }

        if (uidChanged) {
            usageTracker.recordAuthEvent(false)
            resetFirestoreThrottleState()
            cancelOfflineDrain()
            if (previousUid != null) {
                // Real sign-out or account switch: clear ONLY volatile in-memory buffers for strict UID isolation.
                // Persisted Room telemetry packets are NEVER deleted; they remain isolated under previousUid.
                clearOfflineBuffer()
                rtdbWorker.cancel()
                fsWorker.cancel()
            } else if (nextUid != null) {
                // Initial auth restoration: drop only mismatched volatile in-memory entries; Room queue untouched.
                clearMismatchedOwnerPendingData(nextUid)
            }
            refreshQueueStatsAsync()
            syncScope.launch {
                clearRegistrationCaches(nextGeneration, nextUid)
            }
            logWarn("Firebase Auth state changed (prevUid=${previousUid ?: "none"}, nextUid=${nextUid ?: "none"})")
        } else if (!nextVerified && nextUid != null) {
            // Same account temporarily unverified: pause writes while preserving buffered telemetry.
            cancelOfflineDrain()
            pauseWorkersAndPreserveInterrupted(nextUid)
        }

        when {
            user == null -> BleGatewayRuntime.setLastCloudError(null, channel = CHANNEL_AUTH)
            !user.isEmailVerified -> {
                val accountLabel = user.email?.takeIf { it.isNotBlank() } ?: user.uid
                BleGatewayRuntime.setLastCloudError(
                    "Firebase sync blocked: Google account ($accountLabel) email is not verified",
                    channel = CHANNEL_AUTH
                )
            }
            else -> BleGatewayRuntime.setLastCloudError(null, channel = CHANNEL_AUTH)
        }

        pendingTarget?.let { (rawDeviceId, callback) ->
            if (nextUid != null && !isPlaceholderOrDemoDeviceId(rawDeviceId)) {
                ensureRtdbServerOffsetListener()
                synchronized(authStateLock) {
                    if (auth?.currentUser?.uid == nextUid && auth?.currentUser?.isEmailVerified == true) {
                        attachCommandListenersLocked(nextUid, rawDeviceId, callback)
                    }
                }
            }
        }

        if (verificationJustEnabled && nextUid != null) {
            val regen = synchronized(authStateLock) { ++authCacheGeneration }
            syncScope.launch {
                clearRegistrationCaches(regen, nextUid)
            }
        }

        if (nextVerified && nextUid != null && networkAvailable) {
            logWarn("Verified auth ready — resuming live RTDB sync without historical replay")
            startOfflineBufferDrain()
        }

        if (uidChanged || verificationJustEnabled) {
            _authStateVersion.value = _authStateVersion.value + 1L
        }
        updateCloudSyncState()
    }

    private fun handleIdTokenChanged(firebaseAuth: FirebaseAuth) {
        val user = firebaseAuth.currentUser ?: return
        if (user.isEmailVerified) {
            BleGatewayRuntime.setLastCloudError(null, channel = CHANNEL_AUTH)
            needsAuthRecoveryRefresh = false
            ensureCommandListenersAttachedAfterReconnect()
            if (networkAvailable) {
                startOfflineBufferDrain()
            }
        }
        handleAuthStateChanged(firebaseAuth)
    }

    private fun ensureAuthStateListener() {
        if (!isFirebaseReady()) return
        val firebaseAuth = auth ?: return
        synchronized(authStateLock) {
            if (attachedAuthListener != null &&
                attachedIdTokenListener != null &&
                attachedAuthInstance === firebaseAuth
            ) {
                return
            }
            attachedAuthListener?.let { oldListener ->
                runCatching { attachedAuthInstance?.removeAuthStateListener(oldListener) }
            }
            attachedIdTokenListener?.let { oldTokenListener ->
                runCatching { attachedAuthInstance?.removeIdTokenListener(oldTokenListener) }
            }
            lastObservedAuthUid = firebaseAuth.currentUser?.uid
            lastObservedVerified = firebaseAuth.currentUser?.isEmailVerified == true
            val listener = FirebaseAuth.AuthStateListener { updatedAuth ->
                handleAuthStateChanged(updatedAuth)
            }
            val tokenListener = FirebaseAuth.IdTokenListener { updatedAuth ->
                handleIdTokenChanged(updatedAuth)
            }
            attachedAuthInstance = firebaseAuth
            attachedAuthListener = listener
            attachedIdTokenListener = tokenListener
            runCatching { firebaseAuth.addAuthStateListener(listener) }
            runCatching { firebaseAuth.addIdTokenListener(tokenListener) }
        }
    }

    private fun requireVerifiedUid(
        actionLabel: String,
        reportError: Boolean = true
    ): String? {
        ensureAuthStateListener()
        val user = auth?.currentUser
        if (user == null) {
            val msg = "Firebase $actionLabel skipped: operator not signed in"
            logWarn(msg)
            if (reportError) {
                BleGatewayRuntime.setLastCloudError(msg, channel = CHANNEL_AUTH)
            }
            return null
        }
        if (!user.isEmailVerified) {
            val accountLabel = user.email?.takeIf { it.isNotBlank() } ?: user.uid
            val msg = "Firebase $actionLabel blocked: Google account ($accountLabel) email is not verified"
            logWarn(msg)
            if (reportError) {
                BleGatewayRuntime.setLastCloudError(msg, channel = CHANNEL_AUTH)
            }
            return null
        }
        BleGatewayRuntime.setLastCloudError(null, channel = CHANNEL_AUTH)
        return user.uid
    }

    /**
     * Controlled on-demand Firebase ID token and verification-state refresh.
     * Never invoke inside recurring telemetry loops.
     */
    suspend fun refreshAuthToken(forceRefresh: Boolean = true): Boolean {
        ensureAuthStateListener()
        if (!networkAvailable) {
            logWarn("Firebase token refresh deferred: network unavailable")
            BleGatewayRuntime.setLastCloudError(
                "Offline — Firebase token refresh paused until connectivity returns",
                channel = CHANNEL_NETWORK
            )
            return false
        }
        val user = auth?.currentUser
        if (user == null) {
            BleGatewayRuntime.setLastCloudError(
                "Firebase token refresh skipped: operator not signed in",
                channel = CHANNEL_AUTH
            )
            return false
        }
        return try {
            withTimeout(WRITE_TIMEOUT_MS) {
                user.reload().await()
                user.getIdToken(forceRefresh).await()
            }
            val refreshedUser = auth?.currentUser
            if (refreshedUser == null || !refreshedUser.isEmailVerified) {
                val label = refreshedUser?.email?.takeIf { it.isNotBlank() } ?: refreshedUser?.uid ?: user.uid
                BleGatewayRuntime.setLastCloudError(
                    "Firebase token refreshed, but Google account ($label) email is still unverified",
                    channel = CHANNEL_AUTH
                )
                false
            } else {
                BleGatewayRuntime.setLastCloudError(null, channel = CHANNEL_AUTH)
                auth?.let { handleAuthStateChanged(it) }
                true
            }
        } catch (t: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            val msg = "Firebase ID token refresh timed out after $WRITE_TIMEOUT_MS ms"
            logWarn(msg, t)
            BleGatewayRuntime.setLastCloudError(msg, channel = CHANNEL_AUTH)
            false
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val detail = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            val msg = "Firebase ID token refresh failed: $detail"
            logWarn(msg, t)
            BleGatewayRuntime.setLastCloudError(msg, channel = CHANNEL_AUTH)
            false
        }
    }

    private fun chemistryFromCode(code: Int?): String = when (code) {
        1 -> "NCM"
        2 -> "LTO"
        else -> "LFP"
    }

    private fun logWarn(message: String, throwable: Throwable? = null) {
        runCatching {
            if (throwable != null) Log.w(TAG, message, throwable) else Log.w(TAG, message)
        }
    }

    private fun logError(message: String, throwable: Throwable? = null) {
        runCatching {
            if (throwable != null) Log.e(TAG, message, throwable) else Log.e(TAG, message)
        }
    }

    private suspend fun <T> runBoundedFirebaseOp(
        operation: String,
        channel: String,
        timeoutMs: Long = WRITE_TIMEOUT_MS,
        clearErrorOnSuccess: Boolean = true,
        block: suspend () -> T
    ): Result<T> {
        if (!networkAvailable) {
            BleGatewayRuntime.setLastCloudError(
                "Offline — buffering BLE telemetry locally",
                channel = CHANNEL_NETWORK
            )
            return Result.failure(IOException("Network unavailable — skipped $operation"))
        }
        return try {
            val value = withTimeout(timeoutMs) { block() }
            if (clearErrorOnSuccess) {
                BleGatewayRuntime.setLastCloudError(null, channel = channel)
            }
            Result.success(value)
        } catch (t: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            val msg = "$operation timed out after ${timeoutMs} ms"
            logWarn(msg, t)
            BleGatewayRuntime.setLastCloudError(msg, channel = channel)
            Result.failure(t)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            val detail = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            if ((channel == CHANNEL_FIRESTORE || channel == CHANNEL_COMMANDS_FIRESTORE) && isFirestoreQuotaError(detail)) {
                recordFirestoreQuotaExhaustion(detail)
            }
            if (isAuthOrPermissionErrorMessage(detail)) {
                needsAuthRecoveryRefresh = true
            }
            val msg = "$operation failed: $detail"
            logError(msg, t)
            BleGatewayRuntime.setLastCloudError(msg, channel = channel)
            Result.failure(t)
        }
    }

    /**
     * Non-blocking immediate trigger for every newly decoded BMS telemetry packet.
     * Launches independent latest-wins RTDB and Firestore workers concurrently so slower Firestore
     * RTT or stalls never delay real-time RTDB onValue stream updates.
     */
    fun enqueueTelemetrySync(
        rawDeviceId: String,
        frame: JkTelemetryFrame,
        deviceInfo: JkDeviceInfoFrame? = null,
        onFailure: ((JkTelemetryFrame) -> Unit)? = null,
        deviceInfoProvider: (() -> JkDeviceInfoFrame?)? = null,
        onSuccess: ((JkTelemetryFrame) -> Unit)? = null,
        includeRtdb: Boolean = true,
        includeFirestore: Boolean = true,
        onChannelResult: ((channel: String, frame: JkTelemetryFrame, ok: Boolean) -> Unit)? = null,
        isRetry: Boolean = false
    ) {
        if (!isFirebaseReady() || isDemoDeviceId(rawDeviceId)) {
            onFailure?.invoke(frame)
            if (includeRtdb && rtdb != null) onChannelResult?.invoke(CHANNEL_RTDB, frame, false)
            if (includeFirestore) onChannelResult?.invoke(CHANNEL_FIRESTORE, frame, false)
            return
        }
        if (deviceInfo != null) {
            latestDeviceInfoByDevice[rawDeviceId] = deviceInfo
        }
        val resolvedInfo = deviceInfoProvider?.invoke()?.also { latestDeviceInfoByDevice[rawDeviceId] = it }
            ?: deviceInfo
            ?: latestDeviceInfoByDevice[rawDeviceId]
        val effectiveInfoProvider: () -> JkDeviceInfoFrame? = {
            deviceInfoProvider?.invoke()?.also { latestDeviceInfoByDevice[rawDeviceId] = it }
                ?: deviceInfo
                ?: latestDeviceInfoByDevice[rawDeviceId]
        }

        if (!networkAvailable) {
            // Pause cloud writes while offline and retain genuine telemetry scoped strictly to the active UID.
            val currentUser = auth?.currentUser
            val ownerUid = currentUser?.uid?.takeIf { it.isNotBlank() } ?: lastObservedAuthUid?.takeIf { it.isNotBlank() }
            if (ownerUid != null) {
                bufferTelemetryFrameOffline(
                    rawDeviceId = rawDeviceId,
                    frame = frame,
                    deviceInfo = resolvedInfo,
                    ownerUid = ownerUid,
                    needsRtdb = includeRtdb && rtdb != null,
                    needsFirestore = includeFirestore
                )
            } else {
                logWarn(
                    "Quarantined/discarded offline telemetry frame seq=${frame.sequenceNumber} " +
                        "(device=$rawDeviceId): no authenticated ownerUid available"
                )
            }
            return
        }

        val verifiedUid = requireVerifiedUid("telemetry sync")
        if (verifiedUid == null) {
            // Retain genuine offline/unverified frames strictly tied to the signed-in account.
            val pendingOwnerUid = auth?.currentUser?.uid?.takeIf { it.isNotBlank() } ?: lastObservedAuthUid?.takeIf { it.isNotBlank() }
            if (pendingOwnerUid != null && !isRetry) {
                bufferTelemetryFrameOffline(
                    rawDeviceId = rawDeviceId,
                    frame = frame,
                    deviceInfo = resolvedInfo,
                    ownerUid = pendingOwnerUid,
                    needsRtdb = includeRtdb && rtdb != null,
                    needsFirestore = includeFirestore
                )
            }
            onFailure?.invoke(frame)
            if (includeRtdb && rtdb != null) onChannelResult?.invoke(CHANNEL_RTDB, frame, false)
            if (includeFirestore) onChannelResult?.invoke(CHANNEL_FIRESTORE, frame, false)
            return
        }

        // Always clear any stale volatile buffer entries and push live telemetry directly to RTDB.
        if (!offlineBuffer.isEmpty()) {
            offlineBuffer.clear()
        }

        val payload = PendingTelemetryPayload(
            rawDeviceId = rawDeviceId,
            frame = frame,
            deviceInfo = resolvedInfo,
            deviceInfoProvider = effectiveInfoProvider,
            onSuccess = { succeededFrame ->
                _lastSyncedWallMs.value = System.currentTimeMillis()
                onSuccess?.invoke(succeededFrame)
            },
            onFailure = onFailure,
            onChannelResult = onChannelResult,
            isRetry = isRetry,
            ownerUid = verifiedUid,
            onChannelFailure = { channel, failedFrame ->
                if (!networkAvailable || auth?.currentUser?.isEmailVerified != true) {
                    val currentUid = auth?.currentUser?.uid?.takeIf { it.isNotBlank() }
                    if (currentUid != null && currentUid != verifiedUid) {
                        logWarn(
                            "Discarded failed $channel frame seq=${failedFrame.sequenceNumber}: active account switched from $verifiedUid to $currentUid"
                        )
                    } else {
                        bufferTelemetryFrameOffline(
                            rawDeviceId = rawDeviceId,
                            frame = failedFrame,
                            deviceInfo = effectiveInfoProvider(),
                            ownerUid = verifiedUid,
                            needsRtdb = channel == CHANNEL_RTDB,
                            needsFirestore = channel == CHANNEL_FIRESTORE
                        )
                    }
                }
            }
        )

        if (includeRtdb && rtdb != null) {
            rtdbWorker.enqueue(payload)
        }
        if (includeFirestore && shouldDispatchFirestoreTelemetry(verifiedUid, rawDeviceId, frame, isRetry)) {
            fsWorker.enqueue(payload)
        }
        // Race guard: if network dropped right between our initial check and worker.enqueue(), capture it immediately.
        if (!networkAvailable) {
            pauseWorkersAndPreserveInterrupted(verifiedUid)
        }
    }

    private suspend fun ensureRtdbDeviceRegisteredIfNeeded(
        rawDeviceId: String,
        frame: JkTelemetryFrame,
        deviceInfo: JkDeviceInfoFrame?
    ): Boolean {
        if (!networkAvailable) return false
        val uid = requireVerifiedUid("RTDB device registration") ?: return false
        val database = rtdb ?: return true
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val chemistry = chemistryFromCode(frame.batteryTypeCode)
        val safeDeviceName = (deviceInfo?.deviceName?.trim()?.ifEmpty { null } ?: "JK-BMS").take(100)
        val cellCount = frame.cells.size.coerceIn(1, 32)
        val nominalAh = frame.nominalCapacityAh.coerceIn(1.0, 5000.0)
        val regKey = "$uid:$deviceId:$cellCount:$chemistry:$nominalAh:$safeDeviceName"

        return rtdbRegMutex.withLock {
            if (rtdbCacheUid != uid) {
                resetRtdbRegistrationCacheLocked(uid)
            }
            if (lastRtdbRegisteredKey == regKey) return@withLock true

            val root = database.reference.child("devices").child(deviceId)
            val devicePrefix = "$uid:$deviceId"
            if (!ensureRtdbOwnerNodeVerifiedLocked(database, uid, deviceId, devicePrefix, "ownerUid registration")) {
                lastRtdbRegisteredKey = null
                return@withLock false
            }

            val metaPayloadBase = mapOf(
                "deviceId" to deviceId,
                "ownerUid" to uid,
                "deviceName" to safeDeviceName,
                "chemistry" to chemistry,
                "cellCount" to cellCount,
                "nominalCapacityAh" to nominalAh
            )
            val metaRes = runBoundedFirebaseOp(
                operation = "RTDB meta registration ($deviceId)",
                channel = CHANNEL_RTDB
            ) {
                root.child("meta").setValue(
                    metaPayloadBase + ("updatedAt" to ServerValue.TIMESTAMP)
                ).await()
            }
            if (metaRes.isFailure) {
                lastRtdbRegisteredKey = null
                diagnoseRtdbPermissionFailure(uid, deviceId, "meta registration", metaRes.exceptionOrNull())
                return@withLock false
            }
            usageTracker.recordRtdbWrite(Utf8PayloadEstimator.estimateBytes(metaPayloadBase + ("updatedAt" to 0L)))

            lastRtdbRegisteredKey = regKey
            lastRtdbDevicePrefix = devicePrefix
            rtdbTelemetryRegisteredPrefixes.add(devicePrefix)
            rtdbRegisteredDeviceNames[devicePrefix] = safeDeviceName
            rtdbShellRegisteredKeys.add("$devicePrefix:$safeDeviceName")
            true
        }
    }

    private suspend fun diagnoseRtdbPermissionFailure(
        uid: String,
        deviceId: String,
        operation: String,
        cause: Throwable?
    ) {
        val msg = cause?.message ?: return
        if (!isAuthOrPermissionErrorMessage(msg)) return
        val email = auth?.currentUser?.email ?: "no-email"
        val verified = auth?.currentUser?.isEmailVerified == true
        val fsOwner = runCatching {
            withTimeout(WRITE_TIMEOUT_MS) {
                val doc = db?.collection("devices")?.document(deviceId)?.get()?.await()
                if (doc != null) usageTracker.recordFirestoreRead(1L)
                doc?.getString("ownerUid")
            }
        }.getOrNull()
        val rtdbOwner = runCatching {
            withTimeout(WRITE_TIMEOUT_MS) {
                val snap = rtdb?.reference?.child("devices")?.child(deviceId)?.child("ownerUid")?.get()?.await()
                if (snap != null) usageTracker.recordRtdbRead(Utf8PayloadEstimator.estimateBytes(snap.value))
                snap?.getValue(String::class.java)
            }
        }.getOrNull()
        val rtdbMetaOwner = runCatching {
            withTimeout(WRITE_TIMEOUT_MS) {
                val snap = rtdb?.reference?.child("devices")?.child(deviceId)?.child("meta")?.child("ownerUid")?.get()?.await()
                if (snap != null) usageTracker.recordRtdbRead(Utf8PayloadEstimator.estimateBytes(snap.value))
                snap?.getValue(String::class.java)
            }
        }.getOrNull()
        val diag = when {
            !verified ->
                "RTDB $operation denied for devices/$deviceId: Google account ($email / uid=$uid) email is not verified."
            fsOwner != null && fsOwner != uid ->
                "RTDB $operation PERMISSION_DENIED on devices/$deviceId ($RTDB_URL): Android signed-in UID ($uid / $email) does not match Firestore ownerUid ($fsOwner)."
            rtdbOwner != null && rtdbOwner != uid ->
                "RTDB $operation PERMISSION_DENIED on devices/$deviceId ($RTDB_URL): RTDB ownerUid ($rtdbOwner) != signed-in UID ($uid / $email)."
            rtdbMetaOwner != null && rtdbMetaOwner != uid ->
                "RTDB $operation PERMISSION_DENIED on devices/$deviceId ($RTDB_URL): RTDB meta/ownerUid ($rtdbMetaOwner) != signed-in UID ($uid / $email)."
            else ->
                "RTDB $operation PERMISSION_DENIED on devices/$deviceId ($RTDB_URL, db=$FIRESTORE_DATABASE_ID) for UID=$uid ($email, fsOwner=${fsOwner ?: "unknown"}): ${msg.take(140)}"
        }
        logError(diag, cause)
        BleGatewayRuntime.setLastCloudError(diag, channel = CHANNEL_RTDB)
    }

    private suspend fun ensureFirestoreDeviceRegisteredIfNeeded(
        rawDeviceId: String,
        frame: JkTelemetryFrame,
        deviceInfo: JkDeviceInfoFrame?
    ): Boolean {
        if (!networkAvailable) return false
        val uid = requireVerifiedUid("Firestore device registration") ?: return false
        val firestore = db ?: return false
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val chemistry = chemistryFromCode(frame.batteryTypeCode)
        val uartProto = (deviceInfo?.uart1Protocol?.trim()?.ifEmpty { null } ?: "001 - JK BMS RS485 Modbus V1.0").take(120)
        val safeDeviceName = (deviceInfo?.deviceName?.trim()?.ifEmpty { null } ?: "JK-BMS").take(100)
        val hwVersion = (deviceInfo?.hardwareVersion?.trim()?.ifEmpty { null } ?: "JK02").take(64)
        val swVersion = (deviceInfo?.softwareVersion?.trim()?.ifEmpty { null } ?: "BLE").take(64)
        val cellCount = frame.cells.size.coerceIn(1, 32)
        val nominalAh = frame.nominalCapacityAh.coerceIn(1.0, 5000.0)
        val regKey = "$uid:$deviceId:$cellCount:$chemistry:$nominalAh:$safeDeviceName:$hwVersion:$swVersion:$uartProto"

        return fsRegMutex.withLock {
            if (fsCacheUid != uid) {
                resetFsRegistrationCacheLocked(uid)
            }
            if (lastFsRegisteredKey == regKey) return@withLock true

            val devicePayload = hashMapOf<String, Any>(
                "deviceId" to deviceId,
                "ownerUid" to uid,
                "deviceName" to safeDeviceName,
                "hardwareVersion" to hwVersion,
                "softwareVersion" to swVersion,
                "chemistry" to chemistry,
                "cellCount" to cellCount,
                "nominalCapacityAh" to nominalAh,
                "uart1Protocol" to uartProto,
                "sourceMode" to "hardware_ble",
                "updatedAt" to FieldValue.serverTimestamp()
            )

            val docRef = firestore.collection("devices").document(deviceId)
            val snapRes = runBoundedFirebaseOp(
                operation = "Firestore device read ($deviceId)",
                channel = CHANNEL_FIRESTORE,
                clearErrorOnSuccess = false
            ) {
                docRef.get().await()
            }
            val snap = snapRes.getOrNull() ?: return@withLock false
            usageTracker.recordFirestoreRead(1L)
            if (snap.exists()) {
                val existingOwner = snap.getString("ownerUid")?.trim()
                if (!existingOwner.isNullOrBlank() && existingOwner != uid) {
                    val diag = "Firestore device registration blocked on devices/$deviceId: existing ownerUid ($existingOwner) != signed-in UID ($uid). Refusing to overwrite."
                    logError(diag)
                    BleGatewayRuntime.setLastCloudError(diag, channel = CHANNEL_FIRESTORE)
                    return@withLock false
                }
            }

            val writeRes = runBoundedFirebaseOp(
                operation = "Firestore device registration ($deviceId)",
                channel = CHANNEL_FIRESTORE
            ) {
                if (!snap.exists()) {
                    devicePayload["createdAt"] = FieldValue.serverTimestamp()
                    docRef.set(devicePayload).await()
                } else {
                    devicePayload.remove("deviceId")
                    devicePayload.remove("ownerUid")
                    docRef.update(devicePayload).await()
                }
            }
            if (writeRes.isFailure) return@withLock false
            usageTracker.recordFirestoreWrite(1L)

            lastFsRegisteredKey = regKey
            lastFsDevicePrefix = "$uid:$deviceId"
            fsShellRegisteredKeys.add("$uid:$deviceId:$safeDeviceName")
            true
        }
    }

    private suspend fun ensureGatewayFirestoreShellIfNeeded(
        uid: String,
        deviceId: String,
        safeName: String,
        hasExplicitName: Boolean
    ) {
        val firestore = db ?: return
        val shellKey = "$uid:$deviceId:$safeName"
        val devicePrefix = "$uid:$deviceId"
        fsRegMutex.withLock {
            if (fsCacheUid != uid) {
                resetFsRegistrationCacheLocked(uid)
            }
            if (fsShellRegisteredKeys.contains(shellKey)) return@withLock
            if (!hasExplicitName && lastFsDevicePrefix == devicePrefix) return@withLock

            val docRef = firestore.collection("devices").document(deviceId)
            val snap = runBoundedFirebaseOp(
                operation = "Firestore gateway shell read ($deviceId)",
                channel = CHANNEL_FIRESTORE,
                clearErrorOnSuccess = false
            ) {
                docRef.get().await()
            }.getOrNull() ?: return@withLock
            usageTracker.recordFirestoreRead(1L)

            var didWrite = false
            val writeRes = runBoundedFirebaseOp(
                operation = "Firestore gateway shell write ($deviceId)",
                channel = CHANNEL_FIRESTORE
            ) {
                if (!snap.exists()) {
                    docRef.set(
                        hashMapOf<String, Any>(
                            "deviceId" to deviceId,
                            "ownerUid" to uid,
                            "deviceName" to safeName,
                            "hardwareVersion" to "JK02",
                            "softwareVersion" to "BLE",
                            "chemistry" to "LFP",
                            "cellCount" to 8,
                            "nominalCapacityAh" to 100.0,
                            "uart1Protocol" to "001 - JK BMS RS485 Modbus V1.0",
                            "sourceMode" to "hardware_ble",
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                    didWrite = true
                } else if (hasExplicitName) {
                    docRef.update(
                        mapOf(
                            "deviceName" to safeName,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                    didWrite = true
                }
            }
            if (writeRes.isSuccess) {
                if (didWrite) usageTracker.recordFirestoreWrite(1L)
                fsShellRegisteredKeys.add(shellKey)
            }
        }
    }

    /**
     * Verifies `devices/{deviceId}/ownerUid` in RTDB using read-before-write so an existing matching
     * ownerUid is never unnecessarily rewritten and a different existing ownerUid is never overwritten.
     */
    private suspend fun ensureRtdbOwnerNodeVerifiedLocked(
        database: FirebaseDatabase,
        uid: String,
        deviceId: String,
        devicePrefix: String,
        operationLabel: String
    ): Boolean {
        if (rtdbOwnerWrittenPrefixes.contains(devicePrefix)) return true
        val ownerRef = database.reference.child("devices").child(deviceId).child("ownerUid")

        val readRes = runBoundedFirebaseOp(
            operation = "RTDB ownerUid read ($deviceId)",
            channel = CHANNEL_RTDB,
            clearErrorOnSuccess = false
        ) {
            ownerRef.get().await()
        }
        val existingSnap = readRes.getOrNull()
        if (existingSnap != null) {
            usageTracker.recordRtdbRead(Utf8PayloadEstimator.estimateBytes(existingSnap.value))
        }
        if (existingSnap != null && existingSnap.exists()) {
            val existingOwner = existingSnap.getValue(String::class.java)?.trim()
            if (existingOwner == uid) {
                rtdbOwnerWrittenPrefixes.add(devicePrefix)
                return true
            }
            if (!existingOwner.isNullOrBlank()) {
                val diag = "RTDB $operationLabel blocked on devices/$deviceId ($RTDB_URL): existing RTDB ownerUid ($existingOwner) != Android signed-in UID ($uid). Refusing to overwrite."
                logError(diag)
                BleGatewayRuntime.setLastCloudError(diag, channel = CHANNEL_RTDB)
                return false
            }
        }

        // Only write ownerUid when missing or unreadable (guarded server-side by !data.exists() && newData.val() == auth.uid).
        val ownerRes = runBoundedFirebaseOp(
            operation = "RTDB ownerUid write ($deviceId)",
            channel = CHANNEL_RTDB,
            clearErrorOnSuccess = true
        ) {
            ownerRef.setValue(uid).await()
        }
        if (ownerRes.isFailure) {
            rtdbOwnerWrittenPrefixes.remove(devicePrefix)
            diagnoseRtdbPermissionFailure(uid, deviceId, operationLabel, ownerRes.exceptionOrNull())
            return false
        }
        usageTracker.recordRtdbWrite(Utf8PayloadEstimator.estimateBytes(uid))
        rtdbOwnerWrittenPrefixes.add(devicePrefix)
        return true
    }

    private suspend fun ensureGatewayRtdbShellIfNeeded(
        uid: String,
        deviceId: String,
        safeName: String,
        hasExplicitName: Boolean
    ): Boolean {
        val database = rtdb ?: return false
        val devicePrefix = "$uid:$deviceId"
        val shellKey = "$devicePrefix:$safeName"
        return rtdbRegMutex.withLock {
            if (rtdbCacheUid != uid) {
                resetRtdbRegistrationCacheLocked(uid)
            }
            if (rtdbShellRegisteredKeys.contains(shellKey)) return@withLock true
            if (!hasExplicitName && (lastRtdbDevicePrefix == devicePrefix || rtdbTelemetryRegisteredPrefixes.contains(devicePrefix))) {
                return@withLock true
            }

            val root = database.reference.child("devices").child(deviceId)
            if (!ensureRtdbOwnerNodeVerifiedLocked(database, uid, deviceId, devicePrefix, "gateway ownerUid write")) {
                return@withLock false
            }

            if (rtdbTelemetryRegisteredPrefixes.contains(devicePrefix)) {
                // Real telemetry already wrote cellCount, chemistry, and nominalCapacityAh;
                // never overwrite meta with defaults. Only upgrade generic placeholder name if needed.
                val registeredName = rtdbRegisteredDeviceNames[devicePrefix]
                val isPlaceholderName = registeredName.isNullOrBlank() ||
                    registeredName == "JK-BMS" ||
                    registeredName == "JK-BMS Gateway"
                if (hasExplicitName && isPlaceholderName && safeName != registeredName) {
                    val nameUpdateRes = runBoundedFirebaseOp(
                        operation = "RTDB gateway deviceName update ($deviceId)",
                        channel = CHANNEL_RTDB
                    ) {
                        root.child("meta").updateChildren(
                            mapOf(
                                "deviceName" to safeName,
                                "updatedAt" to ServerValue.TIMESTAMP
                            )
                        ).await()
                    }
                    if (nameUpdateRes.isFailure) return@withLock false
                    usageTracker.recordRtdbWrite(
                        Utf8PayloadEstimator.estimateBytes(mapOf("deviceName" to safeName, "updatedAt" to 0L))
                    )
                    rtdbRegisteredDeviceNames[devicePrefix] = safeName
                }
                rtdbShellRegisteredKeys.add(shellKey)
                return@withLock true
            }

            val metaSnapRes = runBoundedFirebaseOp(
                operation = "RTDB gateway meta read ($deviceId)",
                channel = CHANNEL_RTDB,
                clearErrorOnSuccess = false
            ) {
                root.child("meta").get().await()
            }
            val metaSnap = metaSnapRes.getOrNull() ?: return@withLock false
            usageTracker.recordRtdbRead(Utf8PayloadEstimator.estimateBytes(metaSnap.value))

            if (metaSnap.exists()) {
                // Existing persisted RTDB metadata may contain real pack cellCount/chemistry/capacity;
                // preserve all existing fields and only fill a missing/placeholder deviceName if provided.
                val existingName = metaSnap.child("deviceName").getValue(String::class.java)?.trim()
                val isPlaceholderName = existingName.isNullOrBlank() ||
                    existingName == "JK-BMS" ||
                    existingName == "JK-BMS Gateway"
                if (hasExplicitName && isPlaceholderName && safeName != existingName) {
                    val updateRes = runBoundedFirebaseOp(
                        operation = "RTDB gateway deviceName patch ($deviceId)",
                        channel = CHANNEL_RTDB
                    ) {
                        root.child("meta").updateChildren(
                            mapOf(
                                "deviceName" to safeName,
                                "updatedAt" to ServerValue.TIMESTAMP
                            )
                        ).await()
                    }
                    if (updateRes.isFailure) return@withLock false
                    usageTracker.recordRtdbWrite(
                        Utf8PayloadEstimator.estimateBytes(mapOf("deviceName" to safeName, "updatedAt" to 0L))
                    )
                    rtdbRegisteredDeviceNames[devicePrefix] = safeName
                } else {
                    if (!existingName.isNullOrBlank()) {
                        rtdbRegisteredDeviceNames[devicePrefix] = existingName
                    }
                    BleGatewayRuntime.setLastCloudError(null, channel = CHANNEL_RTDB)
                }
                rtdbShellRegisteredKeys.add(shellKey)
                return@withLock true
            }

            val gatewayMetaBase = mapOf(
                "deviceId" to deviceId,
                "ownerUid" to uid,
                "deviceName" to safeName,
                "chemistry" to "LFP",
                "cellCount" to 8,
                "nominalCapacityAh" to 100.0
            )
            val metaRes = runBoundedFirebaseOp(
                operation = "RTDB gateway meta write ($deviceId)",
                channel = CHANNEL_RTDB
            ) {
                root.child("meta").setValue(
                    gatewayMetaBase + ("updatedAt" to ServerValue.TIMESTAMP)
                ).await()
            }
            if (metaRes.isFailure) return@withLock false
            usageTracker.recordRtdbWrite(Utf8PayloadEstimator.estimateBytes(gatewayMetaBase + ("updatedAt" to 0L)))
            rtdbRegisteredDeviceNames[devicePrefix] = safeName
            rtdbShellRegisteredKeys.add(shellKey)
            true
        }
    }

    suspend fun syncGatewayStatus(
        rawDeviceId: String,
        bleState: String,
        gatewayOnline: Boolean,
        samplingHz: Double,
        deviceName: String? = null,
        syncFirestore: Boolean = true
    ) {
        if (!isFirebaseReady() || isPlaceholderOrDemoDeviceId(rawDeviceId)) return
        if (!networkAvailable) {
            synchronized(offlineBufferLock) {
                pendingGatewayStatus = PendingStatusSync(
                    rawDeviceId = rawDeviceId,
                    bleState = bleState,
                    gatewayOnline = gatewayOnline,
                    samplingHz = samplingHz,
                    deviceName = deviceName,
                    ownerUid = auth?.currentUser?.uid ?: lastObservedAuthUid
                )
            }
            return
        }
        val uid = requireVerifiedUid("gateway status sync") ?: run {
            val ownerUid = auth?.currentUser?.uid ?: lastObservedAuthUid
            if (ownerUid != null) {
                synchronized(offlineBufferLock) {
                    pendingGatewayStatus = PendingStatusSync(
                        rawDeviceId = rawDeviceId,
                        bleState = bleState,
                        gatewayOnline = gatewayOnline,
                        samplingHz = samplingHz,
                        deviceName = deviceName,
                        ownerUid = ownerUid
                    )
                }
            }
            return
        }
        val firestore = db
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val safeBleState = GatewayStatusLogic.sanitizeBleState(bleState)
        val safeSamplingHz = GatewayStatusLogic.sanitizeSamplingHz(samplingHz)
        val hasExplicitName = !deviceName.isNullOrBlank()
        val safeName = (deviceName?.trim()?.ifEmpty { null } ?: "JK-BMS Gateway").take(100)

        val fsStatus = hashMapOf<String, Any>(
            "deviceId" to deviceId,
            "ownerUid" to uid,
            "bleState" to safeBleState,
            "gatewayOnline" to gatewayOnline,
            "samplingHz" to safeSamplingHz,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        val rtdbStatus = hashMapOf<String, Any>(
            "deviceId" to deviceId,
            "ownerUid" to uid,
            "bleState" to safeBleState,
            "gatewayOnline" to gatewayOnline,
            "samplingHz" to safeSamplingHz,
            "updatedAt" to ServerValue.TIMESTAMP
        )

        val latestFrame = latestBoundTelemetryRepo?.latestTelemetry?.value
        val latestInfo = latestBoundTelemetryRepo?.deviceInfo?.value ?: latestDeviceInfoByDevice[rawDeviceId]
        val protoVariant = (latestInfo?.inferredProtocolVersion ?: latestFrame?.protocolVersion ?: JkProtocolVersion.JK02_32S).name.take(48)
        val uptimeSec = latestInfo?.uptimeSeconds?.takeIf { it > 0L } ?: latestFrame?.runtimeSeconds ?: 0L
        val uptimeFormatted = formatUptimeShort(uptimeSec).take(48)
        val fsConnection = hashMapOf<String, Any>(
            "deviceId" to deviceId,
            "ownerUid" to uid,
            "protocolVariant" to protoVariant,
            "uptimeFormatted" to uptimeFormatted,
            "updatedAt" to FieldValue.serverTimestamp()
        )

        val shouldSyncFs = firestore != null && syncFirestore && (rtdb == null || !isFirestoreInQuotaCooldown())
        if (shouldSyncFs) {
            syncScope.launch {
                runCatching {
                    ensureGatewayFirestoreShellIfNeeded(uid, deviceId, safeName, hasExplicitName)
                    val fsWriteRes = runBoundedFirebaseOp(
                        operation = "Firestore gateway status write ($deviceId)",
                        channel = CHANNEL_FIRESTORE
                    ) {
                        firestore.collection("devices").document(deviceId)
                            .collection("status").document("gateway")
                            .set(fsStatus)
                            .await()
                        usageTracker.recordFirestoreWrite(1L)
                        if (latestFrame != null || latestInfo != null) {
                            firestore.collection("devices").document(deviceId)
                                .collection("connection").document("ble")
                                .set(fsConnection)
                                .await()
                            usageTracker.recordFirestoreWrite(1L)
                        }
                    }
                    if (fsWriteRes.isSuccess) {
                        val fsNowMono = SystemClock.elapsedRealtime()
                        val fsNowWall = System.currentTimeMillis()
                        lastFsStatusSyncedMonoMs = fsNowMono
                        lastHeartbeatFsWallMs = fsNowWall
                        if (rtdb == null) {
                            lastGatewayStatusSyncedMonoMs = fsNowMono
                        }
                    }
                }
            }
        }

        val database = rtdb ?: return
        statusSyncMutex.withLock {
            val devicePrefix = "$uid:$deviceId"
            val ownerReady = rtdbRegMutex.withLock {
                if (rtdbCacheUid != uid) {
                    resetRtdbRegistrationCacheLocked(uid)
                }
                ensureRtdbOwnerNodeVerifiedLocked(database, uid, deviceId, devicePrefix, "gateway status ownerUid check")
            }
            if (!ownerReady) {
                return@withLock
            }
            // Best-effort meta shell sync; never abort status/gateway updates if optional meta fails.
            runCatching {
                ensureGatewayRtdbShellIfNeeded(uid, deviceId, safeName, hasExplicitName)
            }
            val writeRes = runBoundedFirebaseOp(
                operation = "RTDB gateway status write ($deviceId)",
                channel = CHANNEL_RTDB
            ) {
                database.reference
                    .child("devices").child(deviceId)
                    .child("status").child("gateway")
                    .setValue(rtdbStatus)
                    .await()
            }
            if (writeRes.isFailure) {
                diagnoseRtdbPermissionFailure(uid, deviceId, "gateway status write", writeRes.exceptionOrNull())
            } else {
                val estStatusBytes = Utf8PayloadEstimator.estimateBytes(
                    rtdbStatus.mapValues { (k, v) -> if (k == "updatedAt" || k == "lastHeartbeatAt") 0L else v }
                )
                usageTracker.recordRtdbWrite(estStatusBytes)
                val nowMono = SystemClock.elapsedRealtime()
                val nowWall = System.currentTimeMillis()
                lastRtdbStatusSyncedMonoMs = nowMono
                lastHeartbeatRtdbWallMs = nowWall
                lastRtdbSyncedBleState = safeBleState
                lastRtdbSyncedGatewayOnline = gatewayOnline
                lastGatewayStatusSyncedMonoMs = nowMono
            }
        }
    }

    private fun formatUptimeShort(seconds: Long): String {
        if (seconds <= 0L) return "--"
        val days = seconds / 86_400L
        val hours = (seconds % 86_400L) / 3_600L
        val mins = (seconds % 3_600L) / 60L
        return when {
            days > 0L -> "${days}d ${hours}h ${mins}m"
            hours > 0L -> "${hours}h ${mins}m"
            else -> "${mins}m"
        }
    }

    fun markGatewayOfflineAsync(rawDeviceId: String) {
        syncScope.launch {
            syncGatewayStatus(
                rawDeviceId = rawDeviceId,
                bleState = "disconnected",
                gatewayOnline = false,
                samplingHz = 0.0
            )
        }
    }

    private fun buildTelemetryFields(
        uid: String,
        deviceId: String,
        frame: JkTelemetryFrame
    ): HashMap<String, Any> {
        val clampedPackV = frame.packVoltageV.coerceIn(0.0, 200.0)
        val safeCells = frame.cells.take(32).map { it.voltageV }.ifEmpty { listOf(clampedPackV) }
        val fields = hashMapOf<String, Any>(
            "deviceId" to deviceId,
            "ownerUid" to uid,
            "sourceMode" to "hardware_ble",
            "socPercent" to frame.socPercent.coerceIn(0, 100),
            "packVoltageV" to clampedPackV,
            "packCurrentA" to frame.packCurrentA.coerceIn(-1000.0, 1000.0),
            "packPowerW" to frame.packPowerW.coerceIn(-100000.0, 100000.0),
            "remainingCapacityAh" to frame.remainingCapacityAh,
            "nominalCapacityAh" to frame.nominalCapacityAh.coerceIn(0.0, 5000.0),
            "mosfetTempC" to frame.mosfetTempC,
            "batteryTemp1C" to frame.batteryTemp1C,
            "cellAvgV" to frame.cellAvgV,
            "cellMaxV" to (safeCells.maxOrNull() ?: clampedPackV),
            "cellMinV" to (safeCells.minOrNull() ?: clampedPackV),
            "cellDiffMv" to frame.cellDiffMv,
            "balancingCurrentA" to frame.balancingCurrentA,
            "chargeMosfetOn" to frame.chargeMosfetOn,
            "dischargeMosfetOn" to frame.dischargeMosfetOn,
            "balancerEnabled" to frame.balancerEnabled,
            "isBalancingActive" to (frame.balanceActionCode != 0 && kotlin.math.abs(frame.balancingCurrentA) > 0.01),
            "cellVoltagesV" to safeCells,
            "alarmCount" to Integer.bitCount(frame.alarmMask)
        )
        frame.cycleCount?.takeIf { it in 0L..Jk02Protocol.MAX_VALID_CYCLE_COUNT }?.let { validCycles ->
            fields["cycleCount"] = validCycles
        }
        if (frame.sohPercent in 1..100) {
            fields["sohPercent"] = frame.sohPercent
        }
        frame.batteryTemp2C?.takeIf { it.isFinite() }?.let { temp2 ->
            fields["batteryTemp2C"] = temp2
        }
        return fields
    }

    suspend fun pushTelemetryRtdbImmediate(
        rawDeviceId: String,
        frame: JkTelemetryFrame
    ): Boolean {
        val uid = requireVerifiedUid("RTDB telemetry write") ?: return false
        val database = rtdb ?: return false
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val tStart = SystemClock.elapsedRealtime()
        val baseFields = buildTelemetryFields(uid, deviceId, frame)
        val rtdbPayload = HashMap(baseFields).apply {
            put("updatedAt", ServerValue.TIMESTAMP)
        }
        val res = runBoundedFirebaseOp(
            operation = "RTDB telemetry write ($deviceId, seq=${frame.sequenceNumber})",
            channel = CHANNEL_RTDB
        ) {
            database.reference
                .child("devices").child(deviceId)
                .child("telemetry").child("latest")
                .setValue(rtdbPayload)
                .await()
        }
        if (res.isSuccess) {
            val nowMono = SystemClock.elapsedRealtime()
            val dt = (nowMono - tStart).coerceAtLeast(1L)
            lastRtdbPublishMonoMs = nowMono
            lastRtdbUploadLatencyMs = dt
            lastUploadLatencyMs = dt
            lastPublishedWallMs = System.currentTimeMillis()
            usageTracker.recordRtdbWrite(Utf8PayloadEstimator.estimateBytes(baseFields + ("updatedAt" to 0L)))
            return true
        }
        return false
    }

    suspend fun pushTelemetryFirestoreImmediate(
        rawDeviceId: String,
        frame: JkTelemetryFrame
    ): Boolean {
        val uid = requireVerifiedUid("Firestore telemetry write") ?: return false
        val firestore = db ?: return false
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val tStart = SystemClock.elapsedRealtime()
        val firestorePayload = buildTelemetryFields(uid, deviceId, frame).apply {
            put("updatedAt", FieldValue.serverTimestamp())
        }
        val res = runBoundedFirebaseOp(
            operation = "Firestore telemetry write ($deviceId, seq=${frame.sequenceNumber})",
            channel = CHANNEL_FIRESTORE
        ) {
            firestore.collection("devices").document(deviceId)
                .collection("telemetry").document("latest")
                .set(firestorePayload)
                .await()
        }
        if (res.isSuccess) {
            val dt = (SystemClock.elapsedRealtime() - tStart).coerceAtLeast(1L)
            lastFirestoreUploadLatencyMs = dt
            if (lastRtdbUploadLatencyMs == null) {
                lastUploadLatencyMs = dt
            }
            lastPublishedWallMs = System.currentTimeMillis()
            usageTracker.recordFirestoreWrite(1L)
            return true
        }
        return false
    }

    private fun isAuthOrPermissionErrorMessage(message: String?): Boolean {
        if (message.isNullOrBlank()) return false
        val upper = message.uppercase()
        return upper.contains("PERMISSION_DENIED") ||
            upper.contains("UNAUTHENTICATED") ||
            upper.contains("EMAIL IS NOT VERIFIED") ||
            upper.contains("MISSING OR INSUFFICIENT PERMISSIONS")
    }

    /**
     * Uploads a single durable telemetry packet to Firestore using its immutable, rules-compliant
     * idempotent event ID (`devices/{deviceId}/telemetry/{eventId}`).
     * Returns [DurableUploadResult.Confirmed] strictly after Firestore acknowledges write success.
     */
    suspend fun pushTelemetryEventIdempotent(
        rawDeviceId: String,
        eventId: String,
        frame: JkTelemetryFrame
    ): DurableUploadResult {
        val uid = requireVerifiedUid("Firestore durable telemetry write")
            ?: return DurableUploadResult.Failed(
                errorMessage = "Verified Firebase Auth UID unavailable",
                authOrPermissionError = true
            )
        val firestore = db
            ?: return DurableUploadResult.Failed(
                errorMessage = "Firestore is not initialized",
                authOrPermissionError = false
            )
        val safeEventId = sanitizeId(eventId)
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val tStart = SystemClock.elapsedRealtime()
        val firestorePayload = buildTelemetryFields(uid, deviceId, frame).apply {
            put("updatedAt", FieldValue.serverTimestamp())
        }
        val res = runBoundedFirebaseOp(
            operation = "Firestore event write ($deviceId/$safeEventId, seq=${frame.sequenceNumber})",
            channel = CHANNEL_FIRESTORE
        ) {
            firestore.collection("devices").document(deviceId)
                .collection("telemetry").document(safeEventId)
                .set(firestorePayload)
                .await()
        }
        return if (res.isSuccess) {
            val dt = (SystemClock.elapsedRealtime() - tStart).coerceAtLeast(1L)
            lastFirestoreUploadLatencyMs = dt
            if (lastRtdbUploadLatencyMs == null) {
                lastUploadLatencyMs = dt
            }
            lastPublishedWallMs = System.currentTimeMillis()
            usageTracker.recordFirestoreWrite(1L)
            DurableUploadResult.Confirmed
        } else {
            val err = res.exceptionOrNull()
            val isAuthCode = (err as? FirebaseFirestoreException)?.let {
                it.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                    it.code == FirebaseFirestoreException.Code.UNAUTHENTICATED
            } ?: false
            val msg = err?.message ?: err?.javaClass?.simpleName ?: "Firestore write failed"
            DurableUploadResult.Failed(
                errorMessage = msg,
                authOrPermissionError = isAuthCode || isAuthOrPermissionErrorMessage(msg)
            )
        }
    }

    suspend fun pushTelemetryImmediate(
        rawDeviceId: String,
        frame: JkTelemetryFrame
    ): Boolean = coroutineScope {
        val rtdbJob = if (rtdb != null) async { pushTelemetryRtdbImmediate(rawDeviceId, frame) } else null
        val fsJob = async { pushTelemetryFirestoreImmediate(rawDeviceId, frame) }
        val fsOk = fsJob.await()
        val rtdbOk = rtdbJob?.await() ?: true
        fsOk && rtdbOk
    }

    suspend fun syncConfigurationSettings(
        rawDeviceId: String,
        settings: JkSettingsFrame,
        deviceInfo: JkDeviceInfoFrame?,
        batteryTypeCode: Int?
    ) {
        if (!isFirebaseReady() || isPlaceholderOrDemoDeviceId(rawDeviceId)) return
        if (!networkAvailable) {
            synchronized(offlineBufferLock) {
                pendingConfigSync = PendingConfigSync(
                    rawDeviceId = rawDeviceId,
                    settings = settings,
                    deviceInfo = deviceInfo,
                    batteryTypeCode = batteryTypeCode,
                    ownerUid = auth?.currentUser?.uid ?: lastObservedAuthUid
                )
            }
            return
        }
        val uid = requireVerifiedUid("configuration sync") ?: run {
            val ownerUid = auth?.currentUser?.uid ?: lastObservedAuthUid
            if (ownerUid != null) {
                synchronized(offlineBufferLock) {
                    pendingConfigSync = PendingConfigSync(
                        rawDeviceId = rawDeviceId,
                        settings = settings,
                        deviceInfo = deviceInfo,
                        batteryTypeCode = batteryTypeCode,
                        ownerUid = ownerUid
                    )
                }
            }
            return
        }
        val firestore = db ?: return
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val is32s = settings.protocolVersion == JkProtocolVersion.JK02_32S
        val chemistry = chemistryFromCode(batteryTypeCode)

        val paramMap = hashMapOf<String, Any>(
            "battery_chemistry" to chemistry,
            "charge_mosfet" to settings.chargeSwitchOn,
            "discharge_mosfet" to settings.dischargeSwitchOn,
            "cell_count" to settings.cellCount,
            "battery_capacity" to settings.nominalCapacityAh,
            "balancer_enabled" to settings.balancerSwitchOn,
            "balance_trigger_diff" to settings.balanceTriggerVoltageV,
            "balance_start_voltage" to settings.balanceStartVoltageV,
            "max_balance_current" to settings.maxBalanceCurrentA,
            "cell_ovp" to settings.cellOvpV,
            "cell_ovpr" to settings.cellOvprV,
            "cell_uvp" to settings.cellUvpV,
            "cell_uvpr" to settings.cellUvprV,
            "power_off_voltage" to settings.powerOffVoltageV,
            "cont_charge_current" to settings.maxChargeCurrentA,
            "charge_ocp_delay" to settings.chargeOcpDelayS,
            "charge_ocp_recovery" to settings.chargeOcpRecoveryTimeS,
            "cont_discharge_current" to settings.maxDischargeCurrentA,
            "discharge_ocp_delay" to settings.dischargeOcpDelayS,
            "discharge_ocp_recovery" to settings.dischargeOcpRecoveryTimeS,
            "scp_recovery_time" to settings.scpRecoveryTimeS,
            "scp_delay" to settings.scpDelayUs,
            "charge_otp" to settings.chargeOtpC,
            "charge_otp_recovery" to settings.chargeOtpRecoveryC,
            "charge_utp" to settings.chargeUtpC,
            "charge_utp_recovery" to settings.chargeUtpRecoveryC,
            "discharge_otp" to settings.dischargeOtpC,
            "discharge_otp_recovery" to settings.dischargeOtpRecoveryC,
            "mosfet_otp" to settings.mosfetOtpC,
            "mosfet_otp_recovery" to settings.mosfetOtpRecoveryC
        )

        if (is32s) {
            paramMap["cell_rcv"] = settings.cellRequestChargeVoltageV
            paramMap["cell_rfv"] = settings.cellRequestFloatVoltageV
            paramMap["soc_100_voltage"] = settings.soc100VoltageV
            paramMap["soc_0_voltage"] = settings.soc0VoltageV
            paramMap["smart_sleep_voltage"] = settings.smartSleepVoltageV
            settings.deviceAddress?.let { paramMap["device_address"] = it }
            settings.dischargeUtpC?.let { paramMap["discharge_utp"] = it }
            settings.dischargeUtpRecoveryC?.let { paramMap["discharge_utp_recovery"] = it }
            settings.smartSleepEnabled?.let { paramMap["smart_sleep_enabled"] = it }
            settings.smartSleepDelayH?.let { paramMap["smart_sleep_hours"] = it }
            settings.displayAlwaysOn?.let { paramMap["lcd_always_on"] = it }
            settings.heatingEnabled?.let { paramMap["heating_enabled"] = it }
            settings.disablePclModule?.let { paramMap["disable_pcl_module"] = it }
            settings.dryAlarmIntermittent?.let { paramMap["intermittent_alarm"] = it }
        }
        deviceInfo?.serialNumber?.takeIf { it.isNotBlank() }?.let { paramMap["battery_id"] = it }
        deviceInfo?.uart1Protocol?.takeIf { it.isNotBlank() }?.let { paramMap["uart1_protocol"] = it }
        deviceInfo?.canProtocol?.takeIf { it.isNotBlank() }?.let { paramMap["can_bus_protocol"] = it }

        val safeCellCount = settings.cellCount.coerceIn(1, 32)
        val safeNominalCapacityAh = if (settings.nominalCapacityAh.isFinite()) {
            settings.nominalCapacityAh.coerceIn(1.0, 5000.0)
        } else {
            100.0
        }

        val configDedupeKey = "$uid:$deviceId"
        val configSignatureEntries = HashMap<String, String>(paramMap.size + 4).apply {
            put("deviceId", deviceId)
            put("ownerUid", uid)
            put("chemistry", chemistry)
            put("cellCount", safeCellCount.toString())
            put("nominalCapacityAh", safeNominalCapacityAh.toString())
            paramMap.forEach { (k, v) -> put(k, v.toString()) }
        }
        val configSignature = ConfigWriteDeduplicator.computeSignature(configSignatureEntries)
        if (usageTracker.shouldSkipConfigUpload(configDedupeKey, configSignature)) {
            usageTracker.recordWriteAvoided(1L)
            return
        }

        val fsPayload = hashMapOf<String, Any>(
            "deviceId" to deviceId,
            "ownerUid" to uid,
            "chemistry" to chemistry,
            "cellCount" to safeCellCount,
            "nominalCapacityAh" to safeNominalCapacityAh,
            "parameters" to paramMap,
            "updatedAt" to FieldValue.serverTimestamp()
        )

        val explicitDeviceName = deviceInfo?.deviceName?.trim()?.ifEmpty { null }
        val safeShellName = (explicitDeviceName ?: "JK-BMS").take(100)
        val estConfigBytes = Utf8PayloadEstimator.estimateBytes(
            mapOf(
                "deviceId" to deviceId,
                "ownerUid" to uid,
                "chemistry" to chemistry,
                "cellCount" to safeCellCount,
                "nominalCapacityAh" to safeNominalCapacityAh,
                "parameters" to paramMap,
                "updatedAt" to 0L
            )
        )

        val (fsRes, rtdbRes) = coroutineScope {
            val fsJob = async {
                if (!usageTracker.config.value.firestoreSyncEnabled) {
                    usageTracker.recordWriteAvoided(1L)
                    return@async Result.success<Void?>(null)
                }
                ensureGatewayFirestoreShellIfNeeded(uid, deviceId, safeShellName, explicitDeviceName != null)
                runBoundedFirebaseOp(
                    operation = "Firestore configuration write ($deviceId)",
                    channel = CHANNEL_FIRESTORE
                ) {
                    firestore.collection("devices").document(deviceId)
                        .collection("configuration").document("active")
                        .set(fsPayload)
                        .await()
                }.also { res ->
                    if (res.isSuccess) usageTracker.recordFirestoreWrite(1L)
                }
            }
            val rtdbJob = rtdb?.let { database ->
                async {
                    val shellReady = ensureGatewayRtdbShellIfNeeded(uid, deviceId, safeShellName, explicitDeviceName != null)
                    if (!shellReady) {
                        return@async Result.failure<Void?>(
                            IllegalStateException("RTDB gateway shell/ownership verification failed for $deviceId")
                        )
                    }
                    val rtdbPayload = hashMapOf<String, Any>(
                        "deviceId" to deviceId,
                        "ownerUid" to uid,
                        "chemistry" to chemistry,
                        "cellCount" to safeCellCount,
                        "nominalCapacityAh" to safeNominalCapacityAh,
                        "parameters" to paramMap,
                        "updatedAt" to ServerValue.TIMESTAMP
                    )
                    runBoundedFirebaseOp(
                        operation = "RTDB configuration write ($deviceId)",
                        channel = CHANNEL_RTDB
                    ) {
                        database.reference
                            .child("devices").child(deviceId)
                            .child("configuration").child("active")
                            .setValue(rtdbPayload)
                            .await()
                    }.also { res ->
                        if (res.isSuccess) usageTracker.recordRtdbWrite(estConfigBytes)
                    }
                }
            }
            fsJob.await() to rtdbJob?.await()
        }
        if (fsRes.isSuccess && (rtdbRes == null || rtdbRes.isSuccess)) {
            usageTracker.markConfigUploaded(configDedupeKey, configSignature)
        }
        if (fsRes.isFailure || rtdbRes?.isFailure == true) {
            synchronized(offlineBufferLock) {
                if (pendingConfigSync == null) {
                    pendingConfigSync = PendingConfigSync(
                        rawDeviceId = rawDeviceId,
                        settings = settings,
                        deviceInfo = deviceInfo,
                        batteryTypeCode = batteryTypeCode,
                        ownerUid = uid
                    )
                }
            }
        }
    }

    private fun ensureRtdbServerOffsetListener() {
        if (rtdbServerOffsetListener != null) return
        val database = rtdb ?: return
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val offset = parseNumericLong(snapshot.value)
                if (offset != null) {
                    rtdbServerTimeOffsetMs = offset
                    rtdbOffsetInitialized = true
                }
            }

            override fun onCancelled(error: DatabaseError) {
                logWarn("RTDB serverTimeOffset listener cancelled: ${error.message}")
            }
        }
        rtdbServerOffsetListener = listener
        database.reference.child(".info/serverTimeOffset").addValueEventListener(listener)
    }

    private fun effectiveServerNowMs(): Long =
        if (rtdbOffsetInitialized) {
            System.currentTimeMillis() + rtdbServerTimeOffsetMs
        } else {
            System.currentTimeMillis()
        }

    private fun parseNumericLong(value: Any?): Long? = when (value) {
        is Long -> value
        is Int -> value.toLong()
        is Double -> value.toLong()
        is Float -> value.toLong()
        is Number -> value.toLong()
        else -> null
    }

    fun isCommandExpired(expiresAtMs: Long?, rtdbUpdatedAtMs: Long? = null): Boolean {
        val nowMs = effectiveServerNowMs()
        if (expiresAtMs != null && expiresAtMs > 0L) {
            return nowMs > expiresAtMs
        }
        if (rtdbUpdatedAtMs != null && rtdbUpdatedAtMs > 0L) {
            return (nowMs - rtdbUpdatedAtMs) > DEFAULT_COMMAND_TTL_MS
        }
        return false
    }

    private fun hasRequiredRtdbCommandFields(snapshot: DataSnapshot): Boolean {
        val commandId = snapshot.child("commandId").getValue(String::class.java)
        val deviceId = snapshot.child("deviceId").getValue(String::class.java)
        val ownerUid = snapshot.child("ownerUid").getValue(String::class.java)
        val paramId = snapshot.child("paramId").getValue(String::class.java)
        val requestedValue = snapshot.child("requestedValue").getValue(String::class.java)
        val status = snapshot.child("status").getValue(String::class.java)
        return !commandId.isNullOrBlank() &&
            !deviceId.isNullOrBlank() &&
            !ownerUid.isNullOrBlank() &&
            !paramId.isNullOrBlank() &&
            !requestedValue.isNullOrBlank() &&
            !status.isNullOrBlank()
    }

    suspend fun expireCommandConsistently(
        rawDeviceId: String,
        commandId: String,
        reason: String = "Command expired before gateway execution."
    ) {
        val uid = requireVerifiedUid("command expiry update") ?: return
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val safeCmdId = sanitizeId(commandId)
        val safeReason = reason.take(240)
        seenCommands.add(safeCmdId)
        seenCommands.add("expired:$safeCmdId")

        coroutineScope {
            val fsJob = db?.let { firestore ->
                async {
                    runBoundedFirebaseOp(
                        operation = "Firestore command expiry update ($deviceId/$safeCmdId)",
                        channel = CHANNEL_COMMANDS_FIRESTORE
                    ) {
                        val docRef = firestore.collection("devices").document(deviceId)
                            .collection("commands").document(safeCmdId)
                        val snap = docRef.get().await()
                        usageTracker.recordFirestoreRead(1L)
                        if (!snap.exists()) return@runBoundedFirebaseOp
                        val currentStatus = snap.getString("status")
                        if (currentStatus in TERMINAL_COMMAND_STATUSES) return@runBoundedFirebaseOp
                        docRef.update(
                            mapOf(
                                "status" to "expired",
                                "verifiedValue" to "",
                                "errorMessage" to safeReason,
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        ).await()
                        usageTracker.recordFirestoreWrite(1L)
                    }
                }
            }
            val rtdbJob = rtdb?.let { database ->
                async {
                    runBoundedFirebaseOp(
                        operation = "RTDB command expiry update ($deviceId/$safeCmdId)",
                        channel = CHANNEL_COMMANDS_RTDB
                    ) {
                        val cmdRef = database.reference
                            .child("devices").child(deviceId)
                            .child("commands").child(safeCmdId)
                        val snap = cmdRef.get().await()
                        usageTracker.recordRtdbRead(Utf8PayloadEstimator.estimateBytes(snap.value))
                        if (!snap.exists()) return@runBoundedFirebaseOp
                        if (!hasRequiredRtdbCommandFields(snap)) {
                            logWarn("Skipping RTDB expiry update for $deviceId/$safeCmdId: incomplete command node")
                            return@runBoundedFirebaseOp
                        }
                        val currentStatus = snap.child("status").getValue(String::class.java)
                        if (currentStatus in TERMINAL_COMMAND_STATUSES) return@runBoundedFirebaseOp
                        val expPatch = mapOf(
                            "status" to "expired",
                            "verifiedValue" to "",
                            "errorMessage" to safeReason,
                            "updatedAt" to 0L
                        )
                        cmdRef.updateChildren(
                            mapOf(
                                "status" to "expired",
                                "verifiedValue" to "",
                                "errorMessage" to safeReason,
                                "updatedAt" to ServerValue.TIMESTAMP
                            )
                        ).await()
                        usageTracker.recordRtdbWrite(Utf8PayloadEstimator.estimateBytes(expPatch))
                    }
                }
            }
            fsJob?.await()
            rtdbJob?.await()
        }
    }

    private fun attachCommandListenersLocked(
        uid: String,
        rawDeviceId: String,
        onPendingCommand: (commandId: String, paramId: String, requestedValue: String, expiresAtMs: Long?) -> Unit
    ) {
        if (isPlaceholderOrDemoDeviceId(rawDeviceId)) return
        val firestore = db
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val sameTarget = attachedCommandUid == uid && attachedCommandDeviceId == deviceId
        val needFirestoreAttach = firestore != null &&
            firestoreCommandListener == null &&
            (!isFirestoreInQuotaCooldown() || rtdb == null)
        val needRtdbAttach = rtdb != null && rtdbCommandListener == null

        if (sameTarget && !needFirestoreAttach && !needRtdbAttach) {
            return
        }

        if (!sameTarget) {
            detachCommandListenersLocked()
        }

        if (firestore != null && firestoreCommandListener == null && (!isFirestoreInQuotaCooldown() || rtdb == null)) {
            firestoreCommandListener = firestore.collection("devices").document(deviceId)
                .collection("commands")
                .whereEqualTo("ownerUid", uid)
                .whereEqualTo("status", "pending_gateway")
                .limit(10)
                .addSnapshotListener { snap, err ->
                    val currentUser = auth?.currentUser
                    if (currentUser == null || currentUser.uid != uid || !currentUser.isEmailVerified) {
                        return@addSnapshotListener
                    }
                    if (err != null) {
                        val detail = err.message ?: err.code.name
                        if (isFirestoreQuotaError(detail)) {
                            recordFirestoreQuotaExhaustion(detail)
                        }
                        val msg = "Firestore command listener error ($deviceId): $detail"
                        logError(msg, err)
                        BleGatewayRuntime.setLastCloudError(msg, channel = CHANNEL_COMMANDS_FIRESTORE)
                        synchronized(authStateLock) {
                            firestoreCommandListener?.remove()
                            firestoreCommandListener = null
                            syncActiveListenerCounts()
                        }
                        if (isAuthOrPermissionErrorMessage(err.message)) {
                            needsAuthRecoveryRefresh = true
                        }
                        return@addSnapshotListener
                    }
                    if (snap == null) return@addSnapshotListener
                    usageTracker.recordFirestoreRead(snap.documentChanges.size.coerceAtLeast(1).toLong())
                    BleGatewayRuntime.setLastCloudError(null, channel = CHANNEL_COMMANDS_FIRESTORE)
                    for (doc in snap.documents) {
                        val cmdId = doc.getString("commandId") ?: doc.id
                        val paramId = doc.getString("paramId") ?: continue
                        val reqVal = doc.getString("requestedValue") ?: continue
                        val expiresAt = doc.getLong("expiresAtMs")
                        if (expiresAt != null && expiresAt > 0L) {
                            commandExpiresAtMs[cmdId] = expiresAt
                        }
                        if (isCommandExpired(expiresAt)) {
                            seenCommands.add(cmdId)
                            if (seenCommands.add("expired:$cmdId")) {
                                syncScope.launch {
                                    expireCommandConsistently(rawDeviceId, cmdId)
                                }
                            }
                        } else if (seenCommands.add(cmdId)) {
                            onPendingCommand(cmdId, paramId, reqVal, expiresAt)
                        }
                    }
                }
        }

        if (rtdb != null && rtdbCommandListener == null) {
            rtdb?.let { database ->
                val cmdPath = "devices/$deviceId/commands"
                rtdbCommandPath = cmdPath
                val listener = object : ChildEventListener {
                    override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) {
                        usageTracker.recordRtdbListenerCallback(Utf8PayloadEstimator.estimateBytes(snapshot.value))
                        BleGatewayRuntime.setLastCloudError(null, channel = CHANNEL_COMMANDS_RTDB)
                        handleRtdbCommandSnapshot(snapshot, uid, rawDeviceId, onPendingCommand)
                    }

                    override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) {
                        usageTracker.recordRtdbListenerCallback(Utf8PayloadEstimator.estimateBytes(snapshot.value))
                        BleGatewayRuntime.setLastCloudError(null, channel = CHANNEL_COMMANDS_RTDB)
                        handleRtdbCommandSnapshot(snapshot, uid, rawDeviceId, onPendingCommand)
                    }

                    override fun onChildRemoved(snapshot: DataSnapshot) = Unit
                    override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) = Unit

                    override fun onCancelled(error: DatabaseError) {
                        val msg = "RTDB command listener failed at $cmdPath ($RTDB_URL): ${error.message} (code=${error.code})"
                        logError(msg, error.toException())
                        BleGatewayRuntime.setLastCloudError(msg, channel = CHANNEL_COMMANDS_RTDB)
                        synchronized(authStateLock) {
                            if (rtdbCommandListener === this) {
                                rtdbCommandListener = null
                                syncActiveListenerCounts()
                            }
                        }
                        if (isAuthOrPermissionErrorMessage(error.message)) {
                            needsAuthRecoveryRefresh = true
                        }
                    }
                }
                rtdbCommandListener = listener
                database.reference.child(cmdPath).addChildEventListener(listener)
            }
        }

        attachedCommandUid = uid
        attachedCommandDeviceId = deviceId
        syncActiveListenerCounts()
    }

    fun listenForRemoteCommands(
        rawDeviceId: String,
        onPendingCommand: (commandId: String, paramId: String, requestedValue: String, expiresAtMs: Long?) -> Unit
    ) {
        if (isPlaceholderOrDemoDeviceId(rawDeviceId)) return
        ensureAuthStateListener()
        synchronized(authStateLock) {
            registeredCommandRawDeviceId = rawDeviceId
            registeredCommandCallback = onPendingCommand
        }
        val uid = requireVerifiedUid("command listener")
        if (uid == null) {
            synchronized(authStateLock) {
                detachCommandListenersLocked()
            }
            return
        }
        ensureRtdbServerOffsetListener()
        synchronized(authStateLock) {
            attachCommandListenersLocked(uid, rawDeviceId, onPendingCommand)
        }
    }

    private fun handleRtdbCommandSnapshot(
        snapshot: DataSnapshot,
        uid: String,
        rawDeviceId: String,
        onPendingCommand: (String, String, String, Long?) -> Unit
    ) {
        val currentUser = auth?.currentUser
        if (currentUser == null || currentUser.uid != uid || !currentUser.isEmailVerified) return
        if (!hasRequiredRtdbCommandFields(snapshot)) return
        val status = snapshot.child("status").getValue(String::class.java) ?: return
        val ownerUid = snapshot.child("ownerUid").getValue(String::class.java) ?: return
        if (ownerUid != uid || status != "pending_gateway") return
        val cmdId = snapshot.child("commandId").getValue(String::class.java) ?: snapshot.key ?: return
        val paramId = snapshot.child("paramId").getValue(String::class.java) ?: return
        val reqVal = snapshot.child("requestedValue").getValue(String::class.java) ?: return
        val expiresAtMs = parseNumericLong(snapshot.child("expiresAtMs").value) ?: commandExpiresAtMs[cmdId]
        val updatedAtMs = parseNumericLong(snapshot.child("updatedAt").value)
        if (expiresAtMs != null && expiresAtMs > 0L) {
            commandExpiresAtMs[cmdId] = expiresAtMs
        }
        if (isCommandExpired(expiresAtMs, updatedAtMs)) {
            seenCommands.add(cmdId)
            if (seenCommands.add("expired:$cmdId")) {
                syncScope.launch {
                    expireCommandConsistently(rawDeviceId, cmdId)
                }
            }
            return
        }
        if (seenCommands.add(cmdId)) {
            onPendingCommand(cmdId, paramId, reqVal, expiresAtMs)
        }
    }

    /**
     * Read-only check for a backend-issued Firebase Auth custom claim (`gateway == true`).
     * Requires a verified Firebase Auth account. The Android client never assigns or modifies custom claims.
     */
    suspend fun hasTrustedGatewayClaim(forceRefresh: Boolean = false): Boolean {
        ensureAuthStateListener()
        if (forceRefresh && !networkAvailable) return false
        val user = auth?.currentUser ?: return false
        if (!user.isEmailVerified) return false
        return try {
            val token = withTimeout(WRITE_TIMEOUT_MS) { user.getIdToken(forceRefresh).await() }
            token.claims["gateway"] == true
        } catch (t: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            logWarn("Firebase ID token claim check timed out after $WRITE_TIMEOUT_MS ms", t)
            false
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            logWarn("Firebase ID token claim check failed: ${t.message}", t)
            false
        }
    }

    suspend fun markCommandSentToBms(
        rawDeviceId: String,
        commandId: String
    ): CommandMarkSentResult {
        val firestore = db ?: return CommandMarkSentResult(firestoreOk = false, rtdbOk = false)
        val uid = requireVerifiedUid("command sent update")
            ?: return CommandMarkSentResult(firestoreOk = false, rtdbOk = false)
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val safeCmdId = sanitizeId(commandId)

        val fsUpdates = mapOf<String, Any>(
            "status" to "sent_to_bms",
            "verifiedValue" to "",
            "updatedAt" to FieldValue.serverTimestamp()
        )
        val rtdbUpdates = mapOf<String, Any>(
            "status" to "sent_to_bms",
            "verifiedValue" to "",
            "updatedAt" to ServerValue.TIMESTAMP
        )

        var fsOk = false
        var fsTerminalStatus: String? = null
        var fsExpired = false

        var rtdbOk = rtdb == null
        var rtdbMissing = false
        var rtdbTerminalStatus: String? = null
        var rtdbExpired = false

        coroutineScope {
            val fsJob = async {
                val res = runBoundedFirebaseOp(
                    operation = "Firestore command mark sent ($deviceId/$safeCmdId)",
                    channel = CHANNEL_COMMANDS_FIRESTORE
                ) {
                    val docRef = firestore.collection("devices").document(deviceId)
                        .collection("commands").document(safeCmdId)
                    val snap = docRef.get().await()
                    usageTracker.recordFirestoreRead(1L)
                    if (!snap.exists()) {
                        logWarn("Firestore command node missing for $deviceId/$safeCmdId; skipping markCommandSentToBms")
                        return@runBoundedFirebaseOp false
                    }
                    val currentStatus = snap.getString("status")
                    if (currentStatus in TERMINAL_COMMAND_STATUSES) {
                        fsTerminalStatus = currentStatus
                        return@runBoundedFirebaseOp false
                    }
                    val expiresAt = snap.getLong("expiresAtMs") ?: commandExpiresAtMs[safeCmdId]
                    if (isCommandExpired(expiresAt)) {
                        fsExpired = true
                        return@runBoundedFirebaseOp false
                    }
                    if (currentStatus == "sent_to_bms" || currentStatus == "acknowledged") {
                        return@runBoundedFirebaseOp true
                    }
                    docRef.update(fsUpdates).await()
                    usageTracker.recordFirestoreWrite(1L)
                    true
                }
                fsOk = res.getOrDefault(false)
            }
            val rtdbJob = rtdb?.let { database ->
                async {
                    val res = runBoundedFirebaseOp(
                        operation = "RTDB command mark sent ($deviceId/$safeCmdId)",
                        channel = CHANNEL_COMMANDS_RTDB
                    ) {
                        val cmdRef = database.reference
                            .child("devices").child(deviceId)
                            .child("commands").child(safeCmdId)
                        val snap = cmdRef.get().await()
                        usageTracker.recordRtdbRead(Utf8PayloadEstimator.estimateBytes(snap.value))
                        if (!snap.exists()) {
                            rtdbMissing = true
                            logWarn("RTDB command node missing for $deviceId/$safeCmdId; skipping markCommandSentToBms")
                            return@runBoundedFirebaseOp false
                        }
                        if (!hasRequiredRtdbCommandFields(snap)) {
                            rtdbMissing = true
                            logWarn("RTDB command node incomplete for $deviceId/$safeCmdId; skipping updateChildren")
                            return@runBoundedFirebaseOp false
                        }
                        val currentStatus = snap.child("status").getValue(String::class.java)
                        if (currentStatus in TERMINAL_COMMAND_STATUSES) {
                            rtdbTerminalStatus = currentStatus
                            return@runBoundedFirebaseOp false
                        }
                        val expiresAt = parseNumericLong(snap.child("expiresAtMs").value)
                            ?: commandExpiresAtMs[safeCmdId]
                        val updatedAt = parseNumericLong(snap.child("updatedAt").value)
                        if (isCommandExpired(expiresAt, updatedAt)) {
                            rtdbExpired = true
                            return@runBoundedFirebaseOp false
                        }
                        if (currentStatus == "sent_to_bms" || currentStatus == "acknowledged") {
                            return@runBoundedFirebaseOp true
                        }
                        if (currentStatus != "pending_gateway") {
                            logWarn("RTDB command $deviceId/$safeCmdId in unexpected status '$currentStatus'; cannot mark sent_to_bms")
                            return@runBoundedFirebaseOp false
                        }
                        cmdRef.updateChildren(rtdbUpdates).await()
                        usageTracker.recordRtdbWrite(
                            Utf8PayloadEstimator.estimateBytes(rtdbUpdates.mapValues { (k, v) -> if (k == "updatedAt") 0L else v })
                        )
                        true
                    }
                    rtdbOk = res.getOrDefault(false)
                }
            }
            fsJob.await()
            rtdbJob?.await()
        }

        if (fsExpired || rtdbExpired) {
            expireCommandConsistently(rawDeviceId, safeCmdId)
            return CommandMarkSentResult(
                firestoreOk = false,
                rtdbOk = false,
                rtdbMissing = rtdbMissing,
                alreadyTerminal = true,
                terminalStatus = "expired"
            )
        }

        val observedTerminal = fsTerminalStatus ?: rtdbTerminalStatus
        if (observedTerminal != null) {
            seenCommands.add(safeCmdId)
            return CommandMarkSentResult(
                firestoreOk = false,
                rtdbOk = false,
                rtdbMissing = rtdbMissing,
                alreadyTerminal = true,
                terminalStatus = observedTerminal
            )
        }

        return CommandMarkSentResult(
            firestoreOk = fsOk,
            rtdbOk = rtdbOk,
            rtdbMissing = rtdbMissing,
            alreadyTerminal = false,
            terminalStatus = null
        )
    }

    suspend fun acknowledgeCommand(
        rawDeviceId: String,
        commandId: String,
        verifiedValue: String?,
        succeeded: Boolean,
        errorMessage: String? = null,
        explicitStatus: String? = null
    ) {
        val firestore = db ?: return
        val uid = requireVerifiedUid("command acknowledgement") ?: return
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        val safeCmdId = sanitizeId(commandId)
        seenCommands.add(safeCmdId)
        val trustedGateway = hasTrustedGatewayClaim()

        val requestedStatus = explicitStatus ?: if (succeeded) "acknowledged" else "rejected"
        val canCertifyVerified =
            trustedGateway &&
                requestedStatus == "verified_readback" &&
                !verifiedValue.isNullOrBlank()

        val finalStatus = when {
            canCertifyVerified -> "verified_readback"
            requestedStatus == "verified_readback" -> "acknowledged"
            else -> requestedStatus
        }
        val finalVerifiedValue = if (canCertifyVerified) verifiedValue!!.take(120) else ""
        val finalErrorMessage = when {
            !canCertifyVerified && requestedStatus == "verified_readback" && !trustedGateway ->
                "Physical read-back matched locally, awaiting backend-issued gateway == true claim for verified_readback attestation."
            !canCertifyVerified && requestedStatus == "verified_readback" ->
                "Missing physical read-back value; cannot mark verified_readback."
            else -> errorMessage
        }

        val fsUpdates = mutableMapOf<String, Any>(
            "status" to finalStatus,
            "verifiedValue" to finalVerifiedValue,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (finalErrorMessage != null) fsUpdates["errorMessage"] = finalErrorMessage.take(240)

        val rtdbUpdates = mutableMapOf<String, Any>(
            "status" to finalStatus,
            "verifiedValue" to finalVerifiedValue,
            "updatedAt" to ServerValue.TIMESTAMP
        )
        if (finalErrorMessage != null) rtdbUpdates["errorMessage"] = finalErrorMessage.take(240)

        coroutineScope {
            val fsJob = async {
                runBoundedFirebaseOp(
                    operation = "Firestore command ack ($deviceId/$safeCmdId)",
                    channel = CHANNEL_COMMANDS_FIRESTORE
                ) {
                    val docRef = firestore.collection("devices").document(deviceId)
                        .collection("commands").document(safeCmdId)
                    val snap = docRef.get().await()
                    usageTracker.recordFirestoreRead(1L)
                    if (!snap.exists()) {
                        logWarn("Firestore command node missing for $deviceId/$safeCmdId; skipping acknowledgeCommand")
                        return@runBoundedFirebaseOp
                    }
                    val currentStatus = snap.getString("status")
                    if (currentStatus in TERMINAL_COMMAND_STATUSES) {
                        logWarn("Preserving terminal Firestore status '$currentStatus' on $deviceId/$safeCmdId")
                        return@runBoundedFirebaseOp
                    }
                    docRef.update(fsUpdates).await()
                    usageTracker.recordFirestoreWrite(1L)
                }
            }
            val rtdbJob = rtdb?.let { database ->
                async {
                    runBoundedFirebaseOp(
                        operation = "RTDB command ack ($deviceId/$safeCmdId)",
                        channel = CHANNEL_COMMANDS_RTDB
                    ) {
                        val cmdRef = database.reference
                            .child("devices").child(deviceId)
                            .child("commands").child(safeCmdId)
                        val snap = cmdRef.get().await()
                        usageTracker.recordRtdbRead(Utf8PayloadEstimator.estimateBytes(snap.value))
                        if (!snap.exists()) {
                            logWarn("RTDB command node missing for $deviceId/$safeCmdId; skipping acknowledgeCommand to avoid creating partial node")
                            return@runBoundedFirebaseOp
                        }
                        if (!hasRequiredRtdbCommandFields(snap)) {
                            logWarn("RTDB command node incomplete for $deviceId/$safeCmdId; skipping updateChildren")
                            return@runBoundedFirebaseOp
                        }
                        val currentRtdbStatus = snap.child("status").getValue(String::class.java)
                        if (currentRtdbStatus in TERMINAL_COMMAND_STATUSES) {
                            logWarn("Preserving terminal RTDB status '$currentRtdbStatus' on $deviceId/$safeCmdId")
                            return@runBoundedFirebaseOp
                        }
                        val estAckBytes = Utf8PayloadEstimator.estimateBytes(
                            rtdbUpdates.mapValues { (k, v) -> if (k == "updatedAt") 0L else v }
                        )

                        if (finalStatus == "acknowledged" || finalStatus == "verified_readback") {
                            when (currentRtdbStatus) {
                                "pending_gateway" -> {
                                    val sentPatch = mapOf(
                                        "status" to "sent_to_bms",
                                        "verifiedValue" to "",
                                        "updatedAt" to 0L
                                    )
                                    // RTDB rules forbid pending_gateway -> acknowledged; transition to sent_to_bms first.
                                    cmdRef.updateChildren(
                                        mapOf(
                                            "status" to "sent_to_bms",
                                            "verifiedValue" to "",
                                            "updatedAt" to ServerValue.TIMESTAMP
                                        )
                                    ).await()
                                    usageTracker.recordRtdbWrite(Utf8PayloadEstimator.estimateBytes(sentPatch))
                                    cmdRef.updateChildren(rtdbUpdates).await()
                                    usageTracker.recordRtdbWrite(estAckBytes)
                                }
                                "sent_to_bms", "acknowledged" -> {
                                    cmdRef.updateChildren(rtdbUpdates).await()
                                    usageTracker.recordRtdbWrite(estAckBytes)
                                }
                                else -> {
                                    logWarn("Skipping RTDB ack transition from '$currentRtdbStatus' -> '$finalStatus' on $deviceId/$safeCmdId")
                                }
                            }
                        } else {
                            cmdRef.updateChildren(rtdbUpdates).await()
                            usageTracker.recordRtdbWrite(estAckBytes)
                        }
                    }
                }
            }
            fsJob.await()
            rtdbJob?.await()
        }
    }

    suspend fun appendAuditLog(
        rawDeviceId: String,
        logId: String,
        actionType: String,
        summary: String,
        beforeValue: String,
        afterValue: String,
        hardwareVerified: Boolean
    ) {
        if (!isFirebaseReady() || isPlaceholderOrDemoDeviceId(rawDeviceId)) return
        val uid = requireVerifiedUid("audit log write") ?: return
        val firestore = db ?: return
        val deviceId = resolveCloudDeviceId(uid, rawDeviceId, "hardware_ble")
        ensureGatewayFirestoreShellIfNeeded(uid, deviceId, "JK-BMS", hasExplicitName = false)
        val rtdbShellReady = ensureGatewayRtdbShellIfNeeded(uid, deviceId, "JK-BMS", hasExplicitName = false)
        val safeLogId = sanitizeId(logId)
        val trustedGateway = hasTrustedGatewayClaim()
        val safeHardwareVerified = hardwareVerified && trustedGateway

        val base = hashMapOf<String, Any>(
            "id" to safeLogId,
            "deviceId" to deviceId,
            "ownerUid" to uid,
            "actorUid" to uid,
            "actionType" to actionType,
            "summary" to summary.take(200),
            "beforeValue" to beforeValue.take(120),
            "afterValue" to afterValue.take(120),
            "hardwareVerified" to safeHardwareVerified,
            "sourceMode" to "hardware_ble"
        )

        coroutineScope {
            val fsJob = async {
                val fsEntry = HashMap(base).apply { put("createdAt", FieldValue.serverTimestamp()) }
                runBoundedFirebaseOp(
                    operation = "Firestore audit log write ($deviceId/$safeLogId)",
                    channel = CHANNEL_FIRESTORE
                ) {
                    firestore.collection("devices").document(deviceId)
                        .collection("auditLogs").document(safeLogId)
                        .set(fsEntry)
                        .await()
                }.also { res ->
                    if (res.isSuccess) usageTracker.recordFirestoreWrite(1L)
                }
            }
            val rtdbJob = if (rtdbShellReady) rtdb?.let { database ->
                async {
                    val rtdbEntry = HashMap(base).apply { put("createdAt", ServerValue.TIMESTAMP) }
                    runBoundedFirebaseOp(
                        operation = "RTDB audit log write ($deviceId/$safeLogId)",
                        channel = CHANNEL_RTDB
                    ) {
                        database.reference
                            .child("devices").child(deviceId)
                            .child("auditLogs").child(safeLogId)
                            .setValue(rtdbEntry)
                            .await()
                    }.also { res ->
                        if (res.isSuccess) {
                            usageTracker.recordRtdbWrite(Utf8PayloadEstimator.estimateBytes(base + ("createdAt" to 0L)))
                        }
                    }
                }
            } else null
            fsJob.await()
            rtdbJob?.await()
        }
    }

    fun stop() {
        cancelOfflineDrain()
        networkMonitor?.stop()
        networkMonitor = null
        synchronized(streamBindLock) {
            streamBindJob?.cancel()
            streamBindJob = null
            maintenanceJob?.cancel()
            maintenanceJob = null
            subscribedBoundCommandKey = null
        }
        synchronized(authStateLock) {
            registeredCommandRawDeviceId = null
            registeredCommandCallback = null
            lastObservedVerified = false
            detachCommandListenersLocked()
            attachedAuthListener?.let { listener ->
                runCatching { attachedAuthInstance?.removeAuthStateListener(listener) }
            }
            attachedIdTokenListener?.let { listener ->
                runCatching { attachedAuthInstance?.removeIdTokenListener(listener) }
            }
            attachedAuthListener = null
            attachedIdTokenListener = null
            attachedAuthInstance = null
        }
        resetFirestoreThrottleState()
        rtdbAlarmConfigListener?.let { listener ->
            rtdbAlarmConfigPath?.let { path ->
                runCatching { rtdb?.reference?.child(path)?.removeEventListener(listener) }
            }
        }
        rtdbAlarmConfigListener = null
        rtdbAlarmConfigPath = null
        syncActiveListenerCounts()
        usageTracker.flushNow()
        rtdbServerOffsetListener?.let { listener ->
            runCatching { rtdb?.reference?.child(".info/serverTimeOffset")?.removeEventListener(listener) }
        }
        rtdbServerOffsetListener = null
        rtdbWorker.cancel()
        fsWorker.cancel()
        updateCloudSyncState()
    }

    /**
     * Publishes low-battery alarm settings strictly to RTDB (ZERO Firestore reads/writes).
     * Requires an online network connection, signed-in user, and verified email.
     */
    suspend fun syncLowBatteryAlarmConfigToRtdb(
        rawDeviceId: String,
        config: LowBatteryAlarmConfig
    ): Boolean {
        if (!networkAvailable) return false
        val user = auth?.currentUser ?: return false
        if (!user.isEmailVerified) return false
        val database = rtdb ?: return false
        val deviceId = resolveCloudDeviceId(user.uid, rawDeviceId)
        val safeConfig = LowBatteryAlarmConfig.normalized(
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
            "enabled" to safeConfig.enabled,
            "thresholdSoc" to safeConfig.thresholdSoc,
            "rearmAboveSoc" to safeConfig.rearmAboveSoc,
            "soundEnabled" to safeConfig.soundEnabled,
            "vibrationEnabled" to safeConfig.vibrationEnabled,
            "updatedAt" to ServerValue.TIMESTAMP
        )
        return runCatching {
            withTimeout(6_000L) {
                database.reference
                    .child("devices").child(deviceId)
                    .child("alarms").child("lowBattery").child("config")
                    .setValue(payload)
                    .await()
            }
            usageTracker.recordRtdbWrite(
                Utf8PayloadEstimator.estimateBytes(payload.mapValues { (k, v) -> if (k == "updatedAt") 0L else v })
            )
            true
        }.onFailure { err ->
            logWarn("RTDB low-battery alarm config sync skipped/failed: ${err.message}")
        }.getOrDefault(false)
    }

    /**
     * Subscribes to owner-authorized low-battery alarm config updates from RTDB (ZERO Firestore reads).
     */
    fun subscribeLowBatteryAlarmConfigFromRtdb(
        rawDeviceId: String,
        onConfigReceived: (String, LowBatteryAlarmConfig) -> Unit
    ) {
        val user = auth?.currentUser ?: return
        if (!user.isEmailVerified) return
        val database = rtdb ?: return
        val deviceId = resolveCloudDeviceId(user.uid, rawDeviceId)
        val targetPath = "devices/$deviceId/alarms/lowBattery/config"
        if (rtdbAlarmConfigPath == targetPath && rtdbAlarmConfigListener != null) {
            return
        }
        detachLowBatteryAlarmConfigListener()
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                usageTracker.recordRtdbListenerCallback(Utf8PayloadEstimator.estimateBytes(snapshot.value))
                if (!snapshot.exists()) return
                val ownerUid = snapshot.child("ownerUid").getValue(String::class.java)
                if (ownerUid != user.uid) return
                val enabled = snapshot.child("enabled").getValue(Boolean::class.java) ?: true
                val thresholdSoc = (snapshot.child("thresholdSoc").getValue(Number::class.java)?.toInt())
                    ?: LowBatteryAlarmConfig.DEFAULT_THRESHOLD_SOC
                val rearmAboveSoc = (snapshot.child("rearmAboveSoc").getValue(Number::class.java)?.toInt())
                    ?: LowBatteryAlarmConfig.DEFAULT_REARM_ABOVE_SOC
                val soundEnabled = snapshot.child("soundEnabled").getValue(Boolean::class.java) ?: true
                val vibrationEnabled = snapshot.child("vibrationEnabled").getValue(Boolean::class.java) ?: true
                val updatedAtMs = snapshot.child("updatedAt").getValue(Number::class.java)?.toLong() ?: 0L
                val parsed = LowBatteryAlarmConfig.normalized(
                    enabled = enabled,
                    thresholdSoc = thresholdSoc,
                    rearmAboveSoc = rearmAboveSoc,
                    soundEnabled = soundEnabled,
                    vibrationEnabled = vibrationEnabled,
                    updatedAtMs = updatedAtMs
                )
                onConfigReceived(deviceId, parsed)
            }

            override fun onCancelled(error: DatabaseError) {
                logWarn("RTDB low-battery alarm config listener cancelled: ${error.message}")
                if (rtdbAlarmConfigPath == targetPath) {
                    rtdbAlarmConfigListener = null
                    rtdbAlarmConfigPath = null
                    syncActiveListenerCounts()
                }
            }
        }
        rtdbAlarmConfigPath = targetPath
        rtdbAlarmConfigListener = listener
        runCatching { database.reference.child(targetPath).addValueEventListener(listener) }
        syncActiveListenerCounts()
    }

    fun detachLowBatteryAlarmConfigListener() {
        rtdbAlarmConfigListener?.let { listener ->
            rtdbAlarmConfigPath?.let { path ->
                runCatching { rtdb?.reference?.child(path)?.removeEventListener(listener) }
            }
        }
        rtdbAlarmConfigListener = null
        rtdbAlarmConfigPath = null
        syncActiveListenerCounts()
    }
}
