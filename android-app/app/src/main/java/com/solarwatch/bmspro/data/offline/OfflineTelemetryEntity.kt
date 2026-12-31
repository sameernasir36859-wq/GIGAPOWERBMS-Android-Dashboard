package com.solarwatch.bmspro.data.offline

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Durable upload state for every valid JK BMS telemetry packet stored in Room.
 */
object PacketUploadStatus {
    const val PENDING = "PENDING"
    const val UPLOADING = "UPLOADING"
    const val RETRY_SCHEDULED = "RETRY_SCHEDULED"
    const val UPLOADED = "UPLOADED"
    const val AUTH_BLOCKED = "AUTH_BLOCKED"
    const val OWNER_UNASSIGNED = "OWNER_UNASSIGNED"
    /** Retained locally in Room under OfflineRetentionPolicy without cloud replay. */
    const val LOCAL_RETAINED = "LOCAL_RETAINED"
}

/**
 * Persistent Room entity storing valid JK BMS telemetry packets received over BLE
 * (whether Wi-Fi is ON or OFF) for local retention and diagnostics.
 *
 * Durability & isolation guarantees:
 * - UNIQUE index on event_id and (owner_uid, device_id, sequence_number) prevents duplicate rows.
 * - Offline packets are NEVER replayed to Firebase Firestore or RTDB telemetry/latest upon reconnect;
 *   only the latest live connected BMS frame resumes sync immediately, while older local records
 *   are pruned safely by the explicit OfflineRetentionPolicy.
 */
@Entity(
    tableName = "offline_telemetry_packets",
    indices = [
        Index(value = ["event_id"], unique = true),
        Index(value = ["owner_uid", "device_id", "sequence_number"], unique = true),
        Index(value = ["owner_uid", "upload_status", "next_retry_at_ms", "sequence_number"])
    ]
)
data class OfflineTelemetryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    @ColumnInfo(name = "event_id")
    val eventId: String,

    @ColumnInfo(name = "owner_uid")
    val ownerUid: String,

    @ColumnInfo(name = "device_id")
    val deviceId: String,

    @ColumnInfo(name = "sequence_number")
    val sequenceNumber: Long,

    /**
     * Original absolute epoch timestamp reported by the BMS hardware when available.
     * JK02 0x02 frames report relative runtimeSeconds rather than UTC epoch, so this stays null
     * unless a frame supplies a genuine device clock.
     */
    @ColumnInfo(name = "device_timestamp_ms")
    val deviceTimestampMs: Long? = null,

    @ColumnInfo(name = "received_at_wall_ms")
    val receivedAtWallMs: Long,

    @ColumnInfo(name = "received_at_mono_ms")
    val receivedAtMonoMs: Long,

    @ColumnInfo(name = "created_at_wall_ms")
    val createdAtWallMs: Long,

    @ColumnInfo(name = "upload_status")
    val uploadStatus: String = PacketUploadStatus.PENDING,

    @ColumnInfo(name = "firestore_uploaded")
    val firestoreUploaded: Boolean = false,

    @ColumnInfo(name = "rtdb_latest_uploaded")
    val rtdbLatestUploaded: Boolean = false,

    @ColumnInfo(name = "retry_count")
    val retryCount: Int = 0,

    @ColumnInfo(name = "last_attempt_at_ms")
    val lastAttemptAtMs: Long? = null,

    @ColumnInfo(name = "next_retry_at_ms")
    val nextRetryAtMs: Long = 0L,

    @ColumnInfo(name = "last_error")
    val lastError: String? = null,

    @ColumnInfo(name = "uploaded_at_ms")
    val uploadedAtMs: Long? = null,

    @ColumnInfo(name = "soc_percent")
    val socPercent: Int,

    @ColumnInfo(name = "soh_percent")
    val sohPercent: Int,

    @ColumnInfo(name = "pack_voltage_v")
    val packVoltageV: Double,

    @ColumnInfo(name = "pack_current_a")
    val packCurrentA: Double,

    @ColumnInfo(name = "pack_power_w")
    val packPowerW: Double,

    @ColumnInfo(name = "remaining_capacity_ah")
    val remainingCapacityAh: Double,

    @ColumnInfo(name = "nominal_capacity_ah")
    val nominalCapacityAh: Double,

    @ColumnInfo(name = "cycle_count")
    val cycleCount: Long,

    @ColumnInfo(name = "mosfet_temp_c")
    val mosfetTempC: Double,

    @ColumnInfo(name = "battery_temp_1_c")
    val batteryTemp1C: Double,

    @ColumnInfo(name = "battery_temp_2_c")
    val batteryTemp2C: Double?,

    @ColumnInfo(name = "battery_temp_3_c")
    val batteryTemp3C: Double?,

    @ColumnInfo(name = "battery_temp_4_c")
    val batteryTemp4C: Double?,

    @ColumnInfo(name = "battery_temp_5_c")
    val batteryTemp5C: Double?,

    @ColumnInfo(name = "balancing_current_a")
    val balancingCurrentA: Double,

    @ColumnInfo(name = "charge_mosfet_on")
    val chargeMosfetOn: Boolean,

    @ColumnInfo(name = "discharge_mosfet_on")
    val dischargeMosfetOn: Boolean,

    @ColumnInfo(name = "balancer_enabled")
    val balancerEnabled: Boolean,

    @ColumnInfo(name = "alarm_mask")
    val alarmMask: Int,

    @ColumnInfo(name = "cell_avg_v")
    val cellAvgV: Double,

    @ColumnInfo(name = "cell_diff_mv")
    val cellDiffMv: Int,

    @ColumnInfo(name = "decode_duration_ms")
    val decodeDurationMs: Double,

    @ColumnInfo(name = "balance_action_code")
    val balanceActionCode: Int,

    @ColumnInfo(name = "runtime_seconds")
    val runtimeSeconds: Long,

    @ColumnInfo(name = "battery_type_code")
    val batteryTypeCode: Int?,

    @ColumnInfo(name = "charger_plugged")
    val chargerPlugged: Boolean?,

    @ColumnInfo(name = "heating_active")
    val heatingActive: Boolean,

    @ColumnInfo(name = "protocol_version")
    val protocolVersion: String,

    @ColumnInfo(name = "cells_encoded")
    val cellsEncoded: String,

    @ColumnInfo(name = "active_errors_encoded")
    val activeErrorsEncoded: String,

    @ColumnInfo(name = "device_name")
    val deviceName: String?,

    @ColumnInfo(name = "hardware_version")
    val hardwareVersion: String?,

    @ColumnInfo(name = "software_version")
    val softwareVersion: String?,

    @ColumnInfo(name = "serial_number")
    val serialNumber: String?,

    @ColumnInfo(name = "vendor_id")
    val vendorId: String?,

    @ColumnInfo(name = "uart1_protocol")
    val uart1Protocol: String?
)
