package com.solarwatch.bmspro.ui

import com.solarwatch.bmspro.ui.theme.ClockFormat
import com.solarwatch.bmspro.ui.theme.ClockFormatter
import com.solarwatch.bmspro.ui.theme.ClockPreferences
import com.solarwatch.bmspro.ui.theme.ClockStyle
import com.solarwatch.bmspro.ui.theme.GigaPowerThemeId
import com.solarwatch.bmspro.ui.theme.GigaPowerThemes
import com.solarwatch.bmspro.ui.theme.GraphHistoryFilter
import com.solarwatch.bmspro.ui.theme.GraphMetric
import com.solarwatch.bmspro.ui.theme.GraphRange
import com.solarwatch.bmspro.ui.theme.TelemetryHistorySample
import com.solarwatch.bmspro.ui.theme.UiPreferencesRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale

class GigaPowerUiSettingsTest {

    @Test
    fun allFourThemesPresentWithExactPolarityAndIsolatedPrefsName() {
        assertEquals(4, GigaPowerThemes.all.size)
        assertEquals(
            listOf("Midnight Blue", "Emerald Pro", "Cyber Purple", "Arctic Light"),
            GigaPowerThemeId.entries.map { it.displayName }
        )
        assertTrue(GigaPowerThemes.MidnightBlue.isDark)
        assertTrue(GigaPowerThemes.EmeraldPro.isDark)
        assertTrue(GigaPowerThemes.CyberPurple.isDark)
        assertFalse(GigaPowerThemes.ArcticLight.isDark)
        assertEquals("gigapowerbms_ui_prefs", UiPreferencesRepository.PREFS_NAME)
        assertTrue(UiPreferencesRepository.PREFS_NAME != "sw_bms_prefs")
    }

    @Test
    fun themeStorageKeyFallbackDefaultsToMidnightBlue() {
        assertEquals(GigaPowerThemeId.ARCTIC_LIGHT, GigaPowerThemeId.fromStorageKey("arctic_light"))
        assertEquals(GigaPowerThemeId.CYBER_PURPLE, GigaPowerThemeId.fromStorageKey("cyber_purple"))
        assertEquals(GigaPowerThemeId.EMERALD_PRO, GigaPowerThemeId.fromStorageKey("emerald_pro"))
        assertEquals(GigaPowerThemeId.MIDNIGHT_BLUE, GigaPowerThemeId.fromStorageKey("unknown_key"))
        assertEquals(GigaPowerThemeId.MIDNIGHT_BLUE, GigaPowerThemeId.fromStorageKey(null))
    }

    @Test
    fun clockPreferencesAndFormatting12hAnd24h() {
        val defaults = ClockPreferences()
        assertTrue(defaults.enabled)
        assertEquals(ClockFormat.H12, defaults.format)
        assertTrue(defaults.showDate)
        assertEquals(ClockStyle.COMPACT, defaults.style)

        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.JUNE, 15, 15, 42, 7)
            set(Calendar.MILLISECOND, 0)
        }
        val p12 = ClockFormatter.format(cal.timeInMillis, ClockFormat.H12, Locale.US)
        assertEquals("03:42:07", p12.timeText)
        assertEquals("PM", p12.period)

        val p24 = ClockFormatter.format(cal.timeInMillis, ClockFormat.H24, Locale.US)
        assertEquals("15:42:07", p24.timeText)
        assertEquals("", p24.period)
    }

    @Test
    fun graphFilterStrictlyUsesGenuineSamplesWithinRange() {
        val now = 1_760_000_000_000L
        assertTrue(GraphHistoryFilter.filterByRange(emptyList(), GraphRange.H1, now).isEmpty())

        val samples = listOf(
            sample(now - 8L * 24L * 3600_000L, 1L, 55.0),
            sample(now - 3L * 24L * 3600_000L, 2L, 62.0),
            sample(now - 12L * 3600_000L, 3L, 68.0),
            sample(now - 2L * 3600_000L, 4L, 74.0),
            sample(now - 10L * 60_000L, 5L, 80.0),
            sample(now + 120_000L, 6L, 95.0) // future invalid
        )

        assertEquals(1, GraphHistoryFilter.filterByRange(samples, GraphRange.H1, now).size)
        assertEquals(2, GraphHistoryFilter.filterByRange(samples, GraphRange.H6, now).size)
        assertEquals(3, GraphHistoryFilter.filterByRange(samples, GraphRange.H24, now).size)
        assertEquals(4, GraphHistoryFilter.filterByRange(samples, GraphRange.D7, now).size)
    }

    @Test
    fun appendGenuineSampleDeduplicatesSequenceAndEnforcesBounds() {
        val list1 = GraphHistoryFilter.appendGenuineSample(emptyList(), sample(1000L, 0L, 60.0))
        assertTrue(list1.isEmpty()) // invalid seq ignored

        val list2 = GraphHistoryFilter.appendGenuineSample(emptyList(), sample(1000L, 10L, 60.0))
        val list3 = GraphHistoryFilter.appendGenuineSample(list2, sample(2000L, 10L, 60.0))
        assertEquals(1, list3.size) // duplicate sequence ignored

        assertEquals(setOf(1, 4, 8), GraphHistoryFilter.normalizeHiddenCells(setOf(0, 1, 4, 8, 99, -1)))
        assertEquals(GraphMetric.CELLS, GraphMetric.fromStorageKey("cells"))
        assertEquals(GraphRange.H24, GraphRange.fromStorageKey("24h"))
    }

    private fun sample(tsMs: Long, seq: Long, soc: Double) = TelemetryHistorySample(
        timestampMs = tsMs,
        sequenceNumber = seq,
        socPercent = soc,
        packVoltageV = 26.4,
        packCurrentA = -2.5,
        packPowerW = -66.0,
        cellDiffMv = 8.0,
        cellVoltagesV = List(8) { 3.30 }
    )
}
