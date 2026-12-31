@echo off
setlocal EnableDelayedExpansion
title GIGAPOWERBMS Launcher

set "APP_DIR=%~dp0"
if "%APP_DIR:~-1%"=="\" set "APP_DIR=%APP_DIR:~0,-1%"
cd /d "%APP_DIR%"

set "PORT=3000"
set "APP_URL=http://localhost:%PORT%"

echo ========================================================
echo   GIGAPOWERBMS
echo   Local Server: %APP_URL%
echo ========================================================
echo.

where node >nul 2>nul
if errorlevel 1 (
    echo [ERROR] Node.js is not installed or not in PATH.
    echo Please install Node.js 20 LTS or newer from https://nodejs.org/
    pause
    exit /b 1
)

if not exist "%APP_DIR%\node_modules" (
    echo [SETUP] Installing dependencies ^(first run only^)...
    call npm install
    if errorlevel 1 (
        echo [ERROR] npm install failed. Check your internet connection.
        pause
        exit /b 1
    )
)

REM Check if dashboard server is already running on port 3000
powershell -NoProfile -Command "try { $r = Invoke-WebRequest -Uri '%APP_URL%/api/health' -TimeoutSec 2 -UseBasicParsing; if ($r.StatusCode -eq 200) { exit 0 } else { exit 1 } } catch { exit 1 }"
if errorlevel 1 (
    echo [START] Launching GIGAPOWERBMS local server on port %PORT%...
    start "GIGAPOWERBMS Server" /min cmd /c "cd /d "%APP_DIR%" && npm run dev"

    echo [WAIT] Waiting for server readiness...
    set /a WAIT_COUNT=0
    :wait_loop
    set /a WAIT_COUNT+=1
    if !WAIT_COUNT! GTR 30 (
        echo [WARN] Server did not respond within 30 seconds. Opening browser anyway...
        goto open_browser
    )
    timeout /t 1 /nobreak >nul
    powershell -NoProfile -Command "try { $r = Invoke-WebRequest -Uri '%APP_URL%/api/health' -TimeoutSec 2 -UseBasicParsing; if ($r.StatusCode -eq 200) { exit 0 } else { exit 1 } } catch { exit 1 }"
    if errorlevel 1 goto wait_loop
) else (
    echo [INFO] GIGAPOWERBMS server is already running.
)

:open_browser
echo [OPEN] Opening GIGAPOWERBMS...

set "EDGE_PATH=%ProgramFiles(x86)%\Microsoft\Edge\Application\msedge.exe"
if not exist "%EDGE_PATH%" set "EDGE_PATH=%ProgramFiles%\Microsoft\Edge\Application\msedge.exe"

set "CHROME_PATH=%ProgramFiles%\Google\Chrome\Application\chrome.exe"
if not exist "%CHROME_PATH%" set "CHROME_PATH=%ProgramFiles(x86)%\Google\Chrome\Application\chrome.exe"

if exist "%EDGE_PATH%" (
    start "" "%EDGE_PATH%" --app=%APP_URL% --window-size=1440,900
    goto done
)

if exist "%CHROME_PATH%" (
    start "" "%CHROME_PATH%" --app=%APP_URL% --window-size=1440,900
    goto done
)

start "" "%APP_URL%"

:done
endlocal
exit /b 0
