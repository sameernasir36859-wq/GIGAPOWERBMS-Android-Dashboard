package com.solarwatch.bmspro.ui

import com.solarwatch.bmspro.ble.BleConnectionState
import com.solarwatch.bmspro.ble.BleSignalEvaluator
import com.solarwatch.bmspro.ble.NotificationStatus
import com.solarwatch.bmspro.protocol.Jk02Protocol
import com.solarwatch.bmspro.protocol.JkDeviceInfoFrame
import com.solarwatch.bmspro.protocol.JkSettingsFrame
import com.solarwatch.bmspro.protocol.JkTelemetryFrame
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class ConnectionBadgeState(val label: String) {
    CONNECTED("CONNECTED"),
    CONNECTING("CONNECTING"),
    DEVICE_SELECTED("DEVICE SELECTED"),
    SCANNING("SCANNING"),
    DISCONNECTED("DISCONNECTED")
}

enum class TelemetryFreshnessState(val badgeLabel: String) {
    LIVE_DATA("LIVE DATA"),
    STALE("STALE"),
    DISCONNECTED("DISCONNECTED"),
    WAITING("WAITING")
}

data class TelemetryFreshnessBadge(
    val state: TelemetryFreshnessState,
    val label: String,
    val ageSeconds: Double?
)

enum class BatteryCycleStatusKind {
    ACTUAL_LIVE,
    LAST_KNOWN,
    UNAVAILABLE,
    COMMUNICATION_FAILURE
}

data class BatteryCycleDisplayState(
    val value: Long?,
    val valueText: String,
    val statusKind: BatteryCycleStatusKind,
    val statusLabel: String,
    val sourceCaption: String = "Source: JK BMS"
)

data class CellDisplayCard(
    val cellNumber: Int,
    val voltageText: String,
    val deltaText: String,
    val wireResText: String,
    val isHighest: Boolean,
    val isLowest: Boolean,
    val isBalancing: Boolean
)

data class DashboardDisplayModel(
    val connectionBadge: ConnectionBadgeState,
    val connectedDeviceName: String,
    val connectionStatusDetail: String,
    val freshness: TelemetryFreshnessBadge,
    val socPercent: Int?,
    val socText: String,
    val socTenPercentSegmentsLit: Int,
    val packVoltageText: String,
    val packCurrentText: String,
    val packPowerText: String,
    val remainingAhText: String,
    val nominalAhText: String,
    val cycleCountText: String,
    val batteryCycleDisplay: BatteryCycleDisplayState,
    val sohText: String,
    val runtimeText: String,
    val cellCountLabel: String,
    val cellAvgText: String,
    val cellMaxText: String,
    val cellMinText: String,
    val cellSpreadText: String,
    val mosfetTempText: String,
    val temp1Text: String,
    val temp2Text: String,
    val temp3Text: String,
    val temp4Text: String,
    val temp5Text: String,
    val chargeMosfetText: String,
    val dischargeMosfetText: String,
    val balancerText: String,
    val balancingCurrentText: String,
    val activeAlarms: List<String>,
    val cells: List<CellDisplayCard>,
    val deviceNameText: String,
    val hardwareVerText: String,
    val softwareVerText: String,
    val serialText: String,
    val uart1ProtocolText: String,
    val settingsOvpText: String,
    val settingsOvprText: String,
    val settingsUvpText: String,
    val settingsUvprText: String,
    val settingsMaxChgText: String,
    val settingsMaxDsgText: String,
    val settingsOtpText: String,
    val settingsUtpText: String,
    val settingsBalStartText: String,
    val settingsBalTrigText: String,
    val bleRxIntervalText: String = "--",
    val decodeDurationText: String = "--",
    val rtdbPublishText: String = "--",
    val firestorePublishText: String = "--",
    val uiRenderText: String = "--",
    val samplingHzText: String = "--",
    val lastPacketTimeText: String = "--",
    val packetSeqText: String = "--"
)

object DashboardPresentation {
    const val STALE_THRESHOLD_MS = 4000L

