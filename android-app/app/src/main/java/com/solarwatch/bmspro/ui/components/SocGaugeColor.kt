package com.solarwatch.bmspro.ui.components

import kotlin.math.roundToInt

/**
 * Shared dynamic colour interpolation for the GIGAPOWERBMS SOC circular gauge.
 *
 * Strictly presentation-layer, pure JVM math (zero Android framework / Firebase / BLE dependencies):
 * - Unavailable / non-finite SOC -> returns null so the UI keeps its unavailable/stale indicator.
 * - SOC >= 95% (95%..100%) -> #16C653 (full bright green)
 * - SOC <= 10% (0%..10%)   -> #EF3038 (full bright red)
 * - 10% < SOC < 95%        -> smooth continuous RGB interpolation through orange and yellow.
 *
 * Matches Web `src/utils/socGaugeColor.ts` stop-for-stop.
 */
object SocGaugeColor {
    const val FULL_GREEN_HEX: String = "#16C653"
    const val CRITICAL_RED_HEX: String = "#EF3038"

    private data class ColorStop(
        val soc: Double,
        val r: Int,
        val g: Int,
        val b: Int
    )

    private val STOPS: List<ColorStop> = listOf(
        ColorStop(soc = 10.0, r = 0xEF, g = 0x30, b = 0x38), // #EF3038 bright red
        ColorStop(soc = 35.0, r = 0xFF, g = 0x7A, b = 0x18), // #FF7A18 bright orange
        ColorStop(soc = 62.5, r = 0xFA, g = 0xCC, b = 0x15), // #FACC15 vivid yellow
        ColorStop(soc = 95.0, r = 0x16, g = 0xC6, b = 0x53)  // #16C653 bright green
    )

    fun rgbForSoc(socPercent: Double?): Triple<Int, Int, Int>? {
        if (socPercent == null || !socPercent.isFinite()) return null
        val clamped = socPercent.coerceIn(0.0, 100.0)
        if (clamped >= 95.0) return Triple(0x16, 0xC6, 0x53)
        if (clamped <= 10.0) return Triple(0xEF, 0x30, 0x38)

        for (i in 0 until STOPS.size - 1) {
            val low = STOPS[i]
            val high = STOPS[i + 1]
            if (clamped >= low.soc && clamped <= high.soc) {
                val t = (clamped - low.soc) / (high.soc - low.soc)
                val r = (low.r + (high.r - low.r) * t).roundToInt().coerceIn(0, 255)
                val g = (low.g + (high.g - low.g) * t).roundToInt().coerceIn(0, 255)
                val b = (low.b + (high.b - low.b) * t).roundToInt().coerceIn(0, 255)
                return Triple(r, g, b)
            }
        }
        return Triple(0x16, 0xC6, 0x53)
    }

    fun argbForSoc(socPercent: Double?): Long? {
        val (r, g, b) = rgbForSoc(socPercent) ?: return null
        return (0xFFL shl 24) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
    }

    fun hexForSoc(socPercent: Double?): String? {
        val (r, g, b) = rgbForSoc(socPercent) ?: return null
        return "#%02X%02X%02X".format(r, g, b)
    }
}
