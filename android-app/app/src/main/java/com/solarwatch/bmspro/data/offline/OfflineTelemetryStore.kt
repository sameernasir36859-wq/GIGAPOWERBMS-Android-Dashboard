package com.solarwatch.bmspro.data.offline

import com.solarwatch.bmspro.protocol.Jk02Protocol
import com.solarwatch.bmspro.protocol.JkCellReading
import com.solarwatch.bmspro.protocol.JkDeviceInfoFrame
import com.solarwatch.bmspro.protocol.JkProtocolVersion
import com.solarwatch.bmspro.protocol.JkTelemetryFrame

/**
 * Pure-Kotlin representation of a durably persisted BLE telemetry packet.
 */
data class StoredOfflinePacket(
    val id: Long,
    val eventId: String,
    val ownerUid: String,
    val deviceId: String,
    val sequenceNumber: Long,
    val deviceTimestampMs: Long?,
    val receivedAtWallMs: Long,
    val receivedAtMonoMs: Long,
    val createdAtWallMs: Long,
    val uploadStatus: String,
    val firestoreUploaded: Boolean,
    val rtdbLatestUploaded: Boolean,
    val retryCount: Int,
    val lastAttemptAtMs: Long?,
    val nextRetryAtMs: Long,
    val lastError: String?,
    val uploadedAtMs: Long?,
    val frame: JkTelemetryFrame,
    val deviceInfo: JkDeviceInfoFrame?
)

/**
 * Summary counts for persistent local Room telemetry retention displayed on the Android dashboard.
 */
data class DurableQueueStats(
    val pendingCount: Int = 0,
    val readyPendingCount: Int = 0,
    val uploadingCount: Int = 0,
    val retryScheduledCount: Int = 0,
    val authBlockedCount: Int = 0,
    val uploadedCount: Int = 0,
    val unassignedOwnerCount: Int = 0,
    val unassignedForActiveDeviceCount: Int = 0,
    val otherOwnerCount: Int = 0,
    val totalStoredCount: Int = 0,
    val maxSequenceNumber: Long = 0L,
    val nextRetryAtMs: Long? = null,
    val localRetainedCount: Int = 0,
    val lastRetentionPrunedCount: Int = 0
)

/**
 * Explicit bounded local retention policy for offline/historical Room telemetry packets.
 *
 * Offline packets are retained locally for diagnostics only and NEVER replayed to Firestore or
 * RTDB upon reconnect. Records older than [MAX_RETENTION_AGE_MS] or beyond [MAX_RETAINED_ROWS]
 * are safely discarded locally without affecting current live BLE or live RTDB telemetry sync.
 */
object OfflineRetentionPolicy {
    const val MAX_RETENTION_AGE_MS: Long = 24L * 60L * 60L * 1_000L // 24 hours
    const val MAX_RETAINED_ROWS: Int = 500
    const val PRUNE_CADENCE_PACKETS: Int = 25
}

data class RetentionPruneResult(
    val expiredDeleted: Int = 0,
    val overflowDeleted: Int = 0,
    val remainingCount: Int = 0
) {
    val totalDeleted: Int get() = expiredDeleted + overflowDeleted
}

/**
 * Pure-Kotlin storage threshold evaluator.
 */
object StorageWarningPolicy {
    const val WARNING_PENDING_COUNT = 5_000
    const val CRITICAL_PENDING_COUNT = 20_000
    const val LOW_FREE_BYTES_WARNING = 50L * 1024L * 1024L // 50 MB

    fun evaluate(pendingCount: Int, freeBytes: Long?): String? {
        val lowDisk = freeBytes != null && freeBytes in 1L until LOW_FREE_BYTES_WARNING
        return when {
            lowDisk -> "Low device storage (${freeBytes!! / (1024L * 1024L)} MB free). Recent local packets remain preserved up to ${OfflineRetentionPolicy.MAX_RETAINED_ROWS} rows; Bluetooth stays active."
            pendingCount >= CRITICAL_PENDING_COUNT -> "Local telemetry history large ($pendingCount packet(s)). Recent records are preserved under ${OfflineRetentionPolicy.MAX_RETAINED_ROWS}-row retention; Bluetooth stays active."
            pendingCount >= WARNING_PENDING_COUNT -> "Local telemetry history approaching warning threshold ($pendingCount packet(s)). Recent records are preserved; Bluetooth stays active."
            else -> null
        }
    }
}

/**
 * Abstraction over the bounded Room local telemetry retention store.
 */
