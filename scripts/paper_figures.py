"""Reads the data points of figures 2 and 3 of arXiv 2408.03076 (v1).

Both figures are vector graphics, so the plotted points can be recovered
exactly up to rounding. Input are pages 9 and 10 converted with
"pdftocairo -svg". Only the 15 % density panel of figure 3 is used, because
figure 2 (solution quality) exists for that density only.

Prints CSV: quantity,solver,limit_ms,n,value
  gap    mean gap to the paper's best known solution in percent (figure 2)
  power  mean total power in watts (figure 3), limit_ms is empty

Usage: paper_figures.py <page9.svg> <page10.svg>
"""
import math
import re
import sys

SIZES = [10, 25, 50, 100, 250, 500, 1000]
COLOURS = {"sa": "87.057495%, 56", "tabu": "0.784302%, 61", "loihi": "0.392151%, 45"}
# panels in reading order: time limit in ms, gap between two horizontal grid lines
GAP_PANELS = [(1, 20), (10, 20), (100, 5), (1000, 5), (10000, 2), (100000, 2)]


def paths(svg, colour):
    """Point lists of all paths with this stroke colour, in drawing order."""
    out = []
    for tag in re.findall(r"<path[^>]*?/>", svg):
        if f'stroke="rgb({colour}' in tag:
            d = re.search(r' d="([^"]*)"', tag).group(1)
            out.append([(float(x), float(y)) for x, y in re.findall(r"[ML] ([\d.\-]+) ([\d.\-]+)", d)])
    return out


def panels(svg):
    """Horizontal grid lines grouped by panel: [(x range, [y, ...]), ...]."""
    groups = []
    for points in paths(svg, "69.018555%, 69"):
        (x0, y0), (x1, y1) = points[0], points[-1]
        if y0 != y1:
            continue
        # drawn panel by panel, left and right alternating
        if not groups or groups[-1][0] != (x0, x1):
            groups.append(((x0, x1), []))
        groups[-1][1].append(y0)
    return groups


def value_at(points, x):
    """Linear interpolation: collinear points are dropped in the PDF."""
    for (xa, ya), (xb, yb) in zip(points, points[1:]):
        if xa - 0.01 <= x <= xb + 0.01:
            return ya + (yb - ya) * (x - xa) / (xb - xa)
    raise ValueError(f"x = {x} outside of curve")


def is_line(points):
    """Mean curves run left to right once, confidence bands are closed."""
    xs = [x for x, _ in points]
    return len(xs) > 2 and xs == sorted(xs) and len(set(xs)) == len(xs)


def x_positions(points):
    left, right = points[0][0], points[-1][0]
    return [left + (right - left) * (math.log10(n) - 1) / 2 for n in SIZES]


def main(fig2, fig3):
    print("quantity,solver,limit_ms,n,value")
    grid = panels(fig2)
    assert len(grid) == 6, grid
    for solver, colour in COLOURS.items():
        lines = [p for p in paths(fig2, colour) if is_line(p)]
        assert len(lines) == 6, (solver, len(lines))
        for points, (limit, step), (_, ys) in zip(lines, GAP_PANELS, grid):
            per_percent = (ys[1] - ys[0]) / step
            for n, x in zip(SIZES, x_positions(points)):
                gap = (value_at(points, x) - ys[0]) / per_percent
                print(f"gap,{solver},{limit},{n},{abs(gap):.2f}")
    # Figure 3: logarithmic axis, the first four lines per panel are 0.1, 1, 10, 100 W
    horizontal = [p[0][1] for p in paths(fig3, "69.018555%, 69") if p[0][1] == p[-1][1]]
    low, decade = horizontal[0], horizontal[1] - horizontal[0]
    for solver, colour in COLOURS.items():
        lines = [p for p in paths(fig3, colour) if is_line(p)]
        assert len(lines) == 9, (solver, len(lines))
        middle = lines[3:6]           # 15 % density: two components and the total
        for i, n in enumerate(SIZES):
            watts = max(10 ** ((value_at(p, x_positions(p)[i]) - low) / decade - 1) for p in middle)
            print(f"power,{solver},,{n},{watts:.2f}")


if __name__ == "__main__":
    main(*(open(p).read() for p in sys.argv[1:3]))
