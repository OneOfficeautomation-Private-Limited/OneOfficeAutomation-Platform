"""Shared code for the core and data toolkit groups (groups_core.py).

`resample(ua)` rebuilds the sample cases of an agent with ut.add_sample (the fuller converter first written here,
shared by every helper since A8), so the samples of these toolkits run as they do in CommandSamplesTest:
  * {tmp} becomes a folder of its own for each case (ut_tmp/c<N> in the run folder, emptied when the agent starts),
    and the case's files and expected files live there;
  * {web}/rates.json (the tests' web server) becomes the stand-in's /rates/usd.json (standin/plugins/rates.py);
  * samples the check refuses before a run (error FLOW.INVALID) are left out: an agent with them would not start;
  * expected values {"$contains": text} and {"$type": object|array|number|string|boolean} are checked as such;
  * file contents are compared with Windows line ends turned into \n, as the tests do;
  * "credentials" become Credential variables set from the vault (unit_tests/samples_<locker>_<credential>/<attribute>);
    their test values are in secrets.env (SAMPLE_SECRETS lists them);
  * loop, catch and Assign-several variables, and the steps inside state machines, are declared and numbered;
  * "subflows" become subflows of the agent.
Samples with child agents ("agents") are left for hand-written cases.
"""
from __future__ import annotations

import json
import os
import re

from ut import UnitAgent, _renumber as _renumber_ut  # noqa: F401
import ut

SPECIAL = ut.SPECIAL
# the vault values the sample cases read (OOA_SECRET_... lines in secrets.env)
SAMPLE_SECRETS = {
    "test/crypto/pass": "s3cret!",
    "test/crypto/a": "one",
    "test/crypto/b": "two",
    "test/hmac/key": "key",
    "test/mail/password": "Sample-Mail-Passw0rd",
}


vault_ref = ut.vault_ref


def env_name(ref: str) -> str:
    return "OOA_SECRET_" + vault_ref(ref).replace("/", "_").replace("-", "_").upper()


# ---------------------------------------------------------------------------------------------------------------------

def _wanted(gid, commands):
    from groups import GROUPS
    g = GROUPS[gid]
    wanted = set()
    for pid in g["toolkits"]:
        for c in commands.get(pid, []):
            if not g.get("only") or any(c.split("/", 1)[1].startswith(p) for p in g["only"]):
                if not any(c.split("/", 1)[1].startswith(p) for p in g.get("skip", [])):
                    wanted.add(c)
    return wanted


def resample(ua: UnitAgent, drop=()):
    """Throws away the cases gen.py made from the samples and adds them again with the fuller converter.
    drop: (command, sample name) pairs to leave out (they get hand-written cases instead)."""
    import gen
    gid = ua.f.id[3:]
    f = ua.f
    del f.steps[1:]
    keep = {"ut_dir", "standin_url", "ut_pass", "ut_fail", "ut_report", "ut_err"}
    f.variables[:] = [v for v in f.variables if v["name"] in keep]
    ua.n = 0
    ua.covered = set()
    ua.skipped = []
    # an empty case folder for each run (ut.add_sample_full would add it at the first case that uses {tmp})
    f._stack.append(f.steps[0]["children"])
    f.act("ooa.file/delete", desc="Empty the case folders left by an earlier run", path="ut_tmp", pattern="*",
          include_subfolders=True, cont=True)
    f._stack.pop()
    ua._tmp_cleared = True
    wanted = _wanted(gid, gen.load_commands())
    for s in gen.load_samples():
        if gen.short(s["command"]) in wanted and (s["command"], s.get("name")) not in drop:
            why = add_sample(ua, s)
            if why:
                ua.skipped.append(f'{s["command"]} ({s.get("name", "")}): {why}')


# The sample converter itself is shared by every helper since A8 (16 Dec 2026): ut.add_sample and its parts.
_collect = ut.collect_vars
_state_lists = ut._state_lists
renumber = ut.renumber
_set_type = ut.set_type
add_subflows = ut.add_subflows
rename_var = ut.rename_var
check_value = ut.check_value
add_sample = ut.add_sample_full


def write_secrets(path):
    """Adds the sample vault values to secrets.env (lines that are not there yet)."""
    have = open(path, encoding="utf-8").read() if os.path.exists(path) else ""
    add = [f"{env_name(r)}={v}" for r, v in SAMPLE_SECRETS.items() if env_name(r) + "=" not in have]
    if add:
        with open(path, "a", encoding="utf-8") as fh:
            fh.write(("" if have.endswith("\n") or not have else "\n") + "\n".join(add) + "\n")
    return add
