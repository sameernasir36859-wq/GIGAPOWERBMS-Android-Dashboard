# GIGAPOWERBMS — Native Android Remote BMS Dashboard Client

A native **Kotlin + Jetpack Compose** Android application (`com.solarwatch.bmspro`) designed strictly as a **REMOTE BMS DASHBOARD CLIENT** connected to your **already-running separate Android Gateway mobile phone** via Firebase Realtime Database and Cloud Firestore.

## Architecture

```
EXISTING GATEWAY MOBILE (Separate Phone):
JK BMS ──(Bluetooth LE)──▶ Existing Gateway Android App ──▶ Firebase RTDB + Firestore

THIS APP (GIGAPOWERBMS Android Dashboard Client):
Firebase RTDB + Firestore ──▶ GIGAPOWERBMS Android Dashboard (Live View + Audible Alarm)

REMOTE CONFIGURATION & CONTROL:
Dashboard ──▶ Authenticated Firebase Command (pending_gateway)
          ──▶ Existing Gateway Phone ──▶ JK BMS ──▶ Physical Read-back
          ──▶ Firebase (verified_readback) ──▶ Dashboard
```

- **Zero Bluetooth required on this dashboard phone**: no BLE scanning, no MAC address pairing, no `BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT` runtime prompts, and no gateway Start/Stop controls.
- **Preserves existing Firebase schema & rules** (zero changes to `database.rules.json` or `firestore.rules`):
  - Project ID: `gen-lang-client-0588372091`
  - Package name: `com.solarwatch.bmspro`
  - RTDB URL: `https://gen-lang-client-0588372091-default-rtdb.asia-southeast1.firebasedatabase.app`
  - Named Firestore Database ID: `ai-studio-solarwatchbmspro-758a013b-10e9-4f0e-9361-a3234f18a38a`
  - Paths:
    - Discovery: Firestore `devices` (`where ownerUid == uid`)
    - Gateway Health: RTDB `devices/{deviceId}/status/gateway`
    - Live Telemetry: RTDB `devices/{deviceId}/telemetry/latest`
    - Active Config: RTDB `devices/{deviceId}/configuration/active`
    - Remote Commands: RTDB `devices/{deviceId}/commands/{commandId}` (+ Firestore mirror)
    - Historical Charts: Firestore `devices/{deviceId}/telemetry` (`orderBy updatedAt desc`)
    - Low-Battery Alarm Config: RTDB `devices/{deviceId}/alarms/lowBattery/config`

## Key Features

- **Google Sign-In (Credential Manager + Firebase Auth)** enforcing verified owner email & `ownerUid`.
- **Dashboard Tab**:
  - Automatic gateway BMS device discovery + manual Device ID entry.
  - **Metallic vertical battery visualization immediately left of the dynamic green-to-red circular SOC gauge** on the same horizontal row.
  - Live Energy Flow schematic (`CHARGE` → `PACK CORE` → `LOAD`) and physical JK BMS cycle count status (`Actual`, `Last known`, `Unavailable`, `Communication failure`).
  - Pack temperatures, MOSFET & balancer states, individual cell voltages (min/max/spread), and smooth cubic Bezier interactive charts backed by real Firestore history + live RTDB stream.
- **Remote Control Tab**:
  - Dispatches authenticated `pending_gateway` commands to Firebase with `SafetyEngine` validation and typed confirmation (`CONFIRM OFF`) for MOSFET cutoffs.
  - Never reports success until the gateway phone writes `verified_readback` with a non-empty `verifiedValue`.
- **Gateway Monitor & Settings Tab**:
  - Live gateway online/offline status, gateway-reported BMS link state, last heartbeat, telemetry freshness, stream rate (Hz), and sync errors.
  - **Native Android Audible Low-Battery SOC Alarm** (`SocAlarmAudioService` with `USAGE_ALARM` foreground service):
    - Native phone alarm sound picker (`RingtoneManager.ACTION_RINGTONE_PICKER`).
    - Trigger threshold & re-arm hysteresis (default `<= 60%` / `> 62%`).
    - `Test Alarm` (8s auto-stop), `Stop Alarm` (in-app & ongoing notification action), and honest alarm volume / Do Not Disturb guidance.
    - Evaluates strictly on fresh, genuine `hardware_ble` RTDB telemetry from an online gateway (rejects offline gateways, disconnected RTDB, `demo_sim`, stale timestamps, and owner UID mismatches).
  - All 4 themes: `Midnight Blue`, `Emerald Pro`, `Cyber Purple`, `Arctic Light` + Digital Clock widget settings.
- **Usage Tab**: Local Firebase operation counters, reference quota bars, and optimization controls (never embeds Admin keys).
- **Diagnostics Tab**: Auth state, RTDB `.info/connected` & server offset, Firestore status, gateway heartbeat, command acknowledgement status, error messages, and Share/Copy diagnostic report.

## Building in Android Studio

1. **Add your genuine Firebase config file**:
   Place your real Firebase Android configuration downloaded from Firebase Console (project `gen-lang-client-0588372091`, package `com.solarwatch.bmspro`) at:
   ```
   android-app/app/google-services.json
   ```
   *(Do NOT commit or fabricate placeholder values — `app/build.gradle.kts` rejects template placeholders automatically.)*
2. Open the `android-app/` folder in **Android Studio** (Giraffe / Hedgehog / Jellyfish / Koala or newer, JDK 17).
3. Wait for Gradle Sync to complete.
4. Run **Build → Build Bundle(s) / APK(s) → Build APK(s)** (debug) or run directly on your Android 10+ (API 29+) phone.
5. Verify Google Sign-In SHA-1 fingerprint is registered in Firebase Console for `com.solarwatch.bmspro`.

## Audible SOC Alarm Device Checklist

1. Open the **Gateway** tab → grant notification permission if prompted.
2. Tap **Choose Sound** to select a built-in alarm tone from your phone.
3. Tap **Test Alarm** to verify audible playback over the phone's `STREAM_ALARM` volume (check the displayed DND/volume guidance).
4. Lock the screen while your separate Gateway phone uploads live telemetry and confirm the ongoing alarm notification includes **Stop Alarm**.

## Note on Preserved Source Files

Legacy protocol/BLE/gateway source packages (`protocol/`, `ble/`, `service/`, `data/offline/`, `sync/FirebaseSyncRepository.kt`) remain in the repository untouched for reference, but the app entry points (`SolarWatchApplication.kt`, `BootRecoveryReceiver.kt`, `MainActivity.kt`, `AndroidManifest.xml`, and `SolarWatchDashboard.kt`) operate strictly as a **pure Remote Firebase Dashboard Client** with zero direct Bluetooth dependency.
