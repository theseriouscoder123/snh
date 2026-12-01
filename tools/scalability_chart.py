"""Turn mesh-core/build/scalability.csv (written by ScalabilityTest) into docs/img/scalability.svg.

No dependencies on purpose (plain SVG), so anyone can regenerate the chart:
    ./gradlew :mesh-core:test --tests "*ScalabilityTest*"
    python tools/scalability_chart.py
All numbers are SIMULATED (FakeNetwork, env=fake); the chart says so in its title.
"""
import csv
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "mesh-core", "build", "scalability.csv")
OUT = os.path.join(ROOT, "docs", "img", "scalability.svg")

COLORS = {"compute-heavy": "#1f8a7d", "balanced": "#d9822b", "data-heavy": "#7e57c2"}
LABELS = {
    "compute-heavy": "compute-heavy (4 KB in, 400 ms)",
    "balanced": "balanced (32 KB in, 200 ms)",
    "data-heavy": "data-heavy (64 KB in, 100 ms)",
}


def main():
    if not os.path.exists(SRC):
        sys.exit(f"missing {SRC}: run the ScalabilityTest first")
    series = {}
    with open(SRC, newline="") as f:
        for row in csv.DictReader(f):
            series.setdefault(row["workload"], []).append((int(row["phones"]), float(row["speedup"])))

    w, h = 720, 440
    left, right, top, bottom = 60, 230, 50, 50
    max_x = max(p for pts in series.values() for p, _ in pts)
    max_y = max_x  # ideal line reaches max_x

    def x(v):
        return left + (v - 1) / (max_x - 1) * (w - left - right)

    def y(v):
        return h - bottom - v / max_y * (h - top - bottom)

    out = [f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" font-family="Segoe UI, Arial, sans-serif" font-size="12">',
           f'<rect width="{w}" height="{h}" fill="white"/>',
           f'<text x="{left}" y="24" font-size="15" font-weight="bold" fill="#222">Speed-up vs one phone alone, 1–16 phones (SIMULATED, env=fake)</text>']
    # grid + axes
    for v in range(0, max_y + 1, 2):
        out.append(f'<line x1="{left}" y1="{y(v):.1f}" x2="{w - right}" y2="{y(v):.1f}" stroke="#eee"/>')
        out.append(f'<text x="{left - 8}" y="{y(v) + 4:.1f}" text-anchor="end" fill="#555">{v}×</text>')
    for p in sorted({p for pts in series.values() for p, _ in pts}):
        out.append(f'<text x="{x(p):.1f}" y="{h - bottom + 18}" text-anchor="middle" fill="#555">{p}</text>')
    out.append(f'<text x="{(left + w - right) / 2}" y="{h - 12}" text-anchor="middle" fill="#333">phones in the mesh (coordinator computes too)</text>')
    out.append(f'<line x1="{x(1)}" y1="{y(1):.1f}" x2="{x(max_x)}" y2="{y(max_x):.1f}" stroke="#999" stroke-dasharray="5,4"/>')
    for name, pts in series.items():
        c = COLORS.get(name, "#333")
        path = " ".join(f"{x(p):.1f},{y(s):.1f}" for p, s in pts)
        out.append(f'<polyline points="{path}" fill="none" stroke="{c}" stroke-width="2.5"/>')
        for p, s in pts:
            out.append(f'<circle cx="{x(p):.1f}" cy="{y(s):.1f}" r="3.5" fill="{c}"/>')
        p, s = pts[-1]
        out.append(f'<text x="{x(p) + 8:.1f}" y="{y(s) + 4:.1f}" fill="{c}" font-weight="bold">{s:.1f}×</text>')
    # legend
    lx, ly = w - right + 50, top + 10
    out.append(f'<line x1="{lx}" y1="{ly}" x2="{lx + 24}" y2="{ly}" stroke="#999" stroke-dasharray="5,4"/>')
    out.append(f'<text x="{lx + 30}" y="{ly + 4}" fill="#333">ideal (n×)</text>')
    for i, name in enumerate(series):
        yy = ly + 22 * (i + 1)
        out.append(f'<line x1="{lx}" y1="{yy}" x2="{lx + 24}" y2="{yy}" stroke="{COLORS.get(name, "#333")}" stroke-width="3"/>')
        out.append(f'<text x="{lx + 30}" y="{yy + 4}" fill="#333">{LABELS.get(name, name).split(" (")[0]}</text>')
        out.append(f'<text x="{lx + 30}" y="{yy + 17}" fill="#777" font-size="10">{LABELS.get(name, name)[len(name) + 1:]}</text>')
        ly += 10
    out.append(f'<text x="{w - right + 50}" y="{h - bottom - 30}" fill="#777" font-size="10">96 tasks · 700 kB/s links</text>')
    out.append(f'<text x="{w - right + 50}" y="{h - bottom - 16}" fill="#777" font-size="10">60 ± 30 ms latency · virtual time</text>')
    out.append("</svg>")
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as f:
        f.write("\n".join(out) + "\n")
    print("wrote", OUT)


if __name__ == "__main__":
    main()
