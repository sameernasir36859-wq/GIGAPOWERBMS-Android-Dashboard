package com.solarwatch.bmspro.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

object JkBleUuids {
    val SERVICE_FFE0: UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
    val CHAR_FFE1: UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
    val CHAR_FFE2: UUID = UUID.fromString("0000ffe2-0000-1000-8000-00805f9b34fb")
    val NORDIC_UART_SERVICE: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
    val NORDIC_UART_RX_WRITE: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
    val NORDIC_UART_TX_NOTIFY: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
    val CCCD_DESCRIPTOR: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
}

enum class JkProtocolVersion {
    JK02_32S,
    JK02_24S
}

data class JkCellReading(
    val cellNumber: Int,
    val voltageV: Double,
    val wireResistanceOhm: Double
)

data class JkAckFrame(
    val statusByte: Int,
    val accepted: Boolean,
    val rejected: Boolean,
    val rawFrame: ByteArray
)

sealed class JkParsedPacket {
    data class Frame(val data: ByteArray) : JkParsedPacket()
    data class Ack(val ack: JkAckFrame) : JkParsedPacket()
}

data class JkTelemetryFrame(
    val socPercent: Int,
    val sohPercent: Int,
    val packVoltageV: Double,
    val packCurrentA: Double,
    val packPowerW: Double,
    val remainingCapacityAh: Double,
    val nominalCapacityAh: Double,
    val cycleCount: Long?,
    val mosfetTempC: Double,
    val batteryTemp1C: Double,
    val batteryTemp2C: Double?,
    val balancingCurrentA: Double,
    val chargeMosfetOn: Boolean,
    val dischargeMosfetOn: Boolean,
    val balancerEnabled: Boolean,
    val alarmMask: Int,
    val cells: List<JkCellReading>,
    val cellAvgV: Double,
    val cellDiffMv: Int,
    val receivedAtMonoMs: Long = 0L,
    val receivedAtWallMs: Long = 0L,
    val decodeDurationMs: Double = 0.0,
    val sequenceNumber: Long = 0L,
    val balanceActionCode: Int = 0,
    val runtimeSeconds: Long = 0L,
    val batteryTypeCode: Int? = null,
    val chargerPlugged: Boolean? = null,
    val heatingActive: Boolean = false,
    val protocolVersion: JkProtocolVersion = JkProtocolVersion.JK02_32S,
    val batteryTemp3C: Double? = null,
    val batteryTemp4C: Double? = null,
    val batteryTemp5C: Double? = null,
    val activeErrorMessages: List<String> = emptyList()
)

data class JkDeviceInfoFrame(
    val vendorId: String,
    val hardwareVersion: String,
    val softwareVersion: String,
    val uptimeSeconds: Long,
    val deviceName: String,
    val serialNumber: String,
    val powerOnCount: Long = 0L,
    val manufacturingDate: String = "",
    val uart1ProtocolIndex: Int? = null,
    val uart1Protocol: String = "001 - JK BMS RS485 Modbus V1.0",
    val canProtocolIndex: Int? = null,
    val canProtocol: String? = null,
    val supportedCommandsMaskHex: String? = null,
    val inferredProtocolVersion: JkProtocolVersion = JkProtocolVersion.JK02_32S
)

