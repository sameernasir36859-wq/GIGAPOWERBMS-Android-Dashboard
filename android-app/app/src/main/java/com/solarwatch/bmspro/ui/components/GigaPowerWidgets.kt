package com.solarwatch.bmspro.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.solarwatch.bmspro.ui.theme.ClockFormat
import com.solarwatch.bmspro.ui.theme.ClockFormatter
import com.solarwatch.bmspro.ui.theme.ClockPreferences
import com.solarwatch.bmspro.ui.theme.ClockStyle
import com.solarwatch.bmspro.ui.theme.GigaPowerThemeId
import com.solarwatch.bmspro.ui.theme.GigaPowerThemes
import com.solarwatch.bmspro.ui.theme.GraphHistoryFilter
import com.solarwatch.bmspro.ui.theme.GraphMetric
import com.solarwatch.bmspro.ui.theme.GraphPreferences
import com.solarwatch.bmspro.ui.theme.GraphRange
import com.solarwatch.bmspro.ui.theme.LocalGigaPowerPalette
import com.solarwatch.bmspro.ui.theme.TelemetryHistorySample
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun DigitalClockCard(
    config: ClockPreferences,
    nowWallMs: Long,
    modifier: Modifier = Modifier
) {
    if (!config.enabled) return
    val p = LocalGigaPowerPalette.current
    val parts = remember(nowWallMs / 1000L, config.format) {
        ClockFormatter.format(nowWallMs, config.format)
    }

    if (config.style == ClockStyle.COMPACT) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .background(p.inset, RoundedCornerShape(10.dp))
                .border(1.dp, p.border, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = parts.timeText,
                    color = p.textPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
                if (parts.period.isNotEmpty()) {
                    Text(
                        text = parts.period,
                        color = p.accent,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 10.sp
                    )
                }
            }
            if (config.showDate) {
                Text(
                    text = parts.dateText,
                    color = p.textMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = p.surface),
            border = BorderStroke(1.dp, p.border)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = parts.timeText,
                        color = p.textPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 28.sp
                    )
                    if (parts.period.isNotEmpty()) {
                        Text(
                            text = parts.period,
                            color = p.accent,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "LOCAL TIME (${config.format.label})",
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp
                    )
                    if (config.showDate) {
                        Text(
                            text = parts.dateText,
                            color = p.textPrimary,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ThemeSettingsCard(
    activeThemeId: GigaPowerThemeId,
    clockConfig: ClockPreferences,
    onSelectTheme: (GigaPowerThemeId) -> Unit,
    onUpdateClock: (ClockPreferences) -> Unit
) {
    val p = LocalGigaPowerPalette.current

    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Theme Settings",
                    color = p.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    text = "Switch all dashboard screens immediately. Saved in a separate local preference key so BMS and alarm settings are never touched.",
                    color = p.textMuted,
                    fontSize = 11.sp
                )
            }

            // 2x2 grid of 4 theme preview cards
            GigaPowerThemes.all.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pair.forEach { themePalette ->
                        val selected = themePalette.id == activeThemeId
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .background(themePalette.surface, RoundedCornerShape(10.dp))
                                .border(
                                    width = if (selected) 2.dp else 1.dp,
                                    color = if (selected) themePalette.accent else themePalette.border,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable { onSelectTheme(themePalette.id) }
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = themePalette.id.displayName,
                                    color = themePalette.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (selected) {
                                    Text(
                                        text = "ACTIVE",
                                        color = themePalette.accent,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 8.sp
                                    )
                                }
                            }
                            Text(
                                text = themePalette.id.shortDesc,
                                color = themePalette.textMuted,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                listOf(
                                    themePalette.canvas,
                                    themePalette.inset,
                                    themePalette.border,
                                    themePalette.accent,
                                    themePalette.accent2
                                ).forEach { sw ->
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(10.dp)
                                            .background(sw, RoundedCornerShape(3.dp))
                                            .border(0.5.dp, Color.Black.copy(alpha = 0.15f), RoundedCornerShape(3.dp))
                                    )
                                }
                            }
                            Text(
                                text = if (themePalette.isDark) "DARK MODE" else "LIGHT MODE",
                                color = themePalette.textMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 8.sp
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = p.border)

            // Digital Clock Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Digital Clock Widget",
                        color = p.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "Optional local device clock on main dashboard",
                        color = p.textMuted,
                        fontSize = 10.sp
                    )
                }
                Switch(
                    checked = clockConfig.enabled,
                    onCheckedChange = { onUpdateClock(clockConfig.copy(enabled = it)) }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ClockFormat.entries.forEach { fmt ->
                    val selected = clockConfig.format == fmt
                    FilterChip(
                        selected = selected,
                        onClick = { onUpdateClock(clockConfig.copy(format = fmt)) },
                        label = { Text(fmt.label, fontSize = 10.sp) }
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                ClockStyle.entries.forEach { st ->
                    val selected = clockConfig.style == st
                    FilterChip(
                        selected = selected,
                        onClick = { onUpdateClock(clockConfig.copy(style = st)) },
                        label = { Text(st.label, fontSize = 10.sp) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Show Date on Clock",
                    color = p.textPrimary,
                    fontSize = 12.sp
                )
                Switch(
                    checked = clockConfig.showDate,
                    onCheckedChange = { onUpdateClock(clockConfig.copy(showDate = it)) }
                )
            }

            Text(
                text = "Cross-device cloud theme sync is paused to keep Firebase security rules strictly unmodified. Both Android and Web save theme preferences locally.",
                color = p.textMuted,
                fontSize = 10.sp
            )
        }
    }
}

@Composable
fun PremiumSocGauge(
    socPercent: Int?,
    socText: String,
    litSegments: Int,
    statusLabel: String,
    hasProtectionFault: Boolean,
    isCharging: Boolean,
    isDischarging: Boolean,
    isOffline: Boolean = false,
    isStale: Boolean = false
) {
    val p = LocalGigaPowerPalette.current
    val hasValidSoc = socPercent != null && socPercent in 0..100
    val clampedSoc = socPercent?.coerceIn(0, 100) ?: 0
    val isLow = hasValidSoc && clampedSoc <= 15

    // Animate strictly when real incoming SOC changes — zero continuous/infinite loops.
    val targetSweep = if (hasValidSoc) (clampedSoc / 100f) * 270f else 0f
    val animatedSweep by animateFloatAsState(
        targetValue = targetSweep,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "socGaugeSweep"
    )

    val stateIsDegraded = isOffline || isStale || !hasValidSoc

    // State-distinct ring & glow palette (cyan -> emerald default for modern obsidian styling).
    val accentCyan = Color(0xFF06B6D4)
    val accentEmerald = Color(0xFF10B981)
    val accentMint = Color(0xFF34D399)
    val faultRed = Color(0xFFEF4444)
    val faultOrange = Color(0xFFF97316)
    val staleAmber = Color(0xFFF59E0B)

    val (ringStart, ringMid, ringEnd, glowColor, statusColor, effectiveLabel) = when {
        !hasValidSoc -> GaugeVisualTheme(
            p.textMuted.copy(alpha = 0.25f),
            p.textMuted.copy(alpha = 0.25f),
            p.textMuted.copy(alpha = 0.25f),
            Color.Transparent,
            p.textMuted,
            if (isOffline) "OFFLINE" else "NO DATA"
        )
        isOffline -> GaugeVisualTheme(
            p.textMuted.copy(alpha = 0.42f),
            p.textMuted.copy(alpha = 0.34f),
            p.textMuted.copy(alpha = 0.28f),
            Color.Transparent,
            p.textMuted,
            "OFFLINE"
        )
        isStale -> GaugeVisualTheme(
            staleAmber.copy(alpha = 0.65f),
            staleAmber.copy(alpha = 0.50f),
            p.textMuted.copy(alpha = 0.40f),
            staleAmber.copy(alpha = 0.14f),
            staleAmber,
            "STALE"
        )
        hasProtectionFault || isLow -> GaugeVisualTheme(
            faultRed,
            faultOrange,
            faultRed,
            faultRed.copy(alpha = 0.28f),
            faultRed,
            if (hasProtectionFault) "FAULT" else "LOW SOC"
        )
        isCharging -> GaugeVisualTheme(
            accentCyan,
            accentEmerald,
            accentMint,
            accentEmerald.copy(alpha = 0.30f),
            accentMint,
            statusLabel
        )
        isDischarging -> GaugeVisualTheme(
            Color(0xFF22D3EE),
            accentCyan,
            accentEmerald,
            accentCyan.copy(alpha = 0.28f),
            Color(0xFF22D3EE),
            statusLabel
        )
        else -> GaugeVisualTheme(
            Color(0xFF0891B2),
            accentCyan,
            accentEmerald,
            accentCyan.copy(alpha = 0.20f),
            accentCyan,
            statusLabel
        )
    }

    val discTop = if (p.isDark) Color(0xFF091122) else p.surface
    val discBottom = if (p.isDark) Color(0xFF040812) else p.inset
    val trackColor = if (p.isDark) Color(0xFF132038) else p.grid

    val sweepColors = remember(ringStart, ringMid, ringEnd) {
        listOf(ringStart, ringMid, ringEnd, ringEnd, ringStart)
    }

    Box(
        modifier = Modifier.size(152.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val strokeW = 11.dp.toPx()
            val inset = 15.dp.toPx()
            val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
            val startAngle = 135f
            val totalSweep = 270f

            // Subtle dark obsidian recessed dial backdrop for depth and visual hierarchy.
            val dialRadius = (size.minDimension / 2f) - inset - strokeW * 0.55f
            if (dialRadius > 0f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(discTop, discBottom),
                        center = Offset(center.x, center.y - dialRadius * 0.22f),
                        radius = dialRadius * 1.25f
                    ),
                    radius = dialRadius,
                    center = center
                )
                drawCircle(
                    color = p.border.copy(alpha = if (p.isDark) 0.55f else 0.70f),
                    radius = dialRadius,
                    center = center,
                    style = Stroke(width = 1.dp.toPx())
                )
            }

            // Outer hairline 10% step tick marks.
            val tickInset = 5.dp.toPx()
            val tickSize = Size(size.width - tickInset * 2f, size.height - tickInset * 2f)
            val tickStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
            for (i in 0 until 10) {
                val segStart = startAngle + i * (totalSweep / 10f) + 2f
                val lit = hasValidSoc && i < litSegments
                val tickColor = when {
                    !lit -> p.textMuted.copy(alpha = 0.20f)
                    stateIsDegraded -> statusColor.copy(alpha = 0.45f)
                    else -> ringMid.copy(alpha = 0.85f)
                }
                drawArc(
                    color = tickColor,
                    startAngle = segStart,
                    sweepAngle = (totalSweep / 10f) - 4f,
                    useCenter = false,
                    topLeft = Offset(tickInset, tickInset),
                    size = tickSize,
                    style = tickStroke
                )
            }

            // Recessed background track arc with rounded ends.
            drawArc(
                color = trackColor,
                startAngle = startAngle,
                sweepAngle = totalSweep,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokeW, cap = StrokeCap.Round)
            )

            // Active gradient progress sweep with lightweight layered neon glow.
            if (hasValidSoc && animatedSweep > 0.5f) {
                if (glowColor != Color.Transparent) {
                    drawArc(
                        color = glowColor.copy(alpha = glowColor.alpha * 0.45f),
                        startAngle = startAngle,
                        sweepAngle = animatedSweep,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokeW + 10.dp.toPx(), cap = StrokeCap.Round)
                    )
                    drawArc(
                        color = glowColor.copy(alpha = glowColor.alpha * 0.85f),
                        startAngle = startAngle,
                        sweepAngle = animatedSweep,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokeW + 4.dp.toPx(), cap = StrokeCap.Round)
                    )
                }

                // Rotate sweepGradient so the cyan-to-emerald transition begins cleanly at 135 deg.
                rotate(degrees = startAngle - 4f, pivot = center) {
                    drawArc(
                        brush = Brush.sweepGradient(colors = sweepColors, center = center),
                        startAngle = 4f,
                        sweepAngle = animatedSweep,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokeW, cap = StrokeCap.Round)
                    )
                }

                // Subtle specular highlight dot at the active arc leading edge when live.
                if (!stateIsDegraded) {
                    val endRad = (startAngle + animatedSweep) * (PI / 180.0)
                    val arcRadius = arcSize.width / 2f
                    val tipX = center.x + (arcRadius * kotlin.math.cos(endRad)).toFloat()
                    val tipY = center.y + (arcRadius * sin(endRad)).toFloat()
                    drawCircle(
                        color = Color.White.copy(alpha = 0.78f),
                        radius = strokeW * 0.22f,
                        center = Offset(tipX, tipY)
                    )
                }
            }
        }

        // Balanced central hierarchy: crisp vector battery icon, large SOC%, status label.
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            SocCenterBatteryIcon(
                fillFraction = if (hasValidSoc) (clampedSoc / 100f) else 0f,
                accentColor = statusColor,
                fillEndColor = ringEnd,
                isCharging = isCharging && hasValidSoc && !isOffline && !isStale,
                isUnavailable = !hasValidSoc || isOffline,
                isStale = isStale && !isOffline,
                hasFault = hasProtectionFault && hasValidSoc && !isOffline,
                trackOutlineColor = p.textMuted.copy(alpha = 0.55f)
            )
            Text(
                text = if (hasValidSoc) socText else "--%",
                color = if (stateIsDegraded) p.textPrimary.copy(alpha = 0.70f) else p.textPrimary,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 30.sp,
                letterSpacing = (-0.5).sp,
                maxLines = 1
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(statusColor.copy(alpha = if (p.isDark) 0.16f else 0.12f))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = effectiveLabel,
                    color = statusColor,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 8.sp,
                    letterSpacing = 0.9.sp,
                    maxLines = 1
                )
            }
        }
    }
}

