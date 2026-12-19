#!/usr/bin/env python3
"""汇总真机 CSV：按 run_<组名>_<日期>_<时间>.csv 的组名分组统计。

用法:
  python analyze_csv.py csv/
  python analyze_csv.py csv/ --json out.json --markdown out.md

CSV 列: seq,captureMs,enqueueMs,startMs,endMs,detMs,postMs,e2eMs,faces,queue,worker
被信号量拒绝的帧 faces=-1、detMs=-1，只计入丢帧率。
"""
import argparse
import csv
import glob
import json
import os
import re
import statistics
import sys

TAG_RE = re.compile(r"run_([A-Za-z0-9_]+)_\d{8}_\d{6}\.csv$")


def pct(values, p):
    if not values:
        return 0.0
    s = sorted(values)
    idx = min(len(s) - 1, int(len(s) * p))
    return float(s[idx])


def load(path):
    rows = []
    with open(path, newline="", encoding="utf-8", errors="replace") as f:
        for r in csv.DictReader(f):
            try:
                row = {
                    "seq": int(r["seq"]),
                    "captureMs": int(r["captureMs"]),
                    "enqueueMs": int(r["enqueueMs"]),
                    "startMs": int(r["startMs"]),
                    "endMs": int(r["endMs"]),
                    "detMs": float(r["detMs"]),
                    "postMs": float(r["postMs"]),
                    "e2eMs": float(r.get("e2eMs") or 0),
                    "faces": int(r["faces"]),
                    "queue": int(r["queue"]),
                    "worker": int(r["worker"]),
                }
            except (KeyError, ValueError):
                continue
            row["dropped"] = row["faces"] < 0
            row["q"] = max(0, row["startMs"] - row["enqueueMs"])
            if row["e2eMs"] <= 0 and not row["dropped"]:
                row["e2eMs"] = float(row["endMs"] - row["captureMs"])
            rows.append(row)
    return rows


def summarize(rows):
    if not rows:
        return None
    ok = [r for r in rows if not r["dropped"]]
    drops = [r for r in rows if r["dropped"]]
    span = (max(r["captureMs"] for r in rows) - min(r["captureMs"] for r in rows)) / 1000.0
    fps = len(rows) / span if span > 0 else 0.0
    e2e = [r["e2eMs"] for r in ok]
    det = [r["detMs"] for r in ok]
    q = [r["q"] for r in rows]
    return {
        "n": len(rows),
        "fps": round(fps, 2),
        "drop_pct": round(100.0 * len(drops) / len(rows), 2),
        "faces_mean": round(statistics.fmean([r["faces"] for r in ok]), 2) if ok else 0.0,
        "frames_with_face": sum(1 for r in ok if r["faces"] > 0),
        "e2e_p50": round(pct(e2e, 0.50), 1),
        "e2e_p95": round(pct(e2e, 0.95), 1),
        "e2e_p99": round(pct(e2e, 0.99), 1),
        "e2e_max": round(max(e2e), 1) if e2e else 0.0,
        "det_p50": round(pct(det, 0.50), 2),
        "det_p95": round(pct(det, 0.95), 2),
        "q_p50": round(pct(q, 0.50), 1),
        "q_p95": round(pct(q, 0.95), 1),
        "workers": sorted({r["worker"] for r in ok}),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("paths", nargs="+")
    ap.add_argument("--json")
    ap.add_argument("--markdown")
    args = ap.parse_args()

    files = []
    for p in args.paths:
        if os.path.isdir(p):
            files += sorted(glob.glob(os.path.join(p, "*.csv")))
        else:
            files.append(p)

    groups = {}
    for f in files:
        m = TAG_RE.search(os.path.basename(f))
        tag = m.group(1) if m else os.path.basename(f)
        groups.setdefault(tag, []).extend(load(f))

    result = {tag: summarize(rows) for tag, rows in groups.items()}
    result = {k: v for k, v in result.items() if v}

    hdr = f"{'group':30} {'n':>5} {'FPS':>6} {'drop%':>6} {'faces':>6} " \
          f"{'e2e50':>7} {'e2e95':>7} {'det50':>7} {'det95':>7} {'q50':>6} {'q95':>6}"
    print(hdr)
    print("-" * len(hdr))
    for tag, s in sorted(result.items()):
        print(f"{tag:30} {s['n']:>5} {s['fps']:>6.1f} {s['drop_pct']:>6.2f} "
              f"{s['faces_mean']:>6.2f} {s['e2e_p50']:>7.1f} {s['e2e_p95']:>7.1f} "
              f"{s['det_p50']:>7.2f} {s['det_p95']:>7.2f} {s['q_p50']:>6.1f} {s['q_p95']:>6.1f}")

    if args.json:
        with open(args.json, "w", encoding="utf-8") as f:
            json.dump(result, f, ensure_ascii=False, indent=2)
        print(f"\nJSON -> {args.json}")
    if args.markdown:
        with open(args.markdown, "w", encoding="utf-8") as f:
            f.write("| group | n | FPS | drop% | faces | e2e50 | e2e95 | det50 | det95 | q50 | q95 |\n")
            f.write("|---|---|---|---|---|---|---|---|---|---|---|\n")
            for tag, s in sorted(result.items()):
                f.write(f"| {tag} | {s['n']} | {s['fps']} | {s['drop_pct']} | {s['faces_mean']} | "
                        f"{s['e2e_p50']} | {s['e2e_p95']} | {s['det_p50']} | {s['det_p95']} | "
                        f"{s['q_p50']} | {s['q_p95']} |\n")
        print(f"Markdown -> {args.markdown}")
    return 0


if __name__ == "__main__":
    sys.exit(main())