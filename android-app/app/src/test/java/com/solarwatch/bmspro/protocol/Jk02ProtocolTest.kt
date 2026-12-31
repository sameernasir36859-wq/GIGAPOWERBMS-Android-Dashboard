package com.solarwatch.bmspro.protocol

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class Jk02ProtocolTest {
    @Test
    fun buildCommandFrame_supportsZeroOneTwoAndFourBytePayloads() {
        val query = Jk02Protocol.buildCommandFrame(Jk02Protocol.CMD_REQUEST_SETTINGS.toInt() and 0xFF)
        assertEquals(20, query.size)
        assertEquals(0x96.toByte(), query[4])
        assertEquals(0.toByte(), query[5])
        assertEquals(Jk02Protocol.computeChecksum(query, 19), query[19])

        val len1 = Jk02Protocol.buildCommandFrame(0x3A, 1, -10)
        assertEquals(1.toByte(), len1[5])
        assertEquals((-10).toByte(), len1[6])
        assertEquals(Jk02Protocol.computeChecksum(len1, 19), len1[19])

        val len2 = Jk02Protocol.buildCommandFrame(0xA5, 2, 1)
        assertEquals(2.toByte(), len2[5])
        assertEquals(1.toShort(), ByteBuffer.wrap(len2).order(ByteOrder.LITTLE_ENDIAN).getShort(6))
        assertEquals(Jk02Protocol.computeChecksum(len2, 19), len2[19])

        val len4 = Jk02Protocol.buildCommandFrame(0x04, 4, 3650)
        assertEquals(4.toByte(), len4[5])
        assertEquals(3650, ByteBuffer.wrap(len4).order(ByteOrder.LITTLE_ENDIAN).getInt(6))
        assertEquals(Jk02Protocol.computeChecksum(len4, 19), len4[19])
    }

    @Test
    fun inferProtocolVersion_distinguishes24SAnd32SFirmware() {
        assertEquals(JkProtocolVersion.JK02_24S, Jk02Protocol.inferProtocolVersion("10.07"))
        assertEquals(JkProtocolVersion.JK02_32S, Jk02Protocol.inferProtocolVersion("11.40"))
        assertEquals(JkProtocolVersion.JK02_32S, Jk02Protocol.inferProtocolVersion("V14.20"))
    }

    @Test
    fun assemblerAndDecoder_parse32SEightSeriesFrameAndInterleavedAck() {
        val raw = ByteArray(300)
        raw[0] = 0x55; raw[1] = 0xAA.toByte(); raw[2] = 0xEB.toByte(); raw[3] = 0x90.toByte()
        raw[4] = 0x02
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 8) {
            buf.putShort(6 + i * 2, (3340 + i).toShort())
        }
        buf.putInt(70, 0xFF) // 8 cells enabled at 54 + 16
        buf.putShort(74, 3343)
        buf.putShort(76, 7)
        buf.putShort(144, 315)
        buf.putInt(150, 26748)
        buf.putInt(158, 20000)
        buf.putShort(162, 264)
        buf.putInt(166, 0x0800) // bit 11: Cell UVP
        raw[172] = 2
        raw[173] = 78
        buf.putInt(174, 78000)
        buf.putInt(178, 100000)
        raw[198] = 1
        raw[199] = 1
        raw[299] = Jk02Protocol.computeChecksum(raw, 299)

        val ack = ByteArray(20)
        ack[0] = 0xAA.toByte(); ack[1] = 0x55; ack[2] = 0x90.toByte(); ack[3] = 0xEB.toByte()
        ack[4] = 0xC8.toByte(); ack[5] = 0x01; ack[6] = 0x01
        ack[19] = Jk02Protocol.computeChecksum(ack, 19)

        val combined = ack + raw
        val assembler = JkFrameAssembler()
        val packets = assembler.pushChunkWithAcks(combined.copyOfRange(0, 120)) +
            assembler.pushChunkWithAcks(combined.copyOfRange(120, combined.size))

        assertEquals(2, packets.size)
        val parsedAck = (packets[0] as JkParsedPacket.Ack).ack
        assertTrue(parsedAck.accepted)
        assertFalse(parsedAck.rejected)

        val decoded = Jk02Protocol.decodeTelemetry((packets[1] as JkParsedPacket.Frame).data, JkProtocolVersion.JK02_32S)
        assertEquals(8, decoded.cells.size)
        assertEquals(78, decoded.socPercent)
        assertTrue(decoded.chargeMosfetOn)
        assertTrue(decoded.dischargeMosfetOn)
        assertEquals(listOf("Cell undervoltage"), decoded.activeErrorMessages)
    }

    @Test
    fun decoder_supportsJk02_24SOffsetsAndBit3Suppression() {
        val raw = ByteArray(300)
        raw[0] = 0x55; raw[1] = 0xAA.toByte(); raw[2] = 0xEB.toByte(); raw[3] = 0x90.toByte()
        raw[4] = 0x02
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 8) {
            buf.putShort(6 + i * 2, (3310 + i).toShort())
        }
        buf.putInt(54, 0xFF)
        buf.putShort(58, 3313)
        buf.putShort(60, 7)
        buf.putInt(118, 26508)
        buf.putInt(126, -12500)
        buf.putShort(130, 245)
        buf.putShort(132, 250)
        buf.putShort(134, 384) // 24S MOSFET temp at byte 134
        buf.putShort(136, ((1 shl 3) or (1 shl 11)).toShort()) // bit 3 (suppressed) + bit 11 (Cell UVP)
        raw[141] = 64
        buf.putInt(142, 64000)
        buf.putInt(146, 100000)
        raw[166] = 1
        raw[167] = 1
        raw[299] = Jk02Protocol.computeChecksum(raw, 299)

        val decoded = Jk02Protocol.decodeTelemetry(raw, JkProtocolVersion.JK02_24S)
        assertEquals(JkProtocolVersion.JK02_24S, decoded.protocolVersion)
        assertEquals(8, decoded.cells.size)
        assertEquals(38.4, decoded.mosfetTempC, 0.05)
        assertEquals(-12.5, decoded.packCurrentA, 0.01)
        assertEquals(64, decoded.socPercent)
        assertEquals(listOf("Cell undervoltage"), decoded.activeErrorMessages)
    }

    @Test
    fun decodeSettings_parsesThresholdsControlBitsAndSignedTemperatures() {
        val raw = ByteArray(300)
        raw[0] = 0x55; raw[1] = 0xAA.toByte(); raw[2] = 0xEB.toByte(); raw[3] = 0x90.toByte()
        raw[4] = 0x01; raw[5] = 0x01
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(10, 2600) // UVP 2.60V
        buf.putInt(14, 2800) // UVPR 2.80V
        buf.putInt(18, 3650) // OVP 3.65V
        buf.putInt(22, 3550) // OVPR 3.55V
        buf.putInt(98, -55) // Charge UTP -5.5C
        buf.putInt(102, -15) // Charge UTPR -1.5C
        buf.putInt(114, 16) // 16S
        buf.putInt(118, 1) // Chg ON
        buf.putInt(122, 1) // Dsg ON
        buf.putInt(126, 0) // Bal OFF
        buf.putInt(130, 280000) // 280 Ah
        raw[282] = ((1 shl 0) or (1 shl 3)).toByte() // Heating ON, RS485
        raw[283] = 0
        raw[286] = 36
        raw[296] = (-10).toByte() // Discharge UTP -10C
        raw[297] = (-5).toByte()
        raw[299] = Jk02Protocol.computeChecksum(raw, 299)

        val settings = Jk02Protocol.decodeSettings(raw, JkProtocolVersion.JK02_32S)
        assertEquals(16, settings.cellCount)
        assertEquals(280.0, settings.nominalCapacityAh, 0.01)
        assertEquals(3.65, settings.cellOvpV, 0.001)
        assertEquals(-5.5, settings.chargeUtpC, 0.05)
        assertEquals(-10, settings.dischargeUtpC)
        assertEquals(36, settings.smartSleepDelayH)
        assertFalse(settings.balancerSwitchOn)
        assertEquals(true, settings.heatingEnabled)
        assertEquals("RS485", settings.multiplexedPortMode)
    }

    @Test
    fun inferProtocolVersion_andDetectTelemetryLayout_handle20ByteFragmented8SFrames() {
        assertEquals(JkProtocolVersion.JK02_24S, Jk02Protocol.inferProtocolVersion("SW10.07"))

        val raw = ByteArray(300)
        raw[0] = 0x55; raw[1] = 0xAA.toByte(); raw[2] = 0xEB.toByte(); raw[3] = 0x90.toByte()
        raw[4] = 0x02
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 8) {
            buf.putShort(6 + i * 2, 3350.toShort())
        }
        buf.putInt(54, 0xFF) // JK02_24S 8 cells mask
        buf.putInt(118, 26800) // 26.8V pack voltage matching 8 * 3.35V
        buf.putInt(126, 5400)
        raw[141] = 82
        raw[299] = Jk02Protocol.computeChecksum(raw, 299)

        val assembler = JkFrameAssembler()
        val assembled = mutableListOf<JkParsedPacket>()
        var offset = 0
        while (offset < raw.size) {
            val end = (offset + 20).coerceAtMost(raw.size)
            assembled.addAll(assembler.pushChunkWithAcks(raw.copyOfRange(offset, end)))
            offset = end
        }
        assertEquals(1, assembled.size)
        val frame = (assembled[0] as JkParsedPacket.Frame).data
        assertEquals(JkProtocolVersion.JK02_24S, Jk02Protocol.detectTelemetryLayout(frame))
        val decoded = Jk02Protocol.decodeTelemetry(frame, JkProtocolVersion.JK02_24S)
        assertEquals(8, decoded.cells.size)
        assertEquals(26.8, decoded.packVoltageV, 0.01)
    }

    @Test
    fun decodeTelemetry_v1927_readsRealCycleCountAndRejectsInvalidSentinel() {
        assertEquals(JkProtocolVersion.JK02_32S, Jk02Protocol.inferProtocolVersion("V19.27"))

        val raw = ByteArray(300)
        raw[0] = 0x55; raw[1] = 0xAA.toByte(); raw[2] = 0xEB.toByte(); raw[3] = 0x90.toByte()
        raw[4] = 0x02
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 8) {
            buf.putShort(6 + i * 2, (3330 + i).toShort())
        }
        buf.putInt(70, 0xFF)
        buf.putInt(150, 26668)
        buf.putInt(158, 12000)
        raw[173] = 84
        buf.putInt(174, 84000)
        buf.putInt(178, 100000)
        buf.putInt(182, 47) // Real cycle count at 150 + offset2 (182..185)
        buf.putInt(186, 4850000) // Cycle capacity Ah at 154 + offset2 (must NOT be confused with cycles)
        raw[190] = 99
        raw[299] = Jk02Protocol.computeChecksum(raw, 299)

        val valid = Jk02Protocol.decodeTelemetry(raw, JkProtocolVersion.JK02_32S)
        assertEquals(47L, valid.cycleCount)

        // Genuine 0 cycles
        buf.putInt(182, 0)
        raw[299] = Jk02Protocol.computeChecksum(raw, 299)
        val zeroCycles = Jk02Protocol.decodeTelemetry(raw, JkProtocolVersion.JK02_32S)
        assertEquals(0L, zeroCycles.cycleCount)

        // Invalid sentinel 0xFFFFFFFF -> null
        buf.putInt(182, -1)
        raw[299] = Jk02Protocol.computeChecksum(raw, 299)
        val invalidSentinel = Jk02Protocol.decodeTelemetry(raw, JkProtocolVersion.JK02_32S)
        assertNull(invalidSentinel.cycleCount)
    }
}
