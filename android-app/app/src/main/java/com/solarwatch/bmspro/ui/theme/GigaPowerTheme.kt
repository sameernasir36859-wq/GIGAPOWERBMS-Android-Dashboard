package com.solarwatch.bmspro.ui.theme

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class GigaPowerThemeId(
    val storageKey: String,
    val displayName: String,
    val shortDesc: String,
    val isDark: Boolean
) {
    MIDNIGHT_BLUE(
        storageKey = "midnight_blue",
        displayName = "Midnight Blue",
        shortDesc = "Navy, cyan and electric blue",
        isDark = true
    ),
    EMERALD_PRO(
        storageKey = "emerald_pro",
        displayName = "Emerald Pro",
        shortDesc = "Obsidian, emerald and green",
        isDark = true
    ),
    CYBER_PURPLE(
        storageKey = "cyber_purple",
        displayName = "Cyber Purple",
        shortDesc = "Dark purple, violet and neon accents",
        isDark = true
    ),
    ARCTIC_LIGHT(
        storageKey = "arctic_light",
        displayName = "Arctic Light",
        shortDesc = "White, silver and blue",
        isDark = false
    );

    companion object {
        fun fromStorageKey(raw: String?): GigaPowerThemeId {
            return entries.firstOrNull { it.storageKey == raw } ?: MIDNIGHT_BLUE
        }
    }
}

data class GigaPowerPalette(
    val id: GigaPowerThemeId,
    val isDark: Boolean,
    val canvas: Color,
    val surface: Color,
    val inset: Color,
    val border: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val accent: Color,
    val accent2: Color,
    val positive: Color,
    val warning: Color,
    val danger: Color,
    val grid: Color
) {
    fun toMaterialColorScheme(): ColorScheme {
        return if (isDark) {
            darkColorScheme(
                primary = accent,
                onPrimary = Color.White,
                secondary = accent2,
                onSecondary = Color.White,
                background = canvas,
                onBackground = textPrimary,
                surface = surface,
                onSurface = textPrimary,
                surfaceVariant = inset,
                onSurfaceVariant = textMuted,
                outline = border,
                error = danger,
                onError = Color.White
            )
        } else {
            lightColorScheme(
                primary = accent,
                onPrimary = Color.White,
                secondary = accent2,
                onSecondary = Color.White,
                background = canvas,
                onBackground = textPrimary,
                surface = surface,
                onSurface = textPrimary,
                surfaceVariant = inset,
                onSurfaceVariant = textMuted,
                outline = border,
                error = danger,
                onError = Color.White
            )
        }
    }
}

object GigaPowerThemes {
    val MidnightBlue = GigaPowerPalette(
        id = GigaPowerThemeId.MIDNIGHT_BLUE,
        isDark = true,
        canvas = Color(0xFF050A18),
        surface = Color(0xFF0B1328),
        inset = Color(0xFF070E1F),
        border = Color(0xFF1C2C4D),
        textPrimary = Color(0xFFF1F5F9),
        textMuted = Color(0xFF94A3B8),
        accent = Color(0xFF06B6D4),
        accent2 = Color(0xFF3B82F6),
        positive = Color(0xFF10B981),
        warning = Color(0xFFF59E0B),
        danger = Color(0xFFEF4444),
        grid = Color(0xFF1C2C4D)
    )

    val EmeraldPro = GigaPowerPalette(
        id = GigaPowerThemeId.EMERALD_PRO,
        isDark = true,
        canvas = Color(0xFF050C0A),
        surface = Color(0xFF0B1714),
        inset = Color(0xFF07110E),
        border = Color(0xFF1A332B),
        textPrimary = Color(0xFFECFDF5),
        textMuted = Color(0xFF8CA8A0),
        accent = Color(0xFF10B981),
        accent2 = Color(0xFF22C55E),
        positive = Color(0xFF34D399),
        warning = Color(0xFFF59E0B),
        danger = Color(0xFFEF4444),
        grid = Color(0xFF1A332B)
    )

    val CyberPurple = GigaPowerPalette(
        id = GigaPowerThemeId.CYBER_PURPLE,
        isDark = true,
        canvas = Color(0xFF0B0617),
        surface = Color(0xFF150E2A),
        inset = Color(0xFF0F0920),
        border = Color(0xFF2E2052),
        textPrimary = Color(0xFFF5F3FF),
        textMuted = Color(0xFFA599C4),
        accent = Color(0xFF8B5CF6),
        accent2 = Color(0xFFD946EF),
        positive = Color(0xFF10B981),
        warning = Color(0xFFF59E0B),
        danger = Color(0xFFF43F5E),
        grid = Color(0xFF2E2052)
    )

