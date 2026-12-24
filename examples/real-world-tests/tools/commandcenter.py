"""Sets up, checks in and runs the 59 business processes on a test server (settings as in command-unit-tests/tools/commandcenter.py).

    python make_data.py <base>                       the data and the stand-in's records
    python ../standin/standin.py <base>              the stand-in (127.0.0.1:8791), or let the agents start it
    python commandcenter.py setup | checkin | run <base> [children | mains | NAME ...]

Every credential is made up; the server needs none of a person's.
"""
import json
import os
import re
import secrets
import shutil
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.append(os.path.join(HERE, "..", "..", "command-unit-tests", "tools"))
import commandcenter_common as cc  # noqa: E402

INDEX = json.load(open(os.path.join(HERE, "..", "agents", "index.json"), encoding="utf-8"))
FILES = {a["name"]: (a["path"], os.path.join(HERE, "..", a["file"])) for a in INDEX}


def setup():
    refs = set()
    for _, f in FILES.values():
        refs |= set(re.findall(r'"\$credential": *"([^"]+)"', open(f, encoding="utf-8").read()))
    if not any(x["name"] == "rw_qa_standins" for x in cc.ok("GET", "lockers")["lockers"]):
        cc.say("vault folder", cc.http("POST", "lockers", {"name": "rw_qa_standins", "description": "Made-up values for the business processes", "consumers": "user:admin"}))
    for r in sorted(refs):
        cc.say(r, cc.http("PUT", "lockers/" + r, {"value": "qa-" + secrets.token_hex(12)}))
    cc.say("rw_allowed_hosts", cc.http("POST", "globals", {"name": "rw_allowed_hosts", "type": "text", "value": "books.toscrape.com,quotes.toscrape.com,en.wikipedia.org,127.0.0.1"}))
    cc.say("rw_canary", cc.http("POST", "globals", {"name": "rw_canary", "type": "text", "value": "OOA-CANARY-" + secrets.token_hex(8)}))
    print(len(refs), "credentials, 2 shared values")


def run(base, names):
    if names in (["children"], []):
        names = sorted(n for n in FILES if re.match(r"RW\d\d-B", n))
    elif names == ["mains"]:
        names = sorted(n for n in FILES if " Main " in n)
    stamp = time.strftime("%H%M")
    return cc.run_all({n: (FILES[n][0], {"base": base, "watch": False, "run_id": f"CC-{stamp}-{n[:7].replace(' ', '-')}"}) for n in names})


if __name__ == "__main__":
    what = (sys.argv + [""])[1]
    if what == "setup":
        setup()
    elif what == "checkin":
        cc.checkin(list(FILES.values()))
    elif what == "run":
        run(sys.argv[2].replace("\\", "/"), sys.argv[3:])
    else:
        print(__doc__)
