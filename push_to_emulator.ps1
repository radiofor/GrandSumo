<#
.SYNOPSIS
    Installs app-debug.apk onto a running Android Emulator/connected phone and pushes
    sumo_release.db.gz + images_pack.zip to /sdcard/Download/GrandSumo/ for offline testing.
#>
$ErrorActionPreference = "Stop"
$adb = "C:\Users\57272\AppData\Local\Android\Sdk\platform-tools\adb.exe"
Set-Location $PSScriptRoot

$devs = (& $adb devices) | Select-String "\tdevice$"
if (-not $devs) {
    Write-Host "No running emulator/device found. Start Medium_Phone_API_37.0 in Android Studio first!" -ForegroundColor Yellow
    exit 1
}

Write-Host "[1/3] Installing app-debug.apk ..."
& $adb install -r "android\app\build\outputs\apk\debug\app-debug.apk"

Write-Host "[2/3] Pushing release files to /sdcard/Download/GrandSumo/ ..."
& $adb shell "mkdir -p /sdcard/Download/GrandSumo"
& $adb push "data\release\sumo_release.db.gz" "/sdcard/Download/GrandSumo/sumo_release.db.gz"
& $adb push "data\release\images_pack.zip" "/sdcard/Download/GrandSumo/images_pack.zip"

Write-Host "[3/3] Launching GrandSumo app ..."
& $adb shell "am start -n com.grandsumo.app/.MainActivity"
Write-Host "Done! You can now import from Download/GrandSumo or use http://10.0.2.2:8765."