private data class GaugeVisualTheme(
    val start: Color,
    val mid: Color,
    val end: Color,
    val glow: Color,
    val status: Color,
    val label: String
)

/**
 * Lightweight native Canvas battery glyph displayed in the center of [PremiumSocGauge].
 * Reflects real fill fraction and charging / fault / stale / offline states with zero extra assets.
 */
@Composable
private fun SocCenterBatteryIcon(
    fillFraction: Float,
    accentColor: Color,
    fillEndColor: Color,
    isCharging: Boolean,
    isUnavailable: Boolean,
    isStale: Boolean,
    hasFault: Boolean,
    trackOutlineColor: Color
) {
    Canvas(modifier = Modifier.size(width = 24.dp, height = 13.dp)) {
        val w = size.width
        val h = size.height
        val capW = 2.5.dp.toPx()
        val bodyW = w - capW - 1.5.dp.toPx()
        val strokeW = 1.3.dp.toPx()
        val radius = CornerRadius(2.2.dp.toPx(), 2.2.dp.toPx())
        val outlineColor = if (isUnavailable) trackOutlineColor.copy(alpha = 0.45f) else accentColor.copy(alpha = 0.9f)

        // Outer battery shell
        drawRoundRect(
            color = outlineColor,
            topLeft = Offset(strokeW / 2f, strokeW / 2f),
            size = Size(bodyW - strokeW, h - strokeW),
            cornerRadius = radius,
            style = Stroke(width = strokeW)
        )
        // Positive terminal cap
        drawRoundRect(
            color = outlineColor,
            topLeft = Offset(bodyW + 0.8.dp.toPx(), h * 0.28f),
            size = Size(capW, h * 0.44f),
            cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx())
        )

        // Internal real SOC fill bar (hidden when unavailable)
        if (!isUnavailable && fillFraction > 0f) {
            val pad = strokeW + 1.4.dp.toPx()
            val maxFillW = (bodyW - pad * 2f).coerceAtLeast(0f)
            val fillW = maxFillW * fillFraction.coerceIn(0f, 1f)
            if (fillW > 0f) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = if (isStale) {
                            listOf(accentColor.copy(alpha = 0.55f), accentColor.copy(alpha = 0.40f))
                        } else {
                            listOf(accentColor, fillEndColor)
                        }
                    ),
                    topLeft = Offset(pad, pad),
                    size = Size(fillW, (h - pad * 2f).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx())
                )
            }
        }

        // Crisp lightning bolt overlay when actively charging
        if (isCharging) {
            val cx = bodyW * 0.52f
            val cy = h * 0.5f
            val bolt = Path().apply {
                moveTo(cx + 1.5.dp.toPx(), cy - 4.dp.toPx())
                lineTo(cx - 2.2.dp.toPx(), cy + 0.4.dp.toPx())
                lineTo(cx + 0.2.dp.toPx(), cy + 0.4.dp.toPx())
                lineTo(cx - 1.5.dp.toPx(), cy + 4.dp.toPx())
                lineTo(cx + 2.3.dp.toPx(), cy - 0.5.dp.toPx())
                lineTo(cx - 0.1.dp.toPx(), cy - 0.5.dp.toPx())
                close()
            }
            drawPath(bolt, color = Color.White.copy(alpha = 0.95f))
        } else if (hasFault) {
            val cx = bodyW * 0.5f
            drawLine(
                color = Color.White.copy(alpha = 0.92f),
                start = Offset(cx, h * 0.27f),
                end = Offset(cx, h * 0.58f),
                strokeWidth = 1.4.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.92f),
                radius = 0.9.dp.toPx(),
                center = Offset(cx, h * 0.74f)
            )
        }
    }
}