    val ArcticLight = GigaPowerPalette(
        id = GigaPowerThemeId.ARCTIC_LIGHT,
        isDark = false,
        canvas = Color(0xFFF4F7FB),
        surface = Color(0xFFFFFFFF),
        inset = Color(0xFFEAF0F7),
        border = Color(0xFFCBD5E1),
        textPrimary = Color(0xFF0F172A),
        textMuted = Color(0xFF475569),
        accent = Color(0xFF2563EB),
        accent2 = Color(0xFF0EA5E9),
        positive = Color(0xFF059669),
        warning = Color(0xFFD97706),
        danger = Color(0xFFDC2626),
        grid = Color(0xFFCBD5E1)
    )

    val all: List<GigaPowerPalette> = listOf(MidnightBlue, EmeraldPro, CyberPurple, ArcticLight)

    fun paletteFor(id: GigaPowerThemeId): GigaPowerPalette = when (id) {
        GigaPowerThemeId.MIDNIGHT_BLUE -> MidnightBlue
        GigaPowerThemeId.EMERALD_PRO -> EmeraldPro
        GigaPowerThemeId.CYBER_PURPLE -> CyberPurple
        GigaPowerThemeId.ARCTIC_LIGHT -> ArcticLight
    }

    val cellSeriesColors: List<Color> = listOf(
        Color(0xFF06B6D4), // C1
        Color(0xFF3B82F6), // C2
        Color(0xFF10B981), // C3
        Color(0xFF22C55E), // C4
        Color(0xFF8B5CF6), // C5
        Color(0xFFD946EF), // C6
        Color(0xFFF59E0B), // C7
        Color(0xFFF43F5E)  // C8
    )
}

val LocalGigaPowerPalette = compositionLocalOf { GigaPowerThemes.MidnightBlue }

// ---------- Optional Digital Clock Preferences (Separate Storage) ----------

enum class ClockFormat(val storageKey: String, val label: String) {
    H12("12h", "12H"),
    H24("24h", "24H");

    companion object {
        fun fromStorageKey(raw: String?): ClockFormat =
            if (raw == H24.storageKey) H24 else H12
    }
}

enum class ClockStyle(val storageKey: String, val label: String) {
    COMPACT("compact", "Compact"),
    LARGE("large", "Large");

    companion object {
        fun fromStorageKey(raw: String?): ClockStyle =
            if (raw == LARGE.storageKey) LARGE else COMPACT
    }
}

data class ClockPreferences(
    val enabled: Boolean = true,
    val format: ClockFormat = ClockFormat.H12,
    val showDate: Boolean = true,
    val style: ClockStyle = ClockStyle.COMPACT
)

data class FormattedClockParts(
    val timeText: String,
    val period: String,
    val dateText: String
)

object ClockFormatter {
    fun format(timestampMs: Long, format: ClockFormat, locale: Locale = Locale.getDefault()): FormattedClockParts {
        val date = Date(timestampMs)
        val timePattern = if (format == ClockFormat.H24) "HH:mm:ss" else "hh:mm:ss"
        val timeText = SimpleDateFormat(timePattern, locale).format(date)
        val period = if (format == ClockFormat.H12) {
            SimpleDateFormat("a", locale).format(date).uppercase(locale)
        } else {
            ""
        }
        val dateText = SimpleDateFormat("EEE, MMM d, yyyy", locale).format(date)
        return FormattedClockParts(timeText = timeText, period = period, dateText = dateText)
    }
}

// ---------- Interactive Graph Preferences & Genuine-Only History Filtering ----------

enum class GraphRange(val storageKey: String, val label: String, val windowMs: Long) {
    H1("1h", "1H", 60L * 60L * 1000L),
    H6("6h", "6H", 6L * 60L * 60L * 1000L),
    H24("24h", "24H", 24L * 60L * 60L * 1000L),
    D7("7d", "7D", 7L * 24L * 60L * 60L * 1000L);

    companion object {
        fun fromStorageKey(raw: String?): GraphRange =
            entries.firstOrNull { it.storageKey == raw } ?: H1
    }
}

enum class GraphMetric(val storageKey: String, val label: String, val unit: String, val decimals: Int) {
    SOC("soc", "SOC", "%", 1),
    VOLTAGE("voltage", "Voltage", "V", 2),
    CURRENT("current", "Current", "A", 2),
    POWER("power", "Power", "W", 0),
    CELLS("cells", "Cells", "V", 3),
    DELTA("delta", "Spread", "mV", 0);

    companion object {
        fun fromStorageKey(raw: String?): GraphMetric =
            entries.firstOrNull { it.storageKey == raw } ?: SOC
    }
}

data class GraphPreferences(
    val range: GraphRange = GraphRange.H1,
    val metric: GraphMetric = GraphMetric.SOC,
    val hiddenCells: Set<Int> = emptySet()
)

