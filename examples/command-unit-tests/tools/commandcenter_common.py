"""Talking to One CommandCenter for the test kits: calls, check-in, and running agents on a runner pool.

UT_CC (address), UT_CC_KEY (an administrator's API key, when the address asks for one), UT_POOL (the runner pool's name),
UT_WORKSPACE (the server's Studio workspace folder, for check-in)."""
from __future__ import annotations

import json
import os
import shutil
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

URL, KEY = os.environ.get("UT_CC", "http://127.0.0.1:8811"), os.environ.get("UT_CC_KEY")
q = urllib.parse.quote


def http(method, path, body=None, base="/api/"):
    h = {"content-type": "application/json", "X-OOA-Request": "1"}
    if KEY:
        h["Authorization"] = "Bearer " + KEY
    r = urllib.request.Request(URL + base + path, None if body is None else json.dumps(body).encode(), h, method=method)
    try:
        with urllib.request.urlopen(r, timeout=100) as x:
            return 200, json.loads(x.read() or b"{}")
    except urllib.error.HTTPError as e:
        t = e.read()
        try:
            return e.code, json.loads(t).get("error")
        except ValueError:
            return e.code, t[:200].decode("utf-8", "replace")


def ok(method, path, body=None, base="/api/"):
    c, d = http(method, path, body, base)
    if c != 200:
        sys.exit(f"{method} {path}: {c} {d}")
    return d


def studio(method, path, body=None):
    return http(method, path, body, "/studio/api/")


def say(what, r, fine=("already",)):
    if r[0] != 200 and not any(f in str(r[1]) for f in fine):
        print(what, r[0], str(r[1])[:250])


def checkin(files):
    """files: (path in One CommandCenter, file on disk). A new version of each; one that is there is checked out first."""
    ws = os.environ.get("UT_WORKSPACE") or sys.exit("Set UT_WORKSPACE to the server's Studio workspace folder")
    studio("GET", "cr/status")
    bad = 0
    for p, file in files:
        to, body = os.path.join(ws, p), {"local": p, "comment": "unit tests", "production": True}
        studio("POST", "cr/checkout", {"path": p})                 # the current version first, when there is one
        os.makedirs(os.path.dirname(to), exist_ok=True)
        shutil.copy(file, to)
        r = studio("POST", "cr/checkin", body)
        bad += r[0] != 200
        say(p, r, fine=())
    print("checked in", len(files) - bad, "of", len(files))


def run_all(agents, seconds=1800, results=None):
    """agents: name -> (path, inputs). Runs them on the pool, prints what failed; results: a folder for the answers."""
    pool = next((p["id"] for p in ok("GET", "pools")["pools"] if p["name"] == os.environ.get("UT_POOL")), None) or sys.exit("Set UT_POOL to a runner pool")
    left, good, cases, t = {}, 0, 0, time.time()
    for n, (path, given) in agents.items():
        c, d = http("POST", "runs", {"bot_path": path, "pool_id": pool, "inputs": given})
        if c == 200:
            left[n] = d["run_id"]
        else:
            print("not started:", n, c, str(d)[:250])
    while left and time.time() - t < seconds:
        time.sleep(3)
        for n, i in list(left.items()):
            c, r = http("GET", "runs/" + i)
            if c == 200 and r["status"] == "suspended":      # it carries on as a new run
                later = [x for x in ok("GET", "runs?limit=200")["runs"] if x.get("resumed_from") == i]
                if later:
                    left[n] = later[0].get("run_id") or later[0]["id"]
                continue
            if c != 200 or r["status"] in ("queued", "running", "paused"):
                continue
            del left[n]
            o, e = (json.loads(x) if isinstance(x, str) and x[:1] == "{" else x or {} for x in (r.get("outputs"), r.get("error")))
            if results:
                folder = os.path.join(results, n)
                os.makedirs(folder, exist_ok=True)
                json.dump({"status": r["status"], "outputs": o, "error": e, "run": i, "through": "One CommandCenter"},
                          open(os.path.join(folder, n + ".result.json"), "w", encoding="utf-8"), indent=1, ensure_ascii=False)
            cases += int(o.get("ut_pass") or 0)
            if r["status"] == "success" and not o.get("ut_fail"):
                good += 1
                continue
            print(f'{n}: {r["status"]}  pass {o.get("ut_pass")}  fail {o.get("ut_fail")}  {e.get("code", "")}', flush=True)
            for x in str(o.get("ut_report", "")).splitlines():
                if x.startswith("FAIL"):
                    print("   " + x[:400], flush=True)
    print(f"{good} of {len(agents)} agents passed, {cases} cases, {time.time() - t:.0f} s" + (f"; not finished: {list(left)}" if left else ""))
