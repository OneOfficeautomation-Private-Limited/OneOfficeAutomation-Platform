"""Builds and runs the wrong-input agents: every command of a toolkit gets input a person could give by mistake.

    python -I wrong_input.py [--jobs 3] <group> ...      or --all (every group in GROUPS_HERE)

Per command up to four tries, each in its own Try and Catch:
    empty    every text empty, every list, table and record empty, numbers 0
    missing  files, folders, sessions and names that do not exist; -1 as number
    kind     text where a number, list or table belongs, and the other way round
    odd      names from other scripts, characters no file name may have, a very large number
A try is good when the command works, or fails with a code of its own and a sentence for people. It is a defect when the
message is empty, says "null", shows a Java class, or the code is a general one (see BAD). The agents only touch their
own run folder and nothing outside this computer.
"""
from __future__ import annotations

import json
import os
import re
import subprocess
import sys
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from flowlib import Flow  # noqa: E402
from folders import place  # noqa: E402
from gen import load_commands  # noqa: E402
from groups import GROUPS  # noqa: E402
from run import DATA, OOA, AGENTS, env  # noqa: E402

GROUPS_HERE = ("string number boolean list dictionary datatable datetime json xml convert currency fuzzy file folder csv log "
               "office_attach excel_book excel_cells word powerpoint pdf image ocr idp rules crypto pgp data insights comms mining").split()
# commands that wait for a person or a file for long, or reach outside this computer
LEAVE = re.compile(r"/(wait_|watch|open_in|print|get_from_command_center|keep_in_command_center|share)")
BAD_TEXT = re.compile(r"\bnull\b|[a-z]\.[a-z]+\.[A-Z]\w+|\b\w+(Exception|Error)\b|\bat \w+\.\w+\(|cannot be cast|out of bounds|java\.|^\s*$", re.I)
BAD_CODE = re.compile(r"INTERNAL|UNEXPECTED|^ACTION\.FAILED|^RUN\.FAILED|^STEP\.FAILED")

TRIES = {
    "empty": {"String": "", "Number": 0, "Boolean": False, "List": [], "Dictionary": {}, "Table": {"columns": [], "rows": []}, "Any": ""},
    "missing": {"String": "ut-none/not there.xyz", "Number": -1, "Boolean": True, "List": ["ut-none"], "Dictionary": {"ut": None},
                "Table": {"columns": ["a"], "rows": [[None]]}, "Any": None, "DateTime": "2026-02-30"},
    "kind": {"String": "12", "Number": "twelve", "Boolean": "maybe", "List": "not a list", "Dictionary": "not a record", "Table": "not a table",
             "Any": {"a": [1]}, "DateTime": "not a date"},
    "odd": {"String": "Größe 顧客 <>:|?*", "Number": 99999999999, "Boolean": True, "List": [None, 1, "x", []], "Dictionary": {"": ""},
            "Table": {"columns": ["x", "x"], "rows": [[1], [1, 2, 3]]}, "Any": "Größe 顧客", "DateTime": "9999-12-31T23:59:59Z"},
}


def commands(gid):
    g = GROUPS[gid]
    m = json.loads(open(os.path.join(HERE, "..", "manifest.json"), encoding="utf-8").read(), strict=False)
    for t in m:
        if t["id"] not in g["toolkits"]:
            continue
        for a in t.get("actions") or []:
            cid = a["id"]
            if g.get("only") and not any(cid.startswith(p) for p in g["only"]) or any(cid.startswith(p) for p in g.get("skip", [])):
                continue
            if not LEAVE.search("/" + cid):
                yield t["id"] + "/" + cid, a["inputs"]


