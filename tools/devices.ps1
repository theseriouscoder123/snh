# Lists every adb-connected device as a markdown row for the Devices table in docs/04-spike-devicemesh.md.
# Usage: powershell -File tools/devices.ps1
$serials = adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" } | ForEach-Object { ($_ -split "\t")[0] }
if (-not $serials) { Write-Host "No authorised devices. Check the USB cable, USB debugging, and accept the RSA prompt on the phone."; exit 1 }
Write-Host "| Model | Android version | SDK | adb serial | Battery % |"
Write-Host "|---|---|---|---|---|"
foreach ($s in $serials) {
    $model = (adb -s $s shell getprop ro.product.model).Trim()
    $rel = (adb -s $s shell getprop ro.build.version.release).Trim()
    $sdk = (adb -s $s shell getprop ro.build.version.sdk).Trim()
    # Some devices (e.g. over wireless adb) may not answer; show "?" instead of reusing the previous row's value.
    $lvl = (adb -s $s shell dumpsys battery) | Select-String "level:" | Select-Object -First 1
    $batt = if ($lvl) { $lvl.ToString().Split(":")[1].Trim() } else { "?" }
    Write-Host "| $model | $rel | $sdk | $s | $batt |"
}
