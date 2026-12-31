package com.solarwatch.bmspro.protocol

/**
 * Clean facade for the JK BMS BLE protocol, reusing the verified JK02 frame assembler,
 * checksum validator, command encoder, and telemetry/settings/device-info decoders verbatim.
 */
object JkBmsProtocol {
    val SERVICE_FFE0 = JkBleUuids.SERVICE_FFE0
    val CHAR_FFE1 = JkBleUuids.CHAR_FFE1
    val CCCD_DESCRIPTOR = JkBleUuids.CCCD_DESCRIPTOR

    const val FRAME_TYPE_SETTINGS = Jk02Protocol.FRAME_TYPE_SETTINGS
    const val FRAME_TYPE_CELL_INFO = Jk02Protocol.FRAME_TYPE_CELL_INFO
    const val FRAME_TYPE_DEVICE_INFO = Jk02Protocol.FRAME_TYPE_DEVICE_INFO

    fun buildDeviceInfoRequest(): ByteArray =
        Jk02Protocol.buildCommandFrame(Jk02Protocol.CMD_REQUEST_DEVICE_INFO.toInt() and 0xFF)

    fun buildCellInfoRequest(): ByteArray =
        Jk02Protocol.buildCommandFrame(Jk02Protocol.CMD_REQUEST_CELL_INFO.toInt() and 0xFF)

    fun buildSettingsRequest(): ByteArray =
        Jk02Protocol.buildCommandFrame(Jk02Protocol.CMD_REQUEST_SETTINGS.toInt() and 0xFF)

    fun buildCommandFrame(register: Int, dataLength: Int = 4, valueInt32: Int = 0): ByteArray =
        Jk02Protocol.buildCommandFrame(register, dataLength, valueInt32)

    fun computeChecksum(bytes: ByteArray, lengthWithoutChecksum: Int): Byte =
        Jk02Protocol.computeChecksum(bytes, lengthWithoutChecksum)

    fun verifyResponseFrame(frame: ByteArray): Boolean =
        Jk02Protocol.verifyResponseFrame(frame)

    fun verifyAckFrame(frame: ByteArray): Boolean =
        Jk02Protocol.verifyAckFrame(frame)

    fun decodeTelemetry(frame: ByteArray, version: JkProtocolVersion): JkTelemetryFrame =
        Jk02Protocol.decodeTelemetry(frame, version)

    fun decodeSettings(frame: ByteArray, version: JkProtocolVersion): JkSettingsFrame =
        Jk02Protocol.decodeSettings(frame, version)

    fun decodeDeviceInfo(frame: ByteArray): JkDeviceInfoFrame =
        Jk02Protocol.decodeDeviceInfo(frame)

    fun detectTelemetryLayout(frame: ByteArray): JkProtocolVersion? =
        Jk02Protocol.detectTelemetryLayout(frame)
}
