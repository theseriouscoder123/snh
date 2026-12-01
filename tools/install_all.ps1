# Installs the DeviceMesh debug APK on every connected device (or only -Serial).
# Build first:  cd app; flutter build apk --debug
# Usage: powershell -File tools/install_all.ps1 [-Serial <serial>]
param([string]$Serial)
$apk = "$PSScriptRoot/../app/build/app/outputs/flutter-apk/app-debug.apk"
if (-not (Test-Path $apk)) { Write-Host "APK not found: $apk. Run: cd app; flutter build apk --debug"; exit 1 }
$serials = if ($Serial) { @($Serial) } else {
    adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" } | ForEach-Object { ($_ -split "\t")[0] }
}
foreach ($s in $serials) {
    Write-Host "== $s"
    adb -s $s install -r $apk
}
