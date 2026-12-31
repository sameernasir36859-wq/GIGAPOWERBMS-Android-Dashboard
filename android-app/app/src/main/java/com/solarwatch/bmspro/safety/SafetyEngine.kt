package com.solarwatch.bmspro.safety

import com.solarwatch.bmspro.protocol.AndroidBmsParamSpec
import com.solarwatch.bmspro.protocol.AndroidParamDataType
import com.solarwatch.bmspro.protocol.JkProtocolVersion

enum class Chemistry { LFP, NCM, LTO }

data class VoltageProtectionConfig(
    val chemistry: Chemistry,
    val cellOvpV: Double,
    val cellOvprV: Double,
    val cellUvprV: Double,
    val cellUvpV: Double,
    val powerOffV: Double
)

sealed class SafetyCheckResult {
    data object Valid : SafetyCheckResult()
    data class Warning(val message: String) : SafetyCheckResult()
    data class Blocked(val reason: String) : SafetyCheckResult()
}

object SafetyEngine {
    fun validateVoltageThresholds(cfg: VoltageProtectionConfig): SafetyCheckResult {
        if (cfg.cellOvpV <= cfg.cellOvprV) {
            return SafetyCheckResult.Blocked("Cell OVP (${cfg.cellOvpV}V) must exceed Cell OVPR (${cfg.cellOvprV}V).")
        }
        if (cfg.cellUvpV >= cfg.cellUvprV) {
            return SafetyCheckResult.Blocked("Cell UVP (${cfg.cellUvpV}V) must be below Cell UVPR (${cfg.cellUvprV}V).")
        }
        if (cfg.powerOffV >= cfg.cellUvpV) {
            return SafetyCheckResult.Blocked("Auto Power-Off (${cfg.powerOffV}V) must be below Cell UVP (${cfg.cellUvpV}V).")
        }
        val (maxOvp, minUvp) = when (cfg.chemistry) {
            Chemistry.LFP -> 3.75 to 2.35
            Chemistry.NCM -> 4.25 to 2.75
            Chemistry.LTO -> 2.85 to 1.50
        }
        if (cfg.cellOvpV > maxOvp) {
            return SafetyCheckResult.Blocked("Cell OVP ${cfg.cellOvpV}V exceeds ${cfg.chemistry} ceiling (${maxOvp}V).")
        }
        if (cfg.cellUvpV < minUvp) {
            return SafetyCheckResult.Blocked("Cell UVP ${cfg.cellUvpV}V is below ${cfg.chemistry} safe floor (${minUvp}V).")
        }
        return SafetyCheckResult.Valid
    }

