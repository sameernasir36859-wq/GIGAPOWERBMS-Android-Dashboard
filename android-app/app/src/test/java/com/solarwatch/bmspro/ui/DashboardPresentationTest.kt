package com.solarwatch.bmspro.ui

import com.solarwatch.bmspro.ble.BleConnectionState
import com.solarwatch.bmspro.ble.NotificationStatus
import com.solarwatch.bmspro.protocol.JkCellReading
import com.solarwatch.bmspro.protocol.JkTelemetryFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardPresentationTest {
    @Test
    fun disconnectedState_rendersAlwaysVisible8SDashboardWithPlaceholders() {
        val model = DashboardPresentation.buildDisplayModel(
            connectionState = BleConnectionState.DISCONNECTED,
            notificationStatus = NotificationStatus.DISABLED,
            telemetry = null,
            settings = null,
            deviceInfo = null,
            lastPacketWallMs = null,
            nowWallMs = 1_700_000_000_000L
        )

        assertEquals(ConnectionBadgeState.DISCONNECTED, model.connectionBadge)
        assertEquals(TelemetryFreshnessState.DISCONNECTED, model.freshness.state)
        assertEquals("BMS OFFLINE", model.freshness.label)
        assertEquals("--%", model.socText)
        assertEquals(0, model.socTenPercentSegmentsLit)
        assertEquals("-- V", model.packVoltageText)
        assertEquals("-- A", model.packCurrentText)
        assertEquals("-- W", model.packPowerText)
        assertEquals("--", model.cellCountLabel)
        assertEquals("--", model.deviceNameText)
        assertEquals("--", model.chargeMosfetText)
        assertEquals("--", model.dischargeMosfetText)
        assertEquals("--", model.balancerText)
        assertEquals(8, model.cells.size)
        assertTrue(model.cells.all { it.voltageText == "-- V" && it.deltaText == "Waiting" })
    }

    @Test
    fun connectedWithoutPackets_showsWaitingForRealBmsData() {
        val model = DashboardPresentation.buildDisplayModel(
            connectionState = BleConnectionState.CONNECTED,
            notificationStatus = NotificationStatus.ENABLING,
            telemetry = null,
            settings = null,
            deviceInfo = null,
            lastPacketWallMs = null,
            nowWallMs = 1_700_000_000_000L
        )

        assertEquals(ConnectionBadgeState.CONNECTED, model.connectionBadge)
        assertEquals(TelemetryFreshnessState.WAITING, model.freshness.state)
        assertEquals("WAITING FOR REAL BMS DATA", model.freshness.label)
        assertTrue(model.connectionStatusDetail.contains("Enabling FFE1"))
        assertEquals("--%", model.socText)
        assertEquals("-- V", model.packVoltageText)
    }

    @Test
    fun disconnectedEvenWithPriorTelemetry_doesNotDisplayStaleNumbers() {
        val cells = (1..8).map { idx ->
            JkCellReading(cellNumber = idx, voltageV = 3.340, wireResistanceOhm = 0.04)
        }
        val frame = sampleFrame(cells = cells, soc = 78, packV = 26.75, packA = 18.4, packW = 492.2)
        val now = 1_700_000_010_000L
        val offlineModel = DashboardPresentation.buildDisplayModel(
            connectionState = BleConnectionState.DISCONNECTED,
            notificationStatus = NotificationStatus.DISABLED,
            telemetry = frame,
            settings = null,
            deviceInfo = null,
            lastPacketWallMs = now - 500L,
            nowWallMs = now,
            fallbackDeviceName = "JK-B1A8S0P"
        )

        assertEquals(ConnectionBadgeState.DISCONNECTED, offlineModel.connectionBadge)
        assertEquals(TelemetryFreshnessState.DISCONNECTED, offlineModel.freshness.state)
        assertEquals("JK-B1A8S0P", offlineModel.connectedDeviceName)
        assertEquals("--%", offlineModel.socText)
        assertEquals("-- V", offlineModel.packVoltageText)
        assertTrue(offlineModel.cells.all { it.voltageText == "-- V" })
    }

    @Test
    fun live8SJkBmsTelemetry_rendersLiveDataBadgeAnd10PercentSocSteps() {
        val cells = (1..8).map { idx ->
            JkCellReading(cellNumber = idx, voltageV = 3.340 + idx * 0.001, wireResistanceOhm = 0.042)
        }
        val frame = sampleFrame(cells = cells, soc = 78, packV = 26.75, packA = 18.4, packW = 492.2)
        val now = 1_700_000_010_000L
        val liveModel = DashboardPresentation.buildDisplayModel(
            connectionState = BleConnectionState.CONNECTED,
            notificationStatus = NotificationStatus.ENABLED,
            telemetry = frame,
            settings = null,
            deviceInfo = null,
            lastPacketWallMs = now - 500L,
            nowWallMs = now
        )
        assertEquals(TelemetryFreshnessState.LIVE_DATA, liveModel.freshness.state)
        assertEquals("LIVE DATA", liveModel.freshness.label)
        assertEquals("78%", liveModel.socText)
        assertEquals(8, liveModel.socTenPercentSegmentsLit)
        assertEquals("26.75 V", liveModel.packVoltageText)
        assertEquals(8, liveModel.cells.size)

        val staleBadge = DashboardPresentation.evaluateFreshness(
            state = BleConnectionState.CONNECTED,
            hasTelemetry = true,
            lastPacketWallMs = now - 5000L,
            nowWallMs = now
        )
        assertEquals(TelemetryFreshnessState.STALE, staleBadge.state)
    }

    @Test
    fun connectionBadge_maps5ManualStatesTruthfully() {
        assertEquals(ConnectionBadgeState.CONNECTED, DashboardPresentation.evaluateConnectionBadge(BleConnectionState.CONNECTED))
        assertEquals(ConnectionBadgeState.CONNECTING, DashboardPresentation.evaluateConnectionBadge(BleConnectionState.CONNECTING))
        assertEquals(ConnectionBadgeState.DEVICE_SELECTED, DashboardPresentation.evaluateConnectionBadge(BleConnectionState.DEVICE_SELECTED))
        assertEquals(ConnectionBadgeState.SCANNING, DashboardPresentation.evaluateConnectionBadge(BleConnectionState.SCANNING))
        assertEquals(ConnectionBadgeState.DISCONNECTED, DashboardPresentation.evaluateConnectionBadge(BleConnectionState.DISCONNECTED))
        assertTrue(DashboardPresentation.evaluateConnectionDetail(BleConnectionState.CONNECTED, NotificationStatus.ENABLED, -83).contains("CONNECTED — WEAK SIGNAL (-83 dBm)"))
        assertTrue(DashboardPresentation.evaluateConnectionDetail(BleConnectionState.CONNECTED, NotificationStatus.ENABLED, -65).contains("CONNECTED — GOOD SIGNAL (-65 dBm)"))
        assertEquals("CONNECTING — WAITING FOR ANDROID", DashboardPresentation.evaluateConnectionDetail(BleConnectionState.CONNECTING))
        assertEquals("DISCONNECTED — USER ACTION REQUIRED", DashboardPresentation.evaluateConnectionDetail(BleConnectionState.DISCONNECTED))
    }

    @Test
    fun staleState_clearsOldTelemetryToDoubleDash() {
        val cells = (1..8).map { idx ->
            JkCellReading(cellNumber = idx, voltageV = 3.350, wireResistanceOhm = 0.04)
        }
        val frame = sampleFrame(
            cells = cells,
            soc = 82,
            packV = 26.80,
            packA = 15.0,
            packW = 402.0,
            seq = 42L,
            decodeMs = 1.45
        )
        val now = 1_700_000_010_000L
        val staleModel = DashboardPresentation.buildDisplayModel(
            connectionState = BleConnectionState.CONNECTED,
            notificationStatus = NotificationStatus.ENABLED,
            telemetry = frame,
            settings = null,
            deviceInfo = null,
            lastPacketWallMs = now - 5000L,
            nowWallMs = now,
            bleIntervalMs = 250L,
            decodeDurationMs = 1.45,
            rtdbPublishMs = 45L,
            firestorePublishMs = 120L,
            uiRenderMs = 4.0,
            samplingHz = 4.0
        )

        assertEquals(TelemetryFreshnessState.STALE, staleModel.freshness.state)
        assertEquals("--%", staleModel.socText)
        assertEquals("-- V", staleModel.packVoltageText)
        assertEquals("--", staleModel.rtdbPublishText)
        assertTrue(staleModel.cells.all { it.voltageText == "-- V" })

        val liveModel = DashboardPresentation.buildDisplayModel(
            connectionState = BleConnectionState.CONNECTED,
            notificationStatus = NotificationStatus.ENABLED,
            telemetry = frame,
            settings = null,
            deviceInfo = null,
            lastPacketWallMs = now - 200L,
            nowWallMs = now,
            bleIntervalMs = 250L,
            decodeDurationMs = 1.45,
            rtdbPublishMs = 45L,
            firestorePublishMs = 120L,
            uiRenderMs = 4.0,
            samplingHz = 4.0
        )
        assertEquals(TelemetryFreshnessState.LIVE_DATA, liveModel.freshness.state)
        assertEquals("82%", liveModel.socText)
        assertEquals("250 ms", liveModel.bleRxIntervalText)
        assertEquals("1.45 ms", liveModel.decodeDurationText)
        assertEquals("45 ms", liveModel.rtdbPublishText)
        assertEquals("120 ms", liveModel.firestorePublishText)
        assertEquals("4.00 ms", liveModel.uiRenderText)
        assertEquals("4.0 Hz", liveModel.samplingHzText)
        assertEquals("#42", liveModel.packetSeqText)
    }

    @Test
    fun freshnessStatesContainNoSimulatedState() {
        assertTrue(TelemetryFreshnessState.entries.none { it.name == "SIMULATED" })
    }

    @Test
    fun batteryCycleDisplay_distinguishesLiveLastKnownUnavailableAndCommsFailure() {
        val cells = (1..8).map { idx ->
            JkCellReading(cellNumber = idx, voltageV = 3.340, wireResistanceOhm = 0.04)
        }
        val frame = sampleFrame(cells = cells, soc = 78, packV = 26.75, packA = 18.4, packW = 492.2)
        val now = 1_700_000_010_000L

        val liveModel = DashboardPresentation.buildDisplayModel(
            connectionState = BleConnectionState.CONNECTED,
            notificationStatus = NotificationStatus.ENABLED,
            telemetry = frame,
            settings = null,
            deviceInfo = null,
            lastPacketWallMs = now - 200L,
            nowWallMs = now,
            lastKnownCycleCount = 11L
        )
        assertEquals(BatteryCycleStatusKind.ACTUAL_LIVE, liveModel.batteryCycleDisplay.statusKind)
        assertEquals("12", liveModel.batteryCycleDisplay.valueText)
        assertEquals("Source: JK BMS", liveModel.batteryCycleDisplay.sourceCaption)

        val disconnectedPreserved = DashboardPresentation.buildDisplayModel(
            connectionState = BleConnectionState.DISCONNECTED,
            notificationStatus = NotificationStatus.DISABLED,
            telemetry = null,
            settings = null,
            deviceInfo = null,
            lastPacketWallMs = null,
            nowWallMs = now,
            lastKnownCycleCount = 12L
        )
        assertEquals(BatteryCycleStatusKind.LAST_KNOWN, disconnectedPreserved.batteryCycleDisplay.statusKind)
        assertEquals("12", disconnectedPreserved.batteryCycleDisplay.valueText)

        val commsFailure = DashboardPresentation.buildDisplayModel(
            connectionState = BleConnectionState.DISCONNECTED,
            notificationStatus = NotificationStatus.FAILED,
            telemetry = null,
            settings = null,
            deviceInfo = null,
            lastPacketWallMs = null,
            nowWallMs = now,
            lastKnownCycleCount = null,
            hasCommunicationFailure = true
        )
        assertEquals(BatteryCycleStatusKind.COMMUNICATION_FAILURE, commsFailure.batteryCycleDisplay.statusKind)
        assertEquals("Unavailable", commsFailure.batteryCycleDisplay.valueText)

        val unavailable = DashboardPresentation.buildDisplayModel(
            connectionState = BleConnectionState.CONNECTED,
            notificationStatus = NotificationStatus.ENABLED,
            telemetry = frame.copy(cycleCount = null),
            settings = null,
            deviceInfo = null,
            lastPacketWallMs = now - 200L,
            nowWallMs = now,
            lastKnownCycleCount = null
        )
        assertEquals(BatteryCycleStatusKind.UNAVAILABLE, unavailable.batteryCycleDisplay.statusKind)
        assertEquals("Unavailable", unavailable.batteryCycleDisplay.valueText)
    }

    private fun sampleFrame(
        cells: List<JkCellReading>,
        soc: Int,
        packV: Double,
        packA: Double,
        packW: Double,
        seq: Long = 1L,
        decodeMs: Double = 0.8
    ): JkTelemetryFrame = JkTelemetryFrame(
        socPercent = soc,
        sohPercent = 100,
        packVoltageV = packV,
        packCurrentA = packA,
        packPowerW = packW,
        remainingCapacityAh = soc.toDouble(),
        nominalCapacityAh = 100.0,
        cycleCount = 12L,
        mosfetTempC = 31.2,
        batteryTemp1C = 26.4,
        batteryTemp2C = 26.8,
        balancingCurrentA = 0.0,
        chargeMosfetOn = true,
        dischargeMosfetOn = true,
        balancerEnabled = true,
        alarmMask = 0,
        cells = cells,
        cellAvgV = cells.map { it.voltageV }.average(),
        cellDiffMv = 7,
        decodeDurationMs = decodeMs,
        sequenceNumber = seq
    )
}