@Composable
fun InteractiveTelemetryGraphsCard(
    samples: List<TelemetryHistorySample>,
    preferences: GraphPreferences,
    onUpdatePreferences: (GraphPreferences) -> Unit,
    nowWallMs: Long
) {
    val p = LocalGigaPowerPalette.current
    val filtered = remember(samples, preferences.range, nowWallMs / 5000L) {
        GraphHistoryFilter.filterByRange(samples, preferences.range, nowWallMs)
    }
    var selectedIdx by remember(filtered.size, preferences.metric, preferences.range) {
        mutableStateOf<Int?>(null)
    }

    val cellCount = remember(filtered) {
        val firstWithCells = filtered.firstOrNull { it.cellVoltagesV.isNotEmpty() }
        min(8, firstWithCells?.cellVoltagesV?.size ?: 8)
    }

    val timeFmt = remember(preferences.range) {
        when (preferences.range) {
            GraphRange.D7 -> SimpleDateFormat("MMM d", Locale.getDefault())
            GraphRange.H24 -> SimpleDateFormat("HH:mm", Locale.getDefault())
            else -> SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        }
    }

    val visibleCells = (1..cellCount).filter { it !in preferences.hiddenCells }

    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Interactive Live Graphs",
                        color = p.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "${filtered.size} genuine sample(s) · Range: ${preferences.range.label}",
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp
                    )
                }
            }

            // Metric selector row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GraphMetric.entries.forEach { m ->
                    FilterChip(
                        selected = preferences.metric == m,
                        onClick = { onUpdatePreferences(preferences.copy(metric = m)) },
                        label = { Text(m.label, fontSize = 10.sp) }
                    )
                }
            }

            // Time range selector row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GraphRange.entries.forEach { r ->
                    FilterChip(
                        selected = preferences.range == r,
                        onClick = { onUpdatePreferences(preferences.copy(range = r)) },
                        label = { Text(r.label, fontSize = 10.sp) }
                    )
                }
            }

            // Cell visibility toggles when Cells metric is active
            if (preferences.metric == GraphMetric.CELLS) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    (1..cellCount).forEach { cellNum ->
                        val hidden = cellNum in preferences.hiddenCells
                        val color = GigaPowerThemes.cellSeriesColors[(cellNum - 1) % GigaPowerThemes.cellSeriesColors.size]
                        Surface(
                            modifier = Modifier.clickable {
                                val nextHidden = if (hidden) {
                                    preferences.hiddenCells - cellNum
                                } else {
                                    preferences.hiddenCells + cellNum
                                }
                                onUpdatePreferences(preferences.copy(hiddenCells = nextHidden))
                            },
                            shape = RoundedCornerShape(6.dp),
                            color = if (hidden) Color.Transparent else color.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, if (hidden) p.border else color)
                        ) {
                            Text(
                                text = "C$cellNum",
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                color = if (hidden) p.textMuted else color,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            )
                        }
                    }
                    if (preferences.hiddenCells.isNotEmpty()) {
                        TextButton(
                            onClick = { onUpdatePreferences(preferences.copy(hiddenCells = emptySet())) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("Show All", fontSize = 10.sp, color = p.accent)
                        }
                    }
                }
            }

            if (filtered.size < 2) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .background(p.inset, RoundedCornerShape(10.dp))
                        .border(1.dp, p.border, RoundedCornerShape(10.dp))
                        .padding(14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (filtered.isEmpty()) {
                                "No genuine BMS history in this ${preferences.range.label} window"
                            } else {
                                "1 genuine sample received — waiting for next packet"
                            },
                            color = p.textPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp
                        )
                        Text(
                            text = "Graphs plot strictly real JK BMS frames with zero fake or interpolated data.",
                            color = p.textMuted,
                            fontSize = 10.sp
                        )
                    }
                }
            } else {
                val (minVal, maxVal, avgVal) = remember(filtered, preferences.metric, visibleCells) {
                    val values = ArrayList<Double>()
                    if (preferences.metric == GraphMetric.CELLS) {
                        filtered.forEach { s ->
                            visibleCells.forEach { cn ->
                                s.cellVoltagesV.getOrNull(cn - 1)?.let { values.add(it) }
                            }
                        }
                    } else {
                        filtered.forEach { s ->
                            values.add(readMetricValue(s, preferences.metric))
                        }
                    }
                    if (values.isEmpty()) {
                        Triple(0.0, 100.0, 0.0)
                    } else {
                        val rMin = values.minOrNull() ?: 0.0
                        val rMax = values.maxOrNull() ?: 100.0
                        val avg = values.average()
                        Triple(rMin, rMax, avg)
                    }
                }

                val minSpan = when (preferences.metric) {
                    GraphMetric.SOC -> 2.0
                    GraphMetric.CELLS -> 0.02
                    GraphMetric.DELTA -> 5.0
                    else -> 0.1
                }
                val span = max(minSpan, maxVal - minVal)
                val dMin = minVal - span * 0.12
                val dMax = maxVal + span * 0.12
                val dSpan = max(0.0001, dMax - dMin)

                val minTs = filtered.first().timestampMs
                val maxTs = filtered.last().timestampMs
                val tsSpan = max(1L, maxTs - minTs)

                val lineColor = when (preferences.metric) {
                    GraphMetric.SOC -> p.accent
                    GraphMetric.VOLTAGE -> p.accent2
                    GraphMetric.CURRENT -> p.positive
                    GraphMetric.POWER -> p.accent
                    GraphMetric.DELTA -> p.warning
                    GraphMetric.CELLS -> p.accent
                }

                // Min / Avg / Max summary row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(p.inset, RoundedCornerShape(8.dp))
                        .border(1.dp, p.border, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "MIN ${formatMetricValue(minVal, preferences.metric)}",
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                    Text(
                        text = "AVG ${formatMetricValue(avgVal, preferences.metric)}",
                        color = p.accent,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp
                    )
                    Text(
                        text = "MAX ${formatMetricValue(maxVal, preferences.metric)}",
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                }

                // Tap-to-inspect chart canvas
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Y-axis labels
                    Column(
                        modifier = Modifier
                            .width(48.dp)
                            .height(170.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.End
                    ) {
                        Text(
                            text = formatAxisLabel(dMax, preferences.metric),
                            color = p.textMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp
                        )
                        Text(
                            text = formatAxisLabel((dMin + dMax) / 2.0, preferences.metric),
                            color = p.textMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp
                        )
                        Text(
                            text = formatAxisLabel(dMin, preferences.metric),
                            color = p.textMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp
                        )
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    Canvas(
                        modifier = Modifier
                            .weight(1f)
                            .height(170.dp)
                            .background(p.inset, RoundedCornerShape(8.dp))
                            .border(1.dp, p.border, RoundedCornerShape(8.dp))
                            .pointerInput(filtered) {
                                detectTapGestures { offset ->
                                    if (size.width <= 0) return@detectTapGestures
                                    val ratio = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                    val idx = (ratio * (filtered.size - 1)).roundToInt()
                                        .coerceIn(0, filtered.size - 1)
                                    selectedIdx = idx
                                }
                            }
                    ) {
                        val pad = 10f
                        val w = (size.width - pad * 2f).coerceAtLeast(1f)
                        val h = (size.height - pad * 2f).coerceAtLeast(1f)

                        // Horizontal dashed gridlines
                        val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                        for (step in 0..2) {
                            val y = pad + (step / 2f) * h
                            drawLine(
                                color = p.grid,
                                start = Offset(pad, y),
                                end = Offset(pad + w, y),
                                strokeWidth = 1f,
                                pathEffect = dash
                            )
                        }

                        if (preferences.metric == GraphMetric.CELLS) {
                            visibleCells.forEach { cellNum ->
                                val seriesColor = GigaPowerThemes.cellSeriesColors[(cellNum - 1) % GigaPowerThemes.cellSeriesColors.size]
                                val pts = ArrayList<Offset>(filtered.size)
                                filtered.forEach { s ->
                                    val v = s.cellVoltagesV.getOrNull(cellNum - 1) ?: return@forEach
                                    val x = pad + ((s.timestampMs - minTs).toFloat() / tsSpan.toFloat()) * w
                                    val y = pad + h - (((v - dMin) / dSpan).toFloat().coerceIn(0f, 1f) * h)
                                    pts.add(Offset(x, y))
                                }
                                if (pts.size >= 2) {
                                    val path = buildClampedSmoothPath(pts)
                                    drawPath(
                                        path = path,
                                        color = seriesColor,
                                        style = Stroke(width = 2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                                    )
                                }
                            }
                        } else {
                            val pts = ArrayList<Offset>(filtered.size)
                            filtered.forEach { s ->
                                val v = readMetricValue(s, preferences.metric)
                                val x = pad + ((s.timestampMs - minTs).toFloat() / tsSpan.toFloat()) * w
                                val y = pad + h - (((v - dMin) / dSpan).toFloat().coerceIn(0f, 1f) * h)
                                pts.add(Offset(x, y))
                            }
                            if (pts.size >= 2) {
                                val linePath = buildClampedSmoothPath(pts)
                                val areaPath = Path().apply {
                                    addPath(linePath)
                                    lineTo(pts.last().x, pad + h)
                                    lineTo(pts.first().x, pad + h)
                                    close()
                                }
                                drawPath(
                                    path = areaPath,
                                    brush = Brush.verticalGradient(
                                        colors = listOf(
                                            lineColor.copy(alpha = 0.28f),
                                            lineColor.copy(alpha = 0.04f),
                                            Color.Transparent
                                        ),
                                        startY = pad,
                                        endY = pad + h
                                    )
                                )
                                drawPath(
                                    path = linePath,
                                    color = lineColor,
                                    style = Stroke(width = 3f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                                )
                            }
                        }

                        // Highlight tapped sample
                        val sIdx = selectedIdx
                        if (sIdx != null && sIdx in filtered.indices) {
                            val sample = filtered[sIdx]
                            val x = pad + ((sample.timestampMs - minTs).toFloat() / tsSpan.toFloat()) * w
                            drawLine(
                                color = p.textPrimary.copy(alpha = 0.55f),
                                start = Offset(x, pad),
                                end = Offset(x, pad + h),
                                strokeWidth = 1.5f
                            )
                            if (preferences.metric != GraphMetric.CELLS) {
                                val v = readMetricValue(sample, preferences.metric)
                                val y = pad + h - (((v - dMin) / dSpan).toFloat().coerceIn(0f, 1f) * h)
                                drawCircle(
                                    color = lineColor,
                                    radius = 5.5f,
                                    center = Offset(x, y)
                                )
                            }
                        }
                    }
                }

                // X-axis start/end timestamps
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 54.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = timeFmt.format(Date(minTs)),
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp
                    )
                    Text(
                        text = timeFmt.format(Date(maxTs)),
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp
                    )
                }

                // Tapped sample readout
                val sIdx = selectedIdx
                if (sIdx != null && sIdx in filtered.indices) {
                    val sample = filtered[sIdx]
                    val readout = if (preferences.metric == GraphMetric.CELLS) {
                        val parts = visibleCells.take(4).mapNotNull { cn ->
                            sample.cellVoltagesV.getOrNull(cn - 1)?.let { "C$cn=${String.format(Locale.US, "%.3f", it)}V" }
                        }
                        parts.joinToString(" · ")
                    } else {
                        "${preferences.metric.label}: ${formatMetricValue(readMetricValue(sample, preferences.metric), preferences.metric)}"
                    }
                    Text(
                        text = "${timeFmt.format(Date(sample.timestampMs))} (#${sample.sequenceNumber}) — $readout",
                        color = p.textPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                }
            }
        }
    }
}

