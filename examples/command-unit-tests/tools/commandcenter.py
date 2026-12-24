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
import sys
import urllib.error
import urllib.request

import run as kit
from commandcenter_common import URL, checkin as checkin_files, http, ok, q, run_all, say
from folders import FOLDER, place
from groups import GROUPS

AGENTS = os.path.normpath(kit.AGENTS)
PATHS = {os.path.basename(p)[:-len(".flow.json")]: FOLDER + "/" + os.path.relpath(p, AGENTS).replace("\\", "/")
         for p in glob.glob(AGENTS + "/**/*.flow.json", recursive=True)}
NEEDS = {g["name"]: g.get("needs", "local") for g in GROUPS.values()}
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
    paths = [PATHS[n] for n in names] or sorted(PATHS.values(), key=lambda p: ("UT Item" in p, p)) + [
        FOLDER + "/" + os.path.relpath(p, AGENTS).replace("\\", "/") for e in ("form", "process") for p in glob.glob(f"{AGENTS}/**/*.{e}.json", recursive=True)]
    checkin_files([(p, AGENTS + p[len(FOLDER):]) for p in paths])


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
    try:    # the stand-in begins with its own records again, not with what the last run left
        urllib.request.urlopen(urllib.request.Request(os.environ.get("UT_STANDIN", "http://127.0.0.1:8791") + "/qa/reset", b"", method="POST"), timeout=20)
    except urllib.error.URLError as e:
        sys.exit(f"Start the stand-in first (standin/standin.py): {e}")
    run_all({n: (PATHS[n], inputs(n)) for n in names}, seconds, os.path.join(kit.DATA, "runs"))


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
