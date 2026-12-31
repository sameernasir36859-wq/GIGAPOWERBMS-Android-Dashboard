package com.solarwatch.bmspro.data

import com.solarwatch.bmspro.protocol.JkDeviceInfoFrame
import com.solarwatch.bmspro.protocol.JkProtocolVersion
import com.solarwatch.bmspro.protocol.JkSettingsFrame
import com.solarwatch.bmspro.protocol.JkTelemetryFrame
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Thread-safe, application-level telemetry repository sitting between the BLE layer and both
 * the Android UI and FirebaseSyncRepository.
 *
 * Strictly isolated architecture guarantees:
 * - ZERO Bluetooth / BluetoothGatt imports or control calls.
 * - ZERO Firebase / cloud imports or network-state checks.
 * - Holds only genuine parsed JK BMS frames received from the active BLE session.
 * - Synchronous [durablePacketSink] ensures every valid packet reaches the persistent Room
 *   transaction queue directly WITHOUT passing through a lossy DROP_OLDEST SharedFlow.
 * - Wi-Fi loss, cloud errors, or auth state changes NEVER clear or interrupt these streams.
 */
class TelemetryRepository {
    private val _latestTelemetry = MutableStateFlow<JkTelemetryFrame?>(null)
    val latestTelemetry: StateFlow<JkTelemetryFrame?> = _latestTelemetry

    private val _telemetryEvents = MutableSharedFlow<JkTelemetryFrame>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val telemetryEvents: SharedFlow<JkTelemetryFrame> = _telemetryEvents

    private val _latestSettings = MutableStateFlow<JkSettingsFrame?>(null)
    val latestSettings: StateFlow<JkSettingsFrame?> = _latestSettings

    private val _settingsEvents = MutableSharedFlow<JkSettingsFrame>(
        replay = 1,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val settingsEvents: SharedFlow<JkSettingsFrame> = _settingsEvents

    private val _deviceInfo = MutableStateFlow<JkDeviceInfoFrame?>(null)
    val deviceInfo: StateFlow<JkDeviceInfoFrame?> = _deviceInfo

    private val _detectedProtocolVersion = MutableStateFlow(JkProtocolVersion.JK02_32S)
    val detectedProtocolVersion: StateFlow<JkProtocolVersion> = _detectedProtocolVersion

    private val _samplingHz = MutableStateFlow(0.0)
    val samplingHz: StateFlow<Double> = _samplingHz

    @Volatile
    private var durablePacketSink: ((JkTelemetryFrame, JkDeviceInfoFrame?) -> Unit)? = null

    /**
     * Registers the synchronous durable persistence sink (Room WAL write). Exceptions thrown by
     * the sink are caught so storage/cloud issues can NEVER disrupt BLE reception.
     */
    fun setDurablePacketSink(sink: ((JkTelemetryFrame, JkDeviceInfoFrame?) -> Unit)?) {
        durablePacketSink = sink
    }

    fun publishTelemetry(frame: JkTelemetryFrame) {
        // Persist synchronously FIRST before emitting onto any in-memory flow.
        val sink = durablePacketSink
        if (sink != null) {
            runCatching { sink.invoke(frame, _deviceInfo.value) }
        }
        _latestTelemetry.value = frame
        _telemetryEvents.tryEmit(frame)
    }

    fun publishSettings(settings: JkSettingsFrame) {
        _latestSettings.value = settings
        _settingsEvents.tryEmit(settings)
    }

    fun publishDeviceInfo(info: JkDeviceInfoFrame) {
        _deviceInfo.value = info
    }

    fun updateDetectedProtocolVersion(version: JkProtocolVersion) {
        _detectedProtocolVersion.value = version
    }

    fun updateSamplingHz(hz: Double) {
        _samplingHz.value = hz
    }

    /**
     * Clears in-memory session telemetry ONLY on manual BLE disconnect or genuine BluetoothGatt
     * disconnect. NEVER invoked on Wi-Fi loss, network outages, or Firebase failures.
     * NEVER clears persistent Room storage!
     */
    fun clearSessionData() {
        _latestTelemetry.value = null
        _latestSettings.value = null
        _deviceInfo.value = null
        _samplingHz.value = 0.0
    }
}
