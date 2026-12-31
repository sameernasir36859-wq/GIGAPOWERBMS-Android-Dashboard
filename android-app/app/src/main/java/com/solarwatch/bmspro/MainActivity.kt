package com.solarwatch.bmspro

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import com.solarwatch.bmspro.service.RemoteFirebaseMonitorService
import com.solarwatch.bmspro.sync.RemoteFirebaseDashboardRepository
import com.solarwatch.bmspro.ui.SolarWatchDashboardRoot
import com.solarwatch.bmspro.update.AppUpdateCheckWorker
import com.solarwatch.bmspro.update.AppUpdateCoordinator

/**
 * Pure Remote BMS Dashboard Client entry activity.
 *
 * Connects exclusively to the user's already-running Android Gateway mobile phone through
 * Firebase Realtime Database and Firestore. Performs ZERO Bluetooth scanning, GATT connections,
 * or BLE permission prompts.
 */
class MainActivity : ComponentActivity() {
    private lateinit var remoteRepo: RemoteFirebaseDashboardRepository
    private lateinit var updateCoordinator: AppUpdateCoordinator
    private val openUpdateCenterSignal = mutableIntStateOf(0)

    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (updateCoordinator.canRequestPackageInstalls()) {
            updateCoordinator.retryInstallIfReady { launchInstallPermissionSettings() }
        } else {
            Toast.makeText(
                this,
                "Install permission is required to apply the verified GIGAPOWERBMS update.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            Toast.makeText(this, "Battery alarm notifications enabled.", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(
                this,
                "Notification permission denied. Enable notifications in App Settings for audible SOC alerts.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private val alarmSoundPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val data = result.data
            val pickedUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            }
            val alarmManager = remoteRepo.alarmManager
            if (pickedUri != null) {
                val title = alarmManager.resolveSoundTitle(pickedUri)
                alarmManager.saveSelectedSound(pickedUri, title)
                Toast.makeText(this, "Alarm sound saved: $title", Toast.LENGTH_SHORT).show()
            } else {
                alarmManager.saveSelectedSound(null)
                Toast.makeText(this, "Reset to default system alarm sound.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_SolarWatch)
        super.onCreate(savedInstanceState)

        remoteRepo = RemoteFirebaseDashboardRepository.getInstance(applicationContext)
        remoteRepo.start()
        RemoteFirebaseMonitorService.ensureStarted(applicationContext)

        updateCoordinator = AppUpdateCoordinator.getInstance(applicationContext)
        updateCoordinator.checkForUpdates(manual = false)
        if (intent?.getBooleanExtra(AppUpdateCheckWorker.EXTRA_OPEN_UPDATE_CENTER, false) == true) {
            openUpdateCenterSignal.intValue += 1
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color(0xFF050811),
                    surface = Color(0xFF0B1120),
                    primary = Color(0xFF06B6D4),
                    secondary = Color(0xFF10B981)
                )
            ) {
                SolarWatchDashboardRoot(
                    remoteRepo = remoteRepo,
                    updateCoordinator = updateCoordinator,
                    openUpdateCenterSignal = openUpdateCenterSignal.intValue,
                    onShareDiagnosticReport = { shareDiagnosticReport(it) },
                    onCopyDiagnosticReport = { copyDiagnosticReport(it) },
                    onRequestNotificationPermission = { requestPostNotificationsExplicitly() },
                    onOpenNotificationSettings = { openNotificationSettings() },
                    onOpenAppSettings = { openAppSettings() },
                    onPickAlarmSound = { launchAlarmSoundPicker() },
                    onOpenSoundSettings = { openSoundSettings() },
                    onRequestIgnoreBatteryOptimizations = { requestIgnoreBatteryOptimizations() },
                    onOpenBatterySettings = { openBatterySettings() },
                    onRequestInstallPermission = { launchInstallPermissionSettings() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(AppUpdateCheckWorker.EXTRA_OPEN_UPDATE_CENTER, false)) {
            openUpdateCenterSignal.intValue += 1
        }
    }

    private fun launchInstallPermissionSettings() {
        runCatching {
            installPermissionLauncher.launch(updateCoordinator.buildInstallPermissionIntent())
        }.onFailure {
            Toast.makeText(
                this,
                "Unable to open Install Unknown Apps settings. Enable it manually in App Settings.",
                Toast.LENGTH_LONG
            ).show()
            openAppSettings()
        }
    }

    private fun requestPostNotificationsExplicitly() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                runCatching {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }.onFailure { openNotificationSettings() }
                return
            }
        }
        openNotificationSettings()
    }

    private fun openNotificationSettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            startActivity(intent)
        }.onFailure {
            openAppSettings()
        }
    }

    private fun launchAlarmSoundPicker() {
        val alarmManager = remoteRepo.alarmManager
        val existingUri = alarmManager.effectiveAlarmUri()
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Select Battery SOC Alarm Sound")
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
            putExtra(
                RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI,
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            )
        }
        runCatching {
            alarmSoundPickerLauncher.launch(intent)
        }.onFailure { err ->
            Toast.makeText(this, "Unable to open phone alarm picker (${err.message}).", Toast.LENGTH_LONG).show()
            openSoundSettings()
        }
    }

    private fun openSoundSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_SOUND_SETTINGS))
        }.onFailure {
            openAppSettings()
        }
    }

    private fun openAppSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            })
        }
    }

    private fun requestIgnoreBatteryOptimizations() {
        if (RemoteFirebaseMonitorService.isBatteryOptimizationExempt(this)) {
            Toast.makeText(this, "GIGAPOWERBMS already has Unrestricted battery access.", Toast.LENGTH_SHORT).show()
            openBatterySettings()
            return
        }
        runCatching {
            startActivity(RemoteFirebaseMonitorService.buildIgnoreBatteryOptimizationIntent(this))
        }.onFailure {
            openBatterySettings()
        }
    }

    private fun openBatterySettings() {
        runCatching {
            startActivity(RemoteFirebaseMonitorService.buildAppBatterySettingsIntent(this))
        }.onFailure {
            openAppSettings()
        }
    }

    private fun shareDiagnosticReport(report: String) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "GIGAPOWERBMS Remote Dashboard Diagnostics")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        startActivity(Intent.createChooser(sendIntent, "Share Diagnostic Report"))
    }

    private fun copyDiagnosticReport(report: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("GIGAPOWERBMS Diagnostics", report))
        Toast.makeText(this, "Diagnostic report copied to clipboard", Toast.LENGTH_SHORT).show()
    }
}