private fun readMetricValue(s: TelemetryHistorySample, metric: GraphMetric): Double = when (metric) {
    GraphMetric.SOC -> s.socPercent
    GraphMetric.VOLTAGE -> s.packVoltageV
    GraphMetric.CURRENT -> s.packCurrentA
    GraphMetric.POWER -> s.packPowerW
    GraphMetric.DELTA -> s.cellDiffMv
    GraphMetric.CELLS -> s.cellVoltagesV.average().takeIf { !it.isNaN() } ?: 0.0
}

private fun formatMetricValue(v: Double, metric: GraphMetric): String {
    val pattern = "%.${metric.decimals}f"
    val sign = if (metric == GraphMetric.CURRENT && v > 0) "+" else ""
    val num = if (metric == GraphMetric.POWER) abs(v) else v
    return "$sign${String.format(Locale.US, pattern, num)} ${metric.unit}"
}

private fun formatAxisLabel(v: Double, metric: GraphMetric): String {
    val pattern = when (metric) {
        GraphMetric.CELLS -> "%.3f"
        GraphMetric.VOLTAGE, GraphMetric.CURRENT -> "%.1f"
        else -> "%.0f"
    }
    return String.format(Locale.US, pattern, v)
}

/**
 * Builds a smooth cubic Bezier curve through genuine telemetry samples using
 * horizontal midpoint control points so rendered lines never overshoot real values.
 */