interface OfflineTelemetryStore {
    companion object {
        const val UNASSIGNED_OWNER_UID = "__UNASSIGNED_OWNER__"

        /**
         * Generates a deterministic, Firestore-safe (^[a-zA-Z0-9_-]{1,128}$) unique idempotent
         * event ID for every received telemetry packet.
         */
        fun buildEventId(sequenceNumber: Long, receivedAtWallMs: Long, deviceId: String): String {
            val safeDev = deviceId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(24).ifEmpty { "bms" }
            val safeSeq = sequenceNumber.coerceAtLeast(0L)
            val safeWall = receivedAtWallMs.coerceAtLeast(0L)
            return "evt_${safeDev}_s${safeSeq}_${safeWall}".take(128)
        }

        fun computeRetryBackoffMs(retryCount: Int): Long {
            val shift = (retryCount - 1).coerceIn(0, 4)
            return (2_000L * (1L shl shift)).coerceAtMost(30_000L)
        }
    }

    /**
     * Synchronously and transactionally persists a valid BLE telemetry packet on disk.
     * When [localRetainedOnly] is true (default for live/offline retention), saves directly as
     * LOCAL_RETAINED so historical packets are never uploaded or replayed on reconnect.
     */
    fun persistIncomingPacketSync(
        ownerUid: String?,
        rawDeviceId: String,
        frame: JkTelemetryFrame,
        deviceInfo: JkDeviceInfoFrame?,
        nowWallMs: Long = System.currentTimeMillis(),
        localRetainedOnly: Boolean = false
    ): Boolean

    /**
     * Crash/reboot recovery: transitions any rows stuck in UPLOADING back to PENDING.
     */
    suspend fun resetStuckUploadingToPending(): Int

    /**
     * Unlocks AUTH_BLOCKED packets strictly for the matching verified [ownerUid].
     */
    suspend fun unlockAuthBlockedForOwner(ownerUid: String): Int

    /**
     * Reads eligible unsent packets strictly in ascending sequence order.
     */
    suspend fun getReadyPendingForOwner(ownerUid: String, nowMs: Long, limit: Int): List<StoredOfflinePacket>

    /**
     * Peeks the newest pending packet strictly for non-destructive live dashboard priority.
     */
    suspend fun getNewestPendingForOwner(ownerUid: String): StoredOfflinePacket?

    suspend fun markUploading(id: Long, attemptAtMs: Long)

    suspend fun markFirestoreUploaded(id: Long, uploadedAtMs: Long)

    suspend fun markRtdbLatestUploaded(id: Long)

    suspend fun markRetryScheduled(
        id: Long,
        retryCount: Int,
        attemptAtMs: Long,
        nextRetryAtMs: Long,
        errorMessage: String,
        authBlocked: Boolean
    )

    suspend fun maxSequenceNumber(): Long

    suspend fun claimUnassignedForVerifiedDevice(verifiedUid: String, deviceId: String): Int = 0

    /**
     * Retires any historical PENDING / UPLOADING / RETRY_SCHEDULED / AUTH_BLOCKED packets to
     * LOCAL_RETAINED so old queued packets are never uploaded or replayed on reconnect.
     */
    suspend fun retirePendingOfflinePacketsOnReconnect(ownerUid: String? = null): Int = 0

    /**
     * Applies the explicit local retention policy (max age & max rows), safely discarding only
     * stale/overflow local rows without affecting live telemetry.
     */
    suspend fun applyLocalRetentionPolicy(
        nowWallMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = OfflineRetentionPolicy.MAX_RETENTION_AGE_MS,
        maxRows: Int = OfflineRetentionPolicy.MAX_RETAINED_ROWS
    ): RetentionPruneResult = RetentionPruneResult()

    suspend fun getQueueStats(ownerUid: String?, activeDeviceId: String? = null): DurableQueueStats
}

/**
 * Pure-Kotlin codec between JkTelemetryFrame / JkDeviceInfoFrame and OfflineTelemetryEntity.
 */
object OfflinePacketCodec {
    private const val CELL_SEP = ";"
    private const val FIELD_SEP = "|"
    private const val ERROR_SEP = "\u001F"

    fun encodeCells(cells: List<JkCellReading>): String =
        cells.joinToString(CELL_SEP) { "${it.cellNumber}$FIELD_SEP${it.voltageV}$FIELD_SEP${it.wireResistanceOhm}" }

    fun decodeCells(encoded: String): List<JkCellReading> {
        if (encoded.isBlank()) return emptyList()
        return encoded.split(CELL_SEP).mapNotNull { entry ->
            val parts = entry.split(FIELD_SEP)
            if (parts.size != 3) return@mapNotNull null
            val num = parts[0].toIntOrNull() ?: return@mapNotNull null
            val volt = parts[1].toDoubleOrNull() ?: return@mapNotNull null
            val res = parts[2].toDoubleOrNull() ?: 0.0
            JkCellReading(cellNumber = num, voltageV = volt, wireResistanceOhm = res)
        }
    }

    fun encodeErrors(errors: List<String>): String =
        errors.joinToString(ERROR_SEP) { it.replace(ERROR_SEP, " ").trim() }

