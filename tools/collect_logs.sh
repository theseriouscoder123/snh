#!/usr/bin/env bash
# Bash twin of collect_logs.ps1 (works in Git Bash). Dumps BENCH/SETUP/MESH lines per device, then summarises.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
logdir="$here/../logs"; mkdir -p "$logdir"
for s in $(adb devices | awk 'NR>1 && $2=="device" {print $1}'); do
  adb -s "$s" logcat -d -v epoch -s BENCH:* SETUP:* MESH:* > "$logdir/$s.log"
  echo "$s -> $logdir/$s.log ($(wc -l < "$logdir/$s.log") lines)"
  [[ "${1:-}" == "--clear" ]] && adb -s "$s" logcat -c
done
python "$here/bench_summary.py" "$logdir"/*.log
