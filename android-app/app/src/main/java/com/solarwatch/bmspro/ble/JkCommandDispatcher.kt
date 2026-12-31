package com.solarwatch.bmspro.ble

import com.solarwatch.bmspro.protocol.Jk02Protocol
import com.solarwatch.bmspro.protocol.JkProtocolVersion
import com.solarwatch.bmspro.sync.BmsCommandExecutionResult
import com.solarwatch.bmspro.sync.BmsCommandExecutor

private data class RegisterWriteSpec(
    val register: Int,
    val dataLength: Int = 4,
    val scaleFactor: Double = 1.0,
    val verifySource: String = "settings"
)

/**
 * Translates validated parameter commands into JK02 register writes on the active manual BLE link.
 *
 * Strictly manual BLE guarantees:
 * - ZERO Firebase imports.
 * - ZERO network-state checks.
 * - Rejects ble_scan / ble_connect / ble_disconnect commands unconditionally.
 * - Never opens, closes, scans, or reconnects BluetoothGatt.
 */
class JkCommandDispatcher(
    private val bleManager: BleConnectionManager
) : BmsCommandExecutor {

    override suspend fun executeRegisterCommand(
        paramId: String,
        requestedValue: String
    ): BmsCommandExecutionResult {
        if (paramId == "ble_scan" || paramId == "ble_connect" || paramId == "ble_disconnect") {
            return BmsCommandExecutionResult(
                ok = false,
                status = "rejected",
                errorMessage = "Remote BLE control ($paramId) is disabled. Use manual SCAN/CONNECT/DISCONNECT buttons on the Android app."
            )
        }

        if (paramId == "emergency_cutoff") {
            val rChg = bleManager.writeRegisterAndVerify(0x1D, 4, 0, "charge_mosfet", "settings", "false")
            val rDsg = bleManager.writeRegisterAndVerify(0x1E, 4, 0, "discharge_mosfet", "settings", "false")
            val bothVerified = rChg.ok && rChg.status == "verified_readback" &&
                rDsg.ok && rDsg.status == "verified_readback"
            val finalStatus = if (bothVerified) "verified_readback" else if (rChg.ok) rDsg.status else rChg.status
            return BmsCommandExecutionResult(
                ok = bothVerified,
                status = finalStatus,
                readbackValue = if (bothVerified) "CHG:false DSG:false" else null,
                errorMessage = if (bothVerified) null else "Emergency cutoff incomplete: CHG=${rChg.status}, DSG=${rDsg.status}",
                updatedSettings = rDsg.settings ?: rChg.settings,
                updatedDeviceInfo = rDsg.deviceInfo ?: rChg.deviceInfo
            )
        }

        val activeVersion = bleManager.activeProtocolVersion()
        val spec = resolveRegisterSpec(paramId, requestedValue, activeVersion)
            ?: return BmsCommandExecutionResult(
                ok = false,
                status = "rejected",
                errorMessage = "Unsupported register: $paramId ($activeVersion)"
            )

        val encodedInt = parseScaledCommandValue(paramId, requestedValue, spec)
            ?: return BmsCommandExecutionResult(
                ok = false,
                status = "rejected",
                errorMessage = "Invalid value for $paramId: $requestedValue"
            )

        val result = bleManager.writeRegisterAndVerify(
            register = spec.register,
            dataLength = spec.dataLength,
            valueInt32 = encodedInt,
            label = paramId,
            verifySource = spec.verifySource,
            expectedRawValue = requestedValue
        )
        val verified = result.ok && result.status == "verified_readback" && !result.readbackValue.isNullOrBlank()
        return BmsCommandExecutionResult(
            ok = verified,
            status = result.status,
            readbackValue = if (verified) result.readbackValue else null,
            errorMessage = if (verified) null else result.message,
            updatedSettings = result.settings,
            updatedDeviceInfo = result.deviceInfo
        )
    }

    private fun resolveRegisterSpec(
        paramId: String,
        requestedValue: String,
        version: JkProtocolVersion
    ): RegisterWriteSpec? {
        val is24s = version == JkProtocolVersion.JK02_24S
        return when (paramId) {
            "charge_mosfet" -> RegisterWriteSpec(0x1D, 4, 1.0, "settings")
            "discharge_mosfet" -> RegisterWriteSpec(0x1E, 4, 1.0, "settings")
            "balancer_enabled" -> RegisterWriteSpec(0x1F, 4, 1.0, "settings")
            "power_off_bms" -> RegisterWriteSpec(Jk02Protocol.CMD_SHUTDOWN, 0, 1.0, "ack_only")
            "restart_bms" -> RegisterWriteSpec(Jk02Protocol.CMD_RESTART, 0, 1.0, "ack_only")
            "battery_chemistry" -> if (is24s) null else when (requestedValue.uppercase()) {
                "NCM" -> RegisterWriteSpec(Jk02Protocol.CMD_PRESET_LIION, 0, 1.0, "settings")
                "LTO" -> RegisterWriteSpec(Jk02Protocol.CMD_PRESET_LTO, 0, 1.0, "settings")
                else -> RegisterWriteSpec(Jk02Protocol.CMD_PRESET_LFP, 0, 1.0, "settings")
            }
            "cell_count" -> RegisterWriteSpec(0x1C, 4, 1.0, "settings")
            "battery_capacity" -> RegisterWriteSpec(0x20, 4, 1000.0, "settings")
            "balance_trigger_diff" -> RegisterWriteSpec(0x06, 4, 1000.0, "settings")
            "balance_start_voltage" -> RegisterWriteSpec(if (is24s) 0x26 else 0x22, 4, 1000.0, "settings")
            "max_balance_current" -> RegisterWriteSpec(0x13, 4, 1000.0, "settings")
            "smart_sleep_voltage" -> if (is24s) null else RegisterWriteSpec(0x01, 4, 1000.0, "settings")
            "cell_uvp" -> RegisterWriteSpec(0x02, 4, 1000.0, "settings")
            "cell_uvpr" -> RegisterWriteSpec(0x03, 4, 1000.0, "settings")
            "cell_ovp" -> RegisterWriteSpec(0x04, 4, 1000.0, "settings")
            "cell_ovpr" -> RegisterWriteSpec(0x05, 4, 1000.0, "settings")
            "soc_100_voltage" -> if (is24s) null else RegisterWriteSpec(0x07, 4, 1000.0, "settings")
            "soc_0_voltage" -> if (is24s) null else RegisterWriteSpec(0x08, 4, 1000.0, "settings")
            "cell_rcv" -> if (is24s) null else RegisterWriteSpec(0x09, 4, 1000.0, "settings")
            "cell_rfv" -> if (is24s) null else RegisterWriteSpec(0x0A, 4, 1000.0, "settings")
            "power_off_voltage" -> RegisterWriteSpec(0x0B, 4, 1000.0, "settings")
            "cont_charge_current" -> RegisterWriteSpec(0x0C, 4, 1000.0, "settings")
            "charge_ocp_delay" -> RegisterWriteSpec(0x0D, 4, 1.0, "settings")
            "charge_ocp_recovery" -> RegisterWriteSpec(0x0E, 4, 1.0, "settings")
            "cont_discharge_current" -> RegisterWriteSpec(0x0F, 4, 1000.0, "settings")
            "discharge_ocp_delay" -> RegisterWriteSpec(0x10, 4, 1.0, "settings")
            "discharge_ocp_recovery" -> RegisterWriteSpec(0x11, 4, 1.0, "settings")
            "scp_recovery_time" -> RegisterWriteSpec(0x12, 4, 1.0, "settings")
            "scp_delay" -> RegisterWriteSpec(if (is24s) 0x25 else 0x21, 4, 1.0, "settings")
            "charge_otp" -> RegisterWriteSpec(0x14, 4, 10.0, "settings")
            "charge_otp_recovery" -> RegisterWriteSpec(0x15, 4, 10.0, "settings")
            "discharge_otp" -> RegisterWriteSpec(0x16, 4, 10.0, "settings")
            "discharge_otp_recovery" -> RegisterWriteSpec(0x17, 4, 10.0, "settings")
            "charge_utp" -> RegisterWriteSpec(0x18, 4, 10.0, "settings")
            "charge_utp_recovery" -> RegisterWriteSpec(0x19, 4, 10.0, "settings")
            "mosfet_otp" -> RegisterWriteSpec(0x1A, 4, 10.0, "settings")
            "mosfet_otp_recovery" -> RegisterWriteSpec(0x1B, 4, 10.0, "settings")
            "discharge_utp" -> if (is24s) null else RegisterWriteSpec(0x3A, 1, 1.0, "settings")
            "discharge_utp_recovery" -> if (is24s) null else RegisterWriteSpec(0x3B, 1, 1.0, "settings")
            "heating_enabled" -> if (is24s) null else RegisterWriteSpec(0x27, 4, 1.0, "settings")
            "lcd_always_on" -> if (is24s) null else RegisterWriteSpec(0x2B, 4, 1.0, "settings")
            "smart_sleep_enabled" -> if (is24s) null else RegisterWriteSpec(0x2D, 4, 1.0, "settings")
            "disable_pcl_module" -> if (is24s) null else RegisterWriteSpec(0x2E, 4, 1.0, "settings")
            "intermittent_alarm" -> if (is24s) null else RegisterWriteSpec(0x32, 4, 1.0, "settings")
            "smart_sleep_hours" -> if (is24s) null else RegisterWriteSpec(0x39, 1, 1.0, "settings")
            "uart1_protocol" -> if (is24s) null else RegisterWriteSpec(0xA5, 2, 1.0, "device_info")
            "can_bus_protocol" -> if (is24s) null else RegisterWriteSpec(0xA6, 2, 1.0, "device_info")
            "voltage_calibration" -> RegisterWriteSpec(if (is24s) 0x21 else 0x64, 4, 1000.0, "ack_only")
            "current_calibration" -> RegisterWriteSpec(if (is24s) 0x24 else 0x67, 4, 1000.0, "ack_only")
            else -> if (paramId.startsWith("reg:0x", ignoreCase = true)) {
                paramId.substring(6).toIntOrNull(16)?.let { RegisterWriteSpec(it, 4, 1.0, "settings") }
            } else {
                null
            }
        }
    }

    private fun parseScaledCommandValue(paramId: String, raw: String, spec: RegisterWriteSpec): Int? {
        if (spec.dataLength == 0) return 0
        return when (raw.trim().lowercase()) {
            "true", "on" -> 1
            "false", "off" -> 0
            else -> {
                if (paramId == "uart1_protocol") {
                    val idx = Jk02Protocol.UART_PROTOCOL_OPTIONS.indexOf(raw)
                    if (idx >= 0) return idx
                }
                if (paramId == "can_bus_protocol") {
                    val idx = Jk02Protocol.CAN_PROTOCOL_OPTIONS.indexOf(raw)
                    if (idx >= 0) return idx
                }
                raw.toDoubleOrNull()?.let { kotlin.math.round(it * spec.scaleFactor).toInt() }
            }
        }
    }
}
