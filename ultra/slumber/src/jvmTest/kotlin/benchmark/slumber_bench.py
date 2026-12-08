#!/usr/bin/env python3
"""Back-to-back comparison of SlumberBenchmarkSpec between two checkouts (ULTRA-00340, step B).

  slumber_bench.py run --old <checkout> --new <checkout> --out <dir> [--jvms 5]
      Runs the benchmark alternately (old, new, old, new, ...), JVMS times each, through console/wt-gradle.sh of
      each checkout. Per run it writes <out>/<side>-<n>.table (the SLUMBER-BENCH lines) and appends `uptime`
      before and after to <out>/loads.txt.

  slumber_bench.py collect <xml> <table>
      Extracts the SLUMBER-BENCH lines from one run's JUnit XML.

  slumber_bench.py compare --out <dir>
      Prints a Markdown table: per row the median ns/op, cpu ns/op and bytes/op of each side, the change of the
      median ns/op, and each side's spread ((max - min) / min of ns/op).
"""

import argparse
import glob
import os
import statistics
import subprocess
import sys

XML = ".build-claude/ultra/slumber/test-results/jvmTest/" \
      "TEST-io.peekandpoke.ultra.slumber.benchmark.SlumberBenchmarkSpec.xml"
PREFIX = "SLUMBER-BENCH"


def collect(xml_path, table_path):
    with open(xml_path, encoding="utf-8") as f:
        lines = [line[line.index(PREFIX):].rstrip() for line in f if PREFIX in line]
    if len(lines) < 3:
        sys.exit(f"no benchmark table in {xml_path}")
    with open(table_path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")


def uptime():
    return subprocess.run(["uptime"], capture_output=True, text=True).stdout.strip()


def run(args):
    os.makedirs(args.out, exist_ok=True)
    env = dict(os.environ, KOTEST_TAGS="SlumberBenchmark")
    with open(os.path.join(args.out, "loads.txt"), "a", encoding="utf-8") as loads:
        for n in range(1, args.jvms + 1):
            for side, checkout in (("old", args.old), ("new", args.new)):
                before = uptime()
                xml = os.path.join(checkout, XML)
                if os.path.exists(xml):
                    os.remove(xml)
                result = subprocess.run(
                    ["console/wt-gradle.sh", ":ultra:slumber:jvmTest"],
                    cwd=checkout, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                )
                after = uptime()
                loads.write(f"{side}-{n} exit={result.returncode}\n  before: {before}\n  after:  {after}\n")
                loads.flush()
                if result.returncode != 0:
                    sys.exit(f"{side}-{n}: gradle failed in {checkout}")
                collect(xml, os.path.join(args.out, f"{side}-{n}.table"))
                print(f"{side}-{n} done; load before: {before.split('load average:')[-1].strip()}")


def read_table(path):
    rows = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            parts = [p.strip() for p in line.split("|")]
            if len(parts) < 8 or parts[1] == "shape":
                continue
            rows.append(((parts[1], parts[2]), float(parts[3]), float(parts[4]), float(parts[5])))
    return rows


def side_stats(out, side):
    tables = [read_table(p) for p in sorted(glob.glob(os.path.join(out, f"{side}-*.table")))]
    if not tables:
        sys.exit(f"no {side}-*.table in {out}")
    stats = {}
    for i, (key, _, _, _) in enumerate(tables[0]):
        ns = [t[i][1] for t in tables]
        stats[key] = (
            statistics.median(ns),
            statistics.median(t[i][2] for t in tables),
            statistics.median(t[i][3] for t in tables),
            (max(ns) - min(ns)) / min(ns) * 100,
        )
    return len(tables), stats


def fmt(v):
    return f"{v:,.0f}" if v >= 100 else f"{v:.1f}"


def compare(args):
    n_old, old = side_stats(args.out, "old")
    n_new, new = side_stats(args.out, "new")
    print(f"old: {n_old} JVMs, new: {n_new} JVMs; medians per row\n")
    print("| Shape | Dir | old ns/op | new ns/op | change | old spread | new spread "
          "| old cpu ns/op | new cpu ns/op | old bytes/op | new bytes/op |")
    print("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for key, (o_ns, o_cpu, o_b, o_sp) in old.items():
        if key not in new:
            continue
        n_ns, n_cpu, n_b, n_sp = new[key]
        change = (n_ns - o_ns) / o_ns * 100
        print(f"| {key[0]} | {key[1]} | {fmt(o_ns)} | {fmt(n_ns)} | {change:+.1f} % | {o_sp:.0f} % | {n_sp:.0f} % "
              f"| {fmt(o_cpu)} | {fmt(n_cpu)} | {o_b:,.0f} | {n_b:,.0f} |")


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="cmd", required=True)
    p_run = sub.add_parser("run")
    p_run.add_argument("--old", required=True)
    p_run.add_argument("--new", required=True)
    p_run.add_argument("--out", required=True)
    p_run.add_argument("--jvms", type=int, default=5)
    p_collect = sub.add_parser("collect")
    p_collect.add_argument("xml")
    p_collect.add_argument("table")
    p_compare = sub.add_parser("compare")
    p_compare.add_argument("--out", required=True)
    args = parser.parse_args()

    if args.cmd == "run":
        run(args)
    elif args.cmd == "collect":
        collect(args.xml, args.table)
    else:
        compare(args)


if __name__ == "__main__":
    main()
