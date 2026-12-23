"""Runs the unit tests through One CommandCenter (a test server) on its runners.

    python commandcenter.py setup                    what the agents need: made-up credentials, shared values, the queue,
                                                     the entity, the bucket and the saved connections
    python commandcenter.py checkin [NAME ...]       checks the agents in (all, or the ones named) under Product tests
    python commandcenter.py run NAME ... | --all | --server | --wrong [--mail] [--docs]
                                                     --all: no screen needed; --server: needs One CommandCenter;
                                                     --wrong: wrong-input agents; --mail, --docs: also those two

UT_CC       the server (default http://127.0.0.1:8811), UT_CC_KEY an API key of an administrator when it asks for one.
UT_POOL     the runner pool to run on (its name; needed for run).
Before: standin/standin.py, tools/mail.py for Email, and for Document Automation a DocFlow with tools/da/setup_processes.py.
Server settings: "Agents may save credentials" on and the server's public address set. Values are never printed.
Results go to <data>/runs/<agent>/<agent>.result.json, where index.py reads them.
"""
from __future__ import annotations

import glob
import json
import os
import re
import shutil
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

import run as kit
from folders import FOLDER, place
from groups import GROUPS

URL, KEY = os.environ.get("UT_CC", "http://127.0.0.1:8811"), os.environ.get("UT_CC_KEY")
AGENTS = os.path.normpath(kit.AGENTS)
PATHS = {os.path.basename(p)[:-len(".flow.json")]: FOLDER + "/" + os.path.relpath(p, AGENTS).replace("\\", "/")
         for p in glob.glob(AGENTS + "/**/*.flow.json", recursive=True)}
NEEDS = {g["name"]: g.get("needs", "local") for g in GROUPS.values()}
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


def saved_connections():
    """The connections the agents write to connections.json in a local run: name -> {package, values, credentials}."""
    def texts(x):
        if isinstance(x, dict):
            if x.get("action") == "ooa.file/write_text" and str(x["args"].get("path", "")).endswith("connections.json"):
                yield x["args"]["text"]
            for v in x.values():
                yield from texts(v)
        elif isinstance(x, list):
            for v in x:
                yield from texts(v)
    out = {"UT Google": {"package": "ooa.google", "values": {}, "credentials": {"access_token": "unit_tests/google/token"}}}
    for p in PATHS.values():
        d = json.load(open(AGENTS + p[len(FOLDER):], encoding="utf-8"))
        for t in texts(d.get("steps", [])):
            for v in d["variables"]:
                if isinstance(v.get("default"), (str, int, float)):
                    t = t.replace("${" + v["name"] + "}", str(v["default"])).replace("$" + v["name"] + "$", str(v["default"]))
            out.update(json.loads(t))
    return out


def setup():
    env, conns = kit.env(), saved_connections()
    refs = {"unit_tests/ut_vault/password"} | {r for c in conns.values() for r in c["credentials"].values()}
    for p in PATHS.values():
        refs |= set(re.findall(r'"\$credential": *"([^"]+)"', open(AGENTS + p[len(FOLDER):], encoding="utf-8").read()))
    if not any(x["name"] == "unit_tests" for x in ok("GET", "lockers")["lockers"]):
        say("vault folder", http("POST", "lockers", {"name": "unit_tests", "description": "Made-up values for the unit tests", "consumers": "user:admin"}))
    for r in sorted(refs):
        v = env.get("OOA_SECRET_" + re.sub(r"\W", "_", r).upper())
        if r == "unit_tests/ooa/cr_token":
            for k in ok("GET", "apikeys")["keys"]:
                if k.get("name") == "unit tests":
                    http("DELETE", "apikeys/" + q(k["id"]))
            v = ok("POST", "apikeys", {"name": "unit tests", "days": 1})["key"]     # for UT Item Workflow; one day
        if v is None:
            print("no value for", r)
        else:
            say(r, http("PUT", "lockers/" + "/".join(map(q, r.split("/"))), {"value": v}))
    for n, v, t in (("ut_team", "Finance", "text"), ("ut_threshold", 1000, "number")):
        say(n, http("POST", "globals", {"name": n, "value": v, "changeable": True, "type": t}))
    say("queue", http("POST", "queues", {"name": "ut_longrunning", "max_attempts": 1}))
    say("entity", http("POST", "data/entities", {"name": "ut_customers", "fields": [
        {"name": "name", "type": "text", "required": True}, {"name": "country", "type": "text"}, {"name": "credit", "type": "number"}]}))
    say("bucket", http("POST", "data/buckets", {"name": "ut_files"}))
    for n, c in conns.items():
        say(n, http("PUT", "saved-connections/" + q(n), {"package": c["package"], "description": "Made-up, for the unit tests",
                                                        "values": c["values"], "credentials": c["credentials"], "create": True}))
    print("set up:", len(refs), "credentials,", len(conns), "connections")


