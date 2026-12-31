package com.solarwatch.bmspro

import android.app.Application
import android.util.Log
import com.google.firebase.FirebaseApp
import com.solarwatch.bmspro.service.RemoteFirebaseMonitorService
import com.solarwatch.bmspro.sync.RemoteFirebaseDashboardRepository
import com.solarwatch.bmspro.update.AppUpdateCheckWorker

/**
 * Remote BMS Dashboard application entry point.
 *
 * Initializes Firebase and starts the RemoteFirebaseDashboardRepository + RemoteFirebaseMonitorService
 * to receive live JK BMS telemetry and low-battery / hardware alarms continuously.
 * Performs ZERO direct Bluetooth scanning, GATT connections, or gateway uploads.
 */
class SolarWatchApplication : Application() {
    companion object {
        @Volatile
        var firebaseInitialized: Boolean = false
            private set

        @Volatile
        var firebaseConfigError: String? = null
            private set
    }

    override fun onCreate() {
        super.onCreate()
        val result = runCatching {
            val existing = FirebaseApp.getApps(this)
            if (existing.isEmpty()) {
                FirebaseApp.initializeApp(this)
            } else {
                existing.first()
            }
        }
        val app = result.getOrNull()
        if (app != null) {
            firebaseInitialized = true
            firebaseConfigError = null
        } else {
            firebaseInitialized = false
            firebaseConfigError =
                "Missing genuine android-app/app/google-services.json for com.solarwatch.bmspro (project gen-lang-client-0588372091). Download it from Firebase Console to enable remote dashboard sync."
            Log.e(
                "SolarWatchApp",
                "$firebaseConfigError Cause: ${result.exceptionOrNull()?.message ?: "Default FirebaseApp options unavailable"}"
            )
        }

        // Start remote Firebase RTDB/Firestore listener repository (zero Bluetooth).
        runCatching {
            RemoteFirebaseDashboardRepository.getInstance(this).start()
            RemoteFirebaseMonitorService.ensureStarted(this)
        }.onFailure { err ->
            Log.e(
                "SolarWatchApp",
                "Remote dashboard initialization failed: ${err.message}",
                err
            )
        }

        // Schedule battery-aware periodic GitHub Release update checks (non-intrusive).
        runCatching {
            AppUpdateCheckWorker.syncSchedule(this)
        }.onFailure { err ->
            Log.w("SolarWatchApp", "Update checker scheduling skipped: ${err.message}")
        }
    }
}