private fun buildClampedSmoothPath(points: List<Offset>): Path {
    val path = Path()
    if (points.isEmpty()) return path
    path.moveTo(points.first().x, points.first().y)
    for (i in 0 until points.size - 1) {
        val p0 = points[i]
        val p1 = points[i + 1]
        val midX = (p0.x + p1.x) * 0.5f
        path.cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
    }
    return path
}

/**
 * GPU-friendly native Jetpack Compose metallic vertical battery visualization.
 * Positioned immediately to the left of PremiumSocGauge on the same horizontal row.
 * Infinite wave/particle animations only run while genuinely charging or discharging
 * to keep Android 10 CPU and battery consumption minimal when idle or offline.
 */
@Composable
fun FuturisticVerticalBattery(
    socPercent: Int?,
    isCharging: Boolean,
    isDischarging: Boolean,
    hasProtectionFault: Boolean,
    modifier: Modifier = Modifier
) {
    val p = LocalGigaPowerPalette.current
    val fillFraction = (socPercent?.coerceIn(0, 100) ?: 0) / 100f
    val dynamicColor = socPercent?.let { value ->
        SocGaugeColor.argbForSoc(value.toDouble())?.let { Color(it) }
    }
    val energyTopColor = when {
        socPercent == null -> p.textMuted.copy(alpha = 0.25f)
        hasProtectionFault -> p.danger
        dynamicColor != null -> dynamicColor
        else -> p.positive
    }
    val energyBottomColor = when {
        socPercent == null -> p.textMuted.copy(alpha = 0.12f)
        hasProtectionFault -> Color(0xFF991B1B)
        isCharging -> Color(0xFF047857)
        else -> energyTopColor.copy(alpha = 0.72f)
    }
    val edgeGlowColor = when {
        hasProtectionFault -> p.danger.copy(alpha = 0.85f)
        isCharging -> Color(0xFF22D3EE)
        isDischarging -> p.accent.copy(alpha = 0.9f)
        socPercent != null -> Color(0xFF06B6D4).copy(alpha = 0.58f)
        else -> p.border
    }

    val animateActive = socPercent != null && (isCharging || isDischarging)
    val phaseState = if (animateActive) {
        val transition = rememberInfiniteTransition(label = "battery_energy_motion")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "battery_phase"
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }

    val chamberBg = if (p.isDark) Color(0xFF060E18) else Color(0xFF0F172A)
    val casingLight = if (p.isDark) Color(0xFF475569) else Color(0xFFCBD5E1)
    val casingMid = if (p.isDark) Color(0xFF1E293B) else Color(0xFF94A3B8)
    val casingDark = if (p.isDark) Color(0xFF0F172A) else Color(0xFF64748B)
    val statusBadge = when {
        socPercent == null -> "OFF"
        hasProtectionFault -> "ALM"
        isCharging -> "CHG"
        isDischarging -> "DSG"
        else -> "IDLE"
    }

    Box(
        modifier = modifier
            .width(76.dp)
            .height(134.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val phase = phaseState.value

            // Machined top terminal cap
            val capWidth = w * 0.42f
            val capHeight = 9f
            val capLeft = (w - capWidth) * 0.5f
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(casingDark, casingLight, casingMid, casingDark),
                    startX = capLeft,
                    endX = capLeft + capWidth
                ),
                topLeft = Offset(capLeft, 1f),
                size = Size(capWidth, capHeight),
                cornerRadius = CornerRadius(4f, 4f)
            )

            // Outer brushed metallic casing
            val bodyTop = capHeight + 1f
            val bodyHeight = h - bodyTop - 2f
            val bodyLeft = 4f
            val bodyWidth = w - 8f
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(casingDark, casingLight, casingMid, casingDark),
                    startX = bodyLeft,
                    endX = bodyLeft + bodyWidth
                ),
                topLeft = Offset(bodyLeft, bodyTop),
                size = Size(bodyWidth, bodyHeight),
                cornerRadius = CornerRadius(14f, 14f)
            )

            // Cyan/emerald metallic edge lighting rail
            drawRoundRect(
                color = edgeGlowColor,
                topLeft = Offset(bodyLeft, bodyTop),
                size = Size(bodyWidth, bodyHeight),
                cornerRadius = CornerRadius(14f, 14f),
                style = Stroke(width = 2.2f)
            )

            // Inner dark glass energy chamber
            val innerPad = 6f
            val chamberLeft = bodyLeft + innerPad
            val chamberTop = bodyTop + innerPad
            val chamberW = (bodyWidth - innerPad * 2f).coerceAtLeast(1f)
            val chamberH = (bodyHeight - innerPad * 2f).coerceAtLeast(1f)
            drawRoundRect(
                color = chamberBg,
                topLeft = Offset(chamberLeft, chamberTop),
                size = Size(chamberW, chamberH),
                cornerRadius = CornerRadius(9f, 9f)
            )

            // Energy liquid fill height & subtle meniscus wave
            if (socPercent != null && fillFraction > 0.01f) {
                val fillH = (chamberH * fillFraction).coerceIn(6f, chamberH)
                val fillTop = chamberTop + chamberH - fillH
                val waveAmp = if (animateActive) 3.2f else 0f

                val fillPath = Path().apply {
                    moveTo(chamberLeft, chamberTop + chamberH)
                    lineTo(chamberLeft, fillTop)
                    val segments = 14
                    for (i in 0..segments) {
                        val t = i.toFloat() / segments.toFloat()
                        val x = chamberLeft + chamberW * t
                        val wave = if (waveAmp > 0f) {
                            sin((t * 2.0 * PI) + (phase * 2.0 * PI)).toFloat() * waveAmp
                        } else {
                            0f
                        }
                        val y = (fillTop + wave).coerceIn(chamberTop, chamberTop + chamberH)
                        lineTo(x, y)
                    }
                    lineTo(chamberLeft + chamberW, chamberTop + chamberH)
                    close()
                }
                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(energyTopColor, energyBottomColor),
                        startY = fillTop,
                        endY = chamberTop + chamberH
                    )
                )

                // Bright meniscus top highlight
                drawLine(
                    color = Color.White.copy(alpha = 0.55f),
                    start = Offset(chamberLeft + 3f, fillTop.coerceIn(chamberTop + 2f, chamberTop + chamberH - 2f)),
                    end = Offset(chamberLeft + chamberW - 3f, fillTop.coerceIn(chamberTop + 2f, chamberTop + chamberH - 2f)),
                    strokeWidth = 2f,
                    cap = StrokeCap.Round
                )

                // Lightweight directional energy particles (only when charging/discharging)
                if (animateActive) {
                    val particleCount = 5
                    for (i in 0 until particleCount) {
                        val seed = (i * 0.21f + phase) % 1f
                        val travel = if (isCharging) (1f - seed) else seed
                        val py = fillTop + 6f + travel * (fillH - 12f).coerceAtLeast(1f)
                        val px = chamberLeft + chamberW * (0.20f + (i % 3) * 0.30f) +
                            sin((phase * 2.0 * PI) + i).toFloat() * 3.5f
                        val alpha = (sin(seed * PI).toFloat() * 0.78f).coerceIn(0f, 0.85f)
                        drawCircle(
                            color = Color.White.copy(alpha = alpha),
                            radius = 2.6f + (i % 2) * 1.1f,
                            center = Offset(px.coerceIn(chamberLeft + 4f, chamberLeft + chamberW - 4f), py)
                        )
                    }
                }
            }

            // Subtle 20% horizontal measurement ticks across inner chamber
            for (step in 1..4) {
                val ty = chamberTop + chamberH * (step / 5f)
                drawLine(
                    color = Color.White.copy(alpha = 0.18f),
                    start = Offset(chamberLeft + 4f, ty),
                    end = Offset(chamberLeft + chamberW - 4f, ty),
                    strokeWidth = 1f
                )
            }

            // Vertical glass reflection highlight on left rail
            drawLine(
                color = Color.White.copy(alpha = 0.16f),
                start = Offset(chamberLeft + 5f, chamberTop + 8f),
                end = Offset(chamberLeft + 5f, chamberTop + chamberH - 8f),
                strokeWidth = 2.5f,
                cap = StrokeCap.Round
            )
        }

        // Crisp mini mode indicator at bottom of casing
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xB8020617))
                .border(0.5.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(4.dp))
                .padding(horizontal = 5.dp, vertical = 1.dp)
        ) {
            Text(
                text = statusBadge,
                color = when {
                    hasProtectionFault -> p.danger
                    isCharging -> Color(0xFF34D399)
                    isDischarging -> Color(0xFF38BDF8)
                    else -> Color(0xFFCBD5E1)
                },
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 8.sp
            )
        }
    }
}

