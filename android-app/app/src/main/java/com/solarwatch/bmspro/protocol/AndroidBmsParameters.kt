package com.solarwatch.bmspro.protocol

import com.solarwatch.bmspro.safety.Chemistry
import kotlin.math.roundToInt

enum class AndroidConfigCategory(val label: String) {
    BATTERY("Battery"),
    BALANCING("Balancing"),
    VOLTAGE("Voltage"),
    CURRENT("Current"),
    TEMPERATURE("Temp"),
    SLEEP_HW("Sleep & HW"),
    COMMS("Comms"),
    CALIBRATION("Calibration")
}

enum class AndroidParamDataType {
    NUMBER,
    BOOLEAN,
    ENUM,
    STRING
}

data class AndroidBmsParamSpec(
    val id: String,
    val category: AndroidConfigCategory,
    val name: String,
    val description: String,
    val unit: String,
    val dataType: AndroidParamDataType,
    val enumOptions: List<String> = emptyList(),
    val register32s: Int? = null,
    val register24s: Int? = register32s,
    val dataLength: Int = 4,
    val verifySource: String = "settings",
    val scaleFactor: Double = 1.0,
    val minAllowed: Double = 0.0,
    val maxAllowed: Double = 0.0,
    val step: Double = 1.0,
    val readOnly: Boolean = false,
    val criticalSafety: Boolean = false
) {
    fun resolveRegister(version: JkProtocolVersion): Int? = when {
        id == "battery_chemistry" -> if (version == JkProtocolVersion.JK02_24S) null else Jk02Protocol.CMD_PRESET_LFP
        version == JkProtocolVersion.JK02_24S -> register24s
        else -> register32s
    }

    fun isSupported(version: JkProtocolVersion): Boolean =
        readOnly || resolveRegister(version) != null
}