    fun validateParameterWrite(
        spec: AndroidBmsParamSpec,
        rawNextValue: String,
        currentValues: Map<String, String>,
        chemistry: Chemistry,
        protocolVersion: JkProtocolVersion
    ): SafetyCheckResult {
        if (spec.readOnly) {
            return SafetyCheckResult.Blocked("${spec.name} is hardware read-only.")
        }
        if (!spec.isSupported(protocolVersion)) {
            return SafetyCheckResult.Blocked("${spec.name} is unsupported on $protocolVersion.")
        }
        if (spec.dataType == AndroidParamDataType.BOOLEAN) {
            return when (rawNextValue.trim().lowercase()) {
                "true", "false", "on", "off", "1", "0" -> SafetyCheckResult.Valid
                else -> SafetyCheckResult.Blocked("Invalid boolean state for ${spec.name}.")
            }
        }
        if (spec.dataType == AndroidParamDataType.ENUM) {
            val matched = spec.enumOptions.any { it.equals(rawNextValue.trim(), ignoreCase = true) }
            if (!matched) {
                return SafetyCheckResult.Blocked("Invalid selection for ${spec.name}: $rawNextValue.")
            }
            return if (spec.criticalSafety) {
                SafetyCheckResult.Warning("Applying ${spec.name} preset '$rawNextValue' overwrites cell thresholds in BMS EEPROM.")
            } else {
                SafetyCheckResult.Valid
            }
        }
        if (spec.dataType != AndroidParamDataType.NUMBER) {
            return SafetyCheckResult.Blocked("${spec.name} cannot be written.")
        }

        val num = rawNextValue.trim().toDoubleOrNull()
            ?: return SafetyCheckResult.Blocked("Entered value is not a valid number.")
        if (num < spec.minAllowed || num > spec.maxAllowed) {
            return SafetyCheckResult.Blocked(
                "${spec.name} ($num ${spec.unit}) is outside safe limits (${spec.minAllowed}–${spec.maxAllowed} ${spec.unit})."
            )
        }

        fun curNum(id: String): Double? = currentValues[id]?.toDoubleOrNull()
        val (maxOvp, minUvp) = when (chemistry) {
            Chemistry.LFP -> 3.75 to 2.35
            Chemistry.NCM -> 4.25 to 2.75
            Chemistry.LTO -> 2.85 to 1.50
        }

        when (spec.id) {
            "cell_ovp" -> {
                if (num > maxOvp) {
                    return SafetyCheckResult.Blocked("Cell OVP (${num}V) exceeds $chemistry safe ceiling (${maxOvp}V).")
                }
                curNum("cell_ovpr")?.let { ovpr ->
                    if (num <= ovpr) {
                        return SafetyCheckResult.Blocked("Cell OVP (${num}V) must exceed Cell OVPR (${ovpr}V).")
                    }
                }
            }
            "cell_ovpr" -> curNum("cell_ovp")?.let { ovp ->
                if (num >= ovp) {
                    return SafetyCheckResult.Blocked("Cell OVPR (${num}V) must be strictly below Cell OVP (${ovp}V).")
                }
            }
            "cell_uvp" -> {
                if (num < minUvp) {
                    return SafetyCheckResult.Blocked("Cell UVP (${num}V) is below $chemistry safe floor (${minUvp}V).")
                }
                curNum("cell_uvpr")?.let { uvpr ->
                    if (num >= uvpr) {
                        return SafetyCheckResult.Blocked("Cell UVP (${num}V) must be strictly below Cell UVPR (${uvpr}V).")
                    }
                }
                curNum("power_off_voltage")?.let { po ->
                    if (num <= po) {
                        return SafetyCheckResult.Blocked("Cell UVP (${num}V) must exceed Auto Power-Off (${po}V).")
                    }
                }
            }
            "cell_uvpr" -> curNum("cell_uvp")?.let { uvp ->
                if (num <= uvp) {
                    return SafetyCheckResult.Blocked("Cell UVPR (${num}V) must exceed Cell UVP (${uvp}V).")
                }
            }
            "power_off_voltage" -> curNum("cell_uvp")?.let { uvp ->
                if (num >= uvp) {
                    return SafetyCheckResult.Blocked("Auto Power-Off (${num}V) must be strictly below Cell UVP (${uvp}V).")
                }
            }
            "charge_otp" -> curNum("charge_otp_recovery")?.let { rec ->
                if (num <= rec) {
                    return SafetyCheckResult.Blocked("Charge OTP (${num}°C) must exceed Charge OTP Recovery (${rec}°C).")
                }
            }
            "charge_otp_recovery" -> curNum("charge_otp")?.let { otp ->
                if (num >= otp) {
                    return SafetyCheckResult.Blocked("Charge OTP Recovery (${num}°C) must be below Charge OTP (${otp}°C).")
                }
            }
            "discharge_otp" -> curNum("discharge_otp_recovery")?.let { rec ->
                if (num <= rec) {
                    return SafetyCheckResult.Blocked("Discharge OTP (${num}°C) must exceed Discharge OTP Recovery (${rec}°C).")
                }
            }
            "discharge_otp_recovery" -> curNum("discharge_otp")?.let { otp ->
                if (num >= otp) {
                    return SafetyCheckResult.Blocked("Discharge OTP Recovery (${num}°C) must be below Discharge OTP (${otp}°C).")
                }
            }
            "mosfet_otp" -> curNum("mosfet_otp_recovery")?.let { rec ->
                if (num <= rec) {
                    return SafetyCheckResult.Blocked("MOSFET OTP (${num}°C) must exceed MOSFET OTP Recovery (${rec}°C).")
                }
            }
            "mosfet_otp_recovery" -> curNum("mosfet_otp")?.let { otp ->
                if (num >= otp) {
                    return SafetyCheckResult.Blocked("MOSFET OTP Recovery (${num}°C) must be below MOSFET OTP (${otp}°C).")
                }
            }
            "charge_utp" -> curNum("charge_utp_recovery")?.let { rec ->
                if (num >= rec) {
                    return SafetyCheckResult.Blocked("Charge UTP (${num}°C) must be below Charge UTP Recovery (${rec}°C).")
                }
            }
            "charge_utp_recovery" -> curNum("charge_utp")?.let { utp ->
                if (num <= utp) {
                    return SafetyCheckResult.Blocked("Charge UTP Recovery (${num}°C) must exceed Charge UTP (${utp}°C).")
                }
            }
        }

        if (spec.id == "charge_utp" && num < 0.0 && chemistry == Chemistry.LFP) {
            return SafetyCheckResult.Warning("Charging LFP below 0°C (${num}°C) causes permanent lithium plating.")
        }
        if (spec.id == "cell_count") {
            return SafetyCheckResult.Warning("Changing Series Cell Count to ${num.toInt()}S alters pack protection scaling. Verify balance wiring.")
        }
        if (spec.criticalSafety) {
            return SafetyCheckResult.Warning("${spec.name} is a critical safety parameter; physical BMS read-back will be verified.")
        }
        return SafetyCheckResult.Valid
    }
}

