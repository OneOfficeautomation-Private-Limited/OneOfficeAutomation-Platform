"""Builder for the command unit-test agents ("Product tests" in One CommandCenter).

One agent per command group (usually one toolkit). Every command gets its own numbered Step group:
  * a Comment saying what the command does and what the case checks (so the agent doubles as a usage example);
  * the command's steps inside a Try, then checks of the outputs (a failed check throws UT.CHECK_FAILED);
  * a PASS or FAIL line added to the agent's report, so one failing command never hides the others.
The agent ends with a summary: outputs ut_pass, ut_fail and ut_report, a log line, and an error UT.FAILED when any
case failed, so the run itself shows red in One CommandCenter.

Test data lives in the folder given by the input ut_dir (default C:/Users/virup/OOA Unit tests); outside services are
the local stand-in on http://127.0.0.1:8791 (input standin_url).
"""
from __future__ import annotations

import json
import re
from contextlib import contextmanager

from flowlib import Flow

DATA_DIR = "C:/Users/virup/OOA Unit tests"
STANDIN = "http://127.0.0.1:8791"
FOLDER = "Product tests"          # folders below it: folders.py


def _safe(text: str) -> str:
    """Text placed inside a ${...} interpolated string: no $ or braces from the case title."""
    return re.sub(r"[${}]", "", str(text))


class UnitAgent:
    def __init__(self, agent_id: str, name: str, description: str, commands_note: str = ""):
        self.f = Flow(agent_id, name, description)
        self.f.tags = ["unit-test", "commands"]
        self.n = 0
        self.covered: set[str] = set()
        f = self.f
        f.var("ut_dir", "String", "input", DATA_DIR, "Folder with the test data (files, workbooks, fixtures).")
        f.var("standin_url", "String", "input", STANDIN, "Address of the local stand-in that imitates outside services.")
        f.var("ut_pass", "Number", "output", 0, "Commands whose checks passed.")
        f.var("ut_fail", "Number", "output", 0, "Commands whose checks failed.")
        f.var("ut_report", "String", "output", "", "One line per case: PASS or FAIL, the command and the case.")
        f.var("ut_err", "String", "local", "")
        with f.step("0. About this agent", why=description + (" " + commands_note if commands_note else "")):
            f.log("Unit test agent " + name + " started")

    # ---------- variables used by cases ----------
    def var(self, name, type_="Any", default=None):
        self.f.var(name, type_, "local", default)

    # ---------- one case ----------
    @contextmanager
    def case(self, command: str, title: str, why: str):
        """A numbered Step group for one case of a command; yields the Flow to add the case's steps to."""
        self.n += 1
        self.covered.add(command)
        f = self.f
        label = f"{command}: {_safe(title)}"
        f.cleanup = []          # steps a case asks to run even when it fails (e.g. close its test window)
        with f.step(f"{self.n}. {command} - {title}", why=why):
            with f.try_(desc="Run the command and check what it gave back") as t:
                yield f
                f.expr("ut_pass", "$ut_pass + 1", desc="Count the case as passed")
                f.set("ut_report", "${ut_report}PASS  " + label + "\n", desc="Add a PASS line to the report")
            with f.catch(t, codes=("*",), message_to="ut_err"):
                f.expr("ut_fail", "$ut_fail + 1", desc="Count the case as failed")
                f.set("ut_report", "${ut_report}FAIL  " + label + ": ${ut_err}\n", desc="Add a FAIL line with the reason")
            if f.cleanup:
                with f.finally_(t):
                    for step in f.cleanup:
                        step(f)
        f.cleanup = []

    # ---------- checks ----------
    def check(self, op: str, left, right=None, what: str = "the result"):
        """Throws UT.CHECK_FAILED unless the condition holds (ops as in If: eq, ne, contains, notEmpty, gt, ...)."""
        cond = {"op": op, "left": left}
        if right is not None or op in ("eq", "ne"):
            cond["right"] = right
        f = self.f
        with f.if_(cond, desc="Check " + what) as s:
            f.comment("As expected")
        with f.else_(s):
            shown = json.dumps(right, ensure_ascii=False) if right is not None else ""
            f.act("core/throw", desc="Stop the case: the check failed", code="UT.CHECK_FAILED",
                  message=_safe(f"{what}: expected {op} {shown}"[:300]) + (", got ${" + left[1:-1] + "}" if isinstance(left, str) and re.fullmatch(r"\$[A-Za-z_][A-Za-z0-9_]*\$", left) else ""))

    def check_eq(self, var: str, expected):
        self.check("eq", f"${var}$", expected, what=var)

    def condition_case(self, condition: str, title: str, why: str, args: dict, expected: bool):
        """A case for a toolkit condition: used in an If, and checked to come out true or false as expected."""
        self.var("ut_cond", "Boolean", False)
        with self.case(condition, title, why) as f:
            f.set("ut_cond", False)
            with f.if_({"condition": condition, "args": args}, desc="Use the condition in an If"):
                f.set("ut_cond", True, desc="The condition was true")
            self.check("eq", "$ut_cond$", expected, what="the condition")

    def expect_error(self, code: str, steps_fn):
        """The steps must fail with this error code (or one starting with it)."""
        f = self.f
        self.var("ut_got_error", "Boolean", False)
        f.set("ut_got_error", False)
        with f.try_(desc="These steps should fail with " + code) as t:
            steps_fn(f)
        with f.catch(t, codes=(code,)):
            f.set("ut_got_error", True, desc="The expected error came")
        self.check("eq", "$ut_got_error$", True, what="error " + code)

    # ---------- end ----------
    def finish(self):
        f = self.f
        with f.step(f"{self.n + 1}. Summary", why="How many cases passed; the run fails when any case failed."):
            f.log("Unit test results: ${ut_pass} passed, ${ut_fail} failed\n${ut_report}")
            with f.if_({"op": "gt", "left": "$ut_fail$", "right": 0}, desc="Did any case fail?"):
                f.act("core/throw", desc="Mark the run failed", code="UT.FAILED", message="${ut_fail} of the cases failed; see ut_report")
        return f

    def to_json(self):
        return self.f.to_json()


