package com.solarwatch.bmspro.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class JkBmsProtocolTest {

    @Test
    fun requestFrames_haveValidHeaderOpcodeAndChecksum() {
        val devInfo = JkBmsProtocol.buildDeviceInfoRequest()
        assertEquals(20, devInfo.size)
        assertEquals(0x97.toByte(), devInfo[4])
        assertEquals(JkBmsProtocol.computeChecksum(devInfo, 19), devInfo[19])

        val cellInfo = JkBmsProtocol.buildCellInfoRequest()
        assertEquals(20, cellInfo.size)
        assertEquals(0x96.toByte(), cellInfo[4])
        assertEquals(JkBmsProtocol.computeChecksum(cellInfo, 19), cellInfo[19])

        val settings = JkBmsProtocol.buildSettingsRequest()
        assertEquals(20, settings.size)
        assertEquals(0x96.toByte(), settings[4])
        assertEquals(JkBmsProtocol.computeChecksum(settings, 19), settings[19])
    }

    @Test
    fun verifyResponseFrame_acceptsValidAndRejectsCorruptChecksum() {
        val frame = buildSample8SFrame()
        assertTrue(JkBmsProtocol.verifyResponseFrame(frame))

        val corrupt = frame.copyOf()
        corrupt[299] = (corrupt[299].toInt() xor 0x01).toByte()
        assertFalse(JkBmsProtocol.verifyResponseFrame(corrupt))
    }

    @Test
    fun frameAssembler_reassembles20ByteBleChunksAndDecodes8STelemetry() {
        val frame = buildSample8SFrame()
        val assembler = JkFrameAssembler()
        val assembled = mutableListOf<JkParsedPacket>()

        var offset = 0
        while (offset < frame.size) {
            val end = (offset + 20).coerceAtMost(frame.size)
            assembled.addAll(assembler.pushChunkWithAcks(frame.copyOfRange(offset, end)))
            offset = end
        }

        assertEquals(1, assembled.size)
        val raw = (assembled[0] as JkParsedPacket.Frame).data
        assertTrue(JkBmsProtocol.verifyResponseFrame(raw))

        val telemetry = JkBmsProtocol.decodeTelemetry(raw, JkProtocolVersion.JK02_32S)
        assertEquals(8, telemetry.cells.size)
        assertEquals(26.748, telemetry.packVoltageV, 0.005)
        assertEquals(20.0, telemetry.packCurrentA, 0.01)
        assertEquals(78, telemetry.socPercent)
        assertTrue(telemetry.chargeMosfetOn)
        assertTrue(telemetry.dischargeMosfetOn)
    }

    @Test
    fun ffe0AndFfe1Uuids_matchVerifiedHardwareChannel() {
        assertTrue(JkBmsProtocol.SERVICE_FFE0.toString().uppercase().contains("FFE0"))
        assertTrue(JkBmsProtocol.CHAR_FFE1.toString().uppercase().contains("FFE1"))
        assertFalse(JkBmsProtocol.CHAR_FFE1.toString().uppercase().contains("FFE2"))
    }

    private fun buildSample8SFrame(): ByteArray {
        val raw = ByteArray(300)
        raw[0] = 0x55
        raw[1] = 0xAA.toByte()
        raw[2] = 0xEB.toByte()
        raw[3] = 0x90.toByte()
        raw[4] = 0x02
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 8) {
            buf.putShort(6 + i * 2, (3340 + i).toShort())
        }
        buf.putInt(70, 0xFF)
        buf.putShort(74, 3343)
        buf.putShort(76, 7)
        buf.putShort(144, 315)
        buf.putInt(150, 26748)
        buf.putInt(158, 20000)
        buf.putShort(162, 264)
        buf.putInt(166, 0)
        raw[172] = 2
        raw[173] = 78
        buf.putInt(174, 78000)
        buf.putInt(178, 100000)
        raw[198] = 1
        raw[199] = 1
        raw[299] = JkBmsProtocol.computeChecksum(raw, 299)
        return raw
    }
}
