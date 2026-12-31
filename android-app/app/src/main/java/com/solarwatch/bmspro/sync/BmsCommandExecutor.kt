package com.solarwatch.bmspro.sync

import com.solarwatch.bmspro.protocol.JkDeviceInfoFrame
import com.solarwatch.bmspro.protocol.JkSettingsFrame

/**
 * Pure-Kotlin result of executing a validated JK BMS command over BLE.
 */
data class BmsCommandExecutionResult(
    val ok: Boolean,
    val status: String,
    val readbackValue: String? = null,
    val errorMessage: String? = null,
    val updatedSettings: JkSettingsFrame? = null,
    val updatedDeviceInfo: JkDeviceInfoFrame? = null
)

/**
 * Dependency-inversion boundary between FirebaseSyncRepository and the BLE layer.
 *
 * FirebaseSyncRepository NEVER imports BluetoothGatt, BluetoothAdapter, BleScanner, or
 * BleGatewayService, and NEVER triggers scan/connect/disconnect through this interface.
 */
interface BmsCommandExecutor {
    suspend fun executeRegisterCommand(
        paramId: String,
        requestedValue: String
    ): BmsCommandExecutionResult
}