# ---------------------------------------------------------------------------------------------------------------------
# Command samples (platform/cli/src/test/resources/command-samples) turned into cases
# ---------------------------------------------------------------------------------------------------------------------

def _vars_in(obj, out: set):
    if isinstance(obj, dict):
        for k, v in obj.items():
            if k == "out" and isinstance(v, dict):
                out.update(str(x) for x in v.values())
            elif k == "variable" and isinstance(v, str):
                out.add(v)
            else:
                _vars_in(v, out)
    elif isinstance(obj, list):
        for x in obj:
            _vars_in(x, out)


SPECIAL = {"browser", "desktop", "mail", "ldap", "ssh", "ftp", "internet", "node"}


def add_sample(ua: UnitAgent, sample: dict) -> str | None:
    """Adds one sample case; returns a reason when it cannot be turned into a stand-alone case.

    The basic converter gen.py builds every agent with: placeholders ({tmp}, {web}, {mock}) and credentials are left
    as they are for the group's helper to adapt. Kept as it is so the agents already checked in stay the same; new
    groups use add_sample_full below, which turns a sample into a case that runs as CommandSamplesTest runs it."""
    req = sample.get("requires")
    if req in SPECIAL:
        return f"needs {req}"
    if sample.get("agents") or sample.get("subflows"):
        return "uses child agents or subflows"
    cmd = sample["command"]
    title = sample.get("name") or "case"
    names: set[str] = set()
    _vars_in(sample.get("steps"), names)
    names.update((sample.get("vars") or {}).keys())
    names.update((sample.get("expect") or {}).keys())
    types = sample.get("types") or {}
    for n in sorted(names):
        if n.startswith("ut_"):
            continue
        ua.var(n, types.get(n, "Any"))
    why = sample.get("why") or f"Shows {cmd} ({title}) and checks its result."
    with ua.case(cmd, title, why) as f:
        for path, text in (sample.get("files") or {}).items():
            f.act("ooa.file/write_text", desc="Prepare the test file " + path, path=path, text=text)
        for n, v in (sample.get("vars") or {}).items():
            f.set(n, v, desc="Test value for " + n)
        steps = json.loads(json.dumps(sample["steps"]))
        _renumber(f, steps)
        if sample.get("error"):
            code = sample["error"]
            ua.expect_error(code, lambda ff: ff._stack[-1].extend(steps))
        else:
            f._stack[-1].extend(steps)
            for n, v in (sample.get("expect") or {}).items():
                ua.check_eq(n, v)
            for path, want in (sample.get("expectFiles") or {}).items():
                ua.var("ut_exists", "Boolean", False)
                if want is False:
                    f.act("ooa.file/get_info", desc="Look for " + path, path=path, out={"exists": "ut_exists"}, cont=True)
                    ua.check("eq", "$ut_exists$", False, what=path + " absent")
                else:
                    ua.var("ut_text", "String", "")
                    f.act("ooa.file/read_text", desc="Read " + path, path=path, out={"text": "ut_text"})
                    if isinstance(want, str):
                        ua.check("eq", "$ut_text$", want, what=path)
    return None