def checkin(names):
    """Copies the agents into the server's Studio workspace and checks them in; the sample workflow and form too."""
    ws = os.environ.get("UT_WORKSPACE") or sys.exit("Set UT_WORKSPACE to the server's Studio workspace folder")
    paths = [PATHS[n] for n in names] or sorted(PATHS.values(), key=lambda p: ("UT Item" in p, p)) + [
        FOLDER + "/" + os.path.relpath(p, AGENTS).replace("\\", "/") for e in ("form", "process") for p in glob.glob(f"{AGENTS}/**/*.{e}.json", recursive=True)]
    studio("GET", "cr/status")
    bad = 0
    for p in paths:
        to, body = os.path.join(ws, p), {"local": p, "comment": "unit tests", "production": True}
        studio("POST", "cr/checkout", {"path": p})                 # the current version first, when there is one
        os.makedirs(os.path.dirname(to), exist_ok=True)
        shutil.copy(AGENTS + p[len(FOLDER):], to)
        r = studio("POST", "cr/checkin", body)
        bad += r[0] != 200
        say(p, r, fine=())
    print("checked in", len(paths) - bad, "of", len(paths))


def inputs(name):
    text, i = open(AGENTS + PATHS[name][len(FOLDER):], encoding="utf-8").read(), {}
    if '"terminal_port"' in text and os.environ.get("UT_TERMINAL_PORT"):
        i["terminal_port"] = int(os.environ["UT_TERMINAL_PORT"])
    if '"imap_port"' in text:
        i.update(mail_host="127.0.0.1", imap_port=3143, smtp_port=3025)
    if '"cr_url"' in text:
        i["cr_url"] = os.environ.get("UT_CC_DIRECT", URL)
    if name == "UT Document Automation":
        i.update(ap_process="UT AP - Supplier invoices", ap_version=int(os.environ.get("UT_AP_VERSION", "1")))
    return i


def run(names, seconds=1800):
    pool = next((p["id"] for p in ok("GET", "pools")["pools"] if p["name"] == os.environ.get("UT_POOL")), None) or sys.exit("Set UT_POOL to a runner pool")
    try:    # the stand-in begins with its own records again, not with what the last run left
        urllib.request.urlopen(urllib.request.Request(os.environ.get("UT_STANDIN", "http://127.0.0.1:8791") + "/qa/reset", b"", method="POST"), timeout=20)
    except urllib.error.URLError as e:
        sys.exit(f"Start the stand-in first (standin/standin.py): {e}")
    left, good, cases, t = {}, 0, 0, time.time()
    for n in names:
        c, d = http("POST", "runs", {"bot_path": PATHS[n], "pool_id": pool, "inputs": inputs(n)})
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
            folder = os.path.join(kit.DATA, "runs", n)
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
    print(f"{good} of {len(names)} agents passed, {cases} cases, {time.time() - t:.0f} s" + (f"; not finished: {list(left)}" if left else ""))


if __name__ == "__main__":
    what, args = (sys.argv + ["help"])[1], sys.argv[2:]
    if what == "setup":
        setup()
    elif what == "checkin":
        checkin(args)
    elif what == "run":
        names = [a for a in args if not a.startswith("--")]
        if "--all" in args:
            names += [n for n, need in NEEDS.items() if need in ("local", "office", "standin", "database")]
        if "--server" in args:
            names += [n for n, need in NEEDS.items() if need == "commandcenter" and n != "UT Document Automation"]
        if "--wrong" in args:
            names += [n for n in PATHS if "wrong input" in n]
        names += ["UT Email"] * ("--mail" in args) + ["UT Document Automation"] * ("--docs" in args)
        run(names)
    else:
        print(__doc__)
