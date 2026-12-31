package com.solarwatch.bmspro.ui.components

import com.solarwatch.bmspro.sync.RemoteActiveConfig
import com.solarwatch.bmspro.sync.RemoteTelemetryFrame
import com.solarwatch.bmspro.ui.TelemetryFreshnessState
import kotlin.math.abs
import kotlin.math.roundToInt

enum class BatteryHealthStatus(val label: String) {
    NORMAL("NORMAL"),
    WARNING("WARNING"),
    CRITICAL("CRITICAL"),
    STALE("STALE"),
    OFFLINE("OFFLINE"),
    UNAVAILABLE("UNAVAILABLE")
}

data class BmsProtectionThresholds(
    val cellOvpV: Double? = null,
    val cellOvprV: Double? = null,
    val cellUvpV: Double? = null,
    val cellUvprV: Double? = null,
    val balanceTriggerDiffV: Double? = null,
    val chargeOtpC: Double? = null,
    val chargeUtpC: Double? = null,
    val dischargeOtpC: Double? = null,
    val dischargeUtpC: Double? = null,
    val mosfetOtpC: Double? = null
) {
    val hasAnyThreshold: Boolean
        get() = listOf(
            cellOvpV, cellOvprV, cellUvpV, cellUvprV, balanceTriggerDiffV,
            chargeOtpC, chargeUtpC, dischargeOtpC, dischargeUtpC, mosfetOtpC
        ).any { it != null }

    companion object {
        fun fromActiveConfig(config: RemoteActiveConfig?): BmsProtectionThresholds {
            val params = config?.parameters ?: return BmsProtectionThresholds()
            fun parseDouble(key: String): Double? {
                val raw = params[key]?.trim().orEmpty()
                if (raw.isEmpty()) return null
                return raw.toDoubleOrNull()?.takeIf { it.isFinite() }
            }
            return BmsProtectionThresholds(
                cellOvpV = parseDouble("cell_ovp"),
                cellOvprV = parseDouble("cell_ovpr"),
                cellUvpV = parseDouble("cell_uvp"),
                cellUvprV = parseDouble("cell_uvpr"),
                balanceTriggerDiffV = parseDouble("balance_trigger_diff"),
                chargeOtpC = parseDouble("charge_otp"),
                chargeUtpC = parseDouble("charge_utp"),
                dischargeOtpC = parseDouble("discharge_otp"),
                dischargeUtpC = parseDouble("discharge_utp"),
                mosfetOtpC = parseDouble("mosfet_otp")
            )
        }
    }
}

data class BatteryHealthWarning(
    val severity: BatteryHealthStatus,
    val category: String,
    val message: String
)

data class CellHealthRow(
    val cellNumber: Int,
    val voltageV: Double?,
    val deltaFromAvgMv: Int?,
    val isHighest: Boolean,
    val isLowest: Boolean,
    val isBalancingActiveOnPair: Boolean,
    val barFraction: Float,
    val status: BatteryHealthStatus
)

data class BatteryHealthAssessment(
    val overallStatus: BatteryHealthStatus,
    val statusSummary: String,
    val validCellCount: Int,
    val cells: List<CellHealthRow>,
    val minCellNumber: Int?,
    val maxCellNumber: Int?,
    val minV: Double?,
    val maxV: Double?,
    val avgV: Double?,
    val deltaMv: Double?,
    val deltaSource: String,
    val balancerStateLabel: String,
    val isBalancingActive: Boolean,
    val balancingCurrentA: Double?,
    val balancerEnabled: Boolean?,
    val reportedSohPercent: Double?,
    val batteryTemp1C: Double?,
    val batteryTemp2C: Double?,
    val mosfetTempC: Double?,
    val thresholds: BmsProtectionThresholds,
    val warnings: List<BatteryHealthWarning>
)

/**
 * Pure JVM evaluator for the Battery Health & Cell Balance Monitor.
 *
 * Strict integrity rules:
 * - Zero fabricated voltages, zero fake temperatures, zero invented SOH or health percentages.
 * - Uses only genuine JK BMS telemetry fields and actual configured BMS protection thresholds.
 * - Clearly distinguishes NORMAL, WARNING, CRITICAL, STALE, OFFLINE, and UNAVAILABLE states.
 */