data class TelemetryHistorySample(
    val timestampMs: Long,
    val sequenceNumber: Long,
    val socPercent: Double,
    val packVoltageV: Double,
    val packCurrentA: Double,
    val packPowerW: Double,
    val cellDiffMv: Double,
    val cellVoltagesV: List<Double>
)

object GraphHistoryFilter {
    const val MAX_MEMORY_SAMPLES = 2000

    fun normalizeHiddenCells(raw: Set<Int>): Set<Int> {
        return raw.filter { it in 1..32 }.toSortedSet()
    }

    fun filterByRange(
        samples: List<TelemetryHistorySample>,
        range: GraphRange,
        nowMs: Long
    ): List<TelemetryHistorySample> {
        val cutoff = nowMs - range.windowMs
        return samples
            .filter { it.timestampMs in cutoff..(nowMs + 30_000L) }
            .sortedBy { it.timestampMs }
    }

    fun appendGenuineSample(
        current: List<TelemetryHistorySample>,
        sample: TelemetryHistorySample
    ): List<TelemetryHistorySample> {
        if (sample.timestampMs <= 0L || sample.sequenceNumber <= 0L) return current
        if (current.isNotEmpty() && current.last().sequenceNumber == sample.sequenceNumber) return current
        val next = ArrayList<TelemetryHistorySample>(minOf(current.size + 1, MAX_MEMORY_SAMPLES))
        val dropCount = (current.size + 1 - MAX_MEMORY_SAMPLES).coerceAtLeast(0)
        for (i in dropCount until current.size) {
            next.add(current[i])
        }
        next.add(sample)
        return next
    }
}

/**
 * Stores UI appearance preferences in a dedicated SharedPreferences file
 * (`gigapowerbms_ui_prefs`) completely isolated from BMS, BLE, Firebase,
 * and 60% low-battery alarm preferences.
 */
class UiPreferencesRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadThemeId(): GigaPowerThemeId {
        return GigaPowerThemeId.fromStorageKey(prefs.getString(KEY_THEME_ID, null))
    }

    fun saveThemeId(id: GigaPowerThemeId) {
        prefs.edit().putString(KEY_THEME_ID, id.storageKey).apply()
    }

    fun loadClockPreferences(): ClockPreferences {
        return ClockPreferences(
            enabled = prefs.getBoolean(KEY_CLOCK_ENABLED, true),
            format = ClockFormat.fromStorageKey(prefs.getString(KEY_CLOCK_FORMAT, null)),
            showDate = prefs.getBoolean(KEY_CLOCK_SHOW_DATE, true),
            style = ClockStyle.fromStorageKey(prefs.getString(KEY_CLOCK_STYLE, null))
        )
    }

    fun saveClockPreferences(cfg: ClockPreferences) {
        prefs.edit()
            .putBoolean(KEY_CLOCK_ENABLED, cfg.enabled)
            .putString(KEY_CLOCK_FORMAT, cfg.format.storageKey)
            .putBoolean(KEY_CLOCK_SHOW_DATE, cfg.showDate)
            .putString(KEY_CLOCK_STYLE, cfg.style.storageKey)
            .apply()
    }

    fun loadGraphPreferences(): GraphPreferences {
        val rawHidden = prefs.getString(KEY_GRAPH_HIDDEN_CELLS, "").orEmpty()
        val hiddenSet = rawHidden.split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..32 }
            .toSet()
        return GraphPreferences(
            range = GraphRange.fromStorageKey(prefs.getString(KEY_GRAPH_RANGE, null)),
            metric = GraphMetric.fromStorageKey(prefs.getString(KEY_GRAPH_METRIC, null)),
            hiddenCells = hiddenSet
        )
    }

    fun saveGraphPreferences(cfg: GraphPreferences) {
        val normalizedHidden = GraphHistoryFilter.normalizeHiddenCells(cfg.hiddenCells)
        prefs.edit()
            .putString(KEY_GRAPH_RANGE, cfg.range.storageKey)
            .putString(KEY_GRAPH_METRIC, cfg.metric.storageKey)
            .putString(KEY_GRAPH_HIDDEN_CELLS, normalizedHidden.joinToString(","))
            .apply()
    }

    companion object {
        const val PREFS_NAME = "gigapowerbms_ui_prefs"
        private const val KEY_THEME_ID = "ui_theme_id"
        private const val KEY_CLOCK_ENABLED = "clock_enabled"
        private const val KEY_CLOCK_FORMAT = "clock_format"
        private const val KEY_CLOCK_SHOW_DATE = "clock_show_date"
        private const val KEY_CLOCK_STYLE = "clock_style"
        private const val KEY_GRAPH_RANGE = "graph_range"
        private const val KEY_GRAPH_METRIC = "graph_metric"
        private const val KEY_GRAPH_HIDDEN_CELLS = "graph_hidden_cells"
    }
}
