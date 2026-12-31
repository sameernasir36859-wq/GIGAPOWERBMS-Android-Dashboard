package com.solarwatch.bmspro.sync

import com.solarwatch.bmspro.data.offline.OfflineRetentionPolicy
import com.solarwatch.bmspro.data.offline.OfflineTelemetryStore
import com.solarwatch.bmspro.data.offline.StoredOfflinePacket
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Outcome of a single idempotent durable cloud event upload attempt.
 */
sealed class DurableUploadResult {
    data object Confirmed : DurableUploadResult()
    data class Failed(
        val errorMessage: String,
        val authOrPermissionError: Boolean = false
    ) : DurableUploadResult()
}

data class DurableDrainSummary(
    val recoveredStuckCount: Int = 0,
    val unlockedAuthCount: Int = 0,
    val liveLatestSeqPushed: Long? = null,
    val uploadedCount: Int = 0,
    val failedPacketId: Long? = null,
    val nextRetryAtMs: Long? = null,
    val lastErrorMessage: String? = null,
    val stoppedBecauseOfflineOrUnauth: Boolean = false,
    val retiredHistoricalCount: Int = 0,
    val retentionPrunedCount: Int = 0
)

/**
 * Local-retention coordinator for Room offline telemetry.
 *
 * Strictly enforces:
 * - Zero historical Room queue uploads to Firestore or RTDB on reconnect (never replays stale
 *   offline packets to the dashboard or cloud history).
 * - Transitions any legacy/pending offline rows safely to LOCAL_RETAINED under an explicit
 *   bounded retention policy ([OfflineRetentionPolicy.MAX_RETENTION_AGE_MS],
 *   [OfflineRetentionPolicy.MAX_RETAINED_ROWS]) without disturbing live BLE or live RTDB telemetry.
 */
class DurableQueueDrainer(
    private val store: OfflineTelemetryStore,
    @Suppress("unused") private val batchSize: Int = 50,
    @Suppress("unused") private val maxBatchesPerPass: Int = 20,
    private val maxRetentionAgeMs: Long = OfflineRetentionPolicy.MAX_RETENTION_AGE_MS,
    private val maxRetainedRows: Int = OfflineRetentionPolicy.MAX_RETAINED_ROWS,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private val drainMutex = Mutex()

    suspend fun recoverStuckUploads(): Int =
        store.resetStuckUploadingToPending()

    /**
     * Retires any unuploaded historical Room packets to LOCAL_RETAINED and applies the explicit
     * local retention policy. NEVER invokes cloud uploads or replays stale telemetry.
     */
    suspend fun reconcileLocalRetention(
        ownerUid: String? = null,
        onProgress: suspend () -> Unit = {}
    ): DurableDrainSummary = drainMutex.withLock {
        val recovered = store.resetStuckUploadingToPending()
        val retired = store.retirePendingOfflinePacketsOnReconnect(ownerUid)
        val pruned = store.applyLocalRetentionPolicy(
            nowWallMs = nowMs(),
            maxAgeMs = maxRetentionAgeMs,
            maxRows = maxRetainedRows
        )
        if (recovered > 0 || retired > 0 || pruned.totalDeleted > 0) {
            onProgress()
        }
        DurableDrainSummary(
            recoveredStuckCount = recovered,
            unlockedAuthCount = 0,
            liveLatestSeqPushed = null,
            uploadedCount = 0,
            stoppedBecauseOfflineOrUnauth = false,
            retiredHistoricalCount = retired,
            retentionPrunedCount = pruned.totalDeleted
        )
    }

    /**
     * Retained signature for callers expecting [DurableDrainSummary], strictly enforcing NO
     * historical Room replay: retires pending packets locally and applies retention bounds without
     * invoking [pushLiveLatest] or [pushIdempotentEvent] on historical Room rows.
     */
    suspend fun drainForVerifiedOwner(
        verifiedUid: String,
        isNetworkAvailable: () -> Boolean,
        isOwnerStillVerified: (String) -> Boolean,
        @Suppress("UNUSED_PARAMETER") pushLiveLatest: suspend (StoredOfflinePacket) -> Boolean,
        @Suppress("UNUSED_PARAMETER") pushIdempotentEvent: suspend (StoredOfflinePacket) -> DurableUploadResult,
        @Suppress("UNUSED_PARAMETER") unlockAuthBlocked: Boolean = true,
        onProgress: suspend () -> Unit = {}
    ): DurableDrainSummary = drainMutex.withLock {
        if (!isNetworkAvailable() || !isOwnerStillVerified(verifiedUid)) {
            return@withLock DurableDrainSummary(stoppedBecauseOfflineOrUnauth = true)
        }
        val recovered = store.resetStuckUploadingToPending()
        val retired = store.retirePendingOfflinePacketsOnReconnect(verifiedUid)
        val pruned = store.applyLocalRetentionPolicy(
            nowWallMs = nowMs(),
            maxAgeMs = maxRetentionAgeMs,
            maxRows = maxRetainedRows
        )
        if (recovered > 0 || retired > 0 || pruned.totalDeleted > 0) {
            onProgress()
        }
        DurableDrainSummary(
            recoveredStuckCount = recovered,
            unlockedAuthCount = 0,
            liveLatestSeqPushed = null,
            uploadedCount = 0,
            stoppedBecauseOfflineOrUnauth = false,
            retiredHistoricalCount = retired,
            retentionPrunedCount = pruned.totalDeleted
        )
    }
}