data class JkSettingsFrame(
    val protocolVersion: JkProtocolVersion,
    val smartSleepVoltageV: Double,
    val cellUvpV: Double,
    val cellUvprV: Double,
    val cellOvpV: Double,
    val cellOvprV: Double,
    val balanceTriggerVoltageV: Double,
    val soc100VoltageV: Double,
    val soc0VoltageV: Double,
    val cellRequestChargeVoltageV: Double,
    val cellRequestFloatVoltageV: Double,
    val powerOffVoltageV: Double,
    val maxChargeCurrentA: Double,
    val chargeOcpDelayS: Long,
    val chargeOcpRecoveryTimeS: Long,
    val maxDischargeCurrentA: Double,
    val dischargeOcpDelayS: Long,
    val dischargeOcpRecoveryTimeS: Long,
    val scpRecoveryTimeS: Long,
    val maxBalanceCurrentA: Double,
    val chargeOtpC: Double,
    val chargeOtpRecoveryC: Double,
    val dischargeOtpC: Double,
    val dischargeOtpRecoveryC: Double,
    val chargeUtpC: Double,
    val chargeUtpRecoveryC: Double,
    val mosfetOtpC: Double,
    val mosfetOtpRecoveryC: Double,
    val cellCount: Int,
    val chargeSwitchOn: Boolean,
    val dischargeSwitchOn: Boolean,
    val balancerSwitchOn: Boolean,
    val nominalCapacityAh: Double,
    val scpDelayUs: Long,
    val balanceStartVoltageV: Double,
    val wireResistancesMOhm: List<Double>,
    val deviceAddress: Long? = null,
    val dischargePrechargeTimeS: Long? = null,
    val heatingEnabled: Boolean? = null,
    val disableTempSensors: Boolean? = null,
    val multiplexedPortMode: String? = null,
    val displayAlwaysOn: Boolean? = null,
    val smartSleepEnabled: Boolean? = null,
    val disablePclModule: Boolean? = null,
    val timedStoredData: Boolean? = null,
    val chargingFloatMode: Boolean? = null,
    val emergencyButtonTrigger: Boolean? = null,
    val dryAlarmIntermittent: Boolean? = null,
    val heatingStartTempC: Int? = null,
    val heatingStopTempC: Int? = null,
    val smartSleepDelayH: Int? = null,
    val dischargeUtpC: Int? = null,
    val dischargeUtpRecoveryC: Int? = null
)

object Jk02Protocol {
    const val FRAME_LENGTH = 300
    const val ACK_FRAME_LENGTH = 20

    // Real JK02 BLE Request Commands (0x96 retrieves 0x01 Settings + 0x02 Cell stream; 0x97 retrieves 0x03 Device Info)
    const val CMD_REQUEST_SETTINGS: Byte = 0x96.toByte()
    const val CMD_REQUEST_CELL_INFO: Byte = 0x96.toByte()
    const val CMD_REQUEST_DEVICE_INFO: Byte = 0x97.toByte()
    const val REG_ACK = 0xC8
    const val CMD_SHUTDOWN = 0x65
    const val CMD_RESTART = 0x66
    const val CMD_PRESET_LIION = 0x68
    const val CMD_PRESET_LFP = 0x69
    const val CMD_PRESET_LTO = 0x6A
    const val CMD_EMERGENCY_MODE = 0x6B
    const val CMD_TIME_SYNC = 0x6C
    const val CMD_SOC_CALIBRATION = 0x6E
    const val CMD_SOH_CALIBRATION = 0x6F
    const val CMD_FACTORY_RESET = 0x9D

    const val FRAME_TYPE_SETTINGS = 0x01
    const val FRAME_TYPE_CELL_INFO = 0x02
    const val FRAME_TYPE_DEVICE_INFO = 0x03

    const val ACK_STATUS_OK = 0x01
    const val ACK_STATUS_REJECTED = 0x00

    const val MAX_VALID_CYCLE_COUNT = 1_000_000L
    const val INVALID_CYCLE_SENTINEL = 0xFFFF_FFFFL

    fun parseValidatedCycleCount(rawUnsigned: Long): Long? =
        if (rawUnsigned in 0L..MAX_VALID_CYCLE_COUNT) rawUnsigned else null

    private val REQ_HEADER = byteArrayOf(0xAA.toByte(), 0x55, 0x90.toByte(), 0xEB.toByte())
    private val RESP_HEADER = byteArrayOf(0x55, 0xAA.toByte(), 0xEB.toByte(), 0x90.toByte())

    val UART_PROTOCOL_OPTIONS = listOf(
        "000 - 4G-GPS Remote Module V4.2",
        "001 - JK BMS RS485 Modbus V1.0",
        "002 - NIU U SERIES",
        "003 - China Tower Shared Cabinet V1.1",
        "004 - PACE RS485 Modbus V1.3",
        "005 - PYLON Low Voltage RS485 V3.5",
        "006 - Growatt BMS RS485 Rev2.01",
        "007 - Voltronic Inverter RS485 20200325",
        "008 - China Tower Shared Cabinet V2.0",
        "009 - WOW RS485 Modbus V1.3",
        "010 - JK BMS LCD Protocol V2.0",
        "011 - UART1 User Customization",
        "012 - UART2 User Customization",
        "013 - (9600) JK BMS RS485 Modbus V1.0",
        "014 - (9600) PYLON RS485 V3.5",
        "015 - JK BMS PBxx LCD Protocol V1.0",
        "016 - JK BMS LIN BUS V1.0",
        "017 - JK Active Balancer LCD V1.0",
        "018 - RS485 Protocol 18",
        "019 - RS485 Protocol 19",
        "020 - RS485 Protocol 20"
    )

