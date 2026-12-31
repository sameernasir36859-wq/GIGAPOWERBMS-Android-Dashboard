package com.solarwatch.bmspro.ui.components

import com.solarwatch.bmspro.sync.RemoteAuthState
import com.solarwatch.bmspro.sync.RemoteDashboardSnapshot
import com.solarwatch.bmspro.sync.RemoteGatewayStatus
import com.solarwatch.bmspro.sync.RemoteTelemetryFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class LiveDataHealthEvaluatorTest {

    private val baseNowMs = 1_700_000_100_000L
    private val utc = TimeZone.getTimeZone("UTC")

    private fun sampleAuth(signedIn: Boolean = true, verified: Boolean = true) = RemoteAuthState(
        signedIn = signedIn,
        uid = if (signedIn) "owner-uid-1" else null,
        email = if (signedIn) "owner@example.com" else null,
        emailVerified = verified
    )

    private fun sampleGateway(
        online: Boolean = true,
        bleState: String = "connected_verified",
        samplingHz: Double? = 1.0,
        updatedAtMs: Long? = baseNowMs - 2_000L
    ) = RemoteGatewayStatus(
        deviceId = "jk-bms-01",
        ownerUid = "owner-uid-1",
        bleState = bleState,
        gatewayOnline = online,
        samplingHz = samplingHz,
        updatedAtMs = updatedAtMs,
        source = "rtdb"
    )

    private fun sampleTelemetry(
        updatedAtMs: Long? = baseNowMs - 2_000L,
        sourceMode: String = "hardware_ble",
        deviceId: String = "jk-bms-01"
    ) = RemoteTelemetryFrame(
        deviceId = deviceId,
        ownerUid = "owner-uid-1",
        sourceMode = sourceMode,
        socPercent = 76.0,
        sohPercent = null,
        packVoltageV = 26.5,
        packCurrentA = 8.2,
        packPowerW = 217.3,
        remainingCapacityAh = 210.0,
        nominalCapacityAh = 280.0,
        cycleCount = 24L,
        mosfetTempC = 32.0,
        batteryTemp1C = 27.0,
        batteryTemp2C = 27.5,
        cellAvgV = 3.312,
        cellMaxV = 3.318,
        cellMinV = 3.309,
        cellDiffMv = 9.0,
        balancingCurrentA = 0.0,
        chargeMosfetOn = true,
        dischargeMosfetOn = true,
        balancerEnabled = true,
        isBalancingActive = false,
        alarmCount = 0,
        cellVoltagesV = List(8) { 3.312 },
        updatedAtMs = updatedAtMs,
        receivedAtLocalMs = baseNowMs - 1_500L,
        source = "rtdb"
    )

    @Test
    fun liveTelemetryOnlineGatewayAndSyncedFirebase_reportsLiveAcrossAllMetrics() {
        val snap = RemoteDashboardSnapshot(
            auth = sampleAuth(),
            rtdbConnected = true,
            networkAvailable = true,
            firestoreStatus = "Synced",
            gatewayStatus = sampleGateway(),
            latestTelemetry = sampleTelemetry(),
            lastPacketLocalMs = baseNowMs - 1_500L,
            streamHz = 1.0,
            packetsReceivedSession = 12L
        )
        val events = listOf(baseNowMs - 4_000L, baseNowMs - 3_000L, baseNowMs - 2_000L)

        val result = LiveDataHealthEvaluator.evaluate(
            snap = snap,
            serverNowMs = baseNowMs,
            recentTelemetryEventTimestampsMs = events,
            timeZone = utc
        )

        assertEquals(DataHealthLevel.LIVE, result.overallLevel)
        assertEquals("LIVE", result.overallBadgeLabel)
        assertEquals(DataHealthLevel.LIVE, result.bmsConnection.level)
        assertEquals(DataHealthLevel.LIVE, result.telemetryFreshness.level)
        assertEquals(DataHealthLevel.LIVE, result.firebaseSync.level)
        assertEquals(DataHealthLevel.LIVE, result.gatewayService.level)
        assertEquals(DataHealthLevel.LIVE, result.lastFirebaseUpload.level)
        assertEquals(DataHealthLevel.LIVE, result.lastBmsCommunication.level)
        assertEquals(1.0, result.measuredFrequencyHz!!, 0.01)
        assertEquals("1.00 Hz", result.streamFrequency.value)
        assertNull(result.syncErrorDetail)
    }

    @Test
    fun staleTelemetryState_isDistinguishedFromLiveAndOffline() {
        val staleTs = baseNowMs - 75_000L
        val snap = RemoteDashboardSnapshot(
            auth = sampleAuth(),
            rtdbConnected = true,
            networkAvailable = true,
            firestoreStatus = "Synced",
            gatewayStatus = sampleGateway(updatedAtMs = baseNowMs - 5_000L),
            latestTelemetry = sampleTelemetry(updatedAtMs = staleTs),
            streamHz = 0.0
        )

        val result = LiveDataHealthEvaluator.evaluate(
            snap = snap,
            serverNowMs = baseNowMs,
            recentTelemetryEventTimestampsMs = listOf(staleTs),
            timeZone = utc
        )

        assertEquals(DataHealthLevel.WARNING, result.overallLevel)
        assertEquals("STALE", result.overallBadgeLabel)
        assertEquals(DataHealthLevel.WARNING, result.telemetryFreshness.level)
        assertEquals(DataHealthLevel.WARNING, result.streamFrequency.level)
        assertEquals("0.00 Hz", result.streamFrequency.value)
        assertEquals(DataHealthLevel.LIVE, result.gatewayService.level)
    }

    @Test
    fun gatewayStates_onlineStaleOfflineAndUnavailable_areClearlyDistinguished() {
        val gwOnline = LiveDataHealthEvaluator.evaluate(
            snap = RemoteDashboardSnapshot(
                auth = sampleAuth(),
                rtdbConnected = true,
                networkAvailable = true,
                gatewayStatus = sampleGateway(online = true, updatedAtMs = baseNowMs - 2_000L),
                latestTelemetry = sampleTelemetry()
            ),
            serverNowMs = baseNowMs,
            timeZone = utc
        )
        assertEquals(DataHealthLevel.LIVE, gwOnline.gatewayService.level)
        assertEquals("Online", gwOnline.gatewayService.value)

        val gwStale = LiveDataHealthEvaluator.evaluate(
            snap = RemoteDashboardSnapshot(
                auth = sampleAuth(),
                rtdbConnected = true,
                networkAvailable = true,
                gatewayStatus = sampleGateway(online = true, updatedAtMs = baseNowMs - 90_000L),
                latestTelemetry = sampleTelemetry(updatedAtMs = baseNowMs - 90_000L)
            ),
            serverNowMs = baseNowMs,
            timeZone = utc
        )
        assertEquals(DataHealthLevel.WARNING, gwStale.gatewayService.level)
        assertEquals("Stale", gwStale.gatewayService.value)

        val gwOffline = LiveDataHealthEvaluator.evaluate(
            snap = RemoteDashboardSnapshot(
                auth = sampleAuth(),
                rtdbConnected = true,
                networkAvailable = true,
                gatewayStatus = sampleGateway(online = false, bleState = "disconnected", updatedAtMs = baseNowMs - 2_000L),
                latestTelemetry = null
            ),
            serverNowMs = baseNowMs,
            timeZone = utc
        )
        assertEquals(DataHealthLevel.OFFLINE, gwOffline.gatewayService.level)
        assertEquals("Offline", gwOffline.gatewayService.value)
        assertEquals(DataHealthLevel.OFFLINE, gwOffline.bmsConnection.level)

        val gwUnavailable = LiveDataHealthEvaluator.evaluate(
            snap = RemoteDashboardSnapshot(
                auth = sampleAuth(),
                rtdbConnected = true,
                networkAvailable = true,
                gatewayStatus = null,
                latestTelemetry = null
            ),
            serverNowMs = baseNowMs,
            timeZone = utc
        )
        assertEquals(DataHealthLevel.UNAVAILABLE, gwUnavailable.gatewayService.level)
        assertEquals("Unavailable", gwUnavailable.gatewayService.value)
    }

    @Test
    fun firebaseSync_reportsSuccessErrorOfflineAndSignedOut() {
        val synced = LiveDataHealthEvaluator.evaluate(
            snap = RemoteDashboardSnapshot(
                auth = sampleAuth(),
                rtdbConnected = true,
                networkAvailable = true,
                firestoreStatus = "Active",
                gatewayStatus = sampleGateway(),
                latestTelemetry = sampleTelemetry()
            ),
            serverNowMs = baseNowMs,
            timeZone = utc
        )
        assertEquals(DataHealthLevel.LIVE, synced.firebaseSync.level)
        assertEquals("Synced", synced.firebaseSync.value)

        val rtdbFail = LiveDataHealthEvaluator.evaluate(
            snap = RemoteDashboardSnapshot(
                auth = sampleAuth(),
                rtdbConnected = false,
                networkAvailable = true,
                lastRtdbError = "Permission denied",
                gatewayStatus = sampleGateway(),
                latestTelemetry = sampleTelemetry()
            ),
            serverNowMs = baseNowMs,
            timeZone = utc
        )
        assertEquals(DataHealthLevel.ERROR, rtdbFail.firebaseSync.level)
        assertEquals(DataHealthLevel.ERROR, rtdbFail.overallLevel)
        assertTrue(rtdbFail.syncErrorDetail!!.contains("Permission denied"))

        val fsFail = LiveDataHealthEvaluator.evaluate(
            snap = RemoteDashboardSnapshot(
                auth = sampleAuth(),
                rtdbConnected = true,
                networkAvailable = true,
                lastFirestoreError = "Quota exceeded",
                gatewayStatus = sampleGateway(),
                latestTelemetry = sampleTelemetry()
            ),
            serverNowMs = baseNowMs,
            timeZone = utc
        )
        assertEquals(DataHealthLevel.ERROR, fsFail.firebaseSync.level)
        assertTrue(fsFail.syncErrorDetail!!.contains("Quota exceeded"))

        val noNet = LiveDataHealthEvaluator.evaluate(
            snap = RemoteDashboardSnapshot(
                auth = sampleAuth(),
                rtdbConnected = false,
                networkAvailable = false,
                gatewayStatus = sampleGateway(),
                latestTelemetry = sampleTelemetry()
            ),
            serverNowMs = baseNowMs,
            timeZone = utc
        )
        assertEquals(DataHealthLevel.OFFLINE, noNet.firebaseSync.level)
        assertEquals("No Network", noNet.firebaseSync.value)

        val signedOut = LiveDataHealthEvaluator.evaluate(
            snap = RemoteDashboardSnapshot(auth = sampleAuth(signedIn = false, verified = false)),
            serverNowMs = baseNowMs,
            timeZone = utc
        )
        assertEquals(DataHealthLevel.DISCONNECTED, signedOut.overallLevel)
        assertEquals(DataHealthLevel.DISCONNECTED, signedOut.firebaseSync.level)
    }

    @Test
    fun missingTelemetryTimestamps_areHandledSafelyWithoutFakeValues() {
        val snap = RemoteDashboardSnapshot(
            auth = sampleAuth(),
            rtdbConnected = true,
            networkAvailable = true,
            gatewayStatus = sampleGateway(updatedAtMs = null),
            latestTelemetry = sampleTelemetry(updatedAtMs = null),
            lastPacketLocalMs = null,
            streamHz = 0.0
        )

        val result = LiveDataHealthEvaluator.evaluate(
            snap = snap,
            serverNowMs = baseNowMs,
            recentTelemetryEventTimestampsMs = emptyList(),
            timeZone = utc
        )

        assertEquals(DataHealthLevel.UNAVAILABLE, result.telemetryFreshness.level)
        assertEquals("Missing Timestamp", result.telemetryFreshness.value)
        assertEquals("Unavailable", result.lastFirebaseUpload.value)
        assertEquals("Unavailable", result.lastBmsCommunication.value)
        assertEquals("Unavailable", result.localReceiveTimeText)
        assertNull(result.measuredFrequencyHz)
    }

    @Test
    fun calculateStreamFrequencyHz_computesAccurateRateFromRealEventsOnly() {
        // 5 events spaced 500ms apart over 2000ms span => (5 - 1) / 2.0s = 2.00 Hz
        val hz2 = LiveDataHealthEvaluator.calculateStreamFrequencyHz(
            eventTimestampsMs = listOf(
                baseNowMs - 2_500L,
                baseNowMs - 1_500L,
                baseNowMs - 2_000L,
                baseNowMs - 500L,
                baseNowMs - 1_000L
            ),
            nowMs = baseNowMs
        )
        assertNotNull(hz2)
        assertEquals(2.0, hz2!!, 0.01)

        // 3 events spaced 2000ms apart over 4000ms span => 0.50 Hz
        val hzHalf = LiveDataHealthEvaluator.calculateStreamFrequencyHz(
            eventTimestampsMs = listOf(baseNowMs - 5_000L, baseNowMs - 3_000L, baseNowMs - 1_000L),
            nowMs = baseNowMs
        )
        assertEquals(0.5, hzHalf!!, 0.01)

        // Fewer than 2 valid events, duplicate timestamps, or expired events return null
        assertNull(LiveDataHealthEvaluator.calculateStreamFrequencyHz(emptyList(), baseNowMs))
        assertNull(LiveDataHealthEvaluator.calculateStreamFrequencyHz(listOf(baseNowMs - 1_000L), baseNowMs))
        assertNull(LiveDataHealthEvaluator.calculateStreamFrequencyHz(listOf(baseNowMs - 1_000L, baseNowMs - 1_000L), baseNowMs))
        assertNull(
            LiveDataHealthEvaluator.calculateStreamFrequencyHz(
                eventTimestampsMs = listOf(baseNowMs - 30_000L, baseNowMs - 29_000L),
                nowMs = baseNowMs,
                windowMs = 10_000L
            )
        )
    }
}
