# GIGAPOWERBMS — GitHub Integration & Release Architecture Report

## 1. Phase 1 Inspection Report (All Three ZIP Packages vs. Live Workspace)

Verified via SHA-256 content comparison across all three GIGAPOWERBMS ZIP archives and the live project directory:

| Package | Size | Files | Entry Timestamps | Role & Authoritative Status |
| --- | ---: | ---: | --- | --- |
| `GIGAPOWERBMS-Source.zip` | 1,313,986 B | 138 | 2026-12-26 15:16–15:35 | **Older unified snapshot** (`src/` 40 files, `android-app/` 62 files, `functions/` 3, `public/` 10, `docs/` 1, `firebase-templates/` 2). |
| `GIGAPOWERBMS-Premium-Web.zip` | 2,102,728 B | 144 | 1980-epoch | **Intermediate web snapshot** — superset of `Source.zip` (+`EnergyFlowPanel.tsx`, +`FuturisticVerticalBattery.tsx`, +4 `backups/`, 20 updated web files), but still contains the older 62-file `android-app/`. |
| `GIGAPOWERBMS-Android-Source.zip` | 285,999 B | 68 | 2026-12-27 09:12–09:20 | **Authoritative Android source** — 100% byte-for-byte identical to live `/android-app/`. Contains 6 newer files (`README.md`, `GigaPowerFcmService.kt`, `SocAlarmActionReceiver.kt`, `SocAlarmAudioService.kt`, `RemoteFirebaseMonitorService.kt`, `RemoteFirebaseDashboardRepository.kt`) and 10 updated files vs. `Source.zip`. |
| **Live Workspace `/src/`** | — | 46+ | Latest | **Authoritative Web Dashboard source** — strictly newer than both `Source.zip` and `Premium-Web.zip` (adds `AndroidDashboardPreview.tsx`, `utils/chargingStatus.ts`, generated energy-flow images, plus latest updates to `App.tsx`, `DashboardView.tsx`, `EnergyFlowPanel.tsx`, `AppearanceSettingsPanel.tsx`, `HistoryAndAndroidView.tsx`, `index.css`, and `bmsThemes.ts`). |

Other legacy archives present on disk (`SolarWatch-*.zip`) are older pre-rebrand snapshots and remain untouched locally and ignored by Git (`/*.zip` in `.gitignore`).

### Critical Credential & Signing Audit
- **Original Android signing keystore (`*.jks` / `*.keystore`)**: **NOT present** in any of the three ZIPs or workspace. Per instructions, **no incompatible signing key was generated**.
- **Genuine `android-app/app/google-services.json`**: **NOT present** in any of the three ZIPs or workspace. Only `android-app/app/google-services.json.template` exists (containing `REPLACE_WITH_ANDROID_MOBILESDK_APP_ID_FROM_FIREBASE_CONSOLE`).
- **Private service-account JSONs / tokens**: None found in source folders.

---

## 2. Final Repository Structure (Unified, Zero Duplication)

Rather than duplicating `src/` and `android-app/` into separate copy directories that break Gradle/Vite paths and drift apart, the repository tracks the authoritative live modules directly:

```text
GIGAPOWERBMS/
├── android-app/                 # Authoritative Kotlin/Compose Android project (com.solarwatch.bmspro)
│   ├── version.properties       # Single source of truth: VERSION_CODE=1, VERSION_NAME=1.0.0
│   ├── gradlew / gradlew.bat    # Existing Gradle 8.9 wrapper preserved
│   └── app/
│       ├── build.gradle.kts     # Reads version.properties & env-only release signing
│       ├── google-services.json.template
│       └── src/main/
│           ├── AndroidManifest.xml
│           ├── res/xml/update_file_paths.xml
│           └── java/com/solarwatch/bmspro/
│               ├── MainActivity.kt / SolarWatchApplication.kt
│               ├── ble/ protocol/ service/ safety/ data/ sync/ alarm/ ui/  # Preserved intact
│               └── update/
│                   ├── GitHubApkUpdateManager.kt     # Verified GitHub Release APK updater
│                   └── DashboardManifestChecker.kt   # Native-safe remote manifest checker
├── src/                         # Authoritative React 19 + Vite + Tailwind v4 Web Dashboard
├── public/                      # PWA assets, icons, manifest, service worker
├── functions/                   # Cloud Functions (RTDB-triggered FCM alarm dispatcher)
├── firebase-templates/          # Reference Firebase templates
├── docs/                        # Architecture & GitHub integration reports
├── scripts/
│   ├── bump-android-version.sh       # Monotonic versionCode + SemVer versionName updater
│   ├── generate-dashboard-manifest.mjs # Builds dist/dashboard-manifest.json
│   └── verify-repo-security.sh       # Blocks committed keystores, credentials, google-services.json
├── .github/workflows/
│   ├── android-release.yml      # Build, unit test, signing-gated APK release pipeline
│   └── web-deploy.yml           # Independent Web Dashboard -> Firebase Hosting pipeline
├── firebase.json                # Hosting (dist/), RTDB rules, Firestore rules, Functions
├── .firebaserc                  # Project: gen-lang-client-0588372091
├── firestore.rules              # Preserved unmodified
├── database.rules.json          # Preserved unmodified
└── .gitignore                   # Blocks keystores, service accounts, google-services.json, *.zip
```