    fun decodeErrors(encoded: String): List<String> =
        if (encoded.isBlank()) emptyList() else encoded.split(ERROR_SEP).filter { it.isNotBlank() }

    fun toEntity(
        ownerUid: String?,
        rawDeviceId: String,
        frame: JkTelemetryFrame,
        deviceInfo: JkDeviceInfoFrame?,
        createdAtWallMs: Long,
        localRetainedOnly: Boolean = false
    ): OfflineTelemetryEntity {
        val cleanOwner = ownerUid?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveOwner = cleanOwner ?: OfflineTelemetryStore.UNASSIGNED_OWNER_UID
        val initialStatus = when {
            cleanOwner == null -> PacketUploadStatus.OWNER_UNASSIGNED
            localRetainedOnly -> PacketUploadStatus.LOCAL_RETAINED
            else -> PacketUploadStatus.PENDING
        }
        val receiveWall = if (frame.receivedAtWallMs > 0L) frame.receivedAtWallMs else createdAtWallMs
        val eventId = OfflineTelemetryStore.buildEventId(frame.sequenceNumber, receiveWall, rawDeviceId)
        return OfflineTelemetryEntity(
            eventId = eventId,
            ownerUid = effectiveOwner,
            deviceId = rawDeviceId,
            sequenceNumber = frame.sequenceNumber,
            deviceTimestampMs = null,
            receivedAtWallMs = receiveWall,
            receivedAtMonoMs = frame.receivedAtMonoMs,
            createdAtWallMs = createdAtWallMs,
            uploadStatus = initialStatus,
            firestoreUploaded = false,
            rtdbLatestUploaded = false,
            retryCount = 0,
            lastAttemptAtMs = null,
            nextRetryAtMs = 0L,
            lastError = if (cleanOwner == null) "Received before authenticated owner UID was known; parked safely without deleting or reassigning." else null,
            uploadedAtMs = null,
            socPercent = frame.socPercent,
            sohPercent = frame.sohPercent,
            packVoltageV = frame.packVoltageV,
            packCurrentA = frame.packCurrentA,
            packPowerW = frame.packPowerW,
            remainingCapacityAh = frame.remainingCapacityAh,
            nominalCapacityAh = frame.nominalCapacityAh,
            cycleCount = frame.cycleCount ?: -1L,
            mosfetTempC = frame.mosfetTempC,
            batteryTemp1C = frame.batteryTemp1C,
            batteryTemp2C = frame.batteryTemp2C,
            batteryTemp3C = frame.batteryTemp3C,
            batteryTemp4C = frame.batteryTemp4C,
            batteryTemp5C = frame.batteryTemp5C,
            balancingCurrentA = frame.balancingCurrentA,
            chargeMosfetOn = frame.chargeMosfetOn,
            dischargeMosfetOn = frame.dischargeMosfetOn,
            balancerEnabled = frame.balancerEnabled,
            alarmMask = frame.alarmMask,
            cellAvgV = frame.cellAvgV,
            cellDiffMv = frame.cellDiffMv,
            decodeDurationMs = frame.decodeDurationMs,
            balanceActionCode = frame.balanceActionCode,
            runtimeSeconds = frame.runtimeSeconds,
            batteryTypeCode = frame.batteryTypeCode,
            chargerPlugged = frame.chargerPlugged,
            heatingActive = frame.heatingActive,
            protocolVersion = frame.protocolVersion.name,
            cellsEncoded = encodeCells(frame.cells),
            activeErrorsEncoded = encodeErrors(frame.activeErrorMessages),
            deviceName = deviceInfo?.deviceName,
            hardwareVersion = deviceInfo?.hardwareVersion,
            softwareVersion = deviceInfo?.softwareVersion,
            serialNumber = deviceInfo?.serialNumber,
            vendorId = deviceInfo?.vendorId,
            uart1Protocol = deviceInfo?.uart1Protocol
        )
    }

