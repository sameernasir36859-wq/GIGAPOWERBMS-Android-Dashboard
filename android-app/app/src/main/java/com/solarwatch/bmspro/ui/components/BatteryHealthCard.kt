package com.solarwatch.bmspro.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Balance
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.solarwatch.bmspro.ui.theme.LocalGigaPowerPalette
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Premium dark obsidian, cyan & emerald Battery Health & Cell Balance Monitor.
 *
 * Displays genuine 8S JK BMS cell voltages as compact animated horizontal bars, highlights
 * highest/lowest cells, computes real delta mV, reflects pack-level balancing telemetry,
 * evaluates real configured BMS protection thresholds, and clearly indicates stale/offline/unavailable
 * states without fabricating SOH percentages or per-cell temperatures.
 */
@Composable
fun BatteryHealthCard(
    assessment: BatteryHealthAssessment,
    modifier: Modifier = Modifier
) {
    val p = LocalGigaPowerPalette.current
    var expanded by remember { mutableStateOf(false) }

    val cyan = Color(0xFF06B6D4)
    val emerald = Color(0xFF10B981)
    val mint = Color(0xFF34D399)
    val amber = Color(0xFFF59E0B)
    val red = Color(0xFFEF4444)

    val statusColor = when (assessment.overallStatus) {
        BatteryHealthStatus.NORMAL -> emerald
        BatteryHealthStatus.WARNING -> amber
        BatteryHealthStatus.CRITICAL -> red
        BatteryHealthStatus.STALE -> amber.copy(alpha = 0.85f)
        BatteryHealthStatus.OFFLINE -> p.textMuted
        BatteryHealthStatus.UNAVAILABLE -> p.textMuted
    }

    val statusIcon = when (assessment.overallStatus) {
        BatteryHealthStatus.NORMAL -> Icons.Rounded.CheckCircle
        BatteryHealthStatus.WARNING -> Icons.Rounded.WarningAmber
        BatteryHealthStatus.CRITICAL -> Icons.Rounded.BatteryAlert
        BatteryHealthStatus.STALE -> Icons.Rounded.Schedule
        BatteryHealthStatus.OFFLINE -> Icons.Rounded.CloudOff
        BatteryHealthStatus.UNAVAILABLE -> Icons.Rounded.ErrorOutline
    }

    val cardBg = if (p.isDark) Color(0xFF080F1E) else p.surface
    val cardBorder = when (assessment.overallStatus) {
        BatteryHealthStatus.CRITICAL -> red.copy(alpha = 0.75f)
        BatteryHealthStatus.WARNING -> amber.copy(alpha = 0.60f)
        BatteryHealthStatus.NORMAL -> cyan.copy(alpha = 0.35f)
        else -> p.border
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(1.dp, cardBorder),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. Header with status badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(statusColor.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = statusIcon,
                            contentDescription = assessment.overallStatus.label,
                            tint = statusColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Battery Health & Cell Balance",
                            color = p.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = assessment.statusSummary,
                            color = if (assessment.overallStatus == BatteryHealthStatus.NORMAL) p.textMuted else statusColor,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(statusColor.copy(alpha = 0.16f))
                        .border(1.dp, statusColor.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = assessment.overallStatus.label,
                        color = statusColor,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        letterSpacing = 0.6.sp
                    )
                }
            }

            // 2. Real Summary KPI Strip (Delta mV, Lowest, Highest, Balancer)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HealthMetricPill(
                    modifier = Modifier.weight(1f),
                    label = "Δ SPREAD",
                    value = assessment.deltaMv?.let { "${it.roundToInt()} mV" } ?: "--",
                    accent = when {
                        assessment.overallStatus == BatteryHealthStatus.STALE ||
                            assessment.overallStatus == BatteryHealthStatus.OFFLINE -> statusColor
                        BatteryHealthEvaluator.isAbnormalSpreadDelta(assessment.deltaMv, assessment.thresholds) -> amber
                        assessment.deltaMv != null -> cyan
                        else -> p.textMuted
                    }
                )
                HealthMetricPill(
                    modifier = Modifier.weight(1f),
                    label = "LOW${assessment.minCellNumber?.let { " C$it" } ?: ""}",
                    value = assessment.minV?.let { String.format(Locale.US, "%.3fV", it) } ?: "--",
                    accent = if (assessment.minV != null) amber else p.textMuted
                )
                HealthMetricPill(
                    modifier = Modifier.weight(1f),
                    label = "HIGH${assessment.maxCellNumber?.let { " C$it" } ?: ""}",
                    value = assessment.maxV?.let { String.format(Locale.US, "%.3fV", it) } ?: "--",
                    accent = if (assessment.maxV != null) mint else p.textMuted
                )
                HealthMetricPill(
                    modifier = Modifier.weight(1f),
                    label = "BALANCE",
                    value = when {
                        assessment.isBalancingActive -> assessment.balancingCurrentA?.let {
                            String.format(Locale.US, "%.2fA", it)
                        } ?: "ACTIVE"
                        assessment.balancerEnabled == true -> "ARMED"
                        assessment.balancerEnabled == false -> "OFF"
                        else -> "--"
                    },
                    accent = if (assessment.isBalancingActive) cyan else p.textMuted
                )
            }

            // 3. Compact 8-Cell Horizontal Voltage Bars
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (p.isDark) Color(0xFF050A14) else p.inset)
                    .border(1.dp, p.border.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "CELL VOLTAGES (${assessment.validCellCount}/8 LIVE)",
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 9.sp,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = assessment.avgV?.let { "AVG ${String.format(Locale.US, "%.3fV", it)}" } ?: "AVG --",
                        color = cyan,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        fontSize = 9.sp
                    )
                }

                assessment.cells.forEach { cell ->
                    CellVoltageBarRow(
                        cell = cell,
                        cyan = cyan,
                        emerald = emerald,
                        amber = amber,
                        red = red,
                        muted = p.textMuted,
                        textPrimary = p.textPrimary,
                        trackBg = if (p.isDark) Color(0xFF121E34) else p.border.copy(alpha = 0.35f)
                    )
                }
            }

            // 4. Intelligent Threshold Warnings (shown only when real warnings exist)
            if (assessment.warnings.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    assessment.warnings.forEach { warn ->
                        val wColor = if (warn.severity == BatteryHealthStatus.CRITICAL) red else amber
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(wColor.copy(alpha = 0.12f))
                                .border(1.dp, wColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Icon(
                                imageVector = if (warn.severity == BatteryHealthStatus.CRITICAL) {
                                    Icons.Rounded.BatteryAlert
                                } else {
                                    Icons.Rounded.WarningAmber
                                },
                                contentDescription = warn.category,
                                tint = wColor,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "${warn.category}: ${warn.message}",
                                color = wColor,
                                fontSize = 10.sp,
                                lineHeight = 14.sp
                            )
                        }
                    }
                }
            }

            // 5. Compact Expandable Details Toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.inset)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Balance,
                        contentDescription = null,
                        tint = cyan,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = if (expanded) "Hide Cell & Threshold Details" else "View Cell, Thermal & Threshold Details",
                        color = p.textPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 10.sp
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = p.textMuted,
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(150))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(p.inset)
                        .border(1.dp, p.border.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HealthDetailRow("Spread Source", assessment.deltaSource, p.textMuted, p.textPrimary)
                    HealthDetailRow("Balancer Status", assessment.balancerStateLabel, p.textMuted, if (assessment.isBalancingActive) cyan else p.textPrimary)
                    HealthDetailRow(
                        "Balance Note",
                        "Pack-level JK BMS telemetry (no per-cell bitmask)",
                        p.textMuted,
                        p.textMuted
                    )
                    HorizontalDivider(color = p.border.copy(alpha = 0.5f))
                    HealthDetailRow("Pack Temp 1", BatteryHealthEvaluator.formatTemp(assessment.batteryTemp1C), p.textMuted, p.textPrimary)
                    HealthDetailRow("Pack Temp 2", BatteryHealthEvaluator.formatTemp(assessment.batteryTemp2C), p.textMuted, p.textPrimary)
                    HealthDetailRow("MOSFET Temp", BatteryHealthEvaluator.formatTemp(assessment.mosfetTempC), p.textMuted, p.textPrimary)
                    HealthDetailRow("Individual Cell Temps", "Unavailable (pack probes only)", p.textMuted, p.textMuted)
                    HorizontalDivider(color = p.border.copy(alpha = 0.5f))
                    HealthDetailRow(
                        "BMS Reported SOH",
                        assessment.reportedSohPercent?.let { String.format(Locale.US, "%.1f%%", it) }
                            ?: "Unavailable (not estimated)",
                        p.textMuted,
                        p.textPrimary
                    )
                    HorizontalDivider(color = p.border.copy(alpha = 0.5f))
                    Text(
                        text = "CONFIGURED BMS THRESHOLDS",
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 9.sp,
                        letterSpacing = 0.7.sp
                    )
                    HealthDetailRow("Cell OVP / OVPR", "${BatteryHealthEvaluator.formatVoltage(assessment.thresholds.cellOvpV)} / ${BatteryHealthEvaluator.formatVoltage(assessment.thresholds.cellOvprV)}", p.textMuted, p.textPrimary)
                    HealthDetailRow("Cell UVP / UVPR", "${BatteryHealthEvaluator.formatVoltage(assessment.thresholds.cellUvpV)} / ${BatteryHealthEvaluator.formatVoltage(assessment.thresholds.cellUvprV)}", p.textMuted, p.textPrimary)
                    HealthDetailRow(
                        "Balance Trigger Δ",
                        assessment.thresholds.balanceTriggerDiffV?.let { "${(it * 1000.0).roundToInt()} mV" } ?: "Unavailable",
                        p.textMuted,
                        p.textPrimary
                    )
                    HealthDetailRow("Charge OTP / UTP", "${BatteryHealthEvaluator.formatTemp(assessment.thresholds.chargeOtpC)} / ${BatteryHealthEvaluator.formatTemp(assessment.thresholds.chargeUtpC)}", p.textMuted, p.textPrimary)
                    HealthDetailRow("Discharge OTP / UTP", "${BatteryHealthEvaluator.formatTemp(assessment.thresholds.dischargeOtpC)} / ${BatteryHealthEvaluator.formatTemp(assessment.thresholds.dischargeUtpC)}", p.textMuted, p.textPrimary)
                    HealthDetailRow("MOSFET OTP", BatteryHealthEvaluator.formatTemp(assessment.thresholds.mosfetOtpC), p.textMuted, p.textPrimary)
                }
            }
        }
    }
}

