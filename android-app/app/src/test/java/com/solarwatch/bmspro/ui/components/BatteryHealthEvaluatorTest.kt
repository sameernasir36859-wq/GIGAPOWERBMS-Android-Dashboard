package com.solarwatch.bmspro.ui.components

import com.solarwatch.bmspro.sync.RemoteActiveConfig
import com.solarwatch.bmspro.sync.RemoteTelemetryFrame
import com.solarwatch.bmspro.ui.TelemetryFreshnessState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryHealthEvaluatorTest {

    private fun sampleTelemetry(
        cells: List<Double> = listOf(3.320, 3.322, 3.318, 3.321, 3.323, 3.330, 3.322, 3.320),
        cellDiffMv: Double? = null,
        isBalancingActive: Boolean? = false,
        balancerEnabled: Boolean? = true,
        balancingCurrentA: Double? = 0.0,
        batteryTemp1C: Double? = 28.0,
        batteryTemp2C: Double? = 29.0,
        mosfetTempC: Double? = 34.0,
        sohPercent: Double? = null
    ): RemoteTelemetryFrame {
        return RemoteTelemetryFrame(
            deviceId = "jk-bms-01",
            ownerUid = "uid-1",
            sourceMode = "hardware_ble",
            socPercent = 72.0,
            sohPercent = sohPercent,
            packVoltageV = cells.sum(),
            packCurrentA = 12.0,
            packPowerW = cells.sum() * 12.0,
            remainingCapacityAh = 200.0,
            nominalCapacityAh = 280.0,
            cycleCount = 42L,
            mosfetTempC = mosfetTempC,
            batteryTemp1C = batteryTemp1C,
            batteryTemp2C = batteryTemp2C,
            cellAvgV = if (cells.isNotEmpty()) cells.average() else null,
            cellMaxV = cells.maxOrNull(),
            cellMinV = cells.minOrNull(),
            cellDiffMv = cellDiffMv,
            balancingCurrentA = balancingCurrentA,
            chargeMosfetOn = true,
            dischargeMosfetOn = true,
            balancerEnabled = balancerEnabled,
            isBalancingActive = isBalancingActive,
            alarmCount = 0,
            cellVoltagesV = cells,
            updatedAtMs = 1_700_000_000_000L,
            receivedAtLocalMs = 1_700_000_000_000L,
            source = "rtdb"
        )
    }

    private fun sampleConfig(params: Map<String, String>): RemoteActiveConfig {
        return RemoteActiveConfig(
            deviceId = "jk-bms-01",
            chemistry = "LiFePO4",
            cellCount = 8,
            nominalCapacityAh = 280.0,
            parameters = params,
            updatedAtMs = 1_700_000_000_000L,
            source = "rtdb"
        )
    }

    @Test
    fun eightCells_highlightsHighestAndLowest_computesRealDeltaMv_andNeverFabricatesSoh() {
        val result = BatteryHealthEvaluator.evaluate(
            telemetry = sampleTelemetry(),
            activeConfig = sampleConfig(
                mapOf(
                    "cell_ovp" to "3.65",
                    "cell_ovpr" to "3.55",
                    "cell_uvp" to "2.50",
                    "cell_uvpr" to "2.70",
                    "balance_trigger_diff" to "0.015"
                )
            ),
            gatewayOnline = true,
            freshnessState = TelemetryFreshnessState.LIVE_DATA,
            isCharging = true,
            isDischarging = false
        )

        assertEquals(BatteryHealthStatus.NORMAL, result.overallStatus)
        assertEquals(8, result.validCellCount)
        assertEquals(8, result.cells.size)
        assertEquals(3, result.minCellNumber)
        assertEquals(6, result.maxCellNumber)
        assertEquals(12.0, result.deltaMv!!, 0.1)
        assertEquals("Calculated from cells", result.deltaSource)
        assertTrue(result.cells[5].isHighest)
        assertTrue(result.cells[2].isLowest)
        assertFalse(result.cells[0].isHighest)
        assertNull(result.reportedSohPercent)
    }

    @Test
    fun balancingActive_setsPairIndicatorsAndCurrentLabel() {
        val result = BatteryHealthEvaluator.evaluate(
            telemetry = sampleTelemetry(isBalancingActive = true, balancingCurrentA = 1.15),
            activeConfig = null,
            gatewayOnline = true,
            freshnessState = TelemetryFreshnessState.LIVE_DATA,
            isCharging = true,
            isDischarging = false
        )

        assertTrue(result.isBalancingActive)
        assertTrue(result.balancerStateLabel.contains("1.15"))
        assertTrue(result.cells[5].isBalancingActiveOnPair)
        assertTrue(result.cells[2].isBalancingActiveOnPair)
        assertFalse(result.cells[0].isBalancingActiveOnPair)
    }

    @Test
    fun protectionThresholds_triggerOvervoltageUndervoltageSpreadAndTempAlerts() {
        val cfg = sampleConfig(
            mapOf(
                "cell_ovp" to "3.65",
                "cell_ovpr" to "3.55",
                "cell_uvp" to "2.60",
                "cell_uvpr" to "2.80",
                "balance_trigger_diff" to "0.010",
                "charge_otp" to "45.0",
                "charge_utp" to "0.0",
                "mosfet_otp" to "70.0"
            )
        )
        val result = BatteryHealthEvaluator.evaluate(
            telemetry = sampleTelemetry(
                cells = listOf(3.30, 3.30, 2.55, 3.30, 3.30, 3.66, 3.30, 3.30),
                cellDiffMv = 1110.0,
                batteryTemp1C = 46.5,
                mosfetTempC = 65.0
            ),
            activeConfig = cfg,
            gatewayOnline = true,
            freshnessState = TelemetryFreshnessState.LIVE_DATA,
            isCharging = true,
            isDischarging = false
        )

        assertEquals(BatteryHealthStatus.CRITICAL, result.overallStatus)
        assertTrue(result.warnings.any { it.category == "Overvoltage" && it.severity == BatteryHealthStatus.CRITICAL })
        assertTrue(result.warnings.any { it.category == "Undervoltage" && it.severity == BatteryHealthStatus.CRITICAL })
        assertTrue(result.warnings.any { it.category == "Cell Spread" && it.severity == BatteryHealthStatus.CRITICAL })
        assertTrue(result.warnings.any { it.category == "Temperature" && it.severity == BatteryHealthStatus.CRITICAL })
        assertTrue(result.warnings.any { it.category == "MOSFET Temp" && it.severity == BatteryHealthStatus.WARNING })
    }

    @Test
    fun staleOfflineAndUnavailableStates_neverReportNormalOrFabricateReadings() {
        val stale = BatteryHealthEvaluator.evaluate(
            telemetry = sampleTelemetry(),
            activeConfig = null,
            gatewayOnline = true,
            freshnessState = TelemetryFreshnessState.STALE,
            isCharging = false,
            isDischarging = false
        )
        assertEquals(BatteryHealthStatus.STALE, stale.overallStatus)
        assertTrue(stale.cells.all { it.status == BatteryHealthStatus.STALE })

        val offline = BatteryHealthEvaluator.evaluate(
            telemetry = sampleTelemetry(),
            activeConfig = null,
            gatewayOnline = false,
            freshnessState = TelemetryFreshnessState.LIVE_DATA,
            isCharging = false,
            isDischarging = false
        )
        assertEquals(BatteryHealthStatus.OFFLINE, offline.overallStatus)
        assertFalse(offline.isBalancingActive)

        val unavailable = BatteryHealthEvaluator.evaluate(
            telemetry = null,
            activeConfig = null,
            gatewayOnline = true,
            freshnessState = TelemetryFreshnessState.WAITING,
            isCharging = false,
            isDischarging = false
        )
        assertEquals(BatteryHealthStatus.UNAVAILABLE, unavailable.overallStatus)
        assertEquals(0, unavailable.validCellCount)
        assertNull(unavailable.deltaMv)
        assertNull(unavailable.minV)
        assertNull(unavailable.maxV)
        assertEquals("Unavailable", unavailable.deltaSource)
    }
}
