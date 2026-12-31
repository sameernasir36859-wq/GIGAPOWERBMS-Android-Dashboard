package com.solarwatch.bmspro.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Strictly manual native Android BLE scanner.
 *
 * - Starts ONLY when the user explicitly calls startScan().
 * - Stops immediately when the user calls stopScan() or selects a device to connect.
 * - Never scans automatically, never runs periodic/background loops, never connects to any device.
 */
class BleScanner(private val context: Context) {
    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        mgr?.adapter
    }

    companion object {
        const val SCAN_TIMEOUT_MS = 20_000L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val callbackRegistered = AtomicBoolean(false)
    private val scanTimeoutRunnable = Runnable {
        if (callbackRegistered.get()) {
            stopScanInternal(timedOut = true)
        }
    }

    private val _devices = MutableStateFlow<List<ScannedBleDevice>>(emptyList())
    val devices: StateFlow<List<ScannedBleDevice>> = _devices

    private val _scanStatus = MutableStateFlow(BleScanStatus())
    val scanStatus: StateFlow<BleScanStatus> = _scanStatus

    private var onScanStateChanged: ((Boolean) -> Unit)? = null

    fun setScanStateListener(listener: (Boolean) -> Unit) {
        onScanStateChanged = listener
    }

    fun hasBleScanPermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    fun hasBleConnectPermission(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

    fun isBluetoothEnabled(): Boolean = runCatching { bluetoothAdapter?.isEnabled == true }.getOrDefault(false)

    fun isLocationEnabled(): Boolean {
        val mgr = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return runCatching { mgr.isLocationEnabled }.getOrDefault(false)
    }

    fun isScanning(): Boolean = callbackRegistered.get()

    fun refreshPreFlightStatus() {
        _scanStatus.value = _scanStatus.value.copy(
            bluetoothDisabled = !isBluetoothEnabled(),
            permissionsRequired = !hasBleScanPermission(),
            locationDisabled = Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !isLocationEnabled()
        )
    }

    fun reportPermissionDenied(message: String) {
        _scanStatus.value = BleScanStatus(
            isScanning = false,
            error = message,
            permissionsRequired = true
        )
    }

    fun reportBluetoothDisabled(message: String = "Bluetooth is turned OFF. Turn Bluetooth ON to scan.") {
        _scanStatus.value = BleScanStatus(
            isScanning = false,
            error = message,
            bluetoothDisabled = true
        )
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (r in results) handleResult(r)
        }

        override fun onScanFailed(errorCode: Int) {
            mainHandler.removeCallbacks(scanTimeoutRunnable)
            callbackRegistered.set(false)
            onScanStateChanged?.invoke(false)
            val err = BleHelpers.decodeScanFailure(errorCode)
            _scanStatus.value = _scanStatus.value.copy(
                isScanning = false,
                error = err,
                message = "Scan failed"
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleResult(result: ScanResult) {
        val device = result.device ?: return
        val address = device.address?.uppercase(Locale.US) ?: return
        val rawType = runCatching { device.type }.getOrDefault(BluetoothDevice.DEVICE_TYPE_UNKNOWN)
        if (BleHelpers.isClassicOnlyDeviceType(rawType)) return

        val uuids = result.scanRecord?.serviceUuids
            ?.mapNotNull { it?.uuid?.toString()?.uppercase(Locale.US) }
            ?: emptyList()
        val devName = if (hasBleConnectPermission()) runCatching { device.name }.getOrNull() else null
        val (displayName, isUnnamed) = BleHelpers.resolveDisplayName(
            deviceName = devName,
            scanRecordName = result.scanRecord?.deviceName,
            serviceUuids = uuids
        )

        val item = ScannedBleDevice(
            name = displayName,
            address = address,
            rssi = result.rssi,
            advertisedServiceUuids = uuids,
            isLikelyJkBms = BleHelpers.isLikelyJkBms(displayName, uuids),
            isUnnamed = isUnnamed,
            lastSeenWallMs = System.currentTimeMillis()
        )
        val updated = BleHelpers.upsertDevice(_devices.value, item)
        _devices.value = updated
        if (callbackRegistered.get()) {
            _scanStatus.value = _scanStatus.value.copy(
                isScanning = true,
                error = null,
                message = "Scanning… ${updated.size} BLE device(s) found. Tap your JK BMS to select."
            )
        }
    }

    /**
     * Performs ONE manual BLE scan. Caller must ensure no connection is currently active.
     */
    @SuppressLint("MissingPermission")
    fun startScan(): Boolean {
        val adapter = bluetoothAdapter ?: run {
            _scanStatus.value = BleScanStatus(isScanning = false, error = "Bluetooth hardware unavailable.")
            return false
        }
        if (!adapter.isEnabled) {
            reportBluetoothDisabled()
            return false
        }
        if (!hasBleScanPermission()) {
            val msg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                "Nearby Devices permission (BLUETOOTH_SCAN) is required to scan."
            } else {
                "Fine Location permission is required to scan BLE on Android 10–11."
            }
            reportPermissionDenied(msg)
            return false
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && !isLocationEnabled()) {
            _scanStatus.value = BleScanStatus(
                isScanning = false,
                error = "Enable system Location (GPS) to scan BLE on Android 10–11.",
                locationDisabled = true
            )
            return false
        }
        val scanner = adapter.bluetoothLeScanner ?: run {
            _scanStatus.value = BleScanStatus(isScanning = false, error = "BluetoothLeScanner unavailable. Toggle Bluetooth OFF/ON.")
            return false
        }

        if (callbackRegistered.get()) {
            stopScan()
        }

        _devices.value = emptyList()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setReportDelay(0L)
            .build()

        return try {
            scanner.startScan(null, settings, scanCallback)
            callbackRegistered.set(true)
            mainHandler.removeCallbacks(scanTimeoutRunnable)
            mainHandler.postDelayed(scanTimeoutRunnable, SCAN_TIMEOUT_MS)
            onScanStateChanged?.invoke(true)
            _scanStatus.value = BleScanStatus(
                isScanning = true,
                message = "Scanning nearby BLE devices (auto-stops in ${SCAN_TIMEOUT_MS / 1000L}s)…",
                error = null
            )
            true
        } catch (se: SecurityException) {
            mainHandler.removeCallbacks(scanTimeoutRunnable)
            reportPermissionDenied("Missing BLE scan permission: ${se.message}")
            false
        } catch (ex: Exception) {
            mainHandler.removeCallbacks(scanTimeoutRunnable)
            _scanStatus.value = BleScanStatus(
                isScanning = false,
                error = "Failed to start BLE scan: ${ex.message ?: ex.javaClass.simpleName}"
            )
            false
        }
    }

    fun stopScan() {
        stopScanInternal(timedOut = false)
    }

    @SuppressLint("MissingPermission")
    private fun stopScanInternal(timedOut: Boolean) {
        mainHandler.removeCallbacks(scanTimeoutRunnable)
        val wasRunning = callbackRegistered.getAndSet(false)
        if (wasRunning) {
            runCatching { bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback) }
            onScanStateChanged?.invoke(false)
            val count = _devices.value.size
            val doneMsg = if (timedOut) {
                if (count > 0) "Scan complete ($count device(s) found). Select a device and press CONNECT."
                else "Scan complete (no BLE devices found). Press SCAN to try again."
            } else {
                if (count > 0) "Scan stopped ($count device(s) found)." else "Scan stopped."
            }
            _scanStatus.value = _scanStatus.value.copy(
                isScanning = false,
                message = doneMsg
            )
        } else {
            _scanStatus.value = _scanStatus.value.copy(isScanning = false)
        }
    }
}