object AndroidBmsParameterCatalog {
    val ALL_PARAMS: List<AndroidBmsParamSpec> = listOf(
        // Battery
        AndroidBmsParamSpec(
            id = "battery_chemistry",
            category = AndroidConfigCategory.BATTERY,
            name = "Battery Chemistry Preset",
            description = "Loads JK02 preset (0x69 LFP, 0x68 Li-Ion/NCM, 0x6A LTO, 32S).",
            unit = "Preset",
            dataType = AndroidParamDataType.ENUM,
            enumOptions = listOf("LFP", "NCM", "LTO"),
            register32s = Jk02Protocol.CMD_PRESET_LFP,
            register24s = null,
            dataLength = 0,
            verifySource = "settings",
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "cell_count",
            category = AndroidConfigCategory.BATTERY,
            name = "Series Cell Count",
            description = "Configured series cells monitored by BMS (1–32S).",
            unit = "S",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x1C,
            register24s = 0x1C,
            dataLength = 4,
            scaleFactor = 1.0,
            minAllowed = 1.0,
            maxAllowed = 32.0,
            step = 1.0,
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "battery_capacity",
            category = AndroidConfigCategory.BATTERY,
            name = "Nominal Pack Capacity",
            description = "Design amp-hour capacity for Coulomb counting & SOC.",
            unit = "Ah",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x20,
            register24s = 0x20,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 5.0,
            maxAllowed = 2000.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "device_address",
            category = AndroidConfigCategory.BATTERY,
            name = "RS485 Device Address",
            description = "Hardware address reported in 0x01 settings frame.",
            unit = "Addr",
            dataType = AndroidParamDataType.NUMBER,
            register32s = null,
            register24s = null,
            readOnly = true
        ),
        AndroidBmsParamSpec(
            id = "battery_id",
            category = AndroidConfigCategory.BATTERY,
            name = "Battery Serial Identifier",
            description = "Hardware serial identifier from 0x03 device info.",
            unit = "ID",
            dataType = AndroidParamDataType.STRING,
            register32s = null,
            register24s = null,
            readOnly = true
        ),

        // Balancing
        AndroidBmsParamSpec(
            id = "balancer_enabled",
            category = AndroidConfigCategory.BALANCING,
            name = "Active Balancer Switch",
            description = "Master enable/disable for active cell balancing (Reg 0x1F).",
            unit = "State",
            dataType = AndroidParamDataType.BOOLEAN,
            register32s = 0x1F,
            register24s = 0x1F,
            dataLength = 4
        ),
        AndroidBmsParamSpec(
            id = "balance_trigger_diff",
            category = AndroidConfigCategory.BALANCING,
            name = "Balance Trigger Delta",
            description = "Minimum cell voltage spread to start balancing (Reg 0x06).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x06,
            register24s = 0x06,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 0.003,
            maxAllowed = 1.0,
            step = 0.001
        ),
        AndroidBmsParamSpec(
            id = "balance_start_voltage",
            category = AndroidConfigCategory.BALANCING,
            name = "Start Balance Voltage",
            description = "Minimum cell voltage permitting active balancing (0x22 32S / 0x26 24S).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x22,
            register24s = 0x26,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.2,
            maxAllowed = 4.3,
            step = 0.01
        ),
        AndroidBmsParamSpec(
            id = "max_balance_current",
            category = AndroidConfigCategory.BALANCING,
            name = "Max Balance Current",
            description = "Peak active transfer current between cells (Reg 0x13).",
            unit = "A",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x13,
            register24s = 0x13,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 0.1,
            maxAllowed = 10.0,
            step = 0.1
        ),

        // Voltage Protection
        AndroidBmsParamSpec(
            id = "cell_ovp",
            category = AndroidConfigCategory.VOLTAGE,
            name = "Cell Overvoltage (OVP)",
            description = "Charge MOSFET cutoff threshold (Reg 0x04).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x04,
            register24s = 0x04,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.2,
            maxAllowed = 4.35,
            step = 0.005,
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "cell_ovpr",
            category = AndroidConfigCategory.VOLTAGE,
            name = "Cell OVP Recovery (OVPR)",
            description = "Charge MOSFET re-enable threshold (Reg 0x05).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x05,
            register24s = 0x05,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.2,
            maxAllowed = 4.3,
            step = 0.005,
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "cell_rcv",
            category = AndroidConfigCategory.VOLTAGE,
            name = "Requested Charge Voltage (RCV)",
            description = "Target absorption per-cell voltage for charger/inverter (Reg 0x09, 32S).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x09,
            register24s = null,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.2,
            maxAllowed = 4.25,
            step = 0.005
        ),
        AndroidBmsParamSpec(
            id = "cell_rfv",
            category = AndroidConfigCategory.VOLTAGE,
            name = "Requested Float Voltage (RFV)",
            description = "Target float per-cell voltage for charger/inverter (Reg 0x0A, 32S).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x0A,
            register24s = null,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.2,
            maxAllowed = 4.25,
            step = 0.005
        ),
        AndroidBmsParamSpec(
            id = "soc_100_voltage",
            category = AndroidConfigCategory.VOLTAGE,
            name = "SOC 100% Calibration Voltage",
            description = "Cell threshold resetting SOC to 100% (Reg 0x07, 32S).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x07,
            register24s = null,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.2,
            maxAllowed = 4.25,
            step = 0.005
        ),
        AndroidBmsParamSpec(
            id = "cell_uvpr",
            category = AndroidConfigCategory.VOLTAGE,
            name = "Cell UVP Recovery (UVPR)",
            description = "Discharge MOSFET re-enable voltage (Reg 0x03).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x03,
            register24s = 0x03,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.2,
            maxAllowed = 4.0,
            step = 0.01,
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "cell_uvp",
            category = AndroidConfigCategory.VOLTAGE,
            name = "Cell Undervoltage (UVP)",
            description = "Discharge MOSFET cutoff threshold (Reg 0x02).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x02,
            register24s = 0x02,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.2,
            maxAllowed = 3.8,
            step = 0.01,
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "soc_0_voltage",
            category = AndroidConfigCategory.VOLTAGE,
            name = "SOC 0% Calibration Voltage",
            description = "Cell threshold defining empty state for SOC (Reg 0x08, 32S).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x08,
            register24s = null,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.2,
            maxAllowed = 3.65,
            step = 0.01
        ),
        AndroidBmsParamSpec(
            id = "power_off_voltage",
            category = AndroidConfigCategory.VOLTAGE,
            name = "Auto Power-Off Voltage",
            description = "Cell voltage below which BMS powers down completely (Reg 0x0B).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x0B,
            register24s = 0x0B,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.2,
            maxAllowed = 3.5,
            step = 0.01,
            criticalSafety = true
        ),

        // Current Protection
        AndroidBmsParamSpec(
            id = "cont_charge_current",
            category = AndroidConfigCategory.CURRENT,
            name = "Continuous Charge Limit",
            description = "Charge overcurrent trip threshold (Reg 0x0C).",
            unit = "A",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x0C,
            register24s = 0x0C,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.0,
            maxAllowed = 400.0,
            step = 1.0,
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "charge_ocp_delay",
            category = AndroidConfigCategory.CURRENT,
            name = "Charge OCP Delay",
            description = "Delay before charge overcurrent disconnects MOSFET (Reg 0x0D).",
            unit = "s",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x0D,
            register24s = 0x0D,
            dataLength = 4,
            scaleFactor = 1.0,
            minAllowed = 1.0,
            maxAllowed = 300.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "charge_ocp_recovery",
            category = AndroidConfigCategory.CURRENT,
            name = "Charge OCP Recovery",
            description = "Cooldown before charge MOSFET recovery (Reg 0x0E).",
            unit = "s",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x0E,
            register24s = 0x0E,
            dataLength = 4,
            scaleFactor = 1.0,
            minAllowed = 5.0,
            maxAllowed = 600.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "cont_discharge_current",
            category = AndroidConfigCategory.CURRENT,
            name = "Continuous Discharge Limit",
            description = "Discharge overcurrent trip threshold (Reg 0x0F).",
            unit = "A",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x0F,
            register24s = 0x0F,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 1.0,
            maxAllowed = 400.0,
            step = 1.0,
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "discharge_ocp_delay",
            category = AndroidConfigCategory.CURRENT,
            name = "Discharge OCP Delay",
            description = "Delay before discharge overcurrent disconnects MOSFET (Reg 0x10).",
            unit = "s",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x10,
            register24s = 0x10,
            dataLength = 4,
            scaleFactor = 1.0,
            minAllowed = 1.0,
            maxAllowed = 300.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "discharge_ocp_recovery",
            category = AndroidConfigCategory.CURRENT,
            name = "Discharge OCP Recovery",
            description = "Cooldown before discharge MOSFET recovery (Reg 0x11).",
            unit = "s",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x11,
            register24s = 0x11,
            dataLength = 4,
            scaleFactor = 1.0,
            minAllowed = 5.0,
            maxAllowed = 600.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "scp_recovery_time",
            category = AndroidConfigCategory.CURRENT,
            name = "Short-Circuit Recovery",
            description = "Cooldown before short-circuit lockout releases (Reg 0x12).",
            unit = "s",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x12,
            register24s = 0x12,
            dataLength = 4,
            scaleFactor = 1.0,
            minAllowed = 5.0,
            maxAllowed = 600.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "scp_delay",
            category = AndroidConfigCategory.CURRENT,
            name = "Short-Circuit Delay",
            description = "Hardware short-circuit trip latency (0x21 32S / 0x25 24S).",
            unit = "us",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x21,
            register24s = 0x25,
            dataLength = 4,
            scaleFactor = 1.0,
            minAllowed = 10.0,
            maxAllowed = 2000.0,
            step = 10.0,
            criticalSafety = true
        ),

        // Temperature Protection
        AndroidBmsParamSpec(
            id = "charge_otp",
            category = AndroidConfigCategory.TEMPERATURE,
            name = "Charge Over-Temp (OTP)",
            description = "Stop charging above probe temp (Reg 0x14).",
            unit = "°C",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x14,
            register24s = 0x14,
            dataLength = 4,
            scaleFactor = 10.0,
            minAllowed = 30.0,
            maxAllowed = 85.0,
            step = 1.0,
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "charge_otp_recovery",
            category = AndroidConfigCategory.TEMPERATURE,
            name = "Charge OTP Recovery",
            description = "Resume charging below this temp (Reg 0x15).",
            unit = "°C",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x15,
            register24s = 0x15,
            dataLength = 4,
            scaleFactor = 10.0,
            minAllowed = 20.0,
            maxAllowed = 75.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "charge_utp",
            category = AndroidConfigCategory.TEMPERATURE,
            name = "Charge Under-Temp (UTP)",
            description = "Block charging below freezing (Reg 0x18).",
            unit = "°C",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x18,
            register24s = 0x18,
            dataLength = 4,
            scaleFactor = 10.0,
            minAllowed = -30.0,
            maxAllowed = 25.0,
            step = 1.0,
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "charge_utp_recovery",
            category = AndroidConfigCategory.TEMPERATURE,
            name = "Charge UTP Recovery",
            description = "Resume charging above this temp (Reg 0x19).",
            unit = "°C",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x19,
            register24s = 0x19,
            dataLength = 4,
            scaleFactor = 10.0,
            minAllowed = -20.0,
            maxAllowed = 30.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "discharge_otp",
            category = AndroidConfigCategory.TEMPERATURE,
            name = "Discharge Over-Temp",
            description = "Disconnect discharge above temp (Reg 0x16).",
            unit = "°C",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x16,
            register24s = 0x16,
            dataLength = 4,
            scaleFactor = 10.0,
            minAllowed = 35.0,
            maxAllowed = 90.0,
            step = 1.0,
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "discharge_otp_recovery",
            category = AndroidConfigCategory.TEMPERATURE,
            name = "Discharge OTP Recovery",
            description = "Re-enable discharge below temp (Reg 0x17).",
            unit = "°C",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x17,
            register24s = 0x17,
            dataLength = 4,
            scaleFactor = 10.0,
            minAllowed = 25.0,
            maxAllowed = 80.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "discharge_utp",
            category = AndroidConfigCategory.TEMPERATURE,
            name = "Discharge Under-Temp (UTP)",
            description = "Disconnect discharge below temp (Reg 0x3A, 1B signed int8, 32S).",
            unit = "°C",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x3A,
            register24s = null,
            dataLength = 1,
            scaleFactor = 1.0,
            minAllowed = -40.0,
            maxAllowed = 20.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "discharge_utp_recovery",
            category = AndroidConfigCategory.TEMPERATURE,
            name = "Discharge UTP Recovery",
            description = "Re-enable discharge above temp (Reg 0x3B, 1B signed int8, 32S).",
            unit = "°C",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x3B,
            register24s = null,
            dataLength = 1,
            scaleFactor = 1.0,
            minAllowed = -35.0,
            maxAllowed = 25.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "mosfet_otp",
            category = AndroidConfigCategory.TEMPERATURE,
            name = "MOSFET Over-Temp Limit",
            description = "Thermal cutoff for power MOSFET stage (Reg 0x1A).",
            unit = "°C",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x1A,
            register24s = 0x1A,
            dataLength = 4,
            scaleFactor = 10.0,
            minAllowed = 60.0,
            maxAllowed = 110.0,
            step = 1.0,
            criticalSafety = true
        ),
        AndroidBmsParamSpec(
            id = "mosfet_otp_recovery",
            category = AndroidConfigCategory.TEMPERATURE,
            name = "MOSFET OTP Recovery",
            description = "Recovery threshold after MOSFET thermal trip (Reg 0x1B).",
            unit = "°C",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x1B,
            register24s = 0x1B,
            dataLength = 4,
            scaleFactor = 10.0,
            minAllowed = 40.0,
            maxAllowed = 95.0,
            step = 1.0
        ),

        // Sleep & Hardware
        AndroidBmsParamSpec(
            id = "smart_sleep_enabled",
            category = AndroidConfigCategory.SLEEP_HW,
            name = "Smart Sleep Mode",
            description = "Enter ultra-low-power standby when idle (Reg 0x2D, 32S).",
            unit = "State",
            dataType = AndroidParamDataType.BOOLEAN,
            register32s = 0x2D,
            register24s = null,
            dataLength = 4
        ),
        AndroidBmsParamSpec(
            id = "smart_sleep_voltage",
            category = AndroidConfigCategory.SLEEP_HW,
            name = "Smart Sleep Cell Voltage",
            description = "Cell threshold enabling smart sleep timer (Reg 0x01, 32S).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x01,
            register24s = null,
            dataLength = 4,
            scaleFactor = 1000.0,
            minAllowed = 0.003,
            maxAllowed = 3.65,
            step = 0.01
        ),
        AndroidBmsParamSpec(
            id = "smart_sleep_hours",
            category = AndroidConfigCategory.SLEEP_HW,
            name = "Smart Sleep Idle Delay",
            description = "Hours before entering sleep (Reg 0x39, 1-byte, 32S).",
            unit = "h",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x39,
            register24s = null,
            dataLength = 1,
            scaleFactor = 1.0,
            minAllowed = 1.0,
            maxAllowed = 255.0,
            step = 1.0
        ),
        AndroidBmsParamSpec(
            id = "lcd_always_on",
            category = AndroidConfigCategory.SLEEP_HW,
            name = "External LCD Always On",
            description = "Keep optional external UART LCD illuminated (Reg 0x2B, 32S).",
            unit = "State",
            dataType = AndroidParamDataType.BOOLEAN,
            register32s = 0x2B,
            register24s = null,
            dataLength = 4
        ),
        AndroidBmsParamSpec(
            id = "heating_enabled",
            category = AndroidConfigCategory.SLEEP_HW,
            name = "Battery Heater Control",
            description = "Enable low-temperature heating pad control (Reg 0x27, 32S).",
            unit = "State",
            dataType = AndroidParamDataType.BOOLEAN,
            register32s = 0x27,
            register24s = null,
            dataLength = 4
        ),
        AndroidBmsParamSpec(
            id = "disable_pcl_module",
            category = AndroidConfigCategory.SLEEP_HW,
            name = "Disable Parallel Current Limiter",
            description = "Disable onboard parallel current-limiting stage (Reg 0x2E, 32S).",
            unit = "State",
            dataType = AndroidParamDataType.BOOLEAN,
            register32s = 0x2E,
            register24s = null,
            dataLength = 4
        ),
        AndroidBmsParamSpec(
            id = "intermittent_alarm",
            category = AndroidConfigCategory.SLEEP_HW,
            name = "Dry Alarm Intermittent Mode",
            description = "Pulse dry-contact alarm intermittently (Reg 0x32, 32S).",
            unit = "State",
            dataType = AndroidParamDataType.BOOLEAN,
            register32s = 0x32,
            register24s = null,
            dataLength = 4
        ),

        // Comms
        AndroidBmsParamSpec(
            id = "uart1_protocol",
            category = AndroidConfigCategory.COMMS,
            name = "UART1 Protocol Number",
            description = "RS485/UART protocol format (Reg 0xA5, 2-byte, 32S).",
            unit = "Protocol",
            dataType = AndroidParamDataType.ENUM,
            enumOptions = Jk02Protocol.UART_PROTOCOL_OPTIONS,
            register32s = 0xA5,
            register24s = null,
            dataLength = 2,
            verifySource = "device_info"
        ),
        AndroidBmsParamSpec(
            id = "can_bus_protocol",
            category = AndroidConfigCategory.COMMS,
            name = "CAN Bus Inverter Protocol",
            description = "CAN inverter protocol (Reg 0xA6, 2-byte, PB/v14+ 32S).",
            unit = "Protocol",
            dataType = AndroidParamDataType.ENUM,
            enumOptions = Jk02Protocol.CAN_PROTOCOL_OPTIONS,
            register32s = 0xA6,
            register24s = null,
            dataLength = 2,
            verifySource = "device_info"
        ),

        // Calibration (ACK Only — no read-back register exists on JK02)
        AndroidBmsParamSpec(
            id = "voltage_calibration",
            category = AndroidConfigCategory.CALIBRATION,
            name = "Pack Voltage Calibration",
            description = "Reference total pack voltage from precision multimeter (0x64 32S / 0x21 24S; ACK only).",
            unit = "V",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x64,
            register24s = 0x21,
            dataLength = 4,
            verifySource = "ack_only",
            scaleFactor = 1000.0,
            minAllowed = 10.0,
            maxAllowed = 120.0,
            step = 0.01
        ),
        AndroidBmsParamSpec(
            id = "current_calibration",
            category = AndroidConfigCategory.CALIBRATION,
            name = "Shunt Current Calibration",
            description = "Reference clamp-meter pack current (0x67 32S / 0x24 24S; ACK only).",
            unit = "A",
            dataType = AndroidParamDataType.NUMBER,
            register32s = 0x67,
            register24s = 0x24,
            dataLength = 4,
            verifySource = "ack_only",
            scaleFactor = 1000.0,
            minAllowed = -300.0,
            maxAllowed = 300.0,
            step = 0.1
        )
    )

