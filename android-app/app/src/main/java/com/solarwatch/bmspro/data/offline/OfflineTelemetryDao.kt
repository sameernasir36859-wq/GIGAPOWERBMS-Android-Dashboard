package com.solarwatch.bmspro.data.offline

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

/**
 * Transactional Room DAO for local BLE telemetry retention.
 *
 * Supports explicit local retention bounds (max age and max row cap) and transitions legacy
 * queued packets to LOCAL_RETAINED on reconnect so historical offline packets are never replayed.
 */
@Dao
interface OfflineTelemetryDao {
    /**
     * Transactional idempotent insert. Duplicate event_id or (owner_uid, device_id, sequence_number)
     * records are ignored so existing records are NEVER overwritten.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertIgnoreSync(entity: OfflineTelemetryEntity): Long

    @Transaction
    fun insertPacketTransactionally(entity: OfflineTelemetryEntity): Long =
        insertIgnoreSync(entity)

    /**
     * Crash/reboot recovery: any packet stranded in UPLOADING when the process died is safely
     * transitioned to LOCAL_RETAINED so it is retained locally without historical replay.
     */
    @Transaction
    @Query(
        """
        UPDATE offline_telemetry_packets
        SET upload_status = 'LOCAL_RETAINED',
            next_retry_at_ms = 0,
            last_error = NULL
        WHERE upload_status = 'UPLOADING'
        """
    )
    suspend fun resetStuckUploadingToPending(): Int

    /**
     * Retires all pending/retry/auth-blocked/uploading historical rows for [ownerUid] to
     * LOCAL_RETAINED so historical offline telemetry is never replayed to Firestore or RTDB.
     */
    @Transaction
    @Query(
        """
        UPDATE offline_telemetry_packets
        SET upload_status = 'LOCAL_RETAINED',
            next_retry_at_ms = 0,
            last_error = NULL
        WHERE owner_uid = :ownerUid
          AND firestore_uploaded = 0
          AND upload_status IN ('PENDING', 'UPLOADING', 'RETRY_SCHEDULED', 'AUTH_BLOCKED')
        """
    )
    suspend fun retirePendingForOwner(ownerUid: String): Int

    /**
     * Retires all pending/retry/auth-blocked/uploading historical rows across all owners to
     * LOCAL_RETAINED so stale historical telemetry is never replayed on reconnect.
     */
    @Transaction
    @Query(
        """
        UPDATE offline_telemetry_packets
        SET upload_status = 'LOCAL_RETAINED',
            next_retry_at_ms = 0,
            last_error = NULL
        WHERE firestore_uploaded = 0
          AND upload_status IN ('PENDING', 'UPLOADING', 'RETRY_SCHEDULED', 'AUTH_BLOCKED')
        """
    )
    suspend fun retireAllPendingAsLocalRetained(): Int

    /**
     * Explicit retention cleanup: deletes local rows older than [cutoffWallMs].
     */
    @Transaction
    @Query("DELETE FROM offline_telemetry_packets WHERE received_at_wall_ms < :cutoffWallMs")
    suspend fun deleteExpiredLocalPackets(cutoffWallMs: Long): Int

    /**
     * Explicit retention cleanup: keeps only the newest [maxRows] rows by wall timestamp and ID.
     */
    @Transaction
    @Query(
        """
        DELETE FROM offline_telemetry_packets
        WHERE id NOT IN (
            SELECT id FROM offline_telemetry_packets
            ORDER BY received_at_wall_ms DESC, id DESC
            LIMIT :maxRows
        )
        """
    )
    suspend fun deleteOverflowOldestLocalPackets(maxRows: Int): Int

    /**
     * Unlocks packets previously blocked on expired/missing auth strictly for the exact same ownerUid.
     */
    @Transaction
    @Query(
        """
        UPDATE offline_telemetry_packets
        SET upload_status = 'PENDING',
            next_retry_at_ms = 0
        WHERE owner_uid = :ownerUid
          AND upload_status = 'AUTH_BLOCKED'
          AND firestore_uploaded = 0
        """
    )
    suspend fun unlockAuthBlockedForOwner(ownerUid: String): Int

    /**
     * Reads eligible unsent packets in strict ascending original sequence order.
     */
    @Query(
        """
        SELECT * FROM offline_telemetry_packets
        WHERE owner_uid = :ownerUid
          AND firestore_uploaded = 0
          AND upload_status IN ('PENDING', 'RETRY_SCHEDULED')
          AND next_retry_at_ms <= :nowMs
        ORDER BY sequence_number ASC, received_at_wall_ms ASC, id ASC
        LIMIT :limit
        """
    )
    suspend fun getReadyPendingForOwner(
        ownerUid: String,
        nowMs: Long,
        limit: Int
    ): List<OfflineTelemetryEntity>

    /**
     * Peeks the newest unuploaded packet strictly for local diagnostics.
     */
    @Query(
        """
        SELECT * FROM offline_telemetry_packets
        WHERE owner_uid = :ownerUid
          AND firestore_uploaded = 0
        ORDER BY sequence_number DESC, received_at_wall_ms DESC, id DESC
        LIMIT 1
        """
    )
    suspend fun getNewestPendingForOwner(ownerUid: String): OfflineTelemetryEntity?

    @Transaction
    @Query(
        """
        UPDATE offline_telemetry_packets
        SET upload_status = 'UPLOADING',
            last_attempt_at_ms = :attemptAtMs
        WHERE id = :id
          AND firestore_uploaded = 0
        """
    )
    suspend fun markUploading(id: Long, attemptAtMs: Long): Int