def build(gid):
    g = GROUPS[gid]
    f = Flow(g["id"] + "_wrong_input", g["name"] + " - wrong input",
             "Gives every command of " + g["name"].removeprefix("UT ") + " input a person could give by mistake and keeps what it answers.")
    f.tags = ["unit-test", "wrong-input"]
    f.var("ut_report", "String", "output", "", "One line per try: the command, the try and the answer.")
    f.var("ut_e", "Dictionary", "local", None)
    if gid == "excel_cells":            # these commands work on an open workbook
        with f.step("A workbook to work on", why="The commands below get wrong input, not a missing workbook."):
            f.act("ooa.excel/create_workbook", desc="Create it", path="wrong-input.xlsx", sheet="Data")
            f.act("ooa.excel/write_table", desc="Three rows", table={"columns": ["Item", "Qty"], "rows": [["pen", 2], ["cup", 3], ["mug", 4]]}, start_cell="A1")
    for cmd, inputs in commands(gid):
        props = inputs.get("properties") or {}
        if not props:
            continue
        with f.step(cmd, why="Every kind of wrong input for this command, one try each."):
            for name, values in TRIES.items():
                need = inputs.get("required") or []
                args = {}
                for k, p in props.items():
                    kind = p.get("x-ooa-type", "Any")
                    if k in need or name in ("kind", "odd") and len(props) <= 4 and k not in ("session",):
                        if p.get("enum") and name != "kind":
                            args[k] = p["enum"][0]
                        elif kind in values:
                            args[k] = values[kind]
                        else:
                            args[k] = values["String"]
                if not args and name != "empty":
                    continue
                # through a variable: a wrong kind typed in the panel is refused before the run, one from data is not
                held = {}
                for k, v in args.items():
                    var = f"w_{name}_{type(v).__name__.lower()}_{zlib.crc32(json.dumps(v, sort_keys=True).encode()) % 99999}"
                    f.var(var, "Any", "local", v) if v is not None else f.var(var, "Any", "local")
                    held[k] = f"${var}$"
                label = f"{cmd} [{name}]"
                with f.try_(desc="Try: " + name) as t:
                    f._stack[-1].append({"id": f._id(), "action": cmd, "args": held, "timeoutSeconds": 60})
                    f.set("ut_report", "${ut_report}" + label + "\tworks\t\n")
                with f.catch(t, codes=("*",), as_="ut_e"):
                    f.set("ut_report", "${ut_report}" + label + "\t${ut_e.code}\t${ut_e.message}\u001f\n")
    d = os.path.join(AGENTS, place(gid, g["name"]))
    os.makedirs(d, exist_ok=True)
    path = os.path.join(d, f.name + ".flow.json")
    open(path, "w", encoding="utf-8", newline="\n").write(f.to_json())
    return path, f.name


def run(gid):
    path, name = build(gid)
    runs = os.path.join(DATA, "runs", name)
    os.makedirs(runs, exist_ok=True)
    p = subprocess.run([OOA, "run", path], cwd=runs, env=env(), capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=900)
    try:
        r = json.loads(p.stdout[p.stdout.index("{"):])
    except ValueError:
        return f"{name}: no result: {(p.stderr or p.stdout)[-300:]}"
    text = str((r.get("outputs") or {}).get("ut_report", ""))
    lines = [x.split("\t", 2) for x in re.split(r"(?<=\u001f)\n|(?<=\tworks\t)\n", text) if x.strip()]
    bad = [x for x in lines if x[1] != "works" and (BAD_TEXT.search(x[2].strip("\u001f")) or BAD_CODE.search(x[1]) or len(x[2]) > 600)]
    err = r.get("error") or {}
    out = [f"{name}: {r.get('status')}, {len(lines)} tries, {sum(x[1] == 'works' for x in lines)} accepted, {len(bad)} to look at"
           + (f"  {err.get('code')}: {str(err.get('message'))[:300]}" if err else "")]
    out += ["   " + " | ".join(y.strip("\u001f").replace("\n", " ")[:220] for y in x) for x in bad]
    open(os.path.join(runs, name + ".tries.txt"), "w", encoding="utf-8").write("\n".join("\t".join(x) for x in lines))
    return "\n".join(out)


if __name__ == "__main__":
    args = sys.argv[1:]
    jobs = int(args.pop(args.index("--jobs") + 1)) if "--jobs" in args else 1
    ids = [a for a in args if a != "--jobs"]
    ids = GROUPS_HERE if ids == ["--all"] else ids
    from concurrent.futures import ThreadPoolExecutor
    with ThreadPoolExecutor(jobs) as pool:
        for text in pool.map(run, ids):
            print(text, flush=True)
