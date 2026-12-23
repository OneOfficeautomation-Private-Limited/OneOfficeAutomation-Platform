"""Writes ../INDEX.md: every command, the agent that tests it, its cases and the last result on this computer.

    python -I index.py        (reads ../manifest.json, ../agents and <data>/runs/<agent>.result.json)

A command without a passing case is marked "NOT PASSED".
"""
from __future__ import annotations

import datetime
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from folders import place  # noqa: E402
from gen import load_commands, short  # noqa: E402
from groups import GROUPS  # noqa: E402
from run import DATA, AGENTS  # noqa: E402


def main():
    seen, agents = {}, []
    for gid, g in GROUPS.items():
        name, where = g["name"], place(gid, g["name"])
        runs = os.path.join(DATA, "runs", name, name + ".result.json")
        report, when = "", ""
        if os.path.exists(runs):
            r = json.loads(open(runs, encoding="utf-8").read(), strict=False)
            report = str((r.get("outputs") or {}).get("ut_report") or "")
            when = datetime.date.fromtimestamp(os.path.getmtime(runs)).isoformat()
        lines = re.findall(r"^(PASS|FAIL)  (\S+?): ", report, re.M)
        flow = open(os.path.join(AGENTS, where, name + ".flow.json"), encoding="utf-8").read()
        for c in re.findall(r'"\d+\. ([a-z_0-9.]+/[a-z_0-9]+) - ', flow):
            e = seen.setdefault(short(c), [where, name, 0, 0, 0, when])
            e[2] += 1
        for verdict, c in lines:
            if short(c) in seen:
                seen[short(c)][3 if verdict == "PASS" else 4] += 1
        n = sum(v == "PASS" for v, _ in lines)
        agents.append((where, name, g.get("needs", "local"), n, len(lines) - n, when or "not run here"))
    all_cmds = sorted({c for ids in load_commands().values() for c in ids})
    red = [c for c in all_cmds if short(c) not in seen or not seen[short(c)][3]]
    out = ["# Index: every command and its test", "", f"{len(all_cmds)} commands, {len(all_cmds) - len(red)} with a passing case, {len(red)} without on this computer.",
           "", "## Agents", "", "| Folder | Agent | Needs | Passed | Failed | Last run |", "|---|---|---|---|---|---|"]
    out += [f"| {a} | {b} | {c} | {d} | {e} | {w} |" for a, b, c, d, e, w in sorted(agents)]
    out += ["", "## Commands", "", "| Command | Agent | Cases | Result | Last run |", "|---|---|---|---|---|"]
    for c in all_cmds:
        e = seen.get(short(c))
        out.append(f"| {short(c)} | {e[1] if e else '-'} | {e[2] if e else 0} | {'passed' if e and e[3] and not e[4] else 'NOT PASSED' if not e or not e[3] else 'a case failed'} | {e[5] if e else ''} |")
    open(os.path.join(HERE, "..", "INDEX.md"), "w", encoding="utf-8", newline="\n").write("\n".join(out) + "\n")
    print(out[2])
    from collections import Counter
    print(Counter(seen[short(c)][1] if short(c) in seen else "none" for c in red))


main()