    /**
     * Marks a packet confirmed UPLOADED strictly AFTER Firebase acknowledges the write.
     */
    @Transaction
    @Query(
        """
        UPDATE offline_telemetry_packets
        SET firestore_uploaded = 1,
            upload_status = 'UPLOADED',
            uploaded_at_ms = :uploadedAtMs,
            last_error = NULL
        WHERE id = :id
        """
    )
    suspend fun markFirestoreUploaded(id: Long, uploadedAtMs: Long): Int

    @Transaction
    @Query(
        """
        UPDATE offline_telemetry_packets
        SET rtdb_latest_uploaded = 1
        WHERE id = :id
        """
    )
    suspend fun markRtdbLatestUploaded(id: Long): Int

    @Transaction
    @Query(
        """
        UPDATE offline_telemetry_packets
        SET upload_status = :nextStatus,
            retry_count = :retryCount,
            last_attempt_at_ms = :attemptAtMs,
            next_retry_at_ms = :nextRetryAtMs,
            last_error = :errorMessage
        WHERE id = :id
          AND firestore_uploaded = 0
        """
    )
    suspend fun markRetryScheduled(
        id: Long,
        nextStatus: String,
        retryCount: Int,
        attemptAtMs: Long,
        nextRetryAtMs: Long,
        errorMessage: String
    ): Int

    @Query("SELECT MAX(sequence_number) FROM offline_telemetry_packets")
    suspend fun maxSequenceNumber(): Long?

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets WHERE firestore_uploaded = 0 AND upload_status NOT IN ('OWNER_UNASSIGNED', 'LOCAL_RETAINED')")
    suspend fun countAllPendingOwned(): Int

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets WHERE owner_uid = :ownerUid AND firestore_uploaded = 0 AND upload_status != 'LOCAL_RETAINED'")
    suspend fun countPendingForOwner(ownerUid: String): Int

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets WHERE owner_uid = :ownerUid AND upload_status = 'LOCAL_RETAINED'")
    suspend fun countLocalRetainedForOwner(ownerUid: String): Int

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets WHERE upload_status = 'LOCAL_RETAINED'")
    suspend fun countAllLocalRetained(): Int

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets WHERE owner_uid = :ownerUid AND upload_status = 'RETRY_SCHEDULED' AND firestore_uploaded = 0")
    suspend fun countRetryScheduledForOwner(ownerUid: String): Int

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets WHERE owner_uid = :ownerUid AND upload_status = 'AUTH_BLOCKED' AND firestore_uploaded = 0")
    suspend fun countAuthBlockedForOwner(ownerUid: String): Int

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets WHERE owner_uid = :ownerUid AND firestore_uploaded = 1")
    suspend fun countUploadedForOwner(ownerUid: String): Int

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets WHERE upload_status = 'OWNER_UNASSIGNED'")
    suspend fun countUnassignedOwner(): Int

    @Query(
        """
        SELECT COUNT(*) FROM offline_telemetry_packets
        WHERE upload_status = 'OWNER_UNASSIGNED'
          AND device_id = :deviceId
          AND firestore_uploaded = 0
        """
    )
    suspend fun countUnassignedOwnerForDevice(deviceId: String): Int

    /**
     * Claims records captured before auth hydrated (OWNER_UNASSIGNED) for the current owner and
     * marks them LOCAL_RETAINED under explicit local retention (without cloud replay).
     */
    @Transaction
    @Query(
        """
        UPDATE offline_telemetry_packets
        SET owner_uid = :verifiedUid,
            upload_status = 'LOCAL_RETAINED',
            next_retry_at_ms = 0,
            last_error = NULL
        WHERE owner_uid = '__UNASSIGNED_OWNER__'
          AND upload_status = 'OWNER_UNASSIGNED'
          AND device_id = :deviceId
          AND firestore_uploaded = 0
          AND NOT EXISTS (
              SELECT 1 FROM offline_telemetry_packets AS existing
              WHERE existing.owner_uid = :verifiedUid
                AND existing.device_id = offline_telemetry_packets.device_id
                AND existing.sequence_number = offline_telemetry_packets.sequence_number
          )
        """
    )
    suspend fun claimUnassignedForVerifiedDevice(verifiedUid: String, deviceId: String): Int

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets WHERE owner_uid = :ownerUid AND upload_status = 'PENDING' AND firestore_uploaded = 0")
    suspend fun countReadyPendingForOwner(ownerUid: String): Int

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets WHERE owner_uid = :ownerUid AND upload_status = 'UPLOADING' AND firestore_uploaded = 0")
    suspend fun countUploadingForOwner(ownerUid: String): Int

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets WHERE owner_uid != :ownerUid AND upload_status != 'OWNER_UNASSIGNED'")
    suspend fun countOtherOwnerPackets(ownerUid: String): Int

    @Query("SELECT MIN(next_retry_at_ms) FROM offline_telemetry_packets WHERE owner_uid = :ownerUid AND firestore_uploaded = 0 AND upload_status IN ('RETRY_SCHEDULED', 'AUTH_BLOCKED') AND next_retry_at_ms > :nowMs")
    suspend fun nextScheduledRetryAtMs(ownerUid: String, nowMs: Long): Long?

    @Query("SELECT COUNT(*) FROM offline_telemetry_packets")
    suspend fun countTotalStored(): Int
}