    private fun formatWallTimestamp(wallMs: Long): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(wallMs))

    fun evaluateConnectionBadge(state: BleConnectionState): ConnectionBadgeState = when (state) {
        BleConnectionState.CONNECTED -> ConnectionBadgeState.CONNECTED
        BleConnectionState.CONNECTING -> ConnectionBadgeState.CONNECTING
        BleConnectionState.DEVICE_SELECTED -> ConnectionBadgeState.DEVICE_SELECTED
        BleConnectionState.SCANNING -> ConnectionBadgeState.SCANNING
        BleConnectionState.DISCONNECTED -> ConnectionBadgeState.DISCONNECTED
    }

    fun evaluateConnectionDetail(
        state: BleConnectionState,
        notificationStatus: NotificationStatus = NotificationStatus.DISABLED,
        lastRssiDbm: Int? = null
    ): String = when (state) {
        BleConnectionState.CONNECTED -> {
            val base = BleSignalEvaluator.formatConnectionStatusLabel(state, lastRssiDbm)
            when (notificationStatus) {
                NotificationStatus.ENABLED -> "$base — FFE1 notifications enabled"
                NotificationStatus.ENABLING -> "$base — Enabling FFE1 notifications..."
                NotificationStatus.FAILED -> "$base — Notification setup failed"
                NotificationStatus.DISABLED -> "$base — Discovering services..."
            }
        }
        BleConnectionState.CONNECTING -> BleSignalEvaluator.formatConnectionStatusLabel(state, lastRssiDbm)
        BleConnectionState.DEVICE_SELECTED -> BleSignalEvaluator.formatConnectionStatusLabel(state, lastRssiDbm)
        BleConnectionState.SCANNING -> BleSignalEvaluator.formatConnectionStatusLabel(state, lastRssiDbm)
        BleConnectionState.DISCONNECTED -> BleSignalEvaluator.formatConnectionStatusLabel(state, lastRssiDbm)
    }

    fun evaluateFreshness(
        state: BleConnectionState,
        hasTelemetry: Boolean,
        lastPacketWallMs: Long?,
        nowWallMs: Long,
        staleThresholdMs: Long = STALE_THRESHOLD_MS
    ): TelemetryFreshnessBadge {
        if (state != BleConnectionState.CONNECTED) {
            return TelemetryFreshnessBadge(
                state = TelemetryFreshnessState.DISCONNECTED,
                label = "BMS OFFLINE",
                ageSeconds = null
            )
        }
        val ageMs = lastPacketWallMs?.let { (nowWallMs - it).coerceAtLeast(0L) }
        val ageSec = ageMs?.let { ((it / 100.0).roundToInt() / 10.0) }
        if (!hasTelemetry || ageMs == null) {
            return TelemetryFreshnessBadge(
                state = TelemetryFreshnessState.WAITING,
                label = "WAITING FOR REAL BMS DATA",
                ageSeconds = null
            )
        }
        if (ageMs > staleThresholdMs) {
            return TelemetryFreshnessBadge(
                state = TelemetryFreshnessState.STALE,
                label = "NO RECENT NOTIFICATION (${ageSec ?: 0.0}s) — GATT STILL CONNECTED",
                ageSeconds = ageSec
            )
        }
        return TelemetryFreshnessBadge(
            state = TelemetryFreshnessState.LIVE_DATA,
            label = "LIVE DATA",
            ageSeconds = ageSec
        )
    }

    fun formatDurationSeconds(seconds: Long): String {
        if (seconds <= 0L) return "--"
        val hrs = seconds / 3600L
        val mins = (seconds % 3600L) / 60L
        return if (hrs > 0L) "${hrs}h ${mins}m" else "${mins}m"
    }

    fun resolveBatteryCycleDisplay(
        isLiveTelemetry: Boolean,
        liveCycleCount: Long?,
        lastKnownCycleCount: Long?,
        hasCommunicationFailure: Boolean
    ): BatteryCycleDisplayState {
        val validLive = if (isLiveTelemetry) {
            liveCycleCount?.let { Jk02Protocol.parseValidatedCycleCount(it) }
        } else {
            null
        }
        val validLastKnown = lastKnownCycleCount?.let { Jk02Protocol.parseValidatedCycleCount(it) }

        if (validLive != null) {
            return BatteryCycleDisplayState(
                value = validLive,
                valueText = validLive.toString(),
                statusKind = BatteryCycleStatusKind.ACTUAL_LIVE,
                statusLabel = "Actual physical BMS reading",
                sourceCaption = "Source: JK BMS"
            )
        }

        if (hasCommunicationFailure) {
            return if (validLastKnown != null) {
                BatteryCycleDisplayState(
                    value = validLastKnown,
                    valueText = validLastKnown.toString(),
                    statusKind = BatteryCycleStatusKind.COMMUNICATION_FAILURE,
                    statusLabel = "Communication failure · Last known reading",
                    sourceCaption = "Source: JK BMS"
                )
            } else {
                BatteryCycleDisplayState(
                    value = null,
                    valueText = "Unavailable",
                    statusKind = BatteryCycleStatusKind.COMMUNICATION_FAILURE,
                    statusLabel = "Communication failure",
                    sourceCaption = "Source: JK BMS"
                )
            }
        }

        if (validLastKnown != null) {
            return BatteryCycleDisplayState(
                value = validLastKnown,
                valueText = validLastKnown.toString(),
                statusKind = BatteryCycleStatusKind.LAST_KNOWN,
                statusLabel = "Last known reading",
                sourceCaption = "Source: JK BMS"
            )
        }

        return BatteryCycleDisplayState(
            value = null,
            valueText = "Unavailable",
            statusKind = BatteryCycleStatusKind.UNAVAILABLE,
            statusLabel = "Unavailable reading",
            sourceCaption = "Source: JK BMS"
        )
    }

    fun buildDisplayModel(
        connectionState: BleConnectionState,
        notificationStatus: NotificationStatus = NotificationStatus.DISABLED,
        telemetry: JkTelemetryFrame?,
        settings: JkSettingsFrame?,
        deviceInfo: JkDeviceInfoFrame?,
        lastPacketWallMs: Long?,
        nowWallMs: Long,
        fallbackDeviceName: String? = null,
        bleIntervalMs: Long? = null,
        decodeDurationMs: Double? = null,
        rtdbPublishMs: Long? = null,
        firestorePublishMs: Long? = null,
        uiRenderMs: Double? = null,
        samplingHz: Double = 0.0,
        lastRssiDbm: Int? = null,
        lastKnownCycleCount: Long? = null,
        hasCommunicationFailure: Boolean = false
    ): DashboardDisplayModel {
        val connectionBadge = evaluateConnectionBadge(connectionState)
        val connectionStatusDetail = evaluateConnectionDetail(connectionState, notificationStatus, lastRssiDbm)
        val freshness = evaluateFreshness(connectionState, telemetry != null, lastPacketWallMs, nowWallMs)

        // Never display stale or old readings when freshness != LIVE_DATA.
        val effectiveTelemetry = if (freshness.state == TelemetryFreshnessState.LIVE_DATA) telemetry else null
        val effectiveSettings = if (connectionState == BleConnectionState.CONNECTED) settings else null
        val effectiveDeviceInfo = if (connectionState == BleConnectionState.CONNECTED) deviceInfo else null

        val resolvedName = if (connectionState == BleConnectionState.CONNECTED || connectionState == BleConnectionState.CONNECTING) {
            effectiveDeviceInfo?.deviceName?.ifBlank { null } ?: fallbackDeviceName?.ifBlank { null } ?: "--"
        } else {
            fallbackDeviceName?.ifBlank { null } ?: "--"
        }

        val soc = effectiveTelemetry?.socPercent?.coerceIn(0, 100)
        val segmentsLit = soc?.let { ((it + 5) / 10).coerceIn(0, 10) } ?: 0

        val cells = if (effectiveTelemetry != null && effectiveTelemetry.cells.isNotEmpty()) {
            val maxV = effectiveTelemetry.cells.maxOf { it.voltageV }
            val minV = effectiveTelemetry.cells.minOf { it.voltageV }
            val avgV = effectiveTelemetry.cellAvgV
            effectiveTelemetry.cells.map { cell ->
                val deltaMv = ((cell.voltageV - avgV) * 1000.0).roundToInt()
                val isHigh = kotlin.math.abs(cell.voltageV - maxV) < 0.0005
                val isLow = kotlin.math.abs(cell.voltageV - minV) < 0.0005
                val isBal = effectiveTelemetry.balanceActionCode != 0 &&
                    ((effectiveTelemetry.balanceActionCode == 2 && isHigh) ||
                        (effectiveTelemetry.balanceActionCode == 1 && isLow))
                CellDisplayCard(
                    cellNumber = cell.cellNumber,
                    voltageText = String.format(Locale.US, "%.3f V", cell.voltageV),
                    deltaText = if (deltaMv >= 0) "+${deltaMv} mV" else "${deltaMv} mV",
                    wireResText = String.format(Locale.US, "%.3f Ω", cell.wireResistanceOhm),
                    isHighest = isHigh && effectiveTelemetry.cells.size > 1,
                    isLowest = isLow && effectiveTelemetry.cells.size > 1 && !isHigh,
                    isBalancing = isBal
                )
            }
        } else {
            (1..8).map { num ->
                CellDisplayCard(num, "-- V", "Waiting", "--", false, false, false)
            }
        }

        val effectiveDecode = decodeDurationMs ?: effectiveTelemetry?.decodeDurationMs?.takeIf { it > 0.0 }
        val packetTimeDisplay = lastPacketWallMs?.takeIf { connectionState == BleConnectionState.CONNECTED }
            ?.let { formatWallTimestamp(it) } ?: "--"

        return DashboardDisplayModel(
            connectionBadge = connectionBadge,
            connectedDeviceName = resolvedName,
            connectionStatusDetail = connectionStatusDetail,
            freshness = freshness,
            socPercent = soc,
            socText = soc?.let { "$it%" } ?: "--%",
            socTenPercentSegmentsLit = segmentsLit,
            packVoltageText = effectiveTelemetry?.let { String.format(Locale.US, "%.2f V", it.packVoltageV) } ?: "-- V",
            packCurrentText = effectiveTelemetry?.let {
                val sign = if (it.packCurrentA > 0) "+" else ""
                String.format(Locale.US, "%s%.2f A", sign, it.packCurrentA)
            } ?: "-- A",
            packPowerText = effectiveTelemetry?.let { String.format(Locale.US, "%.0f W", it.packPowerW) } ?: "-- W",
            remainingAhText = effectiveTelemetry?.let { String.format(Locale.US, "%.1f Ah", it.remainingCapacityAh) } ?: "-- Ah",
            nominalAhText = effectiveTelemetry?.let { String.format(Locale.US, "%.0f Ah", it.nominalCapacityAh) }
                ?: effectiveSettings?.let { String.format(Locale.US, "%.0f Ah", it.nominalCapacityAh) } ?: "-- Ah",
            cycleCountText = effectiveTelemetry?.cycleCount?.toString() ?: "--",
            batteryCycleDisplay = resolveBatteryCycleDisplay(
                isLiveTelemetry = freshness.state == TelemetryFreshnessState.LIVE_DATA,
                liveCycleCount = effectiveTelemetry?.cycleCount,
                lastKnownCycleCount = lastKnownCycleCount,
                hasCommunicationFailure = hasCommunicationFailure
            ),
            sohText = effectiveTelemetry?.let { if (it.sohPercent > 0) "${it.sohPercent}%" else "--%" } ?: "--%",
            runtimeText = effectiveTelemetry?.let { formatDurationSeconds(it.runtimeSeconds) } ?: "--",
            cellCountLabel = effectiveTelemetry?.let { "${it.cells.size}S" }
                ?: effectiveSettings?.let { "${it.cellCount}S" } ?: "--",
            cellAvgText = effectiveTelemetry?.let { String.format(Locale.US, "%.3f V", it.cellAvgV) } ?: "-- V",
            cellMaxText = effectiveTelemetry?.cells?.maxOfOrNull { it.voltageV }?.let { String.format(Locale.US, "%.3f V", it) } ?: "-- V",
            cellMinText = effectiveTelemetry?.cells?.minOfOrNull { it.voltageV }?.let { String.format(Locale.US, "%.3f V", it) } ?: "-- V",
            cellSpreadText = effectiveTelemetry?.let { "${it.cellDiffMv} mV" } ?: "-- mV",
            mosfetTempText = effectiveTelemetry?.let { String.format(Locale.US, "%.1f °C", it.mosfetTempC) } ?: "-- °C",
            temp1Text = effectiveTelemetry?.let { String.format(Locale.US, "%.1f °C", it.batteryTemp1C) } ?: "-- °C",
            temp2Text = effectiveTelemetry?.batteryTemp2C?.let { String.format(Locale.US, "%.1f °C", it) } ?: "-- °C",
            temp3Text = effectiveTelemetry?.batteryTemp3C?.let { String.format(Locale.US, "%.1f °C", it) } ?: "-- °C",
            temp4Text = effectiveTelemetry?.batteryTemp4C?.let { String.format(Locale.US, "%.1f °C", it) } ?: "-- °C",
            temp5Text = effectiveTelemetry?.batteryTemp5C?.let { String.format(Locale.US, "%.1f °C", it) } ?: "-- °C",
            chargeMosfetText = effectiveTelemetry?.let { if (it.chargeMosfetOn) "ON" else "OFF" } ?: "--",
            dischargeMosfetText = effectiveTelemetry?.let { if (it.dischargeMosfetOn) "ON" else "OFF" } ?: "--",
            balancerText = effectiveTelemetry?.let {
                if (it.balancerEnabled) "ACTIVE (${String.format(Locale.US, "%.2f A", it.balancingCurrentA)})" else "IDLE"
            } ?: "--",
            balancingCurrentText = effectiveTelemetry?.let { String.format(Locale.US, "%.2f A", it.balancingCurrentA) } ?: "-- A",
            activeAlarms = effectiveTelemetry?.activeErrorMessages ?: emptyList(),
            cells = cells,
            deviceNameText = effectiveDeviceInfo?.deviceName?.ifBlank { null } ?: "--",
            hardwareVerText = effectiveDeviceInfo?.hardwareVersion?.ifBlank { null } ?: "--",
            softwareVerText = effectiveDeviceInfo?.softwareVersion?.ifBlank { null } ?: "--",
            serialText = effectiveDeviceInfo?.serialNumber?.ifBlank { null } ?: "--",
            uart1ProtocolText = effectiveDeviceInfo?.uart1Protocol?.ifBlank { null } ?: "--",
            settingsOvpText = effectiveSettings?.let { String.format(Locale.US, "%.3f V", it.cellOvpV) } ?: "--",
            settingsOvprText = effectiveSettings?.let { String.format(Locale.US, "%.3f V", it.cellOvprV) } ?: "--",
            settingsUvpText = effectiveSettings?.let { String.format(Locale.US, "%.3f V", it.cellUvpV) } ?: "--",
            settingsUvprText = effectiveSettings?.let { String.format(Locale.US, "%.3f V", it.cellUvprV) } ?: "--",
            settingsMaxChgText = effectiveSettings?.let { String.format(Locale.US, "%.1f A", it.maxChargeCurrentA) } ?: "--",
            settingsMaxDsgText = effectiveSettings?.let { String.format(Locale.US, "%.1f A", it.maxDischargeCurrentA) } ?: "--",
            settingsOtpText = effectiveSettings?.let { String.format(Locale.US, "%.1f / %.1f °C", it.chargeOtpC, it.mosfetOtpC) } ?: "--",
            settingsUtpText = effectiveSettings?.let { String.format(Locale.US, "%.1f °C", it.chargeUtpC) } ?: "--",
            settingsBalStartText = effectiveSettings?.let { String.format(Locale.US, "%.3f V", it.balanceStartVoltageV) } ?: "--",
            settingsBalTrigText = effectiveSettings?.let { String.format(Locale.US, "%.3f V", it.balanceTriggerVoltageV) } ?: "--",
            bleRxIntervalText = if (effectiveTelemetry != null && bleIntervalMs != null) "${bleIntervalMs} ms" else "--",
            decodeDurationText = if (effectiveTelemetry != null && effectiveDecode != null) String.format(Locale.US, "%.2f ms", effectiveDecode) else "--",
            rtdbPublishText = if (effectiveTelemetry != null && rtdbPublishMs != null) "${rtdbPublishMs} ms" else "--",
            firestorePublishText = if (effectiveTelemetry != null && firestorePublishMs != null) "${firestorePublishMs} ms" else "--",
            uiRenderText = if (effectiveTelemetry != null && uiRenderMs != null) String.format(Locale.US, "%.2f ms", uiRenderMs) else "--",
            samplingHzText = if (effectiveTelemetry != null && samplingHz > 0.0) String.format(Locale.US, "%.1f Hz", samplingHz) else "--",
            lastPacketTimeText = packetTimeDisplay,
            packetSeqText = if (effectiveTelemetry != null && effectiveTelemetry.sequenceNumber > 0L) "#${effectiveTelemetry.sequenceNumber}" else "--"
        )
    }
}
