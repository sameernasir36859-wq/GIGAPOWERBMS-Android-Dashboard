package com.solarwatch.bmspro.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.solarwatch.bmspro.data.offline.DurableQueueStats
import com.solarwatch.bmspro.sync.FirebaseQuotaReferenceCaps
import com.solarwatch.bmspro.sync.FirebaseUsageTracker
import com.solarwatch.bmspro.sync.FirestoreQuotaProfile
import com.solarwatch.bmspro.sync.QuotaSeverity
import com.solarwatch.bmspro.sync.QuotaWarningEvaluator
import com.solarwatch.bmspro.sync.UsageRange
import com.solarwatch.bmspro.ui.theme.LocalGigaPowerPalette
import kotlin.math.max

/**
 * GIGAPOWERBMS — Theme-aware Android Firebase Usage Dashboard & Optimization Controls.
 *
 * Clearly distinguishes:
 * - Listener Callbacks (local deliveries)
 * - Direct App Requests (SDK get/set/update calls)
 * - Estimated JSON Payload Bytes (excludes TLS/wire overhead)
 * - Official Billed Usage (Unavailable in APK by design — never embeds Admin credentials)
 *
 * Does NOT assume 40,000 free writes until the user selects their verified DB edition.
 */
@Composable
fun FirebaseUsagePanel(
    usageTracker: FirebaseUsageTracker,
    queueStats: DurableQueueStats,
    modifier: Modifier = Modifier
) {
    val palette = LocalGigaPowerPalette.current
    val snap by usageTracker.snapshot.collectAsState()
    val opt by usageTracker.config.collectAsState()
    var showOptimization by remember { mutableStateOf(false) }
    var selectedRange by remember { mutableStateOf(UsageRange.H24) }

    val profile = opt.referenceQuotaProfile
    val effectiveWrites = if (profile.deletesCountInWrites) snap.fsWrites + snap.fsDeletes else snap.fsWrites

    val readWarn = remember(snap.fsReads, profile, opt.warningThresholds) {
        QuotaWarningEvaluator.evaluate(snap.fsReads, profile.readLimit, opt.warningThresholds)
    }
    val writeWarn = remember(effectiveWrites, profile, opt.warningThresholds) {
        QuotaWarningEvaluator.evaluate(effectiveWrites, profile.writeLimit, opt.warningThresholds)
    }
    val delWarn = remember(snap.fsDeletes, profile, opt.warningThresholds) {
        QuotaWarningEvaluator.evaluate(snap.fsDeletes, profile.deleteLimit, opt.warningThresholds)
    }
    val rangeSummary = remember(snap.buckets, selectedRange) {
        usageTracker.aggregate(selectedRange)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header + sub-tab switcher
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(palette.surface)
                .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Firebase Usage & Optimization",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary
            )
            Text(
                text = "Local app-level counters generate zero Firebase traffic. Official billed usage requires an authenticated backend (never embedded in APK).",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textMuted
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TabChip(
                    label = "Usage Dashboard",
                    selected = !showOptimization,
                    onClick = { showOptimization = false },
                    modifier = Modifier.weight(1f)
                )
                TabChip(
                    label = "Optimization",
                    selected = showOptimization,
                    onClick = { showOptimization = true },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (!showOptimization) {
            // Official vs Unavailable Notice Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surface)
                    .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Official Billed Usage",
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        fontSize = 13.sp
                    )
                    SourceBadgePill(text = "UNAVAILABLE", color = Color(0xFF94A3B8))
                }
                Text(
                    text = "Official Firestore/RTDB billing, storage, connections, load, and Hosting bandwidth require a backend with Cloud Monitoring access. Displayed as Unavailable rather than 0.",
                    fontSize = 11.sp,
                    color = palette.textMuted
                )
            }

            // Firestore Reference Cap (edition-aware, never assumes 40k free writes)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surface)
                    .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Firestore Reference Cap",
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        fontSize = 13.sp
                    )
                    SourceBadgePill(
                        text = if (profile == FirestoreQuotaProfile.UNVERIFIED) "UNAVAILABLE" else "ESTIMATED · APP",
                        color = if (profile == FirestoreQuotaProfile.UNVERIFIED) Color(0xFF94A3B8) else palette.accent
                    )
                }

                if (!opt.autoUsageMonitoring) {
                    Text(
                        text = "Unavailable (Monitoring paused)",
                        fontSize = 11.sp,
                        color = palette.textMuted
                    )
                } else {
                    QuotaMeterBar("Document Reads", readWarn.used, readWarn.limit, readWarn.percent, readWarn.severity)
                    QuotaMeterBar(
                        if (profile.deletesCountInWrites) "Writes + Deletes" else "Document Writes",
                        writeWarn.used,
                        writeWarn.limit,
                        writeWarn.percent,
                        writeWarn.severity
                    )
                    if (profile.deletesCountInWrites) {
                        MetricRow("Document Deletes", "${snap.fsDeletes} docs (incl. in Write Units)")
                    } else {
                        QuotaMeterBar("Document Deletes", delWarn.used, delWarn.limit, delWarn.percent, delWarn.severity)
                    }
                }
                Text(
                    text = profile.note,
                    fontSize = 10.sp,
                    color = palette.textMuted
                )
            }

            // RTDB Breakdown (Callbacks vs App Requests vs Payload Bytes vs Official)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surface)
                    .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "RTDB Breakdown, Auth & Queue",
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    fontSize = 13.sp
                )
                MetricRow(
                    "Listener Callbacks",
                    if (opt.autoUsageMonitoring) "${snap.rtdbCallbacks} deliveries" else "Unavailable"
                )
                MetricRow(
                    "Direct App Requests",
                    if (opt.autoUsageMonitoring) "${snap.rtdbReads} get · ${snap.rtdbWrites} set/upd" else "Unavailable"
                )
                MetricRow(
                    "Est. UTF-8 Payload",
                    if (opt.autoUsageMonitoring && snap.rtdbBytesMeasured) {
                        "${formatBytes(snap.rtdbBytesEstimated)} (approx.)"
                    } else {
                        "Unavailable"
                    }
                )
                MetricRow("Official RTDB Load", "Unavailable (Backend API)")
                MetricRow(
                    "Auth Activity",
                    if (opt.autoUsageMonitoring) "${snap.authEvents} events (${snap.authErrors} errors)" else "Unavailable"
                )
                MetricRow(
                    "Active Listeners",
                    if (opt.autoUsageMonitoring) "${snap.activeFirestoreListeners} FS · ${snap.activeRtdbListeners} RTDB" else "Unavailable"
                )
                MetricRow("Offline Room Queue", "${queueStats.pendingCount} pending · ${queueStats.localRetainedCount} retained")
                MetricRow(
                    "Est. Saved Ops",
                    if (opt.autoUsageMonitoring) "${snap.estimatedReadsSaved} reads · ${snap.estimatedWritesSaved} writes" else "Unavailable"
                )
                MetricRow("Hosting Bandwidth", "Unavailable (Backend API)")
            }

            // Historical Usage Graph (24H / 7D / 30D, local TZ calendar days)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surface)
                    .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Historical Usage (${rangeSummary.timeZoneId})",
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        UsageRange.values().forEach { r ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selectedRange == r) palette.accent else palette.inset)
                                    .clickable { selectedRange = r }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = r.label,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selectedRange == r) Color.White else palette.textMuted
                                )
                            }
                        }
                    }
                }

                if (rangeSummary.buckets.isEmpty()) {
                    Text(
                        text = "No recorded hourly buckets in the ${selectedRange.label} window (${rangeSummary.timeZoneId}) yet. Real counters persist locally across app restarts.",
                        fontSize = 11.sp,
                        color = palette.textMuted
                    )
                } else {
                    val maxVal = max(
                        1L,
                        rangeSummary.buckets.maxOf {
                            max(it.fsReads, max(it.fsWrites, max(it.rtdbReads + it.rtdbWrites, it.rtdbCallbacks)))
                        }
                    )
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp)
                    ) {
                        val slotW = size.width / rangeSummary.buckets.size.coerceAtLeast(1)
                        val barW = (slotW * 0.2f).coerceIn(3f, 16f)
                        rangeSummary.buckets.forEachIndexed { idx, bucket ->
                            val cx = idx * slotW + slotW / 2f
                            val hRead = (bucket.fsReads.toFloat() / maxVal.toFloat()) * size.height
                            val hWrite = (bucket.fsWrites.toFloat() / maxVal.toFloat()) * size.height
                            val hReq = ((bucket.rtdbReads + bucket.rtdbWrites).toFloat() / maxVal.toFloat()) * size.height
                            val hCb = (bucket.rtdbCallbacks.toFloat() / maxVal.toFloat()) * size.height
                            drawRect(Color(0xFF38BDF8), Offset(cx - barW * 1.9f, size.height - hRead), Size(barW, hRead.coerceAtLeast(2f)))
                            drawRect(Color(0xFF10B981), Offset(cx - barW * 0.8f, size.height - hWrite), Size(barW, hWrite.coerceAtLeast(2f)))
                            drawRect(Color(0xFFF59E0B), Offset(cx + barW * 0.3f, size.height - hReq), Size(barW, hReq.coerceAtLeast(2f)))
                            drawRect(Color(0xFFA855F7), Offset(cx + barW * 1.4f, size.height - hCb), Size(barW, hCb.coerceAtLeast(2f)))
                        }
                    }
                    Text(
                        text = "FS R:${rangeSummary.totalFsReads} W:${rangeSummary.totalFsWrites} · RTDB Req:${rangeSummary.totalRtdbRequests} CB:${rangeSummary.totalRtdbCallbacks} · Avoided:${rangeSummary.totalFsAvoided}",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = palette.textMuted
                    )
                }
            }
        } else {
            // Optimization Settings Controls
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surface)
                    .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Optimization Controls",
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    fontSize = 13.sp
                )
                Text(
                    text = "Never slows BLE acquisition, never disconnects Bluetooth, never clears Room queues, and never interrupts the 60% low-battery alarm.",
                    fontSize = 11.sp,
                    color = palette.textMuted
                )

                Text(
                    text = "Firestore Free-Tier Reference Profile",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    FirestoreQuotaProfile.values().forEach { item ->
                        val active = opt.referenceQuotaProfile == item
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) palette.accent else palette.inset)
                                .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(8.dp))
                                .clickable { usageTracker.updateConfig { it.copy(referenceQuotaProfile = item) } }
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = item.label,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) Color.White else palette.textPrimary
                            )
                        }
                    }
                }

                OptionSelectorRow(
                    title = "Firestore Mirror Interval",
                    options = FirebaseQuotaReferenceCaps.FIRESTORE_MIRROR_INTERVAL_OPTIONS_MS,
                    selected = opt.firestoreMirrorIntervalMs,
                    labelFor = { "${it / 60_000L}m" },
                    onSelect = { ms -> usageTracker.updateConfig { it.copy(firestoreMirrorIntervalMs = ms) } }
                )

                OptionSelectorRow(
                    title = "History Batch Interval (Unavailable)",
                    options = FirebaseQuotaReferenceCaps.HISTORY_BATCH_INTERVAL_OPTIONS_MS,
                    selected = opt.historyBatchIntervalMs,
                    labelFor = { "${it / 60_000L}m" },
                    enabled = false,
                    note = "Unavailable in live-only mode — Android uploads live telemetry and durable queue items individually with no background history batch uploader.",
                    onSelect = { }
                )

                OptionSelectorRow(
                    title = "History Page Limit (Web-Only)",
                    options = FirebaseQuotaReferenceCaps.HISTORY_LOAD_LIMIT_OPTIONS.map { it.toLong() },
                    selected = opt.historyLoadLimit.toLong(),
                    labelFor = { "$it" },
                    enabled = false,
                    note = "Web Dashboard only — Android gateway does not run paginated Firestore history queries.",
                    onSelect = { }
                )

                OptionSelectorRow(
                    title = "RTDB Publish Interval",
                    options = FirebaseQuotaReferenceCaps.RTDB_INTERVAL_OPTIONS_MS,
                    selected = opt.rtdbPublishIntervalMs,
                    labelFor = { if (it < 1000L) "${it}ms" else "${it / 1000L}s" },
                    onSelect = { ms -> usageTracker.updateConfig { it.copy(rtdbPublishIntervalMs = ms) } }
                )

                OptimizationToggleRow(
                    title = "Optional Firestore Mirror Sync",
                    subtitle = "Disabling keeps RTDB live, BLE active, and 60% alarm running.",
                    checked = opt.firestoreSyncEnabled,
                    onCheckedChange = { v -> usageTracker.updateConfig { it.copy(firestoreSyncEnabled = v) } }
                )
                OptimizationToggleRow(
                    title = "Auto Usage Monitoring",
                    subtitle = "Track genuine local hourly usage buckets (zero Firebase traffic).",
                    checked = opt.autoUsageMonitoring,
                    onCheckedChange = { v -> usageTracker.updateConfig { it.copy(autoUsageMonitoring = v) } }
                )
                OptimizationToggleRow(
                    title = "Deduplicate Config Uploads",
                    subtitle = "Skip identical configuration/active writes via signature check.",
                    checked = opt.dedupeConfigWrites,
                    onCheckedChange = { v -> usageTracker.updateConfig { it.copy(dedupeConfigWrites = v) } }
                )
                OptimizationToggleRow(
                    title = "Deduplicate Telemetry Mirrors",
                    subtitle = "Skip redundant optional Firestore mirror writes when readings match.",
                    checked = opt.dedupeTelemetryWrites,
                    onCheckedChange = { v -> usageTracker.updateConfig { it.copy(dedupeTelemetryWrites = v) } }
                )
                OptimizationToggleRow(
                    title = "Latest-Wins Live RTDB Telemetry (Always On)",
                    subtitle = "Architectural invariant — live RTDB never replays stale offline packets.",
                    checked = true,
                    enabled = false,
                    onCheckedChange = { }
                )

                Text(
                    text = "Warning Thresholds",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FirebaseQuotaReferenceCaps.WARNING_LEVELS.forEach { level ->
                        val active = opt.warningThresholds.contains(level)
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) palette.accent else palette.inset)
                                .border(1.dp, if (active) palette.accent else palette.border, RoundedCornerShape(8.dp))
                                .clickable {
                                    usageTracker.updateConfig { cfg ->
                                        val next = if (cfg.warningThresholds.contains(level)) {
                                            cfg.warningThresholds - level
                                        } else {
                                            (cfg.warningThresholds + level).sorted()
                                        }
                                        cfg.copy(warningThresholds = next)
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "$level%",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (active) Color.White else palette.textMuted
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = { usageTracker.resetConfig() },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.inset, contentColor = palette.textPrimary),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Reset Optimization Defaults", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun TabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalGigaPowerPalette.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) palette.accent else palette.inset)
            .border(1.dp, if (selected) palette.accent else palette.border, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) Color.White else palette.textMuted
        )
    }
}