def _renumber(f: Flow, steps):
    """Gives sample steps fresh ids unique in the agent."""
    for s in steps:
        if isinstance(s, dict):
            s["id"] = f._id()
            for k in ("children", "else", "finally", "default"):
                if isinstance(s.get(k), list):
                    _renumber(f, s[k])
            for k in ("elseIf", "catch", "cases"):
                for b in s.get(k) or []:
                    if isinstance(b, dict) and isinstance(b.get("children"), list):
                        _renumber(f, b["children"])


# ---------------------------------------------------------------------------------------------------------------------
# The full converter (A8, 16 Dec 2026; first written in helpers_core.py, now shared)
# ---------------------------------------------------------------------------------------------------------------------

# Addresses of the tests' own little web server ({web}) that the stand-in serves too (standin/plugins/*.py)
WEB_ON_STANDIN = {"{web}/rates.json": "${standin_url}/rates/usd.json"}


def vault_ref(ref: str) -> str:
    """A sample credential "locker/credential/attribute" as its entry in the unit-test locker of One CommandCenter."""
    locker, cred, attr = ref.split("/")
    return f"unit_tests/samples_{locker}_{cred}/{attr}"


def _state_lists(s):
    out = []
    for st in s.get("states") or []:
        if isinstance(st, dict):
            if isinstance(st.get("entry"), list):
                out.append(st["entry"])
            for t in st.get("transitions") or []:
                if isinstance(t, dict) and isinstance(t.get("steps"), list):
                    out.append(t["steps"])
    return out


def collect_vars(steps, names: set):
    """Every variable a sample's steps write: out maps, Set and Assign several, loop as/index, catch as/message_to,
    and the steps inside branches, catches, cases and state machines (as CommandSamplesTest declares them)."""
    for s in steps or []:
        if not isinstance(s, dict):
            continue
        for v in (s.get("out") or {}).values():
            names.add(str(v))
        a = s.get("args") or {}
        if s.get("action") == "core/set" and isinstance(a.get("variable"), str):
            names.add(a["variable"])
        if s.get("action") == "core/set_many":
            for r in a.get("assignments") or []:
                if isinstance(r, dict) and isinstance(r.get("variable"), str):
                    names.add(r["variable"])
        if s.get("action") == "core/loop":
            for k in ("as", "index"):
                if isinstance(a.get(k), str):
                    names.add(a[k])
        for k in ("children", "else", "finally", "default"):
            collect_vars(s.get(k), names)
        for k in ("elseIf", "catch", "cases", "handlers"):
            for b in s.get(k) or []:
                if isinstance(b, dict):
                    for kk in ("as", "message_to"):
                        if isinstance(b.get(kk), str):
                            names.add(b[kk])
                    collect_vars(b.get("children"), names)
        for lst in _state_lists(s):
            collect_vars(lst, names)


def renumber(f: Flow, steps):
    """Gives sample steps fresh ids unique in the agent (inside branches, catches, cases and state machines too)."""
    for s in steps:
        if isinstance(s, dict):
            s["id"] = f._id()
            for k in ("children", "else", "finally", "default"):
                if isinstance(s.get(k), list):
                    renumber(f, s[k])
            for k in ("elseIf", "catch", "cases", "handlers"):
                for b in s.get(k) or []:
                    if isinstance(b, dict) and isinstance(b.get("children"), list):
                        renumber(f, b["children"])
            for lst in _state_lists(s):
                renumber(f, lst)