    fun toStoredPacket(entity: OfflineTelemetryEntity): StoredOfflinePacket {
        val protocol = runCatching { JkProtocolVersion.valueOf(entity.protocolVersion) }
            .getOrDefault(JkProtocolVersion.JK02_32S)
        val frame = JkTelemetryFrame(
            socPercent = entity.socPercent,
            sohPercent = entity.sohPercent,
            packVoltageV = entity.packVoltageV,
            packCurrentA = entity.packCurrentA,
            packPowerW = entity.packPowerW,
            remainingCapacityAh = entity.remainingCapacityAh,
            nominalCapacityAh = entity.nominalCapacityAh,
            cycleCount = Jk02Protocol.parseValidatedCycleCount(entity.cycleCount),
            mosfetTempC = entity.mosfetTempC,
            batteryTemp1C = entity.batteryTemp1C,
            batteryTemp2C = entity.batteryTemp2C,
            balancingCurrentA = entity.balancingCurrentA,
            chargeMosfetOn = entity.chargeMosfetOn,
            dischargeMosfetOn = entity.dischargeMosfetOn,
            balancerEnabled = entity.balancerEnabled,
            alarmMask = entity.alarmMask,
            cells = decodeCells(entity.cellsEncoded),
            cellAvgV = entity.cellAvgV,
            cellDiffMv = entity.cellDiffMv,
            receivedAtMonoMs = entity.receivedAtMonoMs,
            receivedAtWallMs = entity.receivedAtWallMs,
            decodeDurationMs = entity.decodeDurationMs,
            sequenceNumber = entity.sequenceNumber,
            balanceActionCode = entity.balanceActionCode,
            runtimeSeconds = entity.runtimeSeconds,
            batteryTypeCode = entity.batteryTypeCode,
            chargerPlugged = entity.chargerPlugged,
            heatingActive = entity.heatingActive,
            protocolVersion = protocol,
            batteryTemp3C = entity.batteryTemp3C,
            batteryTemp4C = entity.batteryTemp4C,
            batteryTemp5C = entity.batteryTemp5C,
            activeErrorMessages = decodeErrors(entity.activeErrorsEncoded)
        )
        val info = if (!entity.deviceName.isNullOrBlank() ||
            !entity.hardwareVersion.isNullOrBlank() ||
            !entity.softwareVersion.isNullOrBlank()
        ) {
            JkDeviceInfoFrame(
                vendorId = entity.vendorId ?: "",
                hardwareVersion = entity.hardwareVersion ?: "",
                softwareVersion = entity.softwareVersion ?: "",
                uptimeSeconds = 0L,
                deviceName = entity.deviceName ?: "",
                serialNumber = entity.serialNumber ?: "",
                uart1Protocol = entity.uart1Protocol ?: "001 - JK BMS RS485 Modbus V1.0",
                inferredProtocolVersion = protocol
            )
        } else {
            null
        }
        return StoredOfflinePacket(
            id = entity.id,
            eventId = entity.eventId,
            ownerUid = entity.ownerUid,
            deviceId = entity.deviceId,
            sequenceNumber = entity.sequenceNumber,
            deviceTimestampMs = entity.deviceTimestampMs,
            receivedAtWallMs = entity.receivedAtWallMs,
            receivedAtMonoMs = entity.receivedAtMonoMs,
            createdAtWallMs = entity.createdAtWallMs,
            uploadStatus = entity.uploadStatus,
            firestoreUploaded = entity.firestoreUploaded,
            rtdbLatestUploaded = entity.rtdbLatestUploaded,
            retryCount = entity.retryCount,
            lastAttemptAtMs = entity.lastAttemptAtMs,
            nextRetryAtMs = entity.nextRetryAtMs,
            lastError = entity.lastError,
            uploadedAtMs = entity.uploadedAtMs,
            frame = frame,
            deviceInfo = info
        )
    }
}

/**
 * Bounded Room-backed local telemetry store implementing explicit retention without historical
 * cloud replay.
 */
