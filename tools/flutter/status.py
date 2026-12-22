#!/usr/bin/env python3
"""Progress and scheduling helper for the Flutter rewrite.

  python3 tools/flutter/status.py            # summary by phase
  python3 tools/flutter/status.py --next     # work packages whose dependencies are all done (parallelisable)
  python3 tools/flutter/status.py --wp WP-301  # full JSON for one work package (paste into the worker prompt)
Dependencies inside a cycle (co_dependent_with) are satisfied by the stub rule in docs/flutter/AGENTS.md, so they
only require the *non-cyclic* dependencies to be done.
"""
import json, os, sys, collections
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
m = json.load(open(os.path.join(ROOT, "docs", "flutter", "work-packages.json")))
wps = {w["id"]: w for w in m["work_packages"]}
order = {p["id"]: i for i, p in enumerate(m["phases"])}

gates = m.get("gates", {})
phase_gates = {p["id"]: p.get("requires_gates", []) for p in m["phases"]}

def runnable(w):
    if w["status"] != "todo": return False
    if not all(gates.get(g, {}).get("passed") for g in phase_gates[w["phase"]]): return False
    cyc = set(w.get("co_dependent_with", []))
    return all(wps[d]["status"] == "done" for d in w["depends_on"] if d not in cyc and d in wps)

args = sys.argv[1:]
if "--wp" in args:
    print(json.dumps(wps[args[args.index("--wp") + 1]], indent=1)); sys.exit(0)
if "--next" in args:
    for w in sorted((w for w in wps.values() if runnable(w)), key=lambda w: (order[w["phase"]], w["id"])):
        print(f'{w["id"]:9} {w["phase"]} {w["disposition"]:11} {w["total_lines"]:>6} lines  chunks={len(w["chunks"]):>2}  {w["title"]}')
    sys.exit(0)
by = collections.defaultdict(collections.Counter)
lines = collections.defaultdict(collections.Counter)
for w in wps.values():
    by[w["phase"]][w["status"]] += 1; lines[w["phase"]][w["status"]] += w["total_lines"]
tot_done = sum(w["total_lines"] for w in wps.values() if w["status"] == "done"); tot = sum(w["total_lines"] for w in wps.values())
for p in m["phases"]:
    c = by[p["id"]]; n = sum(c.values())
    print(f'{p["id"]} {p["name"]:38} {c["done"]:>2}/{n:<2} done  in_progress={c["in_progress"]} blocked={c["blocked"]}   gate {p["gate"]}')
print("\ngates:", "  ".join(f'{g}={"PASS" if v.get("passed") else "open"}' for g, v in gates.items()))
print(f"\nKotlin lines covered by done work packages: {tot_done}/{tot} ({100*tot_done//max(tot,1)}%)")
