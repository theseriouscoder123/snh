"""Summarise `BENCH key=value ...` log lines into per-metric stats.

Every measured number in the project is logged as one line, e.g.
    BENCH spike=mesh metric=rtt_ms value=42 peer=B
    BENCH spike=lifecache metric=ttft_s value=1.9 backend=GPU run=3
Lines are grouped by every key except `value` and `run`, so peer/backend splits stay separate.

Usage: python tools/bench_summary.py logs/*.log   (or pipe text on stdin)
       python tools/bench_summary.py --csv logs/*.log > bench.csv
"""
import re
import statistics
import sys
from collections import defaultdict

PAIR = re.compile(r"(\w+)=(\S+)")
# Per-sample details (not group labels): rtt_ms on throughput lines, result hashes on job lines.
IGNORED_FOR_GROUPING = {"value", "run", "seq", "rtt_ms", "result"}


def parse(lines):
    rows = []
    for line in lines:
        idx = line.find("BENCH ")
        if idx < 0:
            continue
        fields = dict(PAIR.findall(line[idx + len("BENCH "):]))
        try:
            fields["value"] = float(fields["value"])
        except (KeyError, ValueError):
            continue  # a BENCH line without a numeric value is a logging bug; skip rather than guess
        rows.append(fields)
    return rows


def percentile(sorted_vals, p):
    # nearest-rank percentile: simple and easy to explain
    k = max(0, min(len(sorted_vals) - 1, round(p / 100 * len(sorted_vals) + 0.5) - 1))
    return sorted_vals[k]


def summarise(rows):
    groups = defaultdict(list)
    for r in rows:
        key = tuple(sorted((k, v) for k, v in r.items() if k not in IGNORED_FOR_GROUPING))
        groups[key].append(r["value"])
    out = []
    for key, vals in sorted(groups.items()):
        s = sorted(vals)
        out.append((dict(key), len(s), statistics.median(s), percentile(s, 95), s[0], s[-1]))
    return out


def main(argv):
    csv = "--csv" in argv
    paths = [a for a in argv if a != "--csv"]
    lines = []
    if paths:
        for p in paths:
            with open(p, encoding="utf-8", errors="replace") as f:
                lines.extend(f)
    else:
        lines = sys.stdin.readlines()
    stats = summarise(parse(lines))
    if not stats:
        print("No BENCH lines found.")
        return
    if csv:
        print("group,n,median,p95,min,max")
        for g, n, med, p95, lo, hi in stats:
            label = " ".join(f"{k}={v}" for k, v in g.items())
            print(f'"{label}",{n},{med:g},{p95:g},{lo:g},{hi:g}')
        return
    print(f"{'group':60} {'n':>4} {'median':>10} {'p95':>10} {'min':>10} {'max':>10}")
    for g, n, med, p95, lo, hi in stats:
        label = " ".join(f"{k}={v}" for k, v in g.items())
        print(f"{label:60} {n:>4} {med:>10g} {p95:>10g} {lo:>10g} {hi:>10g}")


if __name__ == "__main__":
    main(sys.argv[1:])