class RoomOfflineTelemetryStore(
    private val dao: OfflineTelemetryDao
) : OfflineTelemetryStore {
    @Volatile
    private var lastRetentionPrunedCount: Int = 0

    override fun persistIncomingPacketSync(
        ownerUid: String?,
        rawDeviceId: String,
        frame: JkTelemetryFrame,
        deviceInfo: JkDeviceInfoFrame?,
        nowWallMs: Long,
        localRetainedOnly: Boolean
    ): Boolean {
        val entity = OfflinePacketCodec.toEntity(
            ownerUid = ownerUid,
            rawDeviceId = rawDeviceId,
            frame = frame,
            deviceInfo = deviceInfo,
            createdAtWallMs = nowWallMs,
            localRetainedOnly = localRetainedOnly
        )
        return dao.insertPacketTransactionally(entity) != -1L
    }

    override suspend fun resetStuckUploadingToPending(): Int =
        dao.resetStuckUploadingToPending()

    override suspend fun unlockAuthBlockedForOwner(ownerUid: String): Int {
        val clean = ownerUid.trim()
        if (clean.isEmpty() || clean == OfflineTelemetryStore.UNASSIGNED_OWNER_UID) return 0
        return dao.unlockAuthBlockedForOwner(clean)
    }

    override suspend fun getReadyPendingForOwner(
        ownerUid: String,
        nowMs: Long,
        limit: Int
    ): List<StoredOfflinePacket> {
        val clean = ownerUid.trim()
        if (clean.isEmpty() || clean == OfflineTelemetryStore.UNASSIGNED_OWNER_UID || limit <= 0) {
            return emptyList()
        }
        return dao.getReadyPendingForOwner(clean, nowMs, limit).map { OfflinePacketCodec.toStoredPacket(it) }
    }

    override suspend fun getNewestPendingForOwner(ownerUid: String): StoredOfflinePacket? {
        val clean = ownerUid.trim()
        if (clean.isEmpty() || clean == OfflineTelemetryStore.UNASSIGNED_OWNER_UID) return null
        return dao.getNewestPendingForOwner(clean)?.let { OfflinePacketCodec.toStoredPacket(it) }
    }

    override suspend fun markUploading(id: Long, attemptAtMs: Long) {
        dao.markUploading(id, attemptAtMs)
    }

    override suspend fun markFirestoreUploaded(id: Long, uploadedAtMs: Long) {
        dao.markFirestoreUploaded(id, uploadedAtMs)
    }

    override suspend fun markRtdbLatestUploaded(id: Long) {
        dao.markRtdbLatestUploaded(id)
    }

    override suspend fun markRetryScheduled(
        id: Long,
        retryCount: Int,
        attemptAtMs: Long,
        nextRetryAtMs: Long,
        errorMessage: String,
        authBlocked: Boolean
    ) {
        val status = if (authBlocked) PacketUploadStatus.AUTH_BLOCKED else PacketUploadStatus.RETRY_SCHEDULED
        dao.markRetryScheduled(
            id = id,
            nextStatus = status,
            retryCount = retryCount,
            attemptAtMs = attemptAtMs,
            nextRetryAtMs = nextRetryAtMs,
            errorMessage = errorMessage.take(240)
        )
    }

    override suspend fun maxSequenceNumber(): Long =
        dao.maxSequenceNumber() ?: 0L

    override suspend fun claimUnassignedForVerifiedDevice(verifiedUid: String, deviceId: String): Int {
        val cleanUid = verifiedUid.trim()
        val cleanDev = deviceId.trim()
        if (cleanUid.isEmpty() || cleanUid == OfflineTelemetryStore.UNASSIGNED_OWNER_UID || cleanDev.isEmpty()) {
            return 0
        }
        return dao.claimUnassignedForVerifiedDevice(cleanUid, cleanDev)
    }

    override suspend fun retirePendingOfflinePacketsOnReconnect(ownerUid: String?): Int {
        val clean = ownerUid?.trim()?.takeIf { it.isNotEmpty() && it != OfflineTelemetryStore.UNASSIGNED_OWNER_UID }
        return if (clean != null) {
            dao.retirePendingForOwner(clean)
        } else {
            dao.retireAllPendingAsLocalRetained()
        }
    }

    override suspend fun applyLocalRetentionPolicy(
        nowWallMs: Long,
        maxAgeMs: Long,
        maxRows: Int
    ): RetentionPruneResult {
        val safeMaxRows = maxRows.coerceAtLeast(1)
        val cutoffWallMs = (nowWallMs - maxAgeMs.coerceAtLeast(60_000L)).coerceAtLeast(0L)
        val expired = dao.deleteExpiredLocalPackets(cutoffWallMs)
        val overflow = dao.deleteOverflowOldestLocalPackets(safeMaxRows)
        val remaining = dao.countTotalStored()
        val total = expired + overflow
        if (total > 0) {
            lastRetentionPrunedCount += total
        }
        return RetentionPruneResult(
            expiredDeleted = expired,
            overflowDeleted = overflow,
            remainingCount = remaining
        )
    }

    override suspend fun getQueueStats(ownerUid: String?, activeDeviceId: String?): DurableQueueStats {
        val clean = ownerUid?.trim()?.takeIf { it.isNotEmpty() && it != OfflineTelemetryStore.UNASSIGNED_OWNER_UID }
        val cleanDev = activeDeviceId?.trim()?.takeIf { it.isNotEmpty() }
        val pending = if (clean != null) dao.countPendingForOwner(clean) else dao.countAllPendingOwned()
        val ready = if (clean != null) dao.countReadyPendingForOwner(clean) else 0
        val uploading = if (clean != null) dao.countUploadingForOwner(clean) else 0
        val retry = if (clean != null) dao.countRetryScheduledForOwner(clean) else 0
        val authBlocked = if (clean != null) dao.countAuthBlockedForOwner(clean) else 0
        val uploaded = if (clean != null) dao.countUploadedForOwner(clean) else 0
        val localRetained = if (clean != null) dao.countLocalRetainedForOwner(clean) else dao.countAllLocalRetained()
        val unassigned = dao.countUnassignedOwner()
        val unassignedForDev = if (cleanDev != null) dao.countUnassignedOwnerForDevice(cleanDev) else unassigned
        val otherOwner = if (clean != null) dao.countOtherOwnerPackets(clean) else 0
        val total = dao.countTotalStored()
        val maxSeq = dao.maxSequenceNumber() ?: 0L
        val nextRetry = if (clean != null) dao.nextScheduledRetryAtMs(clean, System.currentTimeMillis()) else null
        return DurableQueueStats(
            pendingCount = pending,
            readyPendingCount = ready,
            uploadingCount = uploading,
            retryScheduledCount = retry,
            authBlockedCount = authBlocked,
            uploadedCount = uploaded,
            unassignedOwnerCount = unassigned,
            unassignedForActiveDeviceCount = unassignedForDev,
            otherOwnerCount = otherOwner,
            totalStoredCount = total,
            maxSequenceNumber = maxSeq,
            nextRetryAtMs = nextRetry,
            localRetainedCount = localRetained,
            lastRetentionPrunedCount = lastRetentionPrunedCount
        )
    }
}

