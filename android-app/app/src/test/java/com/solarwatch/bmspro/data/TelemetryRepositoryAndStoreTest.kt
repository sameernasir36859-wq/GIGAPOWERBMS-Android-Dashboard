package com.solarwatch.bmspro.data

import com.solarwatch.bmspro.data.offline.InMemoryOfflineTelemetryStore
import com.solarwatch.bmspro.data.offline.OfflinePacketCodec
import com.solarwatch.bmspro.data.offline.OfflineTelemetryStore
import com.solarwatch.bmspro.data.offline.PacketUploadStatus
import com.solarwatch.bmspro.data.offline.StorageWarningPolicy
import com.solarwatch.bmspro.protocol.JkCellReading
import com.solarwatch.bmspro.protocol.JkDeviceInfoFrame
import com.solarwatch.bmspro.protocol.JkProtocolVersion
import com.solarwatch.bmspro.protocol.JkTelemetryFrame
import com.solarwatch.bmspro.sync.CloudSyncState
import com.solarwatch.bmspro.sync.CloudSyncStateResolver
import com.solarwatch.bmspro.sync.DurableQueueDrainer
import com.solarwatch.bmspro.sync.DurableUploadResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryRepositoryAndStoreTest {

    private fun sampleFrame(
        seq: Long,
        soc: Int = 82,
        wallMs: Long = 1_735_000_000_000L + seq * 1000L,
        errors: List<String> = listOf("Cell over-voltage warning")
    ): JkTelemetryFrame = JkTelemetryFrame(
        socPercent = soc,
        sohPercent = 98,
        packVoltageV = 26.80,
        packCurrentA = 12.5,
        packPowerW = 335.0,
        remainingCapacityAh = 82.0,
        nominalCapacityAh = 100.0,
        cycleCount = 19L,
        mosfetTempC = 31.4,
        batteryTemp1C = 26.8,
        batteryTemp2C = 26.2,
        balancingCurrentA = 0.65,
        chargeMosfetOn = true,
        dischargeMosfetOn = true,
        balancerEnabled = true,
        alarmMask = 0x04,
        cells = listOf(
            JkCellReading(1, 3.351, 0.041),
            JkCellReading(2, 3.349, 0.040),
            JkCellReading(8, 3.354, 0.042)
        ),
        cellAvgV = 3.351,
        cellDiffMv = 5,
        receivedAtMonoMs = seq * 1000L,
        receivedAtWallMs = wallMs,
        decodeDurationMs = 1.25,
        sequenceNumber = seq,
        balanceActionCode = 2,
        runtimeSeconds = 86_400L,
        batteryTypeCode = 0,
        chargerPlugged = true,
        heatingActive = false,
        protocolVersion = JkProtocolVersion.JK02_32S,
        batteryTemp3C = 25.9,
        batteryTemp4C = null,
        batteryTemp5C = null,
        activeErrorMessages = errors
    )

    private fun sampleDeviceInfo(): JkDeviceInfoFrame = JkDeviceInfoFrame(
        vendorId = "JK-BMS",
        hardwareVersion = "V19H",
        softwareVersion = "V19.27",
        uptimeSeconds = 12_345L,
        deviceName = "JK-B1A8S10P",
        serialNumber = "512261K43004816",
        uart1Protocol = "001 - JK BMS RS485 Modbus V1.0",
        inferredProtocolVersion = JkProtocolVersion.JK02_32S
    )

    @Test
    fun telemetryRepository_publishesAndClearsSessionData() {
        val repo = TelemetryRepository()
        val frame = sampleFrame(seq = 10L)
        val info = sampleDeviceInfo()

        repo.updateDetectedProtocolVersion(JkProtocolVersion.JK02_24S)
        repo.updateSamplingHz(1.0)
        repo.publishDeviceInfo(info)
        repo.publishTelemetry(frame)

        assertEquals(JkProtocolVersion.JK02_24S, repo.detectedProtocolVersion.value)
        assertEquals(1.0, repo.samplingHz.value, 0.001)
        assertEquals("512261K43004816", repo.deviceInfo.value?.serialNumber)
        assertEquals(10L, repo.latestTelemetry.value?.sequenceNumber)

        repo.clearSessionData()
        assertNull(repo.latestTelemetry.value)
        assertNull(repo.latestSettings.value)
        assertNull(repo.deviceInfo.value)
        assertEquals(0.0, repo.samplingHz.value, 0.001)
    }

    @Test
    fun telemetryRepository_durablePacketSinkReceivesFramesAndIsolatesErrors() {
        val repo = TelemetryRepository()
        val captured = mutableListOf<Long>()
        repo.setDurablePacketSink { frame, _ ->
            captured.add(frame.sequenceNumber)
            if (frame.sequenceNumber == 2L) {
                throw IllegalStateException("simulated storage hiccup")
            }
        }
        repo.publishTelemetry(sampleFrame(seq = 1L))
        repo.publishTelemetry(sampleFrame(seq = 2L))
        repo.publishTelemetry(sampleFrame(seq = 3L))

        assertEquals(listOf(1L, 2L, 3L), captured)
        assertEquals(3L, repo.latestTelemetry.value?.sequenceNumber)
    }

    @Test
    fun offlinePacketCodec_roundTripsFullTelemetryMetadataAndDeviceInfo() {
        val original = sampleFrame(seq = 42L, errors = listOf("High cell diff", "Low temp"))
        val info = sampleDeviceInfo()

        val entity = OfflinePacketCodec.toEntity(
            ownerUid = "uid_owner_1",
            rawDeviceId = "A4_C1_38_06_B8_4A",
            frame = original,
            deviceInfo = info,
            createdAtWallMs = original.receivedAtWallMs + 50L
        )
        val restored = OfflinePacketCodec.toStoredPacket(entity)

        assertEquals(
            OfflineTelemetryStore.buildEventId(42L, original.receivedAtWallMs, "A4_C1_38_06_B8_4A"),
            restored.eventId
        )
        assertTrue(restored.eventId.matches(Regex("^[a-zA-Z0-9_\\-]{1,128}$")))
        assertEquals("uid_owner_1", restored.ownerUid)
        assertEquals("A4_C1_38_06_B8_4A", restored.deviceId)
        assertEquals(PacketUploadStatus.PENDING, restored.uploadStatus)
        assertNull(restored.deviceTimestampMs)
        assertEquals(original.sequenceNumber, restored.frame.sequenceNumber)
        assertEquals(original.receivedAtWallMs, restored.frame.receivedAtWallMs)
        assertEquals(original.packVoltageV, restored.frame.packVoltageV, 0.0001)
        assertEquals(original.cells, restored.frame.cells)
        assertEquals(original.activeErrorMessages, restored.frame.activeErrorMessages)
        assertEquals(original.batteryTemp3C, restored.frame.batteryTemp3C)
        assertNotNull(restored.deviceInfo)
        assertEquals("512261K43004816", restored.deviceInfo?.serialNumber)
    }

    @Test
    fun offlineStore_zeroLossDoesNotEvictLargeBacklogAndRejectsOverwriteDuplicates() = runBlocking {
        val store = InMemoryOfflineTelemetryStore()
        for (seq in 1L..1_200L) {
            val inserted = store.persistIncomingPacketSync("uid_a", "DEV_1", sampleFrame(seq, soc = 50), null, 1000L + seq)
            assertTrue(inserted)
        }
        // Duplicate seq with modified SOC must NOT overwrite the original queued record.
        val dupInserted = store.persistIncomingPacketSync("uid_a", "DEV_1", sampleFrame(10L, soc = 99), null, 9999L)
        assertFalse(dupInserted)

        val stats = store.getQueueStats("uid_a")
        assertEquals(1_200, stats.pendingCount)
        assertEquals(1_200, stats.totalStoredCount)
        assertEquals(1_200L, stats.maxSequenceNumber)

        val firstPage = store.getReadyPendingForOwner("uid_a", nowMs = Long.MAX_VALUE, limit = 20)
        assertEquals((1L..20L).toList(), firstPage.map { it.sequenceNumber })
        assertEquals(50, firstPage.first { it.sequenceNumber == 10L }.frame.socPercent)
    }

    @Test
    fun offlineStore_preservesUnassignedOwnerPacketsWithoutAssigningToArbitraryAccount() = runBlocking {
        val store = InMemoryOfflineTelemetryStore()
        assertTrue(store.persistIncomingPacketSync(null, "DEV_1", sampleFrame(1L), null, 1000L))
        assertTrue(store.persistIncomingPacketSync("   ", "DEV_1", sampleFrame(2L), null, 2000L))
        assertTrue(store.persistIncomingPacketSync("uid_a", "DEV_1", sampleFrame(3L), null, 3000L))
        assertTrue(store.persistIncomingPacketSync("uid_b", "DEV_1", sampleFrame(4L), null, 4000L))

        val readyForA = store.getReadyPendingForOwner("uid_a", nowMs = Long.MAX_VALUE, limit = 10)
        assertEquals(listOf(3L), readyForA.map { it.sequenceNumber })

        val statsA = store.getQueueStats("uid_a")
        assertEquals(1, statsA.pendingCount)
        assertEquals(2, statsA.unassignedOwnerCount)
        assertEquals(4, statsA.totalStoredCount)
    }

    @Test
    fun durableQueueDrainer_recoversStuckRetiresHistoricalAndNeverReplaysToCloud() = runBlocking {
        val store = InMemoryOfflineTelemetryStore()
        val now = 10_000L
        store.persistIncomingPacketSync("uid_a", "DEV_1", sampleFrame(1L, wallMs = 1000L), null, 1000L)
        store.persistIncomingPacketSync("uid_a", "DEV_1", sampleFrame(2L, wallMs = 2000L), null, 2000L)
        store.persistIncomingPacketSync("uid_a", "DEV_1", sampleFrame(3L, wallMs = 3000L), null, 3000L)
        // Simulate seq 1 stranded in UPLOADING after crash, seq 2 AUTH_BLOCKED after expiry.
        val all = store.getReadyPendingForOwner("uid_a", Long.MAX_VALUE, 10)
        store.markUploading(all[0].id, 9_000L)
        store.markRetryScheduled(all[1].id, retryCount = 1, attemptAtMs = 9_500L, nextRetryAtMs = 50_000L, errorMessage = "PERMISSION_DENIED", authBlocked = true)

        val drainer = DurableQueueDrainer(store = store, nowMs = { now })
        val livePushed = mutableListOf<Long>()
        val eventOrder = mutableListOf<Long>()
        val summary = drainer.drainForVerifiedOwner(
            verifiedUid = "uid_a",
            isNetworkAvailable = { true },
            isOwnerStillVerified = { it == "uid_a" },
            pushLiveLatest = { pkt ->
                livePushed.add(pkt.sequenceNumber)
                true
            },
            pushIdempotentEvent = { pkt ->
                eventOrder.add(pkt.sequenceNumber)
                DurableUploadResult.Confirmed
            }
        )

        assertEquals(1, summary.recoveredStuckCount)
        assertEquals(2, summary.retiredHistoricalCount)
        assertNull(summary.liveLatestSeqPushed)
        assertEquals(0, summary.uploadedCount)
        assertTrue(livePushed.isEmpty())
        assertTrue(eventOrder.isEmpty())

        val finalStats = store.getQueueStats("uid_a")
        assertEquals(0, finalStats.pendingCount)
        assertEquals(0, finalStats.uploadedCount)
        assertEquals(3, finalStats.localRetainedCount)
        assertEquals(3, finalStats.totalStoredCount)
    }

    @Test
    fun offlineStore_explicitRetentionPolicyPrunesExpiredAndOverflowRows() = runBlocking {
        val store = InMemoryOfflineTelemetryStore()
        val now = 2_000_000_000_000L
        val maxAgeMs = 86_400_000L

        // Expired rows (>24h old)
        store.persistIncomingPacketSync("uid_a", "DEV_1", sampleFrame(1L, wallMs = now - maxAgeMs - 60_000L), null, now, localRetainedOnly = true)
        store.persistIncomingPacketSync("uid_a", "DEV_1", sampleFrame(2L, wallMs = now - maxAgeMs - 10_000L), null, now, localRetainedOnly = true)
        // Fresh rows (seq 3..7 within 24h)
        for (seq in 3L..7L) {
            store.persistIncomingPacketSync("uid_a", "DEV_1", sampleFrame(seq, wallMs = now - (10L - seq) * 1000L), null, now, localRetainedOnly = true)
        }

        val pruned = store.applyLocalRetentionPolicy(nowWallMs = now, maxAgeMs = maxAgeMs, maxRows = 3)
        assertEquals(2, pruned.expiredDeleted)
        assertEquals(2, pruned.overflowDeleted)
        assertEquals(3, pruned.remainingCount)

        val stats = store.getQueueStats("uid_a")
        assertEquals(3, stats.localRetainedCount)
        assertEquals(3, stats.totalStoredCount)
        assertEquals(7L, stats.maxSequenceNumber)
    }

    @Test
    fun storageWarningPolicy_evaluatesThresholdsWithoutEviction() {
        assertNull(StorageWarningPolicy.evaluate(pendingCount = 100, freeBytes = 500L * 1024L * 1024L))
        assertNotNull(StorageWarningPolicy.evaluate(pendingCount = 5_000, freeBytes = 500L * 1024L * 1024L))
        assertTrue(StorageWarningPolicy.evaluate(pendingCount = 20_000, freeBytes = 500L * 1024L * 1024L)!!.contains("preserved"))
        assertTrue(StorageWarningPolicy.evaluate(pendingCount = 10, freeBytes = 20L * 1024L * 1024L)!!.contains("Low device storage"))
    }

    @Test
    fun cloudSyncStateResolver_transitionsMatchIndependentArchitecture() {
        assertEquals(
            CloudSyncState.OFFLINE,
            CloudSyncStateResolver.resolve(false, true, true, bufferedCount = 0, isDraining = false, hasError = false)
        )
        assertEquals(
            CloudSyncState.BUFFERING,
            CloudSyncStateResolver.resolve(false, true, true, bufferedCount = 12, isDraining = false, hasError = false)
        )
        assertEquals(
            CloudSyncState.AUTH_REQUIRED,
            CloudSyncStateResolver.resolve(true, false, false, bufferedCount = 0, isDraining = false, hasError = false)
        )
        assertEquals(
            CloudSyncState.AUTH_REQUIRED,
            CloudSyncStateResolver.resolve(true, true, false, bufferedCount = 5, isDraining = false, hasError = false)
        )
        assertEquals(
            CloudSyncState.SYNCING,
            CloudSyncStateResolver.resolve(true, true, true, bufferedCount = 4, isDraining = true, hasError = false)
        )
        assertEquals(
            CloudSyncState.ERROR,
            CloudSyncStateResolver.resolve(true, true, true, bufferedCount = 0, isDraining = false, hasError = true)
        )
        assertEquals(
            CloudSyncState.ONLINE,
            CloudSyncStateResolver.resolve(true, true, true, bufferedCount = 0, isDraining = false, hasError = false)
        )
    }
}