object BatteryHealthEvaluator {
    const val DEFAULT_DISPLAY_CELLS = 8
    private const val TEMP_WARNING_MARGIN_C = 5.0
    private const val MOSFET_WARNING_MARGIN_C = 8.0

    fun evaluate(
        telemetry: RemoteTelemetryFrame?,
        activeConfig: RemoteActiveConfig?,
        gatewayOnline: Boolean,
        freshnessState: TelemetryFreshnessState,
        isCharging: Boolean,
        isDischarging: Boolean
    ): BatteryHealthAssessment {
        val thresholds = BmsProtectionThresholds.fromActiveConfig(activeConfig)

        val rawVoltages = telemetry?.cellVoltagesV.orEmpty()
            .take(DEFAULT_DISPLAY_CELLS)
        val validIndexed = rawVoltages.mapIndexedNotNull { idx, v ->
            if (v.isFinite() && v > 0.0) idx to v else null
        }

        val hasAnyTelemetry = telemetry != null && validIndexed.isNotEmpty()
        val isOffline = !gatewayOnline || freshnessState == TelemetryFreshnessState.DISCONNECTED
        val isStale = !isOffline && freshnessState == TelemetryFreshnessState.STALE

        val minEntry = validIndexed.minByOrNull { it.second }
        val maxEntry = validIndexed.maxByOrNull { it.second }
        val minV = minEntry?.second ?: telemetry?.cellMinV?.takeIf { it.isFinite() && it > 0.0 }
        val maxV = maxEntry?.second ?: telemetry?.cellMaxV?.takeIf { it.isFinite() && it > 0.0 }
        val avgV = telemetry?.cellAvgV?.takeIf { it.isFinite() && it > 0.0 }
            ?: if (validIndexed.isNotEmpty()) validIndexed.map { it.second }.average() else null

        val bmsDiffMv = telemetry?.cellDiffMv?.takeIf { it.isFinite() && it >= 0.0 }
        val derivedDiffMv = if (minV != null && maxV != null && validIndexed.size >= 2) {
            ((maxV - minV) * 1000.0).coerceAtLeast(0.0)
        } else {
            null
        }
        val deltaMv = bmsDiffMv ?: derivedDiffMv
        val deltaSource = when {
            bmsDiffMv != null -> "BMS reported"
            derivedDiffMv != null -> "Calculated from cells"
            else -> "Unavailable"
        }

        val isBalActive = telemetry?.isBalancingActive == true
        val balancerEnabled = telemetry?.balancerEnabled
        val balCurrentA = telemetry?.balancingCurrentA?.takeIf { it.isFinite() }
        val balancerLabel = when (telemetry?.isBalancingActive) {
            true -> if (balCurrentA != null) {
                "ACTIVE (${String.format(java.util.Locale.US, "%.2f", balCurrentA)} A)"
            } else {
                "ACTIVE"
            }
            false -> if (balancerEnabled == true) "ARMED (IDLE)" else "OFF"
            null -> "Unavailable"
        }

        val warnings = mutableListOf<BatteryHealthWarning>()

        if (telemetry != null && !isOffline && !isStale) {
            // 1. Overvoltage & undervoltage using actual configured BMS protection thresholds only.
            if (maxV != null) {
                when {
                    thresholds.cellOvpV != null && maxV >= thresholds.cellOvpV -> {
                        warnings.add(
                            BatteryHealthWarning(
                                severity = BatteryHealthStatus.CRITICAL,
                                category = "Overvoltage",
                                message = "Cell ${maxEntry?.let { it.first + 1 } ?: "?"} (${fmtV(maxV)}) reached configured OVP limit (${fmtV(thresholds.cellOvpV)})."
                            )
                        )
                    }
                    thresholds.cellOvprV != null && maxV >= thresholds.cellOvprV -> {
                        warnings.add(
                            BatteryHealthWarning(
                                severity = BatteryHealthStatus.WARNING,
                                category = "High Cell Voltage",
                                message = "Cell ${maxEntry?.let { it.first + 1 } ?: "?"} (${fmtV(maxV)}) is at/above recovery threshold (${fmtV(thresholds.cellOvprV)})."
                            )
                        )
                    }
                }
            }

            if (minV != null) {
                when {
                    thresholds.cellUvpV != null && minV <= thresholds.cellUvpV -> {
                        warnings.add(
                            BatteryHealthWarning(
                                severity = BatteryHealthStatus.CRITICAL,
                                category = "Undervoltage",
                                message = "Cell ${minEntry?.let { it.first + 1 } ?: "?"} (${fmtV(minV)}) reached configured UVP limit (${fmtV(thresholds.cellUvpV)})."
                            )
                        )
                    }
                    thresholds.cellUvprV != null && minV <= thresholds.cellUvprV -> {
                        warnings.add(
                            BatteryHealthWarning(
                                severity = BatteryHealthStatus.WARNING,
                                category = "Low Cell Voltage",
                                message = "Cell ${minEntry?.let { it.first + 1 } ?: "?"} (${fmtV(minV)}) is at/below recovery threshold (${fmtV(thresholds.cellUvprV)})."
                            )
                        )
                    }
                }
            }

            // 2. Abnormal cell spread compared against actual configured balance_trigger_diff.
            val triggerMv = thresholds.balanceTriggerDiffV?.let { it * 1000.0 }
            if (deltaMv != null && triggerMv != null && triggerMv > 0.0) {
                when {
                    deltaMv >= triggerMv * 4.0 -> {
                        warnings.add(
                            BatteryHealthWarning(
                                severity = BatteryHealthStatus.CRITICAL,
                                category = "Cell Spread",
                                message = "Abnormal spread Δ ${deltaMv.roundToInt()} mV (≥ 4× configured ${triggerMv.roundToInt()} mV balance trigger)."
                            )
                        )
                    }
                    deltaMv >= triggerMv * 2.0 -> {
                        warnings.add(
                            BatteryHealthWarning(
                                severity = BatteryHealthStatus.WARNING,
                                category = "Cell Spread",
                                message = "Elevated spread Δ ${deltaMv.roundToInt()} mV (≥ 2× configured ${triggerMv.roundToInt()} mV balance trigger)."
                            )
                        )
                    }
                }
            }

            // 3. Temperature protection warnings using actual configured OTP/UTP limits.
            val batteryTemps = listOfNotNull(
                telemetry.batteryTemp1C?.takeIf { it.isFinite() }?.let { "Temp 1" to it },
                telemetry.batteryTemp2C?.takeIf { it.isFinite() }?.let { "Temp 2" to it }
            )
            for ((probeName, tempC) in batteryTemps) {
                val activeOtp = if (isCharging) thresholds.chargeOtpC ?: thresholds.dischargeOtpC else thresholds.dischargeOtpC ?: thresholds.chargeOtpC
                val activeUtp = if (isCharging) thresholds.chargeUtpC else if (isDischarging) thresholds.dischargeUtpC else null
                val otpLabel = if (isCharging && thresholds.chargeOtpC != null) "charge OTP" else "OTP"
                val utpLabel = if (isCharging) "charge UTP" else "discharge UTP"

                if (activeOtp != null) {
                    when {
                        tempC >= activeOtp -> warnings.add(
                            BatteryHealthWarning(
                                BatteryHealthStatus.CRITICAL,
                                "Temperature",
                                "$probeName (${fmtC(tempC)}) reached configured $otpLabel (${fmtC(activeOtp)})."
                            )
                        )
                        tempC >= activeOtp - TEMP_WARNING_MARGIN_C -> warnings.add(
                            BatteryHealthWarning(
                                BatteryHealthStatus.WARNING,
                                "Temperature",
                                "$probeName (${fmtC(tempC)}) approaching configured $otpLabel (${fmtC(activeOtp)})."
                            )
                        )
                    }
                }
                if (activeUtp != null) {
                    when {
                        tempC <= activeUtp -> warnings.add(
                            BatteryHealthWarning(
                                BatteryHealthStatus.CRITICAL,
                                "Temperature",
                                "$probeName (${fmtC(tempC)}) reached configured $utpLabel (${fmtC(activeUtp)})."
                            )
                        )
                        tempC <= activeUtp + TEMP_WARNING_MARGIN_C -> warnings.add(
                            BatteryHealthWarning(
                                BatteryHealthStatus.WARNING,
                                "Temperature",
                                "$probeName (${fmtC(tempC)}) approaching configured $utpLabel (${fmtC(activeUtp)})."
                            )
                        )
                    }
                }
            }

            val mosTemp = telemetry.mosfetTempC?.takeIf { it.isFinite() }
            if (mosTemp != null && thresholds.mosfetOtpC != null) {
                when {
                    mosTemp >= thresholds.mosfetOtpC -> warnings.add(
                        BatteryHealthWarning(
                            BatteryHealthStatus.CRITICAL,
                            "MOSFET Temp",
                            "MOSFET (${fmtC(mosTemp)}) reached configured OTP (${fmtC(thresholds.mosfetOtpC)})."
                        )
                    )
                    mosTemp >= thresholds.mosfetOtpC - MOSFET_WARNING_MARGIN_C -> warnings.add(
                        BatteryHealthWarning(
                            BatteryHealthStatus.WARNING,
                            "MOSFET Temp",
                            "MOSFET (${fmtC(mosTemp)}) approaching configured OTP (${fmtC(thresholds.mosfetOtpC)})."
                        )
                    )
                }
            }
        }

        // Dynamic bar scale bounded by real configured UVP/OVP when available, otherwise real min/max window.
        val scaleMin = when {
            thresholds.cellUvpV != null && thresholds.cellOvpV != null && thresholds.cellOvpV > thresholds.cellUvpV ->
                thresholds.cellUvpV
            minV != null && maxV != null ->
                (minV - 0.08).coerceAtLeast(0.0)
            else -> 0.0
        }
        val scaleMax = when {
            thresholds.cellUvpV != null && thresholds.cellOvpV != null && thresholds.cellOvpV > thresholds.cellUvpV ->
                thresholds.cellOvpV
            minV != null && maxV != null ->
                maxV + 0.08
            else -> 1.0
        }
        val scaleSpan = (scaleMax - scaleMin).coerceAtLeast(0.05)

        val cellRows = (0 until DEFAULT_DISPLAY_CELLS).map { idx ->
            val v = rawVoltages.getOrNull(idx)?.takeIf { it.isFinite() && it > 0.0 }
            if (v == null) {
                CellHealthRow(
                    cellNumber = idx + 1,
                    voltageV = null,
                    deltaFromAvgMv = null,
                    isHighest = false,
                    isLowest = false,
                    isBalancingActiveOnPair = false,
                    barFraction = 0f,
                    status = if (isOffline) BatteryHealthStatus.OFFLINE else BatteryHealthStatus.UNAVAILABLE
                )
            } else {
                val isHigh = maxEntry != null && validIndexed.size >= 2 && idx == maxEntry.first && maxEntry.second > (minEntry?.second ?: 0.0)
                val isLow = minEntry != null && validIndexed.size >= 2 && idx == minEntry.first && (maxEntry?.second ?: 0.0) > minEntry.second
                val cellStatus = when {
                    isOffline -> BatteryHealthStatus.OFFLINE
                    isStale -> BatteryHealthStatus.STALE
                    thresholds.cellOvpV != null && v >= thresholds.cellOvpV -> BatteryHealthStatus.CRITICAL
                    thresholds.cellUvpV != null && v <= thresholds.cellUvpV -> BatteryHealthStatus.CRITICAL
                    thresholds.cellOvprV != null && v >= thresholds.cellOvprV -> BatteryHealthStatus.WARNING
                    thresholds.cellUvprV != null && v <= thresholds.cellUvprV -> BatteryHealthStatus.WARNING
                    else -> BatteryHealthStatus.NORMAL
                }
                val bar = ((v - scaleMin) / scaleSpan).toFloat().coerceIn(0.06f, 1.0f)
                val deltaAvg = avgV?.let { ((v - it) * 1000.0).roundToInt() }
                CellHealthRow(
                    cellNumber = idx + 1,
                    voltageV = v,
                    deltaFromAvgMv = deltaAvg,
                    isHighest = isHigh,
                    isLowest = isLow,
                    isBalancingActiveOnPair = isBalActive && !isOffline && !isStale && (isHigh || isLow),
                    barFraction = bar,
                    status = cellStatus
                )
            }
        }

        val overallStatus = when {
            !hasAnyTelemetry -> if (isOffline) BatteryHealthStatus.OFFLINE else BatteryHealthStatus.UNAVAILABLE
            isOffline -> BatteryHealthStatus.OFFLINE
            isStale -> BatteryHealthStatus.STALE
            warnings.any { it.severity == BatteryHealthStatus.CRITICAL } -> BatteryHealthStatus.CRITICAL
            warnings.any { it.severity == BatteryHealthStatus.WARNING } -> BatteryHealthStatus.WARNING
            else -> BatteryHealthStatus.NORMAL
        }

        val summary = when (overallStatus) {
            BatteryHealthStatus.UNAVAILABLE -> "Waiting for genuine JK BMS cell telemetry"
            BatteryHealthStatus.OFFLINE -> "Gateway offline — showing last known values"
            BatteryHealthStatus.STALE -> "Telemetry stale — awaiting fresh packet"
            BatteryHealthStatus.CRITICAL -> "${warnings.count { it.severity == BatteryHealthStatus.CRITICAL }} critical BMS alert(s) active"
            BatteryHealthStatus.WARNING -> "${warnings.count { it.severity == BatteryHealthStatus.WARNING }} threshold warning(s) active"
            BatteryHealthStatus.NORMAL -> if (thresholds.hasAnyThreshold) {
                "All monitored thresholds normal"
            } else {
                "Cells live · BMS thresholds unavailable"
            }
        }

        return BatteryHealthAssessment(
            overallStatus = overallStatus,
            statusSummary = summary,
            validCellCount = validIndexed.size,
            cells = cellRows,
            minCellNumber = minEntry?.let { it.first + 1 },
            maxCellNumber = maxEntry?.let { it.first + 1 },
            minV = minV,
            maxV = maxV,
            avgV = avgV,
            deltaMv = deltaMv,
            deltaSource = deltaSource,
            balancerStateLabel = balancerLabel,
            isBalancingActive = isBalActive && !isOffline && !isStale,
            balancingCurrentA = balCurrentA,
            balancerEnabled = balancerEnabled,
            reportedSohPercent = telemetry?.sohPercent?.takeIf { it.isFinite() && it in 0.0..100.0 },
            batteryTemp1C = telemetry?.batteryTemp1C?.takeIf { it.isFinite() },
            batteryTemp2C = telemetry?.batteryTemp2C?.takeIf { it.isFinite() },
            mosfetTempC = telemetry?.mosfetTempC?.takeIf { it.isFinite() },
            thresholds = thresholds,
            warnings = warnings
        )
    }

    fun formatSignedMv(mv: Int?): String {
        if (mv == null) return "--"
        return when {
            mv > 0 -> "+${mv} mV"
            mv < 0 -> "${mv} mV"
            else -> "0 mV"
        }
    }

    fun formatVoltage(v: Double?): String =
        v?.let { String.format(java.util.Locale.US, "%.3f V", it) } ?: "Unavailable"

    fun formatTemp(c: Double?): String =
        c?.let { String.format(java.util.Locale.US, "%.1f°C", it) } ?: "Unavailable"

    private fun fmtV(v: Double): String = String.format(java.util.Locale.US, "%.3fV", v)
    private fun fmtC(c: Double): String = String.format(java.util.Locale.US, "%.1f°C", c)

    fun isAbnormalSpreadDelta(deltaMv: Double?, thresholds: BmsProtectionThresholds): Boolean {
        val triggerMv = thresholds.balanceTriggerDiffV?.let { abs(it) * 1000.0 } ?: return false
        return deltaMv != null && triggerMv > 0.0 && deltaMv >= triggerMv * 2.0
    }
}
