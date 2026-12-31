package com.solarwatch.bmspro.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.solarwatch.bmspro.ui.theme.LocalGigaPowerPalette
import com.solarwatch.bmspro.update.AppUpdateUiState
import com.solarwatch.bmspro.update.ReleaseMetadataParser
import com.solarwatch.bmspro.update.UpdateCheckStatus
import com.solarwatch.bmspro.update.UpdateDownloadPhase
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Compact notification banner shown on the existing dashboard when a newer verified
 * GitHub Release APK is available or actively downloading/installing.
 */
@Composable
fun UpdateAvailableBanner(
    state: AppUpdateUiState,
    onUpdateNow: () -> Unit,
    onOpenDetails: () -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalGigaPowerPalette.current
    val release = state.availableRelease ?: return
    val isBusy = state.downloadPhase == UpdateDownloadPhase.DOWNLOADING ||
        state.downloadPhase == UpdateDownloadPhase.VERIFYING ||
        state.downloadPhase == UpdateDownloadPhase.INSTALLING

    Card(
        colors = CardDefaults.cardColors(containerColor = p.accent.copy(alpha = 0.14f)),
        border = BorderStroke(1.dp, p.accent),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = "Update available",
                    tint = p.accent,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "NEW GIGAPOWERBMS UPDATE AVAILABLE",
                        color = p.textPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "v${state.installedVersionName} (${state.installedVersionCode}) → v${release.versionName} (${release.versionCode})",
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                }
                if (!isBusy) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss update banner",
                            tint = p.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            if (state.downloadPhase == UpdateDownloadPhase.DOWNLOADING ||
                state.downloadPhase == UpdateDownloadPhase.VERIFYING
            ) {
                val progress = if (state.totalBytes > 0L) state.progressPercent / 100f else null
                if (progress != null && state.downloadPhase == UpdateDownloadPhase.DOWNLOADING) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = p.accent,
                        trackColor = p.inset
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = p.accent,
                        trackColor = p.inset
                    )
                }
                Text(
                    text = if (state.downloadPhase == UpdateDownloadPhase.VERIFYING) {
                        state.verificationStatus
                    } else {
                        "Downloading… ${state.progressPercent}% (${ReleaseMetadataParser.formatBytes(state.downloadedBytes)})"
                    },
                    color = p.textMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onUpdateNow,
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = p.accent),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = when (state.downloadPhase) {
                            UpdateDownloadPhase.DOWNLOADING -> "DOWNLOADING…"
                            UpdateDownloadPhase.VERIFYING -> "VERIFYING…"
                            UpdateDownloadPhase.READY_TO_INSTALL,
                            UpdateDownloadPhase.NEEDS_PERMISSION -> "INSTALL NOW"
                            UpdateDownloadPhase.INSTALLING -> "INSTALLING…"
                            else -> "UPDATE NOW"
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                TextButton(onClick = onOpenDetails) {
                    Text(
                        text = "Details",
                        color = p.accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

/**
 * Full Update Center & About section integrated directly inside the existing Settings/Config tab.
 */
@Composable
fun UpdateCenterCard(
    state: AppUpdateUiState,
    onCheckNow: () -> Unit,
    onUpdateNow: () -> Unit,
    onRetryInstall: () -> Unit,
    onCancelDownload: () -> Unit,
    onGrantInstallPermission: () -> Unit,
    onToggleAutoCheck: (Boolean) -> Unit,
    onRunBuild4Diagnostic: () -> Unit = {},
    onClearDiagnostic: () -> Unit = {}
) {
    val p = LocalGigaPowerPalette.current
    val release = state.availableRelease

    val (badgeText, badgeColor) = when (state.checkStatus) {
        UpdateCheckStatus.CHECKING -> "CHECKING" to p.accent
        UpdateCheckStatus.UPDATE_AVAILABLE -> "UPDATE AVAILABLE" to p.warning
        UpdateCheckStatus.UP_TO_DATE -> "UP TO DATE" to p.positive
        UpdateCheckStatus.UNAVAILABLE -> "UNAVAILABLE" to p.textMuted
        UpdateCheckStatus.ERROR -> "ERROR" to p.danger
        UpdateCheckStatus.IDLE -> "IDLE" to p.textMuted
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = p.surface),
        border = BorderStroke(
            1.dp,
            if (state.checkStatus == UpdateCheckStatus.UPDATE_AVAILABLE) p.accent else p.border
        ),
        shape = RoundedCornerShape(10.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = p.accent,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "App Updates & About",
                            color = p.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "GIGAPOWERBMS · ${state.updateSourceLabel}",
                            color = p.textMuted,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeColor.copy(alpha = 0.16f))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = badgeText,
                        color = badgeColor,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 9.sp
                    )
                }
            }

            if (state.checkStatus == UpdateCheckStatus.UPDATE_AVAILABLE && release != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(p.accent.copy(alpha = 0.12f))
                        .padding(10.dp)
                ) {
                    Text(
                        text = "NEW GIGAPOWERBMS UPDATE AVAILABLE — v${release.versionName} (code ${release.versionCode})",
                        color = p.textPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(p.inset)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                UpdateMetaRow(
                    label = "Installed Version",
                    value = "v${state.installedVersionName} (code ${state.installedVersionCode})",
                    textMuted = p.textMuted,
                    textPrimary = p.textPrimary
                )
                UpdateMetaRow(
                    label = "Latest Available",
                    value = if (state.latestKnownVersionName != null && state.latestKnownVersionCode != null) {
                        "v${state.latestKnownVersionName} (code ${state.latestKnownVersionCode})"
                    } else {
                        "Not checked"
                    },
                    textMuted = p.textMuted,
                    textPrimary = p.textPrimary
                )
                UpdateMetaRow(
                    label = "Release Date",
                    value = formatIsoDate(state.latestPublishedAtIso),
                    textMuted = p.textMuted,
                    textPrimary = p.textPrimary
                )
                UpdateMetaRow(
                    label = "Download Size",
                    value = release?.let { ReleaseMetadataParser.formatBytes(it.apkSizeBytes) } ?: "—",
                    textMuted = p.textMuted,
                    textPrimary = p.textPrimary
                )
                UpdateMetaRow(
                    label = "Last Successful Check",
                    value = formatEpochTime(state.lastSuccessfulCheckAtMs),
                    textMuted = p.textMuted,
                    textPrimary = p.textPrimary
                )
                UpdateMetaRow(
                    label = "Verification Status",
                    value = state.verificationStatus,
                    textMuted = p.textMuted,
                    textPrimary = if (state.verifiedSha256Hex != null) p.positive else p.textPrimary
                )
                UpdateMetaRow(
                    label = "Installation Status",
                    value = state.installStatus,
                    textMuted = p.textMuted,
                    textPrimary = p.textPrimary
                )
                UpdateMetaRow(
                    label = "Metadata Source",
                    value = state.updateSourceLabel,
                    textMuted = p.textMuted,
                    textPrimary = p.textPrimary
                )
                if (!state.lastDiagnosticSummary.isNullOrBlank()) {
                    Text(
                        text = "Diagnostic: ${state.lastDiagnosticSummary}",
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        lineHeight = 13.sp,
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
                    )
                }
            }

            if (!state.latestReleaseNotes.isNullOrBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "RELEASE NOTES",
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 10.sp
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(p.inset)
                            .padding(10.dp)
                    ) {
                        Text(
                            text = state.latestReleaseNotes.take(900),
                            color = p.textPrimary,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
            }

            if (state.downloadPhase == UpdateDownloadPhase.DOWNLOADING ||
                state.downloadPhase == UpdateDownloadPhase.VERIFYING
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (state.downloadPhase == UpdateDownloadPhase.DOWNLOADING && state.totalBytes > 0L) {
                        LinearProgressIndicator(
                            progress = { state.progressPercent / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = p.accent,
                            trackColor = p.inset
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = p.accent,
                            trackColor = p.inset
                        )
                    }
                    Text(
                        text = if (state.downloadPhase == UpdateDownloadPhase.VERIFYING) {
                            state.verificationStatus
                        } else {
                            "${state.progressPercent}% · ${ReleaseMetadataParser.formatBytes(state.downloadedBytes)} / ${ReleaseMetadataParser.formatBytes(state.totalBytes)}"
                        },
                        color = p.textMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                }
            }

            if (!state.verifiedSha256Hex.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Security,
                        contentDescription = null,
                        tint = p.positive,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "SHA-256 verified: ${state.verifiedSha256Hex.take(16)}…${state.verifiedSha256Hex.takeLast(8)}",
                        color = p.positive,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                }
            }

            if (!state.errorMessage.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(p.danger.copy(alpha = 0.12f))
                        .padding(10.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = p.danger,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = state.errorMessage,
                        color = p.danger,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 14.sp
                    )
                }
            } else if (state.checkStatus == UpdateCheckStatus.UP_TO_DATE) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = p.positive,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = state.statusMessage,
                        color = p.positive,
                        fontSize = 11.sp
                    )
                }
            }

            // Primary action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (state.downloadPhase) {
                    UpdateDownloadPhase.DOWNLOADING -> {
                        OutlinedButton(
                            onClick = onCancelDownload,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Cancel Download", fontSize = 11.sp)
                        }
                    }

                    UpdateDownloadPhase.NEEDS_PERMISSION -> {
                        Button(
                            onClick = onGrantInstallPermission,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = p.warning),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Allow Install Permission", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    UpdateDownloadPhase.READY_TO_INSTALL,
                    UpdateDownloadPhase.CANCELLED -> {
                        if (release != null) {
                            Button(
                                onClick = onRetryInstall,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = p.accent),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("Install Verified APK", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    UpdateDownloadPhase.FAILED -> {
                        if (release != null) {
                            Button(
                                onClick = onRetryInstall,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = p.accent),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("Retry Update", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    UpdateDownloadPhase.VERIFYING,
                    UpdateDownloadPhase.INSTALLING -> {
                        Button(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (state.downloadPhase == UpdateDownloadPhase.VERIFYING) "Verifying…" else "Installing…",
                                fontSize = 11.sp
                            )
                        }
                    }

                    UpdateDownloadPhase.IDLE -> {
                        if (state.checkStatus == UpdateCheckStatus.UPDATE_AVAILABLE && release != null) {
                            Button(
                                onClick = onUpdateNow,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(containerColor = p.accent),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("UPDATE NOW", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = onCheckNow,
                    enabled = state.checkStatus != UpdateCheckStatus.CHECKING &&
                        state.downloadPhase != UpdateDownloadPhase.DOWNLOADING &&
                        state.downloadPhase != UpdateDownloadPhase.VERIFYING,
                    modifier = if (release == null) Modifier.fillMaxWidth() else Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    if (state.checkStatus == UpdateCheckStatus.CHECKING) {
                        CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Checking…", fontSize = 11.sp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Check for Updates", fontSize = 11.sp)
                    }
                }
            }

            HorizontalDivider(color = p.border)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = "Automatic Update Notifications",
                        color = p.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp
                    )
                    Text(
                        text = "Background checks run every 12h on Wi-Fi/mobile data when battery is not low. Manual checking always works.",
                        color = p.textMuted,
                        fontSize = 10.sp,
                        lineHeight = 14.sp
                    )
                }
                Switch(
                    checked = state.autoCheckEnabled,
                    onCheckedChange = onToggleAutoCheck
                )
            }

            HorizontalDivider(color = p.border)

            // Read-only Build 4 signing-certificate diagnostic (never installs or bypasses OTA rules)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "SIGNING CERTIFICATE DIAGNOSTIC (READ-ONLY)",
                    color = p.textMuted,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 10.sp
                )
                Text(
                    text = "Downloads public release v1.1.0+4 into temporary cache, checks SHA-256 checksum, package identity, version metadata, and signing certificate, then deletes the file without installing.",
                    color = p.textMuted,
                    fontSize = 10.sp,
                    lineHeight = 14.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onRunBuild4Diagnostic,
                        enabled = !state.diagnosticRunning &&
                            state.downloadPhase != UpdateDownloadPhase.DOWNLOADING &&
                            state.downloadPhase != UpdateDownloadPhase.VERIFYING,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        if (state.diagnosticRunning) {
                            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Verifying Build 4…", fontSize = 11.sp)
                        } else {
                            Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Verify Build 4 (No Install)", fontSize = 11.sp)
                        }
                    }
                    if (!state.diagnosticReportText.isNullOrBlank() && !state.diagnosticRunning) {
                        TextButton(onClick = onClearDiagnostic) {
                            Text("Clear", color = p.textMuted, fontSize = 11.sp)
                        }
                    }
                }
                if (!state.diagnosticStatus.isNullOrBlank()) {
                    val diagColor = when (state.diagnosticPassed) {
                        true -> p.positive
                        false -> p.danger
                        null -> p.textMuted
                    }
                    Text(
                        text = state.diagnosticStatus,
                        color = diagColor,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                }
                if (!state.diagnosticReportText.isNullOrBlank()) {
                    val borderColor = if (state.diagnosticPassed == true) p.positive else p.danger
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(borderColor.copy(alpha = 0.08f))
                            .padding(10.dp)
                    ) {
                        Text(
                            text = state.diagnosticReportText,
                            color = if (state.diagnosticPassed == true) p.positive else p.danger,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            lineHeight = 13.sp
                        )
                    }
                }
            }

            Text(
                text = "Updates verify HTTPS origin, package name, higher versionCode, SHA-256 checksum, and signing certificate before Android installation. Your Firebase login, settings, and BMS data are preserved.",
                color = p.textMuted,
                fontSize = 10.sp,
                lineHeight = 14.sp
            )
        }
    }
}

@Composable
private fun UpdateMetaRow(
    label: String,
    value: String,
    textMuted: Color,
    textPrimary: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = textMuted,
            fontSize = 10.sp,
            modifier = Modifier.padding(end = 8.dp)
        )
        Text(
            text = value,
            color = textPrimary,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            fontSize = 10.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun formatEpochTime(timestampMs: Long): String {
    if (timestampMs <= 0L) return "Never"
    return runCatching {
        SimpleDateFormat("MMM d, yyyy · HH:mm", Locale.getDefault()).format(Date(timestampMs))
    }.getOrDefault("Unknown")
}

private fun formatIsoDate(iso: String?): String {
    if (iso.isNullOrBlank()) return "—"
    return runCatching {
        // Trim standard GitHub ISO-8601 UTC timestamp cleanly without requiring java.time desugaring.
        val datePart = iso.substringBefore("T")
        if (datePart.length == 10) datePart else iso
    }.getOrDefault(iso)
}