    fun readChemistry(
        telemetry: JkTelemetryFrame?,
        settings: JkSettingsFrame?
    ): Chemistry = when (telemetry?.batteryTypeCode) {
        1 -> Chemistry.NCM
        2 -> Chemistry.LTO
        0 -> Chemistry.LFP
        else -> when {
            settings != null && settings.cellOvpV <= 2.95 -> Chemistry.LTO
            settings != null && settings.cellOvpV >= 4.00 -> Chemistry.NCM
            else -> Chemistry.LFP
        }
    }

    fun readCurrentValues(
        telemetry: JkTelemetryFrame?,
        settings: JkSettingsFrame?,
        deviceInfo: JkDeviceInfoFrame?
    ): Map<String, String> {
        val map = mutableMapOf<String, String>()
        if (settings != null) {
            val is24s = settings.protocolVersion == JkProtocolVersion.JK02_24S
            map["battery_chemistry"] = readChemistry(telemetry, settings).name
            map["cell_count"] = settings.cellCount.toString()
            map["battery_capacity"] = formatNumber(settings.nominalCapacityAh)
            settings.deviceAddress?.let { map["device_address"] = it.toString() }
            map["balancer_enabled"] = settings.balancerSwitchOn.toString()
            map["balance_trigger_diff"] = formatNumber(settings.balanceTriggerVoltageV)
            map["balance_start_voltage"] = formatNumber(settings.balanceStartVoltageV)
            map["max_balance_current"] = formatNumber(settings.maxBalanceCurrentA)
            map["cell_ovp"] = formatNumber(settings.cellOvpV)
            map["cell_ovpr"] = formatNumber(settings.cellOvprV)
            if (!is24s) {
                map["cell_rcv"] = formatNumber(settings.cellRequestChargeVoltageV)
                map["cell_rfv"] = formatNumber(settings.cellRequestFloatVoltageV)
                map["soc_100_voltage"] = formatNumber(settings.soc100VoltageV)
                map["soc_0_voltage"] = formatNumber(settings.soc0VoltageV)
                map["smart_sleep_voltage"] = formatNumber(settings.smartSleepVoltageV)
            }
            map["cell_uvpr"] = formatNumber(settings.cellUvprV)
            map["cell_uvp"] = formatNumber(settings.cellUvpV)
            map["power_off_voltage"] = formatNumber(settings.powerOffVoltageV)
            map["cont_charge_current"] = formatNumber(settings.maxChargeCurrentA)
            map["charge_ocp_delay"] = settings.chargeOcpDelayS.toString()
            map["charge_ocp_recovery"] = settings.chargeOcpRecoveryTimeS.toString()
            map["cont_discharge_current"] = formatNumber(settings.maxDischargeCurrentA)
            map["discharge_ocp_delay"] = settings.dischargeOcpDelayS.toString()
            map["discharge_ocp_recovery"] = settings.dischargeOcpRecoveryTimeS.toString()
            map["scp_recovery_time"] = settings.scpRecoveryTimeS.toString()
            map["scp_delay"] = settings.scpDelayUs.toString()
            map["charge_otp"] = formatNumber(settings.chargeOtpC)
            map["charge_otp_recovery"] = formatNumber(settings.chargeOtpRecoveryC)
            map["charge_utp"] = formatNumber(settings.chargeUtpC)
            map["charge_utp_recovery"] = formatNumber(settings.chargeUtpRecoveryC)
            map["discharge_otp"] = formatNumber(settings.dischargeOtpC)
            map["discharge_otp_recovery"] = formatNumber(settings.dischargeOtpRecoveryC)
            settings.dischargeUtpC?.let { map["discharge_utp"] = it.toString() }
            settings.dischargeUtpRecoveryC?.let { map["discharge_utp_recovery"] = it.toString() }
            map["mosfet_otp"] = formatNumber(settings.mosfetOtpC)
            map["mosfet_otp_recovery"] = formatNumber(settings.mosfetOtpRecoveryC)
            settings.smartSleepEnabled?.let { map["smart_sleep_enabled"] = it.toString() }
            settings.smartSleepDelayH?.let { map["smart_sleep_hours"] = it.toString() }
            settings.displayAlwaysOn?.let { map["lcd_always_on"] = it.toString() }
            settings.heatingEnabled?.let { map["heating_enabled"] = it.toString() }
            settings.disablePclModule?.let { map["disable_pcl_module"] = it.toString() }
            settings.dryAlarmIntermittent?.let { map["intermittent_alarm"] = it.toString() }
        }
        if (deviceInfo != null) {
            if (deviceInfo.serialNumber.isNotBlank()) map["battery_id"] = deviceInfo.serialNumber
            if (deviceInfo.uart1Protocol.isNotBlank()) map["uart1_protocol"] = deviceInfo.uart1Protocol
            deviceInfo.canProtocol?.let { if (it.isNotBlank()) map["can_bus_protocol"] = it }
        }
        return map
    }