/**
 * Deterministic in-memory local retention store implementing identical transactional semantics
 * for JVM unit testing without SQLite/Robolectric.
 */
class InMemoryOfflineTelemetryStore : OfflineTelemetryStore {
    private val lock = Any()
    private val rows = mutableListOf<OfflineTelemetryEntity>()
    private var nextId = 1L
    private var lastRetentionPrunedCount = 0

    override fun persistIncomingPacketSync(
        ownerUid: String?,
        rawDeviceId: String,
        frame: JkTelemetryFrame,
        deviceInfo: JkDeviceInfoFrame?,
        nowWallMs: Long,
        localRetainedOnly: Boolean
    ): Boolean = synchronized(lock) {
        val entity = OfflinePacketCodec.toEntity(
            ownerUid = ownerUid,
            rawDeviceId = rawDeviceId,
            frame = frame,
            deviceInfo = deviceInfo,
            createdAtWallMs = nowWallMs,
            localRetainedOnly = localRetainedOnly
        )
        val duplicate = rows.any {
            it.eventId == entity.eventId ||
                (it.ownerUid == entity.ownerUid && it.deviceId == entity.deviceId && it.sequenceNumber == entity.sequenceNumber)
        }
        if (duplicate) return@synchronized false
        rows.add(entity.copy(id = nextId++))
        true
    }

    override suspend fun resetStuckUploadingToPending(): Int = synchronized(lock) {
        var count = 0
        for (i in rows.indices) {
            if (rows[i].uploadStatus == PacketUploadStatus.UPLOADING) {
                rows[i] = rows[i].copy(
                    uploadStatus = PacketUploadStatus.LOCAL_RETAINED,
                    nextRetryAtMs = 0L,
                    lastError = null
                )
                count += 1
            }
        }
        count
    }

    override suspend fun retirePendingOfflinePacketsOnReconnect(ownerUid: String?): Int = synchronized(lock) {
        val clean = ownerUid?.trim()?.takeIf { it.isNotEmpty() && it != OfflineTelemetryStore.UNASSIGNED_OWNER_UID }
        var retired = 0
        for (i in rows.indices) {
            val r = rows[i]
            val ownerMatches = clean == null || r.ownerUid == clean
            val isQueuedStatus = r.uploadStatus == PacketUploadStatus.PENDING ||
                r.uploadStatus == PacketUploadStatus.UPLOADING ||
                r.uploadStatus == PacketUploadStatus.RETRY_SCHEDULED ||
                r.uploadStatus == PacketUploadStatus.AUTH_BLOCKED
            if (ownerMatches && !r.firestoreUploaded && isQueuedStatus) {
                rows[i] = r.copy(
                    uploadStatus = PacketUploadStatus.LOCAL_RETAINED,
                    nextRetryAtMs = 0L,
                    lastError = null
                )
                retired += 1
            }
        }
        retired
    }

    override suspend fun applyLocalRetentionPolicy(
        nowWallMs: Long,
        maxAgeMs: Long,
        maxRows: Int
    ): RetentionPruneResult = synchronized(lock) {
        val safeMaxRows = maxRows.coerceAtLeast(1)
        val cutoffWallMs = (nowWallMs - maxAgeMs.coerceAtLeast(60_000L)).coerceAtLeast(0L)
        val beforeExpired = rows.size
        rows.removeAll { it.receivedAtWallMs < cutoffWallMs }
        val expiredDeleted = beforeExpired - rows.size

        var overflowDeleted = 0
        if (rows.size > safeMaxRows) {
            val keepIds = rows.sortedWith(
                compareByDescending<OfflineTelemetryEntity> { it.receivedAtWallMs }
                    .thenByDescending { it.id }
            ).take(safeMaxRows).map { it.id }.toHashSet()
            val beforeOverflow = rows.size
            rows.removeAll { it.id !in keepIds }
            overflowDeleted = beforeOverflow - rows.size
        }
        val totalDeleted = expiredDeleted + overflowDeleted
        if (totalDeleted > 0) {
            lastRetentionPrunedCount += totalDeleted
        }
        RetentionPruneResult(
            expiredDeleted = expiredDeleted,
            overflowDeleted = overflowDeleted,
            remainingCount = rows.size
        )
    }