def set_type(ua: UnitAgent, name, type_):
    for v in ua.f.variables:
        if v["name"] == name:
            v["type"] = type_
            return
    ua.var(name, type_)


def add_subflows(ua: UnitAgent, subflows):
    """Adds a sample's subflows to the agent (names must be unique in the agent)."""
    f = ua.f
    if not hasattr(f, "subflows"):
        f.subflows = []
        orig = f.to_dict

        def to_dict():
            d = orig()
            d["subflows"] = f.subflows
            return d
        f.to_dict = to_dict
    have = {s["name"] for s in f.subflows}
    for sub in subflows:
        if sub["name"] in have:
            raise ValueError("subflow name used twice: " + sub["name"])
        f.subflows.append(sub)


def rename_var(raw: str, old: str, new: str) -> str:
    """Renames a variable in a sample's JSON text: $old, ${old...} and the string "old" (variable fields, out maps,
    vars, types and expect keys)."""
    o = re.escape(old)
    raw = re.sub(r"\$" + o + r"(?![A-Za-z0-9_])", "$" + new, raw)
    raw = re.sub(r"\$\{" + o + r"(?=[}.\[])", "${" + new, raw)
    return re.sub(r'"' + o + r'"', '"' + new + '"', raw)


def check_value(ua: UnitAgent, name, want):
    """A check of a sample's expected value, with the {"$contains"} and {"$type"} matchers of CommandSamplesTest."""
    if isinstance(want, dict) and len(want) == 1 and "$contains" in want:
        ua.check("contains", f"${name}$", want["$contains"], what=name)
    elif isinstance(want, dict) and len(want) == 1 and "$type" in want:
        t = want["$type"]
        if t == "object":
            ua.check("startsWith", f"${name}$", "{", what=name + " is a Dictionary")
        elif t == "array":
            ua.check("startsWith", f"${name}$", "[", what=name + " is a List")
        elif t == "number":
            ua.check("matches", f"${name}$", r"^-?[0-9]", what=name + " is a number")
        elif t == "boolean":
            ua.check("in", f"${name}$", [True, False], what=name + " is true or false")
        else:
            ua.check("notEmpty", f"${name}$", what=name + " is text")
    elif isinstance(want, dict) and "$binary" in want:
        # a Binary or Image value (shown as Base64 in run results): its size and content are checked by other values
        ua.check("notEmpty", f"${name}$", what=name + " (Binary or Image) holds a value")
    elif want == "****":
        # a Credential result (masked in run results): it can only be checked to hold something
        ua.check("notEmpty", f"${name}$", what=name + " (a Credential) holds a value")
    else:
        ua.check_eq(name, want)


def _empty_case_folders(ua: UnitAgent, root: str):
    """Once per agent: its first step group empties the case folders an earlier run left."""
    if getattr(ua, "_tmp_cleared", False):
        return
    ua._tmp_cleared = True
    first = ua.f.steps[0]["children"]
    ua.f._stack.append(first)
    ua.f.act("ooa.file/delete", desc="Empty the case folders left by an earlier run", path=root, pattern="*",
             include_subfolders=True, cont=True)
    ua.f._stack.pop()


