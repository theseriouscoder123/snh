# Installs DeviceMesh on every connected device (or only -Serial), picking the APK that matches each phone's CPU.
# The app bundles native libraries (Vosk, ML Kit, translation) for several CPU types, so one universal APK is ~270 MB;
# per-CPU APKs are about half that. Build first:
#   python tools/fetch_models.py          (once: offline speech models)
#   cd app; flutter build apk --release --split-per-abi
# Usage: powershell -File tools/install_all.ps1 [-Serial <serial>]
param([string]$Serial)
$dir = "$PSScriptRoot/../app/build/app/outputs/flutter-apk"
$serials = if ($Serial) { @($Serial) } else {
    adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" } | ForEach-Object { ($_ -split "\t")[0] }
}
foreach ($s in $serials) {
    $abi = (adb -s $s shell getprop ro.product.cpu.abi).Trim()
    $apk = "$dir/app-$abi-release.apk"
    Write-Host "== $s ($abi)"
    if (-not (Test-Path $apk)) { Write-Host "  missing $apk. Run: cd app; flutter build apk --release --split-per-abi"; continue }
    adb -s $s install -r $apk
}
