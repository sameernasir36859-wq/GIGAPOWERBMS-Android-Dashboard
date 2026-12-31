package com.solarwatch.bmspro.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SocGaugeColorTest {

    @Test
    fun exactBoundaryAndUnavailableValues() {
        assertEquals(SocGaugeColor.FULL_GREEN_HEX, SocGaugeColor.hexForSoc(100.0))
        assertEquals(SocGaugeColor.FULL_GREEN_HEX, SocGaugeColor.hexForSoc(95.0))
        assertEquals(SocGaugeColor.CRITICAL_RED_HEX, SocGaugeColor.hexForSoc(10.0))
        assertEquals(SocGaugeColor.CRITICAL_RED_HEX, SocGaugeColor.hexForSoc(0.0))

        // Clamping
        assertEquals(SocGaugeColor.FULL_GREEN_HEX, SocGaugeColor.hexForSoc(120.0))
        assertEquals(SocGaugeColor.CRITICAL_RED_HEX, SocGaugeColor.hexForSoc(-5.0))

        // Unavailable / invalid SOC must return null
        assertNull(SocGaugeColor.hexForSoc(null))
        assertNull(SocGaugeColor.hexForSoc(Double.NaN))
        assertNull(SocGaugeColor.hexForSoc(Double.POSITIVE_INFINITY))
    }

    @Test
    fun smoothContinuousTransitionAtAllRequestedLevels() {
        val c100 = SocGaugeColor.hexForSoc(100.0)
        val c95 = SocGaugeColor.hexForSoc(95.0)
        val c75 = SocGaugeColor.hexForSoc(75.0)
        val c60 = SocGaugeColor.hexForSoc(60.0)
        val c50 = SocGaugeColor.hexForSoc(50.0)
        val c25 = SocGaugeColor.hexForSoc(25.0)
        val c10 = SocGaugeColor.hexForSoc(10.0)
        val c0 = SocGaugeColor.hexForSoc(0.0)

        assertEquals("#16C653", c100)
        assertEquals("#16C653", c95)
        assertEquals("#EF3038", c10)
        assertEquals("#EF3038", c0)
        assertNotNull(c75)
        assertNotNull(c60)
        assertNotNull(c50)
        assertNotNull(c25)

        // All sampled points from 95% down to 10% must produce distinct colours
        val unique = setOf(c95, c75, c60, c50, c25, c10)
        assertEquals(6, unique.size)

        val rgb95 = SocGaugeColor.rgbForSoc(95.0)!!
        val rgb75 = SocGaugeColor.rgbForSoc(75.0)!!
        val rgb60 = SocGaugeColor.rgbForSoc(60.0)!!
        val rgb50 = SocGaugeColor.rgbForSoc(50.0)!!
        val rgb25 = SocGaugeColor.rgbForSoc(25.0)!!
        val rgb10 = SocGaugeColor.rgbForSoc(10.0)!!

        // Smooth progression: green -> yellow-green -> yellow -> orange -> red
        assertTrue(rgb75.first > rgb95.first && rgb75.second > 150)
        assertTrue(rgb60.first > 230 && rgb60.second > 180 && rgb60.third < 60)
        assertTrue(rgb50.first > 230 && rgb50.second < rgb60.second && rgb50.second > rgb25.second)
        assertTrue(rgb25.first > 230 && rgb25.second < rgb50.second && rgb25.second > rgb10.second)

        // Continuity across 60% (no fixed colour band jump)
        val a = SocGaugeColor.rgbForSoc(60.0)!!
        val b = SocGaugeColor.rgbForSoc(59.9)!!
        assertTrue(abs(a.first - b.first) <= 2 && abs(a.second - b.second) <= 2 && abs(a.third - b.third) <= 2)
    }

    @Test
    fun argbMatchesHexFormat() {
        val green = SocGaugeColor.argbForSoc(100.0)
        val red = SocGaugeColor.argbForSoc(0.0)
        assertEquals(0xFF16C653L, green)
        assertEquals(0xFFEF3038L, red)
        assertNull(SocGaugeColor.argbForSoc(null))
    }
}