    val CAN_PROTOCOL_OPTIONS = listOf(
        "000 - JK BMS CAN Protocol (250K) V2.0",
        "001 - Deye LV Hybrid Inverter CAN V1.0",
        "002 - PYLON Low-Voltage CAN V1.2",
        "003 - Growatt BMS CAN Rev 05",
        "004 - Victron CANbus BMS 20170717",
        "005 - MEGAREVO Hybrid BMS CAN V1.0",
        "006 - JK BMS CAN Protocol (500K) V2.0",
        "007 - INVT BMS CAN Bus V1.02",
        "008 - GoodWe LV BMS Protocol",
        "009 - FSS-ConnectingBat-TI V1.0",
        "010 - MUST PV1800F CAN V1.04.04",
        "011 - LuxpowerTek Battery CAN V01",
        "012 - CAN BUS User Customization 1",
        "013 - CAN BUS User Customization 2",
        "014 - JINLONG LV Inverter CAN V1.0",
        "015 - NMEA 2000 V1.300"
    )

    val ERROR_BITS = listOf(
        "Wire resistance", // bit 0
        "MOSFET overtemperature", // bit 1
        "Cell count mismatch", // bit 2
        "", // bit 3 (suppressed by BMS firmware)
        "Battery fully charged", // bit 4
        "Battery pack overvoltage", // bit 5
        "Charge overcurrent", // bit 6
        "Charge short circuit", // bit 7
        "Charge overtemperature", // bit 8
        "Charge undertemperature", // bit 9
        "Coprocessor communication error", // bit 10
        "Cell undervoltage", // bit 11
        "Battery pack undervoltage", // bit 12
        "Discharge overcurrent", // bit 13
        "Discharge short circuit", // bit 14
        "Discharge overtemperature", // bit 15
        "Charging MOSFET abnormal", // bit 16
        "Discharging MOSFET abnormal", // bit 17
        "GPS disconnected", // bit 18
        "Modify password in time", // bit 19
        "Discharge on failed", // bit 20
        "Battery overtemperature", // bit 21
        "Temperature sensor anomaly", // bit 22
        "PL module anomaly", // bit 23
        "SCP release failed", // bit 24
        "Discharge OCP II", // bit 25
        "Discharge OCP III", // bit 26
        "Discharge undertemperature alarm", // bit 27
        "GPS remote lock" // bit 28
    )

    fun inferProtocolVersion(softwareVersion: String): JkProtocolVersion {
        val major = Regex("(\\d+)").find(softwareVersion.trim())
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
        return if (major != null && major in 1..10) {
            JkProtocolVersion.JK02_24S
        } else {
            JkProtocolVersion.JK02_32S
        }
    }

    /**
     * Disambiguates JK02_32S vs JK02_24S from a raw 0x02 frame when 0x03 Device Info has not yet arrived.
     */
    fun detectTelemetryLayout(frame: ByteArray): JkProtocolVersion? {
        if (!verifyResponseFrame(frame) || (frame[4].toInt() and 0xFF) != FRAME_TYPE_CELL_INFO) {
            return null
        }
        fun score(version: JkProtocolVersion): Double? {
            val decoded = runCatching { decodeTelemetry(frame, version) }.getOrNull() ?: return null
            if (decoded.cells.isEmpty() || decoded.packVoltageV !in 3.0..180.0) return null
            val sumCells = decoded.cells.sumOf { it.voltageV }
            val diff = kotlin.math.abs(sumCells - decoded.packVoltageV)
            if (diff > 2.5) return null
            return diff
        }
        val score32 = score(JkProtocolVersion.JK02_32S)
        val score24 = score(JkProtocolVersion.JK02_24S)
        return when {
            score32 != null && score24 == null -> JkProtocolVersion.JK02_32S
            score24 != null && score32 == null -> JkProtocolVersion.JK02_24S
            score32 != null && score24 != null ->
                if (score24 + 0.25 < score32) JkProtocolVersion.JK02_24S else JkProtocolVersion.JK02_32S
            else -> null
        }
    }