@Composable
private fun SourceBadgePill(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(text = text, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = color)
    }
}

@Composable
private fun QuotaMeterBar(
    label: String,
    used: Long,
    limit: Long?,
    percent: Double?,
    severity: QuotaSeverity
) {
    val palette = LocalGigaPowerPalette.current
    if (limit == null || percent == null) {
        MetricRow(label, "$used docs · Cap: Unavailable")
        return
    }
    val fill = when (severity) {
        QuotaSeverity.CRITICAL -> Color(0xFFF43F5E)
        QuotaSeverity.HIGH -> Color(0xFFF97316)
        QuotaSeverity.WARNING -> Color(0xFFFBBF24)
        QuotaSeverity.INFO -> Color(0xFF38BDF8)
        QuotaSeverity.NORMAL -> Color(0xFF10B981)
        QuotaSeverity.UNAVAILABLE -> Color(0xFF94A3B8)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = label, fontSize = 11.sp, color = palette.textPrimary)
            Text(
                text = "$used / $limit (${"%.1f".format(percent)}%)",
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                color = palette.textMuted
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(palette.inset)
        ) {
            val fraction = (percent.toFloat() / 100f).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(fill)
            )
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    val palette = LocalGigaPowerPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(palette.inset)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, fontSize = 11.sp, color = palette.textMuted)
        Text(
            text = value,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = palette.textPrimary
        )
    }
}