---

## 3. Preserved Identifiers & Configuration

| Setting | Value |
| --- | --- |
| Android `applicationId` / package | `com.solarwatch.bmspro` (preserved) |
| Existing `versionCode` | `1` (`android-app/version.properties`) |
| Existing `versionName` | `1.0.0` (`android-app/version.properties`) |
| Android SDK / Toolchain | `minSdk 29`, `targetSdk 35`, `compileSdk 35`, JDK 17, Gradle 8.9, AGP 8.5.2, Kotlin 2.0.20 |
| Firebase Project ID | `gen-lang-client-0588372091` |
| Named Firestore DB | `ai-studio-solarwatchbmspro-758a013b-10e9-4f0e-9361-a3234f18a38a` |
| Firebase RTDB URL | `https://gen-lang-client-0588372091-default-rtdb.asia-southeast1.firebasedatabase.app` |
| Firebase Auth / Google Sign-In | Preserved (Web OAuth client ID unchanged in `strings.xml` and `firebase-applet-config.json`) |
| BLE / JK02 / Gateway Service | Preserved intact (`BleConnectionManager`, `BleGatewayRuntime`, `BleScanner`, `BleGatewayService`, `Jk02Protocol`, `RemoteFirebaseMonitorService`, `RemoteFirebaseDashboardRepository`) |
| Firestore & RTDB Security Rules | Unmodified |

---

## 4. Required Manual GitHub Setup & Secrets

After connecting and pushing this project to your **private `GIGAPOWERBMS` repository** using the AI Studio GitHub button:

### Required GitHub Repository Secrets (`Settings → Secrets and variables → Actions`)

| Secret Name | Purpose | Required For |
| --- | --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded **original** release `.jks`/`.keystore` | Signed APK & GitHub Release |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password | Signed APK & GitHub Release |
| `ANDROID_KEY_ALIAS` | Original key alias inside keystore | Signed APK & GitHub Release |
| `ANDROID_KEY_PASSWORD` | Original key password | Signed APK & GitHub Release |
| `GOOGLE_SERVICES_JSON_BASE64` | Base64-encoded **genuine** `android-app/app/google-services.json` from Firebase Console | Production Firebase sync & Google Sign-In |
| `FIREBASE_SERVICE_ACCOUNT` | Firebase Hosting deploy service-account JSON for `gen-lang-client-0588372091` | Automated Web Hosting deploy |

### Optional GitHub Repository Variable (`Variables` tab)
- `VITE_FIREBASE_DATABASE_URL`: `https://gen-lang-client-0588372091-default-rtdb.asia-southeast1.firebasedatabase.app` (workflow defaults to this verified value).

### Publishing a Versioned Android APK Release
1. Go to **GitHub → Actions → Android Build & Release → Run workflow**.
2. Enter desired `version_name` (e.g. `1.0.1`, `1.1.0`, `2.0.0`) or leave blank to keep current.
3. Set `publish_release` = `true`.
4. The workflow validates security, decodes secrets into runner temp storage, increments `versionCode` monotonically, runs `./gradlew testDebugUnitTest assembleRelease`, uploads the APK + `.sha256`, commits `version.properties`, and publishes a GitHub Release while preserving all prior releases for rollback.

> **Signing Safety Gate**: If any of the four signing secrets or `GOOGLE_SERVICES_JSON_BASE64` is missing when `publish_release=true`, the workflow **aborts without generating a substitute key** and never publishes an incompatible APK.

### Independent Web Dashboard Deployments
- Pushing changes under `src/`, `public/`, `index.html`, or `vite.config.ts` triggers **only** `web-deploy.yml`.
- It type-checks (`bun run lint`), builds (`bun run build`), emits `dist/dashboard-manifest.json`, validates `dist/`, stores a rollback artifact for 30 days, and deploys to Firebase Hosting without rebuilding Android APKs.

---

## 5. Failure Protection & Native Separation

- **No WebView Conversion**: BLE communication, gateway foreground service, Firebase Auth, battery telemetry, physical BMS commands, critical alarms, and notifications stay 100% native Kotlin.
- **In-App APK Updater (`GitHubApkUpdateManager.kt`)**: Enforces HTTPS GitHub-only hosts, validates `.sha256` checksum, verifies `com.solarwatch.bmspro` package identity and matching signing certificate SHA-256, confines downloads to `cacheDir/apk_updates/`, and uses standard Android `FileProvider` install approval.
- **Remote Manifest Checker (`DashboardManifestChecker.kt`)**: Checks `dashboard-manifest.json` schema compatibility and retains the last verified cached manifest on offline/error/incompatible responses.
- **Graceful Degradation**: Outages in GitHub, Firebase, internet, web deployments, APK builds, or manifest checks never interrupt active BLE or gateway monitoring.