    override suspend fun unlockAuthBlockedForOwner(ownerUid: String): Int = synchronized(lock) {
        val clean = ownerUid.trim()
        if (clean.isEmpty() || clean == OfflineTelemetryStore.UNASSIGNED_OWNER_UID) return@synchronized 0
        var count = 0
        for (i in rows.indices) {
            val r = rows[i]
            if (r.ownerUid == clean && r.uploadStatus == PacketUploadStatus.AUTH_BLOCKED && !r.firestoreUploaded) {
                rows[i] = r.copy(uploadStatus = PacketUploadStatus.PENDING, nextRetryAtMs = 0L)
                count += 1
            }
        }
        count
    }

    override suspend fun getReadyPendingForOwner(
        ownerUid: String,
        nowMs: Long,
        limit: Int
    ): List<StoredOfflinePacket> = synchronized(lock) {
        val clean = ownerUid.trim()
        if (clean.isEmpty() || clean == OfflineTelemetryStore.UNASSIGNED_OWNER_UID || limit <= 0) {
            return@synchronized emptyList()
        }
        rows.filter {
            it.ownerUid == clean &&
                !it.firestoreUploaded &&
                (it.uploadStatus == PacketUploadStatus.PENDING || it.uploadStatus == PacketUploadStatus.RETRY_SCHEDULED) &&
                it.nextRetryAtMs <= nowMs
        }
            .sortedWith(
                compareBy<OfflineTelemetryEntity> { it.sequenceNumber }
                    .thenBy { it.receivedAtWallMs }
                    .thenBy { it.id }
            )
            .take(limit)
            .map { OfflinePacketCodec.toStoredPacket(it) }
    }

    override suspend fun getNewestPendingForOwner(ownerUid: String): StoredOfflinePacket? = synchronized(lock) {
        val clean = ownerUid.trim()
        if (clean.isEmpty() || clean == OfflineTelemetryStore.UNASSIGNED_OWNER_UID) return@synchronized null
        rows.filter { it.ownerUid == clean && !it.firestoreUploaded }
            .maxWithOrNull(
                compareBy<OfflineTelemetryEntity> { it.sequenceNumber }
                    .thenBy { it.receivedAtWallMs }
                    .thenBy { it.id }
            )
            ?.let { OfflinePacketCodec.toStoredPacket(it) }
    }

    override suspend fun markUploading(id: Long, attemptAtMs: Long) = synchronized(lock) {
        val idx = rows.indexOfFirst { it.id == id && !it.firestoreUploaded }
        if (idx >= 0) {
            rows[idx] = rows[idx].copy(uploadStatus = PacketUploadStatus.UPLOADING, lastAttemptAtMs = attemptAtMs)
        }
    }

    override suspend fun markFirestoreUploaded(id: Long, uploadedAtMs: Long) = synchronized(lock) {
        val idx = rows.indexOfFirst { it.id == id }
        if (idx >= 0) {
            rows[idx] = rows[idx].copy(
                firestoreUploaded = true,
                uploadStatus = PacketUploadStatus.UPLOADED,
                uploadedAtMs = uploadedAtMs,
                lastError = null
            )
        }
    }

    override suspend fun markRtdbLatestUploaded(id: Long) = synchronized(lock) {
        val idx = rows.indexOfFirst { it.id == id }
        if (idx >= 0) {
            rows[idx] = rows[idx].copy(rtdbLatestUploaded = true)
        }
    }

    override suspend fun markRetryScheduled(
        id: Long,
        retryCount: Int,
        attemptAtMs: Long,
        nextRetryAtMs: Long,
        errorMessage: String,
        authBlocked: Boolean
    ) = synchronized(lock) {
        val idx = rows.indexOfFirst { it.id == id && !it.firestoreUploaded }
        if (idx >= 0) {
            rows[idx] = rows[idx].copy(
                uploadStatus = if (authBlocked) PacketUploadStatus.AUTH_BLOCKED else PacketUploadStatus.RETRY_SCHEDULED,
                retryCount = retryCount,
                lastAttemptAtMs = attemptAtMs,
                nextRetryAtMs = nextRetryAtMs,
                lastError = errorMessage.take(240)
            )
        }
    }

    override suspend fun maxSequenceNumber(): Long = synchronized(lock) {
        rows.maxOfOrNull { it.sequenceNumber } ?: 0L
    }