@Composable
private fun OptimizationToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = LocalGigaPowerPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(palette.inset.copy(alpha = if (enabled) 1f else 0.65f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = title,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) palette.textPrimary else palette.textMuted
            )
            Text(text = subtitle, fontSize = 10.sp, color = palette.textMuted)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
private fun OptionSelectorRow(
    title: String,
    options: List<Long>,
    selected: Long,
    labelFor: (Long) -> String,
    enabled: Boolean = true,
    note: String? = null,
    onSelect: (Long) -> Unit
) {
    val palette = LocalGigaPowerPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) palette.textPrimary else palette.textMuted
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { opt ->
                val isSelected = opt == selected
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            when {
                                !enabled && isSelected -> palette.accent.copy(alpha = 0.45f)
                                isSelected -> palette.accent
                                else -> palette.inset.copy(alpha = if (enabled) 1f else 0.55f)
                            }
                        )
                        .border(
                            1.dp,
                            if (isSelected) palette.accent.copy(alpha = if (enabled) 1f else 0.45f) else palette.border,
                            RoundedCornerShape(8.dp)
                        )
                        .then(if (enabled) Modifier.clickable { onSelect(opt) } else Modifier)
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = labelFor(opt),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isSelected) Color.White else palette.textMuted
                    )
                }
            }
        }
        if (note != null) {
            Text(text = note, fontSize = 10.sp, color = palette.textMuted)
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    if (bytes < 1024L * 1024L) return "${"%.1f".format(bytes / 1024.0)} KB"
    return "${"%.2f".format(bytes / (1024.0 * 1024.0))} MB"
}