    fun buildCommandFrame(commandOrReg: Int, dataLength: Int = 0, valueInt32: Int = 0): ByteArray {
        val frame = ByteArray(20)
        REQ_HEADER.copyInto(frame, 0)
        frame[4] = (commandOrReg and 0xFF).toByte()
        frame[5] = (dataLength and 0xFF).toByte()
        when {
            dataLength == 1 -> frame[6] = (valueInt32 and 0xFF).toByte()
            dataLength == 2 -> ByteBuffer.wrap(frame, 6, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(valueInt32.toShort())
            dataLength >= 4 -> ByteBuffer.wrap(frame, 6, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(valueInt32)
        }
        frame[19] = computeChecksum(frame, 19)
        return frame
    }

    fun computeChecksum(bytes: ByteArray, lengthWithoutChecksum: Int): Byte {
        var sum = 0
        for (i in 0 until lengthWithoutChecksum) {
            sum = (sum + (bytes[i].toInt() and 0xFF)) and 0xFF
        }
        return sum.toByte()
    }

    fun verifyResponseFrame(frame: ByteArray): Boolean {
        if (frame.size < FRAME_LENGTH) return false
        for (i in 0..3) {
            if (frame[i] != RESP_HEADER[i]) return false
        }
        return frame[FRAME_LENGTH - 1] == computeChecksum(frame, FRAME_LENGTH - 1)
    }

    fun verifyAckFrame(frame: ByteArray): Boolean {
        if (frame.size < ACK_FRAME_LENGTH) return false
        for (i in 0..3) {
            if (frame[i] != REQ_HEADER[i]) return false
        }
        if ((frame[4].toInt() and 0xFF) != REG_ACK || (frame[5].toInt() and 0xFF) != 0x01) {
            return false
        }
        return frame[ACK_FRAME_LENGTH - 1] == computeChecksum(frame, ACK_FRAME_LENGTH - 1)
    }

    fun decodeAckFrame(frame: ByteArray): JkAckFrame {
        require(verifyAckFrame(frame)) { "Invalid JK02 0xC8 ACK frame or checksum mismatch" }
        val statusByte = frame[6].toInt() and 0xFF
        return JkAckFrame(
            statusByte = statusByte,
            accepted = statusByte == ACK_STATUS_OK,
            rejected = statusByte == ACK_STATUS_REJECTED,
            rawFrame = frame.copyOfRange(0, ACK_FRAME_LENGTH)
        )
    }

    fun decodeTelemetry(
        frame: ByteArray,
        version: JkProtocolVersion = JkProtocolVersion.JK02_32S
    ): JkTelemetryFrame {
        require(verifyResponseFrame(frame) && (frame[4].toInt() and 0xFF) == FRAME_TYPE_CELL_INFO) {
            "Invalid JK02 cell telemetry frame or checksum mismatch"
        }
        val buf = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        val offset = if (version == JkProtocolVersion.JK02_32S) 16 else 0
        val offset2 = offset * 2
        val maxSlots = if (version == JkProtocolVersion.JK02_32S) 32 else 24

        val enabledCellsMask = buf.getInt(54 + offset).toLong() and 0xFFFFFFFFL
        val cells = mutableListOf<JkCellReading>()

        for (i in 0 until maxSlots) {
            val isEnabled = if (enabledCellsMask != 0L) ((enabledCellsMask ushr i) and 1L) != 0L else true
            val mv = buf.getShort(6 + i * 2).toInt() and 0xFFFF
            val resMOhm = buf.getShort(64 + offset + i * 2).toInt() and 0xFFFF
            if (enabledCellsMask != 0L) {
                if (isEnabled && mv in 1..6499) {
                    cells.add(JkCellReading(i + 1, mv / 1000.0, resMOhm / 1000.0))
                }
            } else {
                if (mv in 1..6499) {
                    cells.add(JkCellReading(i + 1, mv / 1000.0, resMOhm / 1000.0))
                } else if (cells.isNotEmpty() && mv == 0) {
                    break
                }
            }
        }

        val avgV = (buf.getShort(58 + offset).toInt() and 0xFFFF) / 1000.0
        val diffMv = buf.getShort(60 + offset).toInt() and 0xFFFF
        val packVoltage = (buf.getInt(118 + offset2).toLong() and 0xFFFFFFFFL) / 1000.0
        val packCurrent = buf.getInt(126 + offset2) / 1000.0
        val packPower = packVoltage * packCurrent

        val temp1 = buf.getShort(130 + offset2).toInt() / 10.0
        val rawTemp2 = buf.getShort(132 + offset2).toInt()
        val temp2 = if (rawTemp2 == -2000 || rawTemp2 == 0x7FFF) null else rawTemp2 / 10.0

        val mosTemp: Double
        val rawAlarmMask: Int
        if (version == JkProtocolVersion.JK02_32S) {
            mosTemp = buf.getShort(112 + offset2).toInt() / 10.0 // byte 144
            rawAlarmMask = buf.getInt(134 + offset2) // bytes 166..169
        } else {
            mosTemp = buf.getShort(134).toInt() / 10.0 // byte 134
            rawAlarmMask = buf.getShort(136).toInt() and 0xFFFF // bytes 136..137
        }

        val sanitizedMask = rawAlarmMask and (1 shl 3).inv()
        val activeMsgs = mutableListOf<String>()
        val bitCount = if (version == JkProtocolVersion.JK02_32S) 29 else 16
        for (bit in 0 until bitCount) {
            if ((sanitizedMask and (1 shl bit)) != 0 && bit < ERROR_BITS.size && ERROR_BITS[bit].isNotEmpty()) {
                activeMsgs.add(ERROR_BITS[bit])
            }
        }

        val balCurrent = buf.getShort(138 + offset2).toInt() / 1000.0
        val balAction = frame[140 + offset2].toInt() and 0xFF
        val soc = (frame[141 + offset2].toInt() and 0xFF).coerceIn(0, 100)
        val remAh = (buf.getInt(142 + offset2).toLong() and 0xFFFFFFFFL) / 1000.0
        val nomAh = (buf.getInt(146 + offset2).toLong() and 0xFFFFFFFFL) / 1000.0
        val rawCycles = buf.getInt(150 + offset2).toLong() and 0xFFFFFFFFL
        val cycles = parseValidatedCycleCount(rawCycles)
        val rawSoh = frame[158 + offset2].toInt() and 0xFF
        val soh = rawSoh.coerceIn(0, 100)
        val runtimeSec = buf.getInt(162 + offset2).toLong() and 0xFFFFFFFFL
        val chargeMos = (frame[166 + offset2].toInt() and 0xFF) == 1
        val dischargeMos = (frame[167 + offset2].toInt() and 0xFF) == 1
        val heatingActive = (frame[183 + offset2].toInt() and 0xFF) == 1

        var temp3: Double? = null
        var temp4: Double? = null
        var temp5: Double? = null
        var chargerPlugged: Boolean? = null
        var batteryTypeCode: Int? = null
        if (version == JkProtocolVersion.JK02_32S) {
            chargerPlugged = (frame[213 + offset2].toInt() and 0xFF) == 1
            val rawT5 = buf.getShort(222 + offset2).toInt()
            val rawT4 = buf.getShort(224 + offset2).toInt()
            val rawT3 = buf.getShort(226 + offset2).toInt()
            temp3 = if (rawT3 == -2000 || rawT3 == 0x7FFF) null else rawT3 / 10.0
            temp4 = if (rawT4 == -2000 || rawT4 == 0x7FFF) null else rawT4 / 10.0
            temp5 = if (rawT5 == -2000 || rawT5 == 0x7FFF) null else rawT5 / 10.0
            batteryTypeCode = frame[243 + offset2].toInt() and 0xFF
        }

        val balancerLive = balAction != 0 || kotlin.math.abs(balCurrent) > 0.01

        val computedSpreadMv = if (cells.size > 1) {
            kotlin.math.round((cells.maxOf { it.voltageV } - cells.minOf { it.voltageV }) * 1000.0).toInt()
        } else {
            0
        }

        return JkTelemetryFrame(
            socPercent = soc,
            sohPercent = soh,
            packVoltageV = packVoltage,
            packCurrentA = packCurrent,
            packPowerW = packPower,
            remainingCapacityAh = remAh,
            nominalCapacityAh = nomAh,
            cycleCount = cycles,
            mosfetTempC = mosTemp,
            batteryTemp1C = temp1,
            batteryTemp2C = temp2,
            balancingCurrentA = balCurrent,
            chargeMosfetOn = chargeMos,
            dischargeMosfetOn = dischargeMos,
            balancerEnabled = balancerLive,
            alarmMask = sanitizedMask,
            cells = cells,
            cellAvgV = if (cells.isNotEmpty()) cells.sumOf { it.voltageV } / cells.size else avgV,
            cellDiffMv = if (diffMv > 0) diffMv else computedSpreadMv,
            balanceActionCode = balAction,
            runtimeSeconds = runtimeSec,
            batteryTypeCode = batteryTypeCode,
            chargerPlugged = chargerPlugged,
            heatingActive = heatingActive,
            protocolVersion = version,
            batteryTemp3C = temp3,
            batteryTemp4C = temp4,
            batteryTemp5C = temp5,
            activeErrorMessages = activeMsgs
        )
    }

    fun decodeSettings(
        frame: ByteArray,
        version: JkProtocolVersion = JkProtocolVersion.JK02_32S
    ): JkSettingsFrame {
        require(verifyResponseFrame(frame) && (frame[4].toInt() and 0xFF) == FRAME_TYPE_SETTINGS) {
            "Invalid JK02 settings frame (0x01) or checksum mismatch"
        }
        val buf = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        val wireBase = if (version == JkProtocolVersion.JK02_24S) 158 else 142
        val maxWireCells = if (version == JkProtocolVersion.JK02_24S) 24 else 32
        val wireResistances = List(maxWireCells) { i ->
            (buf.getInt(wireBase + i * 4).toLong() and 0xFFFFFFFFL) / 1000.0
        }

        val rawCellCount = (buf.getInt(114).toLong() and 0xFFFFFFFFL).toInt()
        val cellCount = (if (rawCellCount > 0) rawCellCount else (frame[114].toInt() and 0xFF)).coerceIn(1, 32)

        val is32S = version == JkProtocolVersion.JK02_32S
        val ctrlLow = frame[282].toInt() and 0xFF
        val ctrlHigh = frame[283].toInt() and 0xFF

        return JkSettingsFrame(
            protocolVersion = version,
            smartSleepVoltageV = (buf.getInt(6).toLong() and 0xFFFFFFFFL) / 1000.0,
            cellUvpV = (buf.getInt(10).toLong() and 0xFFFFFFFFL) / 1000.0,
            cellUvprV = (buf.getInt(14).toLong() and 0xFFFFFFFFL) / 1000.0,
            cellOvpV = (buf.getInt(18).toLong() and 0xFFFFFFFFL) / 1000.0,
            cellOvprV = (buf.getInt(22).toLong() and 0xFFFFFFFFL) / 1000.0,
            balanceTriggerVoltageV = (buf.getInt(26).toLong() and 0xFFFFFFFFL) / 1000.0,
            soc100VoltageV = (buf.getInt(30).toLong() and 0xFFFFFFFFL) / 1000.0,
            soc0VoltageV = (buf.getInt(34).toLong() and 0xFFFFFFFFL) / 1000.0,
            cellRequestChargeVoltageV = (buf.getInt(38).toLong() and 0xFFFFFFFFL) / 1000.0,
            cellRequestFloatVoltageV = (buf.getInt(42).toLong() and 0xFFFFFFFFL) / 1000.0,
            powerOffVoltageV = (buf.getInt(46).toLong() and 0xFFFFFFFFL) / 1000.0,
            maxChargeCurrentA = (buf.getInt(50).toLong() and 0xFFFFFFFFL) / 1000.0,
            chargeOcpDelayS = buf.getInt(54).toLong() and 0xFFFFFFFFL,
            chargeOcpRecoveryTimeS = buf.getInt(58).toLong() and 0xFFFFFFFFL,
            maxDischargeCurrentA = (buf.getInt(62).toLong() and 0xFFFFFFFFL) / 1000.0,
            dischargeOcpDelayS = buf.getInt(66).toLong() and 0xFFFFFFFFL,
            dischargeOcpRecoveryTimeS = buf.getInt(70).toLong() and 0xFFFFFFFFL,
            scpRecoveryTimeS = buf.getInt(74).toLong() and 0xFFFFFFFFL,
            maxBalanceCurrentA = (buf.getInt(78).toLong() and 0xFFFFFFFFL) / 1000.0,
            chargeOtpC = buf.getInt(82) / 10.0,
            chargeOtpRecoveryC = buf.getInt(86) / 10.0,
            dischargeOtpC = buf.getInt(90) / 10.0,
            dischargeOtpRecoveryC = buf.getInt(94) / 10.0,
            chargeUtpC = buf.getInt(98) / 10.0,
            chargeUtpRecoveryC = buf.getInt(102) / 10.0,
            mosfetOtpC = buf.getInt(106) / 10.0,
            mosfetOtpRecoveryC = buf.getInt(110) / 10.0,
            cellCount = cellCount,
            chargeSwitchOn = (frame[118].toInt() and 0xFF) != 0,
            dischargeSwitchOn = (frame[122].toInt() and 0xFF) != 0,
            balancerSwitchOn = (frame[126].toInt() and 0xFF) != 0,
            nominalCapacityAh = (buf.getInt(130).toLong() and 0xFFFFFFFFL) / 1000.0,
            scpDelayUs = buf.getInt(134).toLong() and 0xFFFFFFFFL,
            balanceStartVoltageV = (buf.getInt(138).toLong() and 0xFFFFFFFFL) / 1000.0,
            wireResistancesMOhm = wireResistances,
            deviceAddress = if (is32S) (buf.getInt(270).toLong() and 0xFFFFFFFFL) else null,
            dischargePrechargeTimeS = if (is32S) (buf.getInt(274).toLong() and 0xFFFFFFFFL) else null,
            heatingEnabled = if (is32S) (ctrlLow and 0x01) != 0 else null,
            disableTempSensors = if (is32S) (ctrlLow and 0x02) != 0 else null,
            multiplexedPortMode = if (is32S) (if ((ctrlLow and 0x08) != 0) "RS485" else "CAN") else null,
            displayAlwaysOn = if (is32S) (ctrlLow and 0x10) != 0 else null,
            smartSleepEnabled = if (is32S) (ctrlLow and 0x40) != 0 else null,
            disablePclModule = if (is32S) (ctrlLow and 0x80) != 0 else null,
            timedStoredData = if (is32S) (ctrlHigh and 0x01) != 0 else null,
            chargingFloatMode = if (is32S) (ctrlHigh and 0x02) != 0 else null,
            emergencyButtonTrigger = if (is32S) (ctrlHigh and 0x04) != 0 else null,
            dryAlarmIntermittent = if (is32S) (ctrlHigh and 0x08) != 0 else null,
            heatingStartTempC = if (is32S) frame[284].toInt() else null,
            heatingStopTempC = if (is32S) frame[285].toInt() else null,
            smartSleepDelayH = if (is32S) (frame[286].toInt() and 0xFF) else null,
            dischargeUtpC = if (is32S) frame[296].toInt() else null,
            dischargeUtpRecoveryC = if (is32S) frame[297].toInt() else null
        )
    }

    fun decodeDeviceInfo(frame: ByteArray): JkDeviceInfoFrame {
        require(verifyResponseFrame(frame) && (frame[4].toInt() and 0xFF) == FRAME_TYPE_DEVICE_INFO) {
            "Invalid JK02 device info frame"
        }
        val buf = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
        fun ascii(offset: Int, len: Int): String =
            frame.copyOfRange(offset, offset + len)
                .takeWhile { it != 0.toByte() }
                .filter { it in 32..126 }
                .toByteArray()
                .toString(Charsets.US_ASCII)
                .trim()

        val softwareVer = ascii(30, 8)
        val inferredVersion = inferProtocolVersion(softwareVer)
        val rawMfg = ascii(78, 6)
        val mfgDate = if (rawMfg.length == 6) "20$rawMfg" else rawMfg

        var uart1Idx: Int? = null
        var uart1Label = "001 - JK BMS RS485 Modbus V1.0"
        var canIdx: Int? = null
        var canLabel: String? = null
        var maskHex: String? = null

        if (inferredVersion == JkProtocolVersion.JK02_32S) {
            maskHex = frame.copyOfRange(150, 182)
                .reversed()
                .joinToString("") { "%02X".format(it.toInt() and 0xFF) }
            val uIdx = frame[184].toInt() and 0xFF
            uart1Idx = uIdx
            uart1Label = UART_PROTOCOL_OPTIONS.getOrElse(uIdx) { "Protocol #$uIdx" }
            val cIdx = frame[185].toInt() and 0xFF
            canIdx = cIdx
            canLabel = CAN_PROTOCOL_OPTIONS.getOrElse(cIdx) { "CAN Protocol #$cIdx" }
        }

        return JkDeviceInfoFrame(
            vendorId = ascii(6, 16),
            hardwareVersion = ascii(22, 8),
            softwareVersion = softwareVer,
            uptimeSeconds = buf.getInt(38).toLong() and 0xFFFFFFFFL,
            powerOnCount = buf.getInt(42).toLong() and 0xFFFFFFFFL,
            deviceName = ascii(46, 16),
            manufacturingDate = mfgDate,
            serialNumber = ascii(86, 11),
            uart1ProtocolIndex = uart1Idx,
            uart1Protocol = uart1Label,
            canProtocolIndex = canIdx,
            canProtocol = canLabel,
            supportedCommandsMaskHex = maskHex,
            inferredProtocolVersion = inferredVersion
        )
    }
}

class JkFrameAssembler {
    private val buffer = ArrayList<Byte>(1024)

    var framesDecodedCount: Long = 0L
        private set
    var acksDecodedCount: Long = 0L
        private set
    var checksumFailureCount: Long = 0L
        private set
    var assemblyErrorCount: Long = 0L
        private set
    var discardedBytesCount: Long = 0L
        private set

    fun reset() {
        buffer.clear()
    }

    fun resetStats() {
        buffer.clear()
        framesDecodedCount = 0L
        acksDecodedCount = 0L
        checksumFailureCount = 0L
        assemblyErrorCount = 0L
        discardedBytesCount = 0L
    }

    fun pushChunk(chunk: ByteArray): List<ByteArray> =
        pushChunkWithAcks(chunk).filterIsInstance<JkParsedPacket.Frame>().map { it.data }

    fun pushChunkWithAcks(chunk: ByteArray): List<JkParsedPacket> {
        val packets = mutableListOf<JkParsedPacket>()
        for (b in chunk) buffer.add(b)

        while (buffer.size >= 4) {
            val next = findNextHeader()
            if (next == null) {
                if (buffer.size > 3) {
                    discardedBytesCount += (buffer.size - 3)
                    val tail = buffer.takeLast(3)
                    buffer.clear()
                    buffer.addAll(tail)
                }
                break
            }
            if (next.first > 0) {
                discardedBytesCount += next.first
                buffer.subList(0, next.first).clear()
            }

            if (next.second == HEADER_TYPE_ACK) {
                if (buffer.size < Jk02Protocol.ACK_FRAME_LENGTH) break
                val ackCandidate = ByteArray(Jk02Protocol.ACK_FRAME_LENGTH) { buffer[it] }
                if (Jk02Protocol.verifyAckFrame(ackCandidate)) {
                    acksDecodedCount += 1
                    packets.add(JkParsedPacket.Ack(Jk02Protocol.decodeAckFrame(ackCandidate)))
                    buffer.subList(0, Jk02Protocol.ACK_FRAME_LENGTH).clear()
                } else {
                    if ((ackCandidate[4].toInt() and 0xFF) == Jk02Protocol.REG_ACK) {
                        checksumFailureCount += 1
                    } else {
                        assemblyErrorCount += 1
                    }
                    buffer.removeAt(0)
                }
                continue
            }

            if (buffer.size < Jk02Protocol.FRAME_LENGTH) break
            val candidate = ByteArray(Jk02Protocol.FRAME_LENGTH) { buffer[it] }
            if (Jk02Protocol.verifyResponseFrame(candidate)) {
                framesDecodedCount += 1
                packets.add(JkParsedPacket.Frame(candidate))
                buffer.subList(0, Jk02Protocol.FRAME_LENGTH).clear()
            } else {
                checksumFailureCount += 1
                buffer.removeAt(0)
            }
        }

        if (buffer.size > 2048) {
            assemblyErrorCount += 1
            discardedBytesCount += (buffer.size - 512)
            val tail = buffer.takeLast(512)
            buffer.clear()
            buffer.addAll(tail)
        }
        return packets
    }

    private fun findNextHeader(): Pair<Int, Int>? {
        for (i in 0..buffer.size - 4) {
            if (buffer[i] == 0x55.toByte() &&
                buffer[i + 1] == 0xAA.toByte() &&
                buffer[i + 2] == 0xEB.toByte() &&
                buffer[i + 3] == 0x90.toByte()
            ) {
                return i to HEADER_TYPE_RESP
            }
            if (buffer[i] == 0xAA.toByte() &&
                buffer[i + 1] == 0x55.toByte() &&
                buffer[i + 2] == 0x90.toByte() &&
                buffer[i + 3] == 0xEB.toByte()
            ) {
                return i to HEADER_TYPE_ACK
            }
        }
        return null
    }

    private companion object {
        const val HEADER_TYPE_RESP = 1
        const val HEADER_TYPE_ACK = 2
    }
}
