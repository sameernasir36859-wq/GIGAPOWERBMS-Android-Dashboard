package com.solarwatch.bmspro.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Speed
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.solarwatch.bmspro.ui.theme.LocalGigaPowerPalette
import java.util.Locale

/**
 * Premium dark obsidian, cyan & emerald Live Data Health Monitor.
 *
 * Displays all 7 real-time health metrics sourced directly from genuine gateway, JK BMS,
 * and Firebase state. Uses responsive layout breakpoints for small and wide Android screens
 * and lightweight event-driven transitions (zero polling loops or infinite animations).
 */
@Composable
fun LiveDataHealthCard(
    assessment: LiveDataHealthAssessment,
    modifier: Modifier = Modifier
) {
    val p = LocalGigaPowerPalette.current
    var expanded by remember { mutableStateOf(false) }

    val cyan = Color(0xFF06B6D4)
    val emerald = Color(0xFF10B981)
    val amber = Color(0xFFF59E0B)
    val red = Color(0xFFEF4444)

    fun colorFor(level: DataHealthLevel): Color = when (level) {
        DataHealthLevel.LIVE -> emerald
        DataHealthLevel.WARNING -> amber
        DataHealthLevel.ERROR -> red
        DataHealthLevel.OFFLINE -> p.textMuted
        DataHealthLevel.DISCONNECTED -> p.textMuted
        DataHealthLevel.UNAVAILABLE -> cyan.copy(alpha = 0.72f)
    }

    val overallColor by animateColorAsState(
        targetValue = colorFor(assessment.overallLevel),
        animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
        label = "liveHealthOverallColor"
    )
    val headerIcon = when (assessment.overallLevel) {
        DataHealthLevel.LIVE -> Icons.Rounded.CloudDone
        DataHealthLevel.WARNING -> Icons.Rounded.WarningAmber
        DataHealthLevel.ERROR -> Icons.Rounded.ErrorOutline
        DataHealthLevel.OFFLINE, DataHealthLevel.DISCONNECTED -> Icons.Rounded.CloudOff
        DataHealthLevel.UNAVAILABLE -> Icons.Rounded.Schedule
    }

    val cardBg = if (p.isDark) Color(0xFF080F1E) else p.surface
    val tileBg = if (p.isDark) Color(0xFF050A14) else p.inset
    val cardBorder = when (assessment.overallLevel) {
        DataHealthLevel.ERROR -> red.copy(alpha = 0.70f)
        DataHealthLevel.WARNING -> amber.copy(alpha = 0.55f)
        DataHealthLevel.LIVE -> cyan.copy(alpha = 0.38f)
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
            // 1. Header with status dot & badge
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
                            .background(overallColor.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = headerIcon,
                            contentDescription = assessment.overallBadgeLabel,
                            tint = overallColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Live Data Health Monitor",
                            color = p.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = assessment.overallSummary,
                            color = if (assessment.overallLevel == DataHealthLevel.LIVE) p.textMuted else overallColor,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(overallColor.copy(alpha = 0.15f))
                        .border(1.dp, overallColor.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(overallColor)
                    )
                    Text(
                        text = assessment.overallBadgeLabel,
                        color = overallColor,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp,
                        letterSpacing = 0.5.sp
                    )
                }
            }

            // 2. Responsive Metric Grid (adapts between single-column narrow and 2-column standard/wide)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val useTwoColumns = maxWidth >= 290.dp
                val tiles = listOf(
                    Triple(assessment.bmsConnection, Icons.Rounded.BluetoothConnected, colorFor(assessment.bmsConnection.level)),
                    Triple(assessment.telemetryFreshness, Icons.Rounded.Schedule, colorFor(assessment.telemetryFreshness.level)),
                    Triple(assessment.firebaseSync, if (assessment.firebaseSync.level == DataHealthLevel.LIVE) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff, colorFor(assessment.firebaseSync.level)),
                    Triple(assessment.gatewayService, Icons.Rounded.Router, colorFor(assessment.gatewayService.level)),
                    Triple(assessment.streamFrequency, Icons.Rounded.Speed, colorFor(assessment.streamFrequency.level)),
                    Triple(assessment.lastFirebaseUpload, Icons.Rounded.CloudUpload, colorFor(assessment.lastFirebaseUpload.level))
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (useTwoColumns) {
                        tiles.chunked(2).forEach { pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                pair.forEach { (metric, icon, accent) ->
                                    LiveHealthTile(
                                        modifier = Modifier.weight(1f),
                                        metric = metric,
                                        icon = icon,
                                        accent = accent,
                                        bg = tileBg,
                                        border = p.border.copy(alpha = 0.55f),
                                        muted = p.textMuted
                                    )
                                }
                            }
                        }
                    } else {
                        tiles.forEach { (metric, icon, accent) ->
                            LiveHealthTile(
                                modifier = Modifier.fillMaxWidth(),
                                metric = metric,
                                icon = icon,
                                accent = accent,
                                bg = tileBg,
                                border = p.border.copy(alpha = 0.55f),
                                muted = p.textMuted
                            )
                        }
                    }

                    // 7th full-width highlight row: Last successful BMS communication time
                    LiveHealthTile(
                        modifier = Modifier.fillMaxWidth(),
                        metric = assessment.lastBmsCommunication,
                        icon = Icons.Rounded.Memory,
                        accent = colorFor(assessment.lastBmsCommunication.level),
                        bg = tileBg,
                        border = p.border.copy(alpha = 0.55f),
                        muted = p.textMuted
                    )
                }
            }

            // 3. Explicit sync error banner when a real Firebase or BMS error exists
            if (!assessment.syncErrorDetail.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(red.copy(alpha = 0.12f))
                        .border(1.dp, red.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = "Synchronization error",
                        tint = red,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = assessment.syncErrorDetail,
                        color = red,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        lineHeight = 13.sp
                    )
                }
            }

            // 4. Compact expandable pipeline diagnostics (real session counts & transport status)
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
                Text(
                    text = if (expanded) "Hide Pipeline Details" else "View Sync & Stream Details",
                    color = p.textPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 10.sp
                )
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
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    HealthPipelineRow("RTDB Connection", if (assessment.rtdbConnected) "Connected" else "Disconnected", p.textMuted, if (assessment.rtdbConnected) emerald else amber)
                    HealthPipelineRow("Firestore Status", assessment.firestoreStatus, p.textMuted, p.textPrimary)
                    HealthPipelineRow("Device Network", if (assessment.networkAvailable) "Available" else "Offline", p.textMuted, if (assessment.networkAvailable) emerald else red)
                    HorizontalDivider(color = p.border.copy(alpha = 0.5f))
                    HealthPipelineRow("Packets (Session)", assessment.packetsReceivedSession.toString(), p.textMuted, p.textPrimary)
                    HealthPipelineRow("Local Packet Rx", assessment.localReceiveTimeText, p.textMuted, p.textPrimary)
                    HealthPipelineRow(
                        "Measured Stream Hz",
                        assessment.measuredFrequencyHz?.let { String.format(Locale.US, "%.2f Hz", it) } ?: "Unavailable",
                        p.textMuted,
                        cyan
                    )
                    HealthPipelineRow(
                        "Gateway Reported Hz",
                        assessment.gatewayReportedHz?.let { String.format(Locale.US, "%.2f Hz", it) } ?: "Unavailable",
                        p.textMuted,
                        p.textPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveHealthTile(
    modifier: Modifier,
    metric: HealthMetricState,
    icon: ImageVector,
    accent: Color,
    bg: Color,
    border: Color,
    muted: Color
) {
    val animatedAccent by animateColorAsState(
        targetValue = accent,
        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
        label = "tileAccent_${metric.title}"
    )
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = metric.title,
                tint = animatedAccent,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = metric.title.uppercase(Locale.US),
                color = muted,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 8.sp,
                letterSpacing = 0.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = metric.value,
            color = animatedAccent,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = metric.detail,
            color = muted,
            fontSize = 9.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HealthPipelineRow(
    label: String,
    value: String,
    labelColor: Color,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
