# GIGAPOWERBMS — Windows Desktop Setup

Run **GIGAPOWERBMS** locally on Windows with a dedicated desktop shortcut and custom application icon.

## Prerequisites
- **Node.js 20 LTS** or newer (`node -v` in PowerShell / Command Prompt)
- **Microsoft Edge** or **Google Chrome** (for standalone `--app` window launch)
- Internet access for Firebase Authentication, Firestore, and Realtime Database sync

## 1. Extract & Configure
1. Extract `GIGAPOWERBMS-Web-Source.zip` to a permanent folder, for example:
   `C:\GIGAPOWERBMS`
2. Copy `.env.example` to `.env` if you want to customize environment variables.
   By default, the dashboard reads the configured Firebase project (`gen-lang-client-0588372091`) and Realtime Database URL (`https://gen-lang-client-0588372091-default-rtdb.asia-southeast1.firebasedatabase.app`) from `firebase-applet-config.json`.
   > Do not place private admin/service-account credentials in `.env` or frontend code.

## 2. Install Dependencies (Optional — launcher also does this automatically)
```powershell
cd C:\GIGAPOWERBMS
npm install
```

## 3. Create the Windows Desktop Shortcut
Right-click PowerShell in the project folder and run:
```powershell
powershell -ExecutionPolicy Bypass -File .\create-windows-shortcut.ps1
```
This creates **`GIGAPOWERBMS.lnk`** on your Desktop using the custom `public\favicon.ico` icon.

## 4. Launch the Dashboard
Double-click **GIGAPOWERBMS** on your Desktop:
- Checks if Node.js is installed and `node_modules` exists.
- Starts the local server on `http://localhost:3000` (minimized).
- Waits until `http://localhost:3000/api/health` responds.
- Opens **GIGAPOWERBMS** in a clean Edge/Chrome app window (with fallback to your default browser).

## 5. Production Build Check (Optional)
```powershell
npm run build
npm run start
```
To stop the background local server, close the minimized **GIGAPOWERBMS Server** taskbar window or run `Ctrl+C` inside it.

## Troubleshooting
- **Port 3000 busy**: Close any existing Node process using port 3000 or check Task Manager.
- **No live battery readings**: Confirm you are signed in with the same Google account used in the Android JK BMS gateway app and that the Android app is actively connected and uploading to Firebase. The web dashboard never generates fake readings.
- **Install as PWA**: You can also click the **Install App** button inside the sidebar (Chrome/Edge) to pin GIGAPOWERBMS to your Start menu or taskbar.