/**
 * Compact mobile-friendly 3-node energy flow schematic driven strictly by live JK BMS data.
 * Uses compositor-cheap Canvas path pulses only when current is actively flowing.
 */
@Composable
fun EnergyFlowSchematicCard(
    socPercent: Int?,
    socText: String,
    packPowerText: String,
    packCurrentA: Double?,
    chargeMosfetOn: Boolean?,
    dischargeMosfetOn: Boolean?,
    mosfetTempText: String,
    cycleValueText: String,
    cycleStatusLabel: String
) {
    val p = LocalGigaPowerPalette.current
    val isCharging = (packCurrentA ?: 0.0) > 0.15
    val isDischarging = (packCurrentA ?: 0.0) < -0.15
    val flowActive = isCharging || isDischarging

    val pulseProgress = if (flowActive) {
        val transition = rememberInfiniteTransition(label = "energy_flow_pulse")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1500, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "flow_t"
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }

    val chargeColor = if (chargeMosfetOn == true) p.positive else if (chargeMosfetOn == false) p.danger else p.textMuted
    val dischargeColor = if (dischargeMosfetOn == true) p.accent else if (dischargeMosfetOn == false) p.danger else p.textMuted
    val activeConduitColor = when {
        isCharging -> p.positive
        isDischarging -> p.accent
        else -> p.border
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(1.dp, p.border)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Live Energy Flow",
                    color = p.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
                Text(
                    text = when {
                        isCharging -> "CHARGING"
                        isDischarging -> "DISCHARGING"
                        socPercent != null -> "STANDBY"
                        else -> "OFFLINE"
                    },
                    color = activeConduitColor,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                EnergyFlowNode(
                    modifier = Modifier.weight(1f),
                    title = "CHARGE",
                    value = when (chargeMosfetOn) {
                        true -> "MOS ON"
                        false -> "MOS OFF"
                        null -> "--"
                    },
                    accent = chargeColor,
                    highlighted = isCharging
                )

                // Left conduit: Charge -> Pack
                Canvas(
                    modifier = Modifier
                        .width(24.dp)
                        .height(14.dp)
                ) {
                    val cy = size.height * 0.5f
                    val color = if (isCharging) p.positive else p.border
                    drawLine(
                        color = color.copy(alpha = if (isCharging) 0.85f else 0.55f),
                        start = Offset(0f, cy),
                        end = Offset(size.width, cy),
                        strokeWidth = if (isCharging) 3f else 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f), 0f)
                    )
                    if (isCharging) {
                        val px = size.width * pulseProgress.value
                        drawCircle(color = p.positive, radius = 4f, center = Offset(px, cy))
                    }
                }

                EnergyFlowNode(
                    modifier = Modifier.weight(1.15f),
                    title = "PACK CORE",
                    value = socText,
                    subtitle = packPowerText,
                    accent = socPercent?.let { s ->
                        SocGaugeColor.argbForSoc(s.toDouble())?.let { Color(it) }
                    } ?: p.textMuted,
                    highlighted = flowActive
                )

                // Right conduit: Pack -> Load
                Canvas(
                    modifier = Modifier
                        .width(24.dp)
                        .height(14.dp)
                ) {
                    val cy = size.height * 0.5f
                    val color = if (isDischarging) p.accent else p.border
                    drawLine(
                        color = color.copy(alpha = if (isDischarging) 0.85f else 0.55f),
                        start = Offset(0f, cy),
                        end = Offset(size.width, cy),
                        strokeWidth = if (isDischarging) 3f else 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f), 0f)
                    )
                    if (isDischarging) {
                        val px = size.width * pulseProgress.value
                        drawCircle(color = p.accent, radius = 4f, center = Offset(px, cy))
                    }
                }

                EnergyFlowNode(
                    modifier = Modifier.weight(1f),
                    title = "LOAD",
                    value = when (dischargeMosfetOn) {
                        true -> "MOS ON"
                        false -> "MOS OFF"
                        null -> "--"
                    },
                    accent = dischargeColor,
                    highlighted = isDischarging
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(p.inset, RoundedCornerShape(8.dp))
                    .border(1.dp, p.border, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "MOS Temp: $mosfetTempText",
                    color = p.textMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
                Text(
                    text = "Cycles: $cycleValueText ($cycleStatusLabel)",
                    color = p.textPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun EnergyFlowNode(
    modifier: Modifier,
    title: String,
    value: String,
    accent: Color,
    highlighted: Boolean,
    subtitle: String? = null
) {
    val p = LocalGigaPowerPalette.current
    Column(
        modifier = modifier
            .background(p.inset, RoundedCornerShape(10.dp))
            .border(
                width = if (highlighted) 1.5.dp else 1.dp,
                color = if (highlighted) accent.copy(alpha = 0.8f) else p.border,
                shape = RoundedCornerShape(10.dp)
            )
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = title,
            color = p.textMuted,
            fontFamily = FontFamily.Monospace,
            fontSize = 8.sp,
            maxLines = 1
        )
        Text(
            text = value,
            color = if (highlighted) accent else p.textPrimary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                color = p.textMuted,
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