    override suspend fun claimUnassignedForVerifiedDevice(verifiedUid: String, deviceId: String): Int = synchronized(lock) {
        val cleanUid = verifiedUid.trim()
        val cleanDev = deviceId.trim()
        if (cleanUid.isEmpty() || cleanUid == OfflineTelemetryStore.UNASSIGNED_OWNER_UID || cleanDev.isEmpty()) {
            return@synchronized 0
        }
        var claimed = 0
        for (i in rows.indices) {
            val r = rows[i]
            if (r.ownerUid == OfflineTelemetryStore.UNASSIGNED_OWNER_UID &&
                r.uploadStatus == PacketUploadStatus.OWNER_UNASSIGNED &&
                r.deviceId == cleanDev &&
                !r.firestoreUploaded
            ) {
                val collides = rows.any {
                    it.ownerUid == cleanUid &&
                        it.deviceId == r.deviceId &&
                        it.sequenceNumber == r.sequenceNumber
                }
                if (!collides) {
                    rows[i] = r.copy(
                        ownerUid = cleanUid,
                        uploadStatus = PacketUploadStatus.LOCAL_RETAINED,
                        nextRetryAtMs = 0L,
                        lastError = null
                    )
                    claimed += 1
                }
            }
        }
        claimed
    }

    override suspend fun getQueueStats(ownerUid: String?, activeDeviceId: String?): DurableQueueStats = synchronized(lock) {
        val clean = ownerUid?.trim()?.takeIf { it.isNotEmpty() && it != OfflineTelemetryStore.UNASSIGNED_OWNER_UID }
        val cleanDev = activeDeviceId?.trim()?.takeIf { it.isNotEmpty() }
        val now = System.currentTimeMillis()
        val pending = if (clean != null) {
            rows.count { it.ownerUid == clean && !it.firestoreUploaded && it.uploadStatus != PacketUploadStatus.LOCAL_RETAINED }
        } else {
            rows.count { !it.firestoreUploaded && it.uploadStatus != PacketUploadStatus.OWNER_UNASSIGNED && it.uploadStatus != PacketUploadStatus.LOCAL_RETAINED }
        }
        val localRetained = if (clean != null) {
            rows.count { it.ownerUid == clean && it.uploadStatus == PacketUploadStatus.LOCAL_RETAINED }
        } else {
            rows.count { it.uploadStatus == PacketUploadStatus.LOCAL_RETAINED }
        }
        val ready = if (clean != null) {
            rows.count { it.ownerUid == clean && it.uploadStatus == PacketUploadStatus.PENDING && !it.firestoreUploaded }
        } else 0
        val uploading = if (clean != null) {
            rows.count { it.ownerUid == clean && it.uploadStatus == PacketUploadStatus.UPLOADING && !it.firestoreUploaded }
        } else 0
        val retry = if (clean != null) {
            rows.count { it.ownerUid == clean && it.uploadStatus == PacketUploadStatus.RETRY_SCHEDULED && !it.firestoreUploaded }
        } else 0
        val authBlocked = if (clean != null) {
            rows.count { it.ownerUid == clean && it.uploadStatus == PacketUploadStatus.AUTH_BLOCKED && !it.firestoreUploaded }
        } else 0
        val uploaded = if (clean != null) {
            rows.count { it.ownerUid == clean && it.firestoreUploaded }
        } else 0
        val unassigned = rows.count { it.uploadStatus == PacketUploadStatus.OWNER_UNASSIGNED }
        val unassignedForDev = if (cleanDev != null) {
            rows.count { it.uploadStatus == PacketUploadStatus.OWNER_UNASSIGNED && it.deviceId == cleanDev && !it.firestoreUploaded }
        } else unassigned
        val otherOwner = if (clean != null) {
            rows.count { it.ownerUid != clean && it.uploadStatus != PacketUploadStatus.OWNER_UNASSIGNED }
        } else 0
        val nextRetry = if (clean != null) {
            rows.filter {
                it.ownerUid == clean && !it.firestoreUploaded &&
                    (it.uploadStatus == PacketUploadStatus.RETRY_SCHEDULED || it.uploadStatus == PacketUploadStatus.AUTH_BLOCKED) &&
                    it.nextRetryAtMs > now
            }.minOfOrNull { it.nextRetryAtMs }
        } else null
        DurableQueueStats(
            pendingCount = pending,
            readyPendingCount = ready,
            uploadingCount = uploading,
            retryScheduledCount = retry,
            authBlockedCount = authBlocked,
            uploadedCount = uploaded,
            unassignedOwnerCount = unassigned,
            unassignedForActiveDeviceCount = unassignedForDev,
            otherOwnerCount = otherOwner,
            totalStoredCount = rows.size,
            maxSequenceNumber = rows.maxOfOrNull { it.sequenceNumber } ?: 0L,
            nextRetryAtMs = nextRetry,
            localRetainedCount = localRetained,
            lastRetentionPrunedCount = lastRetentionPrunedCount
        )
    }
}