@Composable
private fun CellVoltageBarRow(
    cell: CellHealthRow,
    cyan: Color,
    emerald: Color,
    amber: Color,
    red: Color,
    muted: Color,
    textPrimary: Color,
    trackBg: Color
) {
    val animatedFraction by animateFloatAsState(
        targetValue = if (cell.voltageV != null) cell.barFraction else 0f,
        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
        label = "cellBar_${cell.cellNumber}"
    )

    val barBrush = when {
        cell.voltageV == null || cell.status == BatteryHealthStatus.OFFLINE ->
            Brush.horizontalGradient(listOf(muted.copy(alpha = 0.35f), muted.copy(alpha = 0.25f)))
        cell.status == BatteryHealthStatus.STALE ->
            Brush.horizontalGradient(listOf(amber.copy(alpha = 0.55f), muted.copy(alpha = 0.45f)))
        cell.status == BatteryHealthStatus.CRITICAL ->
            Brush.horizontalGradient(listOf(red, Color(0xFFF97316)))
        cell.status == BatteryHealthStatus.WARNING ->
            Brush.horizontalGradient(listOf(amber, Color(0xFFFBBF24)))
        cell.isHighest ->
            Brush.horizontalGradient(listOf(cyan, emerald, Color(0xFF34D399)))
        cell.isLowest ->
            Brush.horizontalGradient(listOf(amber.copy(alpha = 0.85f), cyan))
        else ->
            Brush.horizontalGradient(listOf(Color(0xFF0891B2), cyan))
    }

    val tagText: String? = when {
        cell.voltageV == null -> null
        cell.isHighest && cell.isBalancingActiveOnPair -> "MAX·BAL"
        cell.isLowest && cell.isBalancingActiveOnPair -> "MIN·BAL"
        cell.isHighest -> "MAX"
        cell.isLowest -> "MIN"
        else -> null
    }
    val tagColor = when {
        cell.status == BatteryHealthStatus.CRITICAL -> red
        cell.isHighest -> emerald
        cell.isLowest -> amber
        else -> cyan
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text(
            text = "C${cell.cellNumber}",
            color = when {
                cell.isHighest -> emerald
                cell.isLowest -> amber
                else -> muted
            },
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp,
            modifier = Modifier.width(19.dp)
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(trackBg)
        ) {
            if (animatedFraction > 0.01f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animatedFraction.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(5.dp))
                        .background(barBrush)
                )
            }
        }

        if (tagText != null) {
            Text(
                text = tagText,
                color = tagColor,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 7.sp,
                modifier = Modifier.width(34.dp),
                maxLines = 1
            )
        } else {
            Spacer(modifier = Modifier.width(34.dp))
        }

        Text(
            text = cell.voltageV?.let { String.format(Locale.US, "%.3fV", it) } ?: "--",
            color = if (cell.voltageV == null || cell.status == BatteryHealthStatus.OFFLINE) muted else textPrimary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            fontSize = 10.sp,
            modifier = Modifier.width(46.dp)
        )

        Text(
            text = BatteryHealthEvaluator.formatSignedMv(cell.deltaFromAvgMv),
            color = when {
                cell.deltaFromAvgMv == null -> muted
                cell.isHighest -> emerald
                cell.isLowest -> amber
                else -> muted
            },
            fontFamily = FontFamily.Monospace,
            fontSize = 8.sp,
            modifier = Modifier.width(38.dp),
            maxLines = 1
        )
    }
}

@Composable
private fun HealthMetricPill(
    modifier: Modifier,
    label: String,
    value: String,
    accent: Color
) {
    val p = LocalGigaPowerPalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (p.isDark) Color(0xFF060C18) else p.inset)
            .border(1.dp, accent.copy(alpha = 0.28f), RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            color = p.textMuted,
            fontFamily = FontFamily.Monospace,
            fontSize = 7.sp,
            letterSpacing = 0.4.sp,
            maxLines = 1
        )
        Text(
            text = value,
            color = accent,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HealthDetailRow(
    label: String,
    value: String,
    labelColor: Color,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = labelColor,
            fontSize = 10.sp,
            modifier = Modifier.padding(end = 8.dp)
        )
        Text(
            text = value,
            color = valueColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
