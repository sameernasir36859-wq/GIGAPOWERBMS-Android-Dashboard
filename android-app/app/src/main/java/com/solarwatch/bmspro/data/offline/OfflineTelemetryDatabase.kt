package com.solarwatch.bmspro.data.offline

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [OfflineTelemetryEntity::class],
    version = 2,
    exportSchema = false
)
abstract class OfflineTelemetryDatabase : RoomDatabase() {
    abstract fun offlineTelemetryDao(): OfflineTelemetryDao

    companion object {
        private const val DATABASE_NAME = "solarwatch_offline_telemetry.db"

        /**
         * Lossless v1 -> v2 schema migration preserving every existing queued BLE telemetry packet.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS offline_telemetry_packets_v2 (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        event_id TEXT NOT NULL,
                        owner_uid TEXT NOT NULL,
                        device_id TEXT NOT NULL,
                        sequence_number INTEGER NOT NULL,
                        device_timestamp_ms INTEGER,
                        received_at_wall_ms INTEGER NOT NULL,
                        received_at_mono_ms INTEGER NOT NULL,
                        created_at_wall_ms INTEGER NOT NULL,
                        upload_status TEXT NOT NULL,
                        firestore_uploaded INTEGER NOT NULL,
                        rtdb_latest_uploaded INTEGER NOT NULL,
                        retry_count INTEGER NOT NULL,
                        last_attempt_at_ms INTEGER,
                        next_retry_at_ms INTEGER NOT NULL,
                        last_error TEXT,
                        uploaded_at_ms INTEGER,
                        soc_percent INTEGER NOT NULL,
                        soh_percent INTEGER NOT NULL,
                        pack_voltage_v REAL NOT NULL,
                        pack_current_a REAL NOT NULL,
                        pack_power_w REAL NOT NULL,
                        remaining_capacity_ah REAL NOT NULL,
                        nominal_capacity_ah REAL NOT NULL,
                        cycle_count INTEGER NOT NULL,
                        mosfet_temp_c REAL NOT NULL,
                        battery_temp_1_c REAL NOT NULL,
                        battery_temp_2_c REAL,
                        battery_temp_3_c REAL,
                        battery_temp_4_c REAL,
                        battery_temp_5_c REAL,
                        balancing_current_a REAL NOT NULL,
                        charge_mosfet_on INTEGER NOT NULL,
                        discharge_mosfet_on INTEGER NOT NULL,
                        balancer_enabled INTEGER NOT NULL,
                        alarm_mask INTEGER NOT NULL,
                        cell_avg_v REAL NOT NULL,
                        cell_diff_mv INTEGER NOT NULL,
                        decode_duration_ms REAL NOT NULL,
                        balance_action_code INTEGER NOT NULL,
                        runtime_seconds INTEGER NOT NULL,
                        battery_type_code INTEGER,
                        charger_plugged INTEGER,
                        heating_active INTEGER NOT NULL,
                        protocol_version TEXT NOT NULL,
                        cells_encoded TEXT NOT NULL,
                        active_errors_encoded TEXT NOT NULL,
                        device_name TEXT,
                        hardware_version TEXT,
                        software_version TEXT,
                        serial_number TEXT,
                        vendor_id TEXT,
                        uart1_protocol TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO offline_telemetry_packets_v2 (
                        id, event_id, owner_uid, device_id, sequence_number, device_timestamp_ms,
                        received_at_wall_ms, received_at_mono_ms, created_at_wall_ms,
                        upload_status, firestore_uploaded, rtdb_latest_uploaded,
                        retry_count, last_attempt_at_ms, next_retry_at_ms, last_error, uploaded_at_ms,
                        soc_percent, soh_percent, pack_voltage_v, pack_current_a, pack_power_w,
                        remaining_capacity_ah, nominal_capacity_ah, cycle_count,
                        mosfet_temp_c, battery_temp_1_c, battery_temp_2_c, battery_temp_3_c,
                        battery_temp_4_c, battery_temp_5_c, balancing_current_a,
                        charge_mosfet_on, discharge_mosfet_on, balancer_enabled, alarm_mask,
                        cell_avg_v, cell_diff_mv, decode_duration_ms, balance_action_code,
                        runtime_seconds, battery_type_code, charger_plugged, heating_active,
                        protocol_version, cells_encoded, active_errors_encoded,
                        device_name, hardware_version, software_version, serial_number,
                        vendor_id, uart1_protocol
                    )
                    SELECT
                        id,
                        'evt_' || sequence_number || '_' || received_at_wall_ms,
                        owner_uid, device_id, sequence_number, NULL,
                        received_at_wall_ms, received_at_mono_ms, buffered_at_wall_ms,
                        'PENDING', 0, 0,
                        0, NULL, 0, NULL, NULL,
                        soc_percent, soh_percent, pack_voltage_v, pack_current_a, pack_power_w,
                        remaining_capacity_ah, nominal_capacity_ah, cycle_count,
                        mosfet_temp_c, battery_temp_1_c, battery_temp_2_c, battery_temp_3_c,
                        battery_temp_4_c, battery_temp_5_c, balancing_current_a,
                        charge_mosfet_on, discharge_mosfet_on, balancer_enabled, alarm_mask,
                        cell_avg_v, cell_diff_mv, decode_duration_ms, balance_action_code,
                        runtime_seconds, battery_type_code, charger_plugged, heating_active,
                        protocol_version, cells_encoded, active_errors_encoded,
                        device_name, hardware_version, software_version, serial_number,
                        vendor_id, uart1_protocol
                    FROM offline_telemetry_packets
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE offline_telemetry_packets")
                db.execSQL("ALTER TABLE offline_telemetry_packets_v2 RENAME TO offline_telemetry_packets")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_offline_telemetry_packets_event_id ON offline_telemetry_packets (event_id)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_offline_telemetry_packets_owner_uid_device_id_sequence_number ON offline_telemetry_packets (owner_uid, device_id, sequence_number)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_offline_telemetry_packets_owner_uid_upload_status_next_retry_at_ms_sequence_number ON offline_telemetry_packets (owner_uid, upload_status, next_retry_at_ms, sequence_number)")
            }
        }

        @Volatile
        private var instance: OfflineTelemetryDatabase? = null

        fun getInstance(context: Context): OfflineTelemetryDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    OfflineTelemetryDatabase::class.java,
                    DATABASE_NAME
                )
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .addMigrations(MIGRATION_1_2)
                    // Intentionally NO fallbackToDestructiveMigration() — zero-loss guarantee!
                    .build()
                    .also { instance = it }
            }
    }
}