def add_sample_full(ua: UnitAgent, sample: dict, tmp_root: str = "ut_tmp", web=None, vault=vault_ref) -> str | None:
    """Adds one command sample (platform/cli/src/test/resources/command-samples) as a case, as CommandSamplesTest runs it:
      * {tmp} is a folder of its own for each case (<tmp_root>/c<N> in the run folder, emptied when the agent starts),
        and the case's files and expected files live there;
      * {web} addresses the stand-in also serves (web, default WEB_ON_STANDIN) are pointed at it; others are left out;
      * expected values {"$contains"} and {"$type"} are checked as such; file contents with Windows line ends as \n;
      * "credentials" become Credential variables set from the vault (vault(ref), default unit_tests/samples_...);
      * loop, catch and Assign-several variables, and the steps inside state machines, are declared and numbered;
      * "subflows" become subflows of the agent; a file expected to be absent is looked for with the Exists condition.
    Returns a reason when the sample cannot be a stand-alone case (child agents, error handler, mock or other servers)."""
    req = sample.get("requires")
    if req in SPECIAL:
        return f"needs {req}"
    if sample.get("agents"):
        return "uses child agents"
    if sample.get("onError") or sample.get("mock"):
        return "uses an error handler or a mock server"
    if sample.get("error") == "FLOW.INVALID":
        return "refused by the check before the run (FLOW.INVALID), so it cannot sit in an agent that runs"
    if not isinstance(sample.get("steps"), list):
        return "a whole agent of its own (\"flow\"), not steps"
    cmd = sample["command"]
    title = sample.get("name") or "case"
    n = ua.n + 1
    tmp = f"{tmp_root}/c{n}"
    raw = json.dumps(sample, ensure_ascii=False)
    # Credential variables and variables of a given type get names of their own (cred_<name>, <name>_c<N>), so they
    # never clash with a variable of the same name and another type in another case
    for nm in sample.get("credentials") or {}:
        raw = rename_var(raw, nm, "cred_" + nm)
    for nm in sample.get("types") or {}:
        raw = rename_var(raw, nm, f"{nm}_c{n}")
    have = {s["name"] for s in getattr(ua.f, "subflows", [])}
    for sub in sample.get("subflows") or []:
        if sub.get("name") in have:
            raw = raw.replace('"' + sub["name"] + '"', '"' + sub["name"] + f' c{n}"')
    for placeholder in ("{mock}", "{ldap}", "{smtp_port}", "{imap_port}", "{ssh_port}", "{ftp_port}"):
        if placeholder in raw:
            return "needs the tests' own " + placeholder.strip("{}") + " server"
    uses_tmp = "{tmp}" in raw
    raw = raw.replace("{tmp}", tmp)
    if "{web}" in raw:
        for k, v in (WEB_ON_STANDIN if web is None else web).items():
            raw = raw.replace(k, v)
        if "{web}" in raw:
            return "reads a file from the tests' web server"
    sample = json.loads(raw)
    if uses_tmp:
        _empty_case_folders(ua, tmp_root)
    base = tmp + "/" if uses_tmp else ""
    names: set[str] = set(sample.get("vars") or {})
    collect_vars(sample.get("steps"), names)
    for sub in sample.get("subflows") or []:
        collect_vars(sub.get("steps"), names)
    names.update((sample.get("expect") or {}).keys())
    types = sample.get("types") or {}
    creds = sample.get("credentials") or {}
    for nm in sorted(names - set(creds)):
        if not nm.startswith("ut_"):
            ua.var(nm, types.get(nm, "Any"))
    for nm in creds:
        set_type(ua, nm, "Credential")
    why = sample.get("why") or f"Shows {cmd} ({title}) and checks its result."
    with ua.case(cmd, title, why) as f:
        for nm, ref in creds.items():
            f.set(nm, {"$credential": vault(ref)}, desc="Test passphrase from the vault for " + nm)
        for path, text in (sample.get("files") or {}).items():
            f.act("ooa.file/write_text", desc="Prepare the test file " + path, path=base + path, text=text)
        for nm, v in (sample.get("vars") or {}).items():
            f.set(nm, v, desc="Test value for " + nm)
        steps = sample["steps"]
        renumber(f, steps)
        if sample.get("subflows"):
            for sub in sample["subflows"]:
                renumber(f, sub["steps"])
            add_subflows(ua, sample["subflows"])
        if sample.get("error"):
            ua.expect_error(sample["error"], lambda ff: ff._stack[-1].extend(steps))
        else:
            f._stack[-1].extend(steps)
            for nm, v in (sample.get("expect") or {}).items():
                check_value(ua, nm, v)
        for path, want in (sample.get("expectFiles") or {}).items():
            p = base + path
            if isinstance(want, bool):
                ua.var("ut_exists", "Boolean", False)
                f.set("ut_exists", False)
                with f.if_({"condition": "ooa.file/exists", "args": {"path": p}}, desc="Look for " + path):
                    f.set("ut_exists", True)
                ua.check("eq", "$ut_exists$", want, what=path + (" exists" if want else " absent"))
            else:
                ua.var("ut_text", "String", "")
                f.act("ooa.file/read_text", desc="Read " + path, path=p, out={"text": "ut_text"})
                f.expr("ut_text", "replace($ut_text, '\\r\\n', '\\n')", desc="Windows line ends as \\n")
                ua.check("eq", "$ut_text$", str(want), what=path)
    return None
