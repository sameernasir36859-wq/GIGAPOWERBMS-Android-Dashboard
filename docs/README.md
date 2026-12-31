# GIGAPOWERBMS — Architecture, Firebase Setup & Hardware Checklist

## 1. Overview
**GIGAPOWERBMS** is a dual-platform JK BMS monitoring and configuration system:
- **Web Console & Live Preview** (`src/` + `server.ts`): React 19 + TypeScript + Tailwind CSS v4 + Web Bluetooth API JK02 protocol client (`WebBleJkClient`) + isolated Demo Simulation + Safety Engine + CSV/JSON Import/Export + Source ZIP Generator (`/api/export-zip`).
- **Native Android Kotlin App** (`android-app/`): Kotlin + Jetpack Compose + Material 3 + Android BLE GATT client (`JkBleManager.kt`) + Foreground Gateway Service (`BmsGatewayService.kt`) + Boot Recovery + non-blocking latest-wins cloud sync (`FirebaseSyncRepository.kt`).
- **Firebase Backend (`gen-lang-client-0588372091`)**:
  - **Cloud Firestore (provisioned & rules deployed)**: Named DB `ai-studio-solarwatchbmspro-758a013b-10e9-4f0e-9361-a3234f18a38a`, Google Auth, and audited `firestore.rules`.
  - **Firebase Realtime Database (dual-sync ready)**: Hardened `database.rules.json` + concurrent RTDB telemetry/command mirror in both Web (`firebaseSyncService.ts`) and Android (`FirebaseSyncRepository.kt`).

> **Credential Integrity**: Never reuse any legacy project credentials. Because this sandbox cannot mint Android OAuth/App IDs or create an RTDB instance on your Firebase account via CLI, no fabricated `mobilesdk_app_id` or mock RTDB URL is hardcoded.

---

## 2. Completing Android Firebase (`google-services.json`) & Realtime Database
1. **Web Local `.env` Configuration (no private secrets)**:
   - Create a local `.env` file (copied from `.env.example`) containing:
     ```env
     VITE_FIREBASE_DATABASE_URL=https://gen-lang-client-0588372091-default-rtdb.asia-southeast1.firebasedatabase.app
     ```
   - `firebase-applet-config.json` also includes the verified public `databaseURL`. Never place service-account JSON files or private API secrets in frontend files.
2. **Register Android App (`com.solarwatch.bmspro`)**:
   - Open Firebase Console → Project **`gen-lang-client-0588372091`** → **Project Settings → Your apps → Add app → Android**.
   - Enter Android package name **`com.solarwatch.bmspro`** (and add your debug/release SHA-1 fingerprint for Google Sign-In).
   - Download the genuine `google-services.json` and save it to **`android-app/app/google-services.json`**.
   - `android-app/app/build.gradle.kts` automatically activates `com.google.gms.google-services` only when a genuine file exists, and **fails the build** if `REPLACE_WITH_` or `YOUR_` template placeholders are detected (so `google-services.json.template` cannot accidentally be used in production).
3. **Deploy RTDB Rules & Provision Trusted Gateway Custom Claim**:
   - Live RTDB instance confirmed reachable & locked at **`https://gen-lang-client-0588372091-default-rtdb.asia-southeast1.firebasedatabase.app`** (HTTP 401 unauthenticated).
   - Deploy `database.rules.json` manually from Windows CMD after reviewing in Firebase Rules Playground:
     ```cmd
     firebase login
     firebase deploy --only database --project gen-lang-client-0588372091
     ```
   - To allow the Android gateway to certify `verified_readback` / `hardwareVerified: true`, assign the Firebase Auth custom claim `{ "gateway": true }` exclusively from a **trusted backend / Admin SDK** environment — never from the Android or Web client.
4. **Build & Install Android APK**:
   ```bash
   cd android-app
   ./gradlew testDebugUnitTest assembleDebug
   adb install app/build/outputs/apk/debug/app-debug.apk
   ```

---

## 3. Background Execution & OEM Battery Guidance
For uninterrupted background BLE telemetry on Vivo (FuntouchOS / OriginOS), Xiaomi, Oppo, and Samsung devices:
1. Disable **Battery Optimization** for GIGAPOWERBMS (`Settings → Battery → Don't optimize`).
2. Enable **Auto-start** in OEM Security/iManager so `BootRecoveryReceiver` can restart `BmsGatewayService` after reboot.
3. Lock the app in the Recent Apps switcher.

---

## 4. Physical JK BMS Hardware Verification Checklist
- [ ] Verify BMS Bluetooth radio is awake (connect charger or press BMS power button).
- [ ] Confirm BLE GATT Service `0000FFE0-0000-1000-8000-00805F9B34FB` and Notify/Write Characteristic `0000FFE1-...` appear in Protocol Discovery.
- [ ] Verify Device Info (`0x97`) reports actual hardware version, software version, and uptime identifier (e.g., `11D4H6M53S`).
- [ ] Verify Cell Count (`1–32S`) matches physical balance harness before writing protection thresholds.
- [ ] Verify `0x96` Cell Info checksum passes (`sum(0..298) & 0xFF == byte[299]`).
- [ ] Test non-critical parameter write + readback verification (`0x95`) before modifying OVP/UVP limits.
- [ ] Test Charge/Discharge MOSFET toggle separately from Deep Power-Off.