    fun encodeParameterCommand(
        spec: AndroidBmsParamSpec,
        rawValue: String,
        version: JkProtocolVersion
    ): Triple<Int, Int, Int>? {
        if (spec.readOnly) return null
        if (spec.id == "battery_chemistry") {
            if (version == JkProtocolVersion.JK02_24S) return null
            val cmd = when (rawValue.trim().uppercase()) {
                "NCM" -> Jk02Protocol.CMD_PRESET_LIION
                "LTO" -> Jk02Protocol.CMD_PRESET_LTO
                else -> Jk02Protocol.CMD_PRESET_LFP
            }
            return Triple(cmd, 0, 0)
        }
        val reg = spec.resolveRegister(version) ?: return null
        val encoded: Int = when (spec.dataType) {
            AndroidParamDataType.BOOLEAN -> when (rawValue.trim().lowercase()) {
                "true", "on", "1" -> 1
                "false", "off", "0" -> 0
                else -> return null
            }
            AndroidParamDataType.ENUM -> {
                val idx = spec.enumOptions.indexOfFirst { it.equals(rawValue.trim(), ignoreCase = true) }
                if (idx >= 0) idx else return null
            }
            AndroidParamDataType.NUMBER -> {
                val num = rawValue.trim().toDoubleOrNull() ?: return null
                (num * spec.scaleFactor).roundToInt()
            }
            AndroidParamDataType.STRING -> return null
        }
        return Triple(reg, spec.dataLength, encoded)
    }

    private fun formatNumber(v: Double): String {
        val rounded = (v * 1000.0).roundToInt() / 1000.0
        return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
    }
}
