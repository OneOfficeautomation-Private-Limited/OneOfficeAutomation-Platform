"""Runs unit-test agents on this computer with `ooa run` and prints their results.

    python -I run.py "UT String" ["UT Excel" ...]      agent names (see folders.py for where)
    python -I run.py --jobs 4 --all                   the same, four at a time
    python -I run.py --all                            every agent whose group needs "local", "office", "standin" or "database"

Runs in <data>/runs (the agent's work folder). Vault values are passed in memory as OOA_SECRET_... variables: the kit's
made-up ones (helpers_core.SAMPLE_SECRETS and the secrets_*.env files here), then <data>/secrets.env, which wins.
Writes <data>/runs/<agent>.result.json and prints PASS/FAIL counts and the FAIL lines.
"""
from __future__ import annotations

import glob
import json
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from groups import GROUPS  # noqa: E402
from folders import place  # noqa: E402

DATA = os.environ.get("UT_DATA", "C:/Users/virup/OOA Unit tests")
OOA = os.environ.get("OOA_BAT", "C:/OOA/ooa-local-server/app/bin/ooa.bat")
AGENTS = os.path.join(HERE, "..", "agents")
PLACES = {g["name"]: place(k, g["name"]) for k, g in GROUPS.items()}


def _read_env(p, e):
    for line in open(p, encoding="utf-8"):
        if "=" in line and not line.startswith("#"):
            k, v = line.rstrip("\n").split("=", 1)
            e[k] = v


def env():
    """The run's environment: the kit's made-up vault values in memory (nothing is written), then the person's own."""
    from helpers_core import sample_env
    e = dict(os.environ)
    e.update(sample_env())
    for p in sorted(glob.glob(os.path.join(HERE, "secrets_*.env"))):
        _read_env(p, e)
    p = os.path.join(DATA, "secrets.env")
    if os.path.exists(p):
        _read_env(p, e)
    return e


def run(name: str, timeout=1800):
    runs = os.path.join(DATA, "runs", name)          # each agent its own work folder: helpers run in parallel
    os.makedirs(runs, exist_ok=True)
    flow = os.path.join(AGENTS, PLACES[name], name + ".flow.json")
    cmd = [OOA, "run", flow]
    if os.environ.get("UT_STANDIN"):                  # a helper's own stand-in (its plugins), e.g. http://127.0.0.1:8793
        cmd += ["-i", "standin_url=" + os.environ["UT_STANDIN"]]
    if os.environ.get("UT_TERMINAL_PORT") and '"terminal_port"' in open(flow, encoding="utf-8").read():   # VT host off 2323 (Windows may hold it)
        cmd += ["-i", "terminal_port=" + os.environ["UT_TERMINAL_PORT"]]
    p = subprocess.run(cmd, cwd=runs, env=env(), capture_output=True, text=True, encoding="utf-8",
                       errors="replace", timeout=timeout)
    out = p.stdout
    try:
        r = json.loads(out[out.index("{"):])
    except ValueError:
        r = {"status": "no result", "stdout": out[-2000:], "stderr": p.stderr[-2000:]}
    open(os.path.join(runs, name + ".result.json"), "w", encoding="utf-8").write(json.dumps(r, indent=1, ensure_ascii=False))
    o = r.get("outputs") or {}
    fails = [l for l in str(o.get("ut_report", "")).splitlines() if l.startswith("FAIL")]
    err = r.get("error") or {}
    print(f'{name}: {r.get("status")}  pass {o.get("ut_pass")}  fail {o.get("ut_fail")}'
          + (f'  error {err.get("code")}: {err.get("message")}' if err and err.get("code") != "UT.FAILED" else ""))
    for l in fails:
        print("   " + l)
    if r.get("status") == "no result":
        print("   " + (r.get("stderr") or r.get("stdout") or "")[-600:])
    return r


if __name__ == "__main__":
    args = sys.argv[1:]
    jobs = int(args.pop(args.index("--jobs") + 1)) if "--jobs" in args else 1
    names = [a for a in args if a != "--jobs"]
    if names == ["--all"]:
        names = [g["name"] for g in GROUPS.values() if g.get("needs", "local") in ("local", "office", "standin", "database")]
    from concurrent.futures import ThreadPoolExecutor      # each agent has its own work folder and process
    with ThreadPoolExecutor(jobs) as pool:
        done = list(pool.map(run, names))
    good = sum(r.get("status") == "success" for r in done)
    print(f"{good} of {len(done)} agents passed")
    sys.exit(0 if good == len(done) else 1)
