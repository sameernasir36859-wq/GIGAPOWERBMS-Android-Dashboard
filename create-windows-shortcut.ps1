param(
    [string]$ShortcutName = "GIGAPOWERBMS"
)

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$LauncherPath = Join-Path $ScriptDir "launch-solarwatchpro.bat"
$IconPath = Join-Path $ScriptDir "public\favicon.ico"
$DesktopPath = [Environment]::GetFolderPath("Desktop")
$ShortcutPath = Join-Path $DesktopPath "$ShortcutName.lnk"

if (-not (Test-Path $LauncherPath)) {
    Write-Error "Launcher script not found at: $LauncherPath"
    exit 1
}

$WScriptShell = New-Object -ComObject WScript.Shell
$Shortcut = $WScriptShell.CreateShortcut($ShortcutPath)
$Shortcut.TargetPath = $LauncherPath
$Shortcut.WorkingDirectory = $ScriptDir
$Shortcut.Description = "Launch GIGAPOWERBMS (JK BMS Live Solar Battery Monitor)"
$Shortcut.WindowStyle = 7 # Minimized console while launching browser window

if (Test-Path $IconPath) {
    $Shortcut.IconLocation = "$IconPath,0"
}

$Shortcut.Save()

Write-Host ""
Write-Host "Desktop shortcut created successfully:" -ForegroundColor Green
Write-Host "  $ShortcutPath" -ForegroundColor Cyan
Write-Host ""
Write-Host "Double-click '$ShortcutName' on your Desktop to launch GIGAPOWERBMS."
