# Dumps BENCH/SETUP/MESH logcat lines from every connected device into logs/<serial>.log, then summarises BENCH lines.
# Usage: powershell -File tools/collect_logs.ps1            (add -Clear to wipe device log buffers afterwards)
param([switch]$Clear)
$logDir = "$PSScriptRoot/../logs"
New-Item -ItemType Directory -Force $logDir | Out-Null
$serials = adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" } | ForEach-Object { ($_ -split "\t")[0] }
foreach ($s in $serials) {
    $out = "$logDir/$s.log"
    # -v epoch gives sortable timestamps across devices; -d dumps and exits.
    adb -s $s logcat -d -v epoch -s BENCH:* SETUP:* MESH:* | Out-File -Encoding utf8 $out
    Write-Host "$s -> $out ($((Get-Content $out | Measure-Object -Line).Lines) lines)"
    if ($Clear) { adb -s $s logcat -c }
}
python "$PSScriptRoot/bench_summary.py" (Get-ChildItem "$logDir/*.log" | ForEach-Object { $_.FullName })
