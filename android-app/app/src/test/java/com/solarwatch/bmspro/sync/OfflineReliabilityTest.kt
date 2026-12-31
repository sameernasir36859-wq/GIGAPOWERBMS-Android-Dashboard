
package com.solarwatch.bmspro.sync

import com.solarwatch.bmspro.ble.BleConnectionState
import com.solarwatch.bmspro.ble.NotificationStatus
import com.solarwatch.bmspro.protocol.JkTelemetryFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class OfflineReliabilityTest {

    private fun testFrame(
        seq: Long,
        soc: Int = 75,
        alarmMask: Int = 0,
        chargeMosfetOn: Boolean = true,
        dischargeMosfetOn: Boolean = true,
        balancerEnabled: Boolean = false,
        heatingActive: Boolean = false,
        chargerPlugged: Boolean? = null
    ): JkTelemetryFrame = JkTelemetryFrame(
        socPercent = soc,
        sohPercent = 99,
        packVoltageV = 52.8,
        packCurrentA = 10.0,
        packPowerW = 528.0,
        remainingCapacityAh = 150.0,
        nominalCapacityAh = 200.0,
        cycleCount = 42L,
        mosfetTempC = 32.0,
        batteryTemp1C = 28.0,
        batteryTemp2C = 27.5,
        balancingCurrentA = 0.0,
        chargeMosfetOn = chargeMosfetOn,
        dischargeMosfetOn = dischargeMosfetOn,
        balancerEnabled = balancerEnabled,
        alarmMask = alarmMask,
        cells = emptyList(),
        cellAvgV = 3.30,
        cellDiffMv = 5,
        receivedAtMonoMs = seq * 1000L,
        receivedAtWallMs = 1_700_000_000_000L + seq * 1000L,
        sequenceNumber = seq,
        chargerPlugged = chargerPlugged,
        heatingActive = heatingActive
    )

    @Test
    fun offlineBuffer_boundedAt60AndKeepsNewestFrameLast() {
        val buffer = OfflineTelemetryBuffer(maxFrames = 60)
        for (seq in 1L..85L) {
            buffer.buffer(
                rawDeviceId = "DEV_1",
                frame = testFrame(seq = seq, soc = (seq % 100).toInt()),
                deviceInfo = null,
                ownerUid = "uid_a"
            )
        }
        assertEquals(60, buffer.size())
        val snapshot = buffer.snapshotEntries()
        assertEquals(26L, snapshot.first().frame.sequenceNumber)
        assertEquals(85L, snapshot.last().frame.sequenceNumber)

        val plan = buffer.drainForVerifiedOwner("uid_a") { _, _ -> false }
        assertNotNull(plan)
        assertEquals(85L, plan!!.rtdbEntry?.frame?.sequenceNumber)
        assertEquals(25L, plan.droppedWhileFull)
        assertEquals(59, plan.coalescedOlder)
        assertTrue(buffer.isEmpty())
    }

    @Test
    fun offlineBuffer_olderInterruptedFrameNeverRegressesLatest() {
        val buffer = OfflineTelemetryBuffer(maxFrames = 60)
        buffer.buffer("DEV_1", testFrame(seq = 12, alarmMask = 0), null, ownerUid = "uid_a", needsRtdb = true, needsFirestore = false)
        buffer.buffer("DEV_1", testFrame(seq = 10, alarmMask = 1), null, ownerUid = "uid_a", needsRtdb = false, needsFirestore = true)

        val snapshot = buffer.snapshotEntries()
        assertEquals(listOf(10L, 12L), snapshot.map { it.frame.sequenceNumber })

        val plan = buffer.drainForVerifiedOwner("uid_a") { _, _ -> false }
        assertNotNull(plan)
        assertEquals(12L, plan!!.rtdbEntry?.frame?.sequenceNumber)
        assertEquals(12L, plan.firestoreEntry?.frame?.sequenceNumber)
        assertTrue(plan.hasBufferedStateChange)
        assertTrue(plan.forceFirestoreDispatch)
    }

    @Test
    fun offlineBuffer_interruptedFirestoreOnlyWriteTriggersImmediateLatestFsDispatch() {
        val buffer = OfflineTelemetryBuffer(maxFrames = 60)
        buffer.buffer("DEV_1", testFrame(seq = 20), null, ownerUid = "uid_a", needsRtdb = false, needsFirestore = true)
        buffer.buffer("DEV_1", testFrame(seq = 21), null, ownerUid = "uid_a", needsRtdb = true, needsFirestore = false)

        val plan = buffer.drainForVerifiedOwner("uid_a") { _, _ -> false }
        assertNotNull(plan)
        assertEquals(21L, plan!!.rtdbEntry?.frame?.sequenceNumber)
        assertEquals(21L, plan.firestoreEntry?.frame?.sequenceNumber)
        assertTrue(plan.forceFirestoreDispatch)
    }

    @Test
    fun offlineBuffer_preservesStateChangeAcrossEviction() {
        val buffer = OfflineTelemetryBuffer(maxFrames = 3)
        buffer.buffer("DEV_1", testFrame(seq = 1, alarmMask = 0), null, ownerUid = "uid_a")
        buffer.buffer("DEV_1", testFrame(seq = 2, alarmMask = 1), null, ownerUid = "uid_a")
        buffer.buffer("DEV_1", testFrame(seq = 3, alarmMask = 1), null, ownerUid = "uid_a")
        buffer.buffer("DEV_1", testFrame(seq = 4, alarmMask = 1), null, ownerUid = "uid_a")

        val plan = buffer.drainForVerifiedOwner("uid_a") { _, _ -> false }
        assertNotNull(plan)
        assertEquals(4L, plan!!.rtdbEntry?.frame?.sequenceNumber)
        assertEquals(4L, plan.firestoreEntry?.frame?.sequenceNumber)
        assertTrue(plan.hasBufferedStateChange)
        assertTrue(plan.forceFirestoreDispatch)
    }

    @Test
    fun offlineBuffer_enforcesOwnerIsolationAndRetainsMatchingFrames() {
        val buffer = OfflineTelemetryBuffer(maxFrames = 60)
        val s1 = buffer.buffer("DEV_1", testFrame(seq = 10), null, ownerUid = "uid_a")
        val s2 = buffer.buffer("DEV_1", testFrame(seq = 11), null, ownerUid = "uid_b")
        val sUnowned = buffer.buffer("DEV_1", testFrame(seq = 12), null, ownerUid = null)

        assertTrue(s1.inserted)
        assertTrue(s2.inserted)
        assertFalse(sUnowned.inserted)
        assertEquals(1L, sUnowned.rejectedUnownedTotal)
        assertEquals(listOf(10L, 11L), buffer.snapshotEntries().map { it.frame.sequenceNumber })

        val dropped = buffer.clearForDifferentOwner("uid_b")
        assertEquals(1, dropped)
        assertEquals(listOf(11L), buffer.snapshotEntries().map { it.frame.sequenceNumber })

        val plan = buffer.drainForVerifiedOwner("uid_a") { _, _ -> false }
        assertNotNull(plan)
        assertEquals(1, plan!!.droppedMismatchedOwner)
        assertEquals(0, plan.totalBuffered)
        assertNull(plan.rtdbEntry)
        assertNull(plan.firestoreEntry)
    }

    @Test
    fun offlineBuffer_rejectsNullAndBlankOwnerTelemetryFromDrainingUnderAnyUid() {
        val buffer = OfflineTelemetryBuffer(maxFrames = 60)
        val nullStats = buffer.buffer("DEV_1", testFrame(seq = 1), null, ownerUid = null)
        val blankStats = buffer.buffer("DEV_1", testFrame(seq = 2), null, ownerUid = "   ")

        assertFalse(nullStats.inserted)
        assertFalse(blankStats.inserted)
        assertEquals(2L, buffer.rejectedUnownedCount())
        assertEquals(0, buffer.size())
        assertTrue(buffer.isEmpty())

        assertNull(buffer.drainForVerifiedOwner("uid_a") { _, _ -> true })
        assertNull(buffer.drainForVerifiedOwner("uid_b") { _, _ -> true })
        assertNull(buffer.drainForVerifiedOwner("   ") { _, _ -> true })
    }

    @Test
    fun offlineBuffer_accountSwitchCannotLeakTelemetryOrEvictedStateChangeFlag() {
        val buffer = OfflineTelemetryBuffer(maxFrames = 2)
        buffer.buffer("DEV_1", testFrame(seq = 1, alarmMask = 0), null, ownerUid = "uid_a")
        buffer.buffer("DEV_1", testFrame(seq = 2, alarmMask = 1), null, ownerUid = "uid_a")
        buffer.buffer("DEV_1", testFrame(seq = 3, alarmMask = 1), null, ownerUid = "uid_a")

        val planB = buffer.drainForVerifiedOwner("uid_b") { _, _ -> true }
        assertNotNull(planB)
        assertEquals(2, planB!!.droppedMismatchedOwner)
        assertEquals(0, planB.totalBuffered)
        assertNull(planB.rtdbEntry)
        assertNull(planB.firestoreEntry)
        assertFalse(planB.hasBufferedStateChange)
        assertFalse(planB.forceFirestoreDispatch)
    }

    @Test
    fun offlineBuffer_rejectsCrossOwnerMergeOnDuplicateSequenceNumber() {
        val buffer = OfflineTelemetryBuffer(maxFrames = 60)
        val first = buffer.buffer("DEV_1", testFrame(seq = 42), null, ownerUid = "uid_a", needsRtdb = true, needsFirestore = false)
        val conflict = buffer.buffer("DEV_1", testFrame(seq = 42), null, ownerUid = "uid_b", needsRtdb = false, needsFirestore = true)

        assertTrue(first.inserted)
        assertFalse(conflict.inserted)
        assertEquals(1L, conflict.rejectedOwnerConflictTotal)
        assertEquals(1, buffer.size())
        val stored = buffer.snapshotEntries().single()
        assertEquals("uid_a", stored.ownerUid)
        assertTrue(stored.needsRtdb)
        assertFalse(stored.needsFirestore)
    }

    @Test
    fun offlineBuffer_mergesChannelFlagsForDuplicateSequence() {
        val buffer = OfflineTelemetryBuffer(maxFrames = 60)
        buffer.buffer("DEV_1", testFrame(seq = 50), null, ownerUid = "uid_a", needsRtdb = true, needsFirestore = false)
        buffer.buffer("DEV_1", testFrame(seq = 50), null, ownerUid = "uid_a", needsRtdb = false, needsFirestore = true)

        assertEquals(1, buffer.size())
        val entry = buffer.snapshotEntries().single()
        assertTrue(entry.needsRtdb)
        assertTrue(entry.needsFirestore)
    }

    // FIXED: JUnit 4 requires this test method to return Unit.
    @Test
    fun worker_pauseAndDrainInterrupted_preservesInFlightAndPendingFrames() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val started = CompletableDeferred<Long>()
                val gate = CompletableDeferred<Boolean>()
                val worker = TelemetryChannelWorker(
                    scope = scope,
                    channelName = "rtdb",
                    maxRetries = 1,
                    baseRetryDelayMs = 50L,
                    maxRetryDelayMs = 100L,
                    fastFailureCooldownMs = 10L,
                    nowMs = { 0L },
                    isNetworkAvailable = { false }
                ) { _, frame, _ ->
                    if (!started.isCompleted) started.complete(frame.sequenceNumber)
                    gate.await()
                }

                worker.enqueue(PendingTelemetryPayload("DEV_1", testFrame(seq = 10), null, ownerUid = "uid_a"))
                assertEquals(10L, started.await())
                worker.enqueue(PendingTelemetryPayload("DEV_1", testFrame(seq = 11), null, ownerUid = "uid_a"))

                val interrupted = worker.pauseAndDrainInterrupted()
                assertEquals(listOf(10L, 11L), interrupted.map { it.frame.sequenceNumber })
                gate.complete(false)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun worker_pauseDoesNotRebufferSucceededFrameAndBlocksStaleCallbacks() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val pushEntered = CompletableDeferred<Unit>()
            val allowFinish = CompletableDeferred<Boolean>()
            val callbacks = CopyOnWriteArrayList<String>()
            val online = AtomicBoolean(true)
            val clock = AtomicLong(0L)
            var attemptCount = 0

            val worker = TelemetryChannelWorker(
                scope = scope,
                channelName = "rtdb",
                maxRetries = 1,
                baseRetryDelayMs = 20L,
                maxRetryDelayMs = 40L,
                fastFailureCooldownMs = 5L,
                nowMs = { clock.getAndAdd(10L) },
                isNetworkAvailable = { online.get() }
            ) { _, frame, _ ->
                attemptCount += 1
                if (frame.sequenceNumber == 1L) {
                    true
                } else {
                    pushEntered.complete(Unit)
                    allowFinish.await()
                }
            }

            worker.enqueue(
                PendingTelemetryPayload(
                    rawDeviceId = "DEV_1",
                    frame = testFrame(seq = 1),
                    deviceInfo = null,
                    onSuccess = { callbacks.add("ok:${it.sequenceNumber}") }
                )
            )
            delay(50L)
            assertTrue(callbacks.contains("ok:1"))

            worker.enqueue(
                PendingTelemetryPayload(
                    rawDeviceId = "DEV_1",
                    frame = testFrame(seq = 1),
                    deviceInfo = null,
                    isRetry = true
                )
            )
            delay(30L)
            assertEquals(1, attemptCount)

            worker.enqueue(
                PendingTelemetryPayload(
                    rawDeviceId = "DEV_1",
                    frame = testFrame(seq = 2),
                    deviceInfo = null,
                    onSuccess = { callbacks.add("stale_ok:${it.sequenceNumber}") },
                    onChannelResult = { _, f, ok -> callbacks.add("res:${f.sequenceNumber}:$ok") }
                )
            )
            pushEntered.await()
            online.set(false)
            val preserved = worker.pauseAndDrainInterrupted()
            assertEquals(listOf(2L), preserved.map { it.frame.sequenceNumber })

            allowFinish.complete(true)
            delay(50L)
            assertFalse(callbacks.contains("stale_ok:2"))
            assertFalse(callbacks.contains("res:2:true"))
            assertFalse(callbacks.contains("res:2:false"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun worker_recoveryEnqueuesLatestInterruptedFrameCleanly() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val uploaded = CopyOnWriteArrayList<Long>()
            val pushGate = CompletableDeferred<Boolean>()
            val firstStarted = CompletableDeferred<Unit>()
            val online = AtomicBoolean(true)

            val worker = TelemetryChannelWorker(
                scope = scope,
                channelName = "rtdb",
                maxRetries = 1,
                baseRetryDelayMs = 20L,
                maxRetryDelayMs = 40L,
                fastFailureCooldownMs = 5L,
                nowMs = { 0L },
                isNetworkAvailable = { online.get() }
            ) { _, frame, _ ->
                if (!firstStarted.isCompleted) {
                    firstStarted.complete(Unit)
                    pushGate.await()
                } else {
                    uploaded.add(frame.sequenceNumber)
                    true
                }
            }

            worker.enqueue(PendingTelemetryPayload("DEV_1", testFrame(seq = 30), null, ownerUid = "uid_a"))
            firstStarted.await()
            online.set(false)
            val interrupted = worker.pauseAndDrainInterrupted()
            pushGate.complete(false)

            val buffer = OfflineTelemetryBuffer(60)
            interrupted.forEach {
                buffer.buffer(it.rawDeviceId, it.frame, it.deviceInfo, ownerUid = it.ownerUid, needsRtdb = true, needsFirestore = false)
            }
            buffer.buffer("DEV_1", testFrame(seq = 31), null, ownerUid = "uid_a", needsRtdb = true, needsFirestore = false)

            online.set(true)
            val plan = buffer.drainForVerifiedOwner("uid_a") { _, _ -> false }
            assertNotNull(plan)
            assertNull(plan!!.firestoreEntry)
            assertEquals(31L, plan.rtdbEntry?.frame?.sequenceNumber)

            worker.enqueue(PendingTelemetryPayload("DEV_1", plan.rtdbEntry!!.frame, null, ownerUid = "uid_a"))
            delay(60L)
            assertEquals(listOf(31L), uploaded)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun worker_fullCancel_clearsSequenceHistoryForAccountSwitch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val uploaded = CopyOnWriteArrayList<Long>()
            val worker = TelemetryChannelWorker(
                scope = scope,
                channelName = "rtdb",
                maxRetries = 1,
                baseRetryDelayMs = 20L,
                maxRetryDelayMs = 40L,
                fastFailureCooldownMs = 5L,
                nowMs = { 0L },
                isNetworkAvailable = { true }
            ) { _, frame, _ ->
                uploaded.add(frame.sequenceNumber)
                true
            }

            worker.enqueue(PendingTelemetryPayload("DEV_1", testFrame(seq = 100), null, ownerUid = "uid_a"))
            delay(40L)
            worker.cancel()

            worker.enqueue(PendingTelemetryPayload("DEV_1", testFrame(seq = 1), null, ownerUid = "uid_b"))
            delay(40L)
            assertEquals(listOf(100L, 1L), uploaded)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cloudSyncStateResolver_transitionsCleanlyAcrossOfflineBufferingSyncingAndOnline() {
        assertEquals(
            CloudSyncState.OFFLINE,
            CloudSyncStateResolver.resolve(
                networkAvailable = false,
                hasSignedInUser = true,
                emailVerified = true,
                bufferedCount = 0,
                isDraining = false,
                hasError = false
            )
        )
        assertEquals(
            CloudSyncState.BUFFERING,
            CloudSyncStateResolver.resolve(
                networkAvailable = false,
                hasSignedInUser = true,
                emailVerified = true,
                bufferedCount = 5,
                isDraining = false,
                hasError = false
            )
        )
        assertEquals(
            CloudSyncState.SYNCING,
            CloudSyncStateResolver.resolve(
                networkAvailable = true,
                hasSignedInUser = true,
                emailVerified = true,
                bufferedCount = 5,
                isDraining = true,
                hasError = false
            )
        )
        assertEquals(
            CloudSyncState.AUTH_REQUIRED,
            CloudSyncStateResolver.resolve(
                networkAvailable = true,
                hasSignedInUser = true,
                emailVerified = false,
                bufferedCount = 5,
                isDraining = false,
                hasError = false
            )
        )
        assertEquals(
            CloudSyncState.ONLINE,
            CloudSyncStateResolver.resolve(
                networkAvailable = true,
                hasSignedInUser = true,
                emailVerified = true,
                bufferedCount = 0,
                isDraining = false,
                hasError = false
            )
        )
    }

    @Test
    fun durableDrainer_retiresHistoricalPacketsWithoutCloudReplay() = runBlocking {
        val store = com.solarwatch.bmspro.data.offline.InMemoryOfflineTelemetryStore()
        val drainer = DurableQueueDrainer(
            store = store,
            maxRetentionAgeMs = com.solarwatch.bmspro.data.offline.OfflineRetentionPolicy.MAX_RETENTION_AGE_MS,
            maxRetainedRows = 500,
            nowMs = { 10_000L }
        )

        store.persistIncomingPacketSync("uid_a", "A4_C1_38_06_B8_4A", testFrame(seq = 1), null, 1_000L, localRetainedOnly = false)
        store.persistIncomingPacketSync("uid_a", "A4_C1_38_06_B8_4A", testFrame(seq = 2), null, 2_000L, localRetainedOnly = false)
        store.persistIncomingPacketSync("uid_a", "A4_C1_38_06_B8_4A", testFrame(seq = 3), null, 3_000L, localRetainedOnly = false)

        val uploadedSeqs = mutableListOf<Long>()
        val replayedLiveSeqs = mutableListOf<Long>()
        val summary = drainer.drainForVerifiedOwner(
            verifiedUid = "uid_a",
            isNetworkAvailable = { true },
            isOwnerStillVerified = { true },
            pushLiveLatest = { pkt ->
                replayedLiveSeqs.add(pkt.sequenceNumber)
                true
            },
            pushIdempotentEvent = { pkt ->
                uploadedSeqs.add(pkt.sequenceNumber)
                DurableUploadResult.Confirmed
            }
        )

        assertEquals(0, summary.uploadedCount)
        assertNull(summary.liveLatestSeqPushed)
        assertEquals(3, summary.retiredHistoricalCount)
        assertTrue(uploadedSeqs.isEmpty())
        assertTrue(replayedLiveSeqs.isEmpty())
        val stats = store.getQueueStats("uid_a")
        assertEquals(0, stats.pendingCount)
        assertEquals(0, stats.uploadedCount)
        assertEquals(3, stats.localRetainedCount)
    }

    @Test
    fun gatewayStatusLogic_sanitizesNaNSamplingHzAndResolvesVerifiedBleState() {
        assertEquals(0.0, GatewayStatusLogic.sanitizeSamplingHz(Double.NaN), 0.0)
        assertEquals(0.0, GatewayStatusLogic.sanitizeSamplingHz(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.0, GatewayStatusLogic.sanitizeSamplingHz(-3.5), 0.0)
        assertEquals(100.0, GatewayStatusLogic.sanitizeSamplingHz(250.0), 0.0)
        assertEquals(2.5, GatewayStatusLogic.sanitizeSamplingHz(2.5), 0.0001)

        assertEquals(
            "connected_verified",
            GatewayStatusLogic.resolveCloudBleState(
                connectionState = BleConnectionState.CONNECTED,
                notificationStatus = NotificationStatus.ENABLED,
                lastPacketMonoMs = null,
                mappedState = "connecting"
            )
        )
        assertEquals(
            "connected_verified",
            GatewayStatusLogic.resolveCloudBleState(
                connectionState = BleConnectionState.CONNECTED,
                notificationStatus = NotificationStatus.ENABLING,
                lastPacketMonoMs = 12_345L,
                mappedState = "connecting"
            )
        )
        assertEquals(
            "disconnected",
            GatewayStatusLogic.resolveCloudBleState(
                connectionState = BleConnectionState.DISCONNECTED,
                notificationStatus = NotificationStatus.DISABLED,
                lastPacketMonoMs = null,
                mappedState = null
            )
        )
        assertEquals("connected_verified", GatewayStatusLogic.sanitizeBleState(" CONNECTED_VERIFIED "))
        assertEquals("disconnected", GatewayStatusLogic.sanitizeBleState("unknown_state"))
    }
}
