# A Python session for OOA (Scripts > Open Python session): one Python process kept for the steps of a run.
# Requests arrive one JSON object per line on standard input; each answer is one line on standard output that starts
# with the result marker. What the step's code prints is captured and sent back inside the answer, so the protocol
# lines stay clean. Variables defined by one step stay for the next (they live in one shared namespace).
import builtins, contextlib, io, json, os, sys, traceback

MARK = "__OOA_RESULT__"
_out = sys.stdout
_inp = sys.stdin
sys.stdin = io.StringIO("")  # code that asks for input gets end of file instead of reading the protocol
G = {"__name__": "__main__", "__builtins__": builtins}


def _send(o):
    try:
        text = json.dumps(o, default=str, allow_nan=False)
    except (TypeError, ValueError):
        o["result"] = str(o.get("result"))
        text = json.dumps(o, default=str)
    _out.write(MARK + text + "\n")
    _out.flush()


def _find(name):
    parts = name.split(".")
    if parts[0] in G:
        target = G[parts[0]]
    elif hasattr(builtins, parts[0]):
        target = getattr(builtins, parts[0])
    else:
        raise NameError("name '" + parts[0] + "' is not defined in this session")
    for p in parts[1:]:
        target = getattr(target, p)
    return target


def _run(code, name):
    """Runs the code in the session; a single expression gives its value."""
    try:
        compiled = compile(code, name, "eval")
    except SyntaxError:
        exec(compile(code, name, "exec"), G)
        return None
    return eval(compiled, G)


_send({"ok": True, "result": sys.version.split()[0], "output": "", "error_output": ""})
while True:
    line = _inp.readline()
    if not line:
        break
    line = line.strip()
    if not line:
        continue
    try:
        req = json.loads(line)
    except ValueError as e:
        _send({"ok": False, "type": "ProtocolError", "message": str(e), "trace": "", "output": "", "error_output": ""})
        continue
    op = req.get("op")
    if op == "quit":
        _send({"ok": True, "result": None, "output": "", "error_output": ""})
        break
    out, err = io.StringIO(), io.StringIO()
    try:
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            for k, v in (req.get("variables") or {}).items():
                G[k] = v
            if "argv" in req:
                sys.argv = ["session"] + [str(a) for a in (req.get("argv") or [])]
            sys.stdin = io.StringIO(req.get("stdin") or "")
            result = None
            if op == "exec":
                result = _run(req.get("code") or "", req.get("name") or "<step>")
            elif op == "load":
                path = os.path.abspath(req["path"])
                folder = os.path.dirname(path)
                if folder not in sys.path:
                    sys.path.insert(0, folder)
                with open(path, encoding="utf-8-sig") as f:
                    source = f.read()
                G["__file__"] = path
                exec(compile(source, path, "exec"), G)
            elif op == "call":
                fn = _find(req["name"])
                if not callable(fn):
                    raise TypeError(req["name"] + " is not a function")
                result = fn(*(req.get("args") or []), **(req.get("kwargs") or {}))
            elif op != "ping":
                raise ValueError("unknown request " + str(op))
            rv = req.get("return_variable")
            if rv:
                result = _find(rv)
        _send({"ok": True, "result": result, "output": out.getvalue(), "error_output": err.getvalue()})
    except SystemExit as e:
        ok = e.code in (None, 0)
        _send({"ok": ok, "result": None, "type": "SystemExit", "message": "exit(" + str(e.code) + ")", "trace": "",
               "output": out.getvalue(), "error_output": err.getvalue()})
    except BaseException as e:
        _send({"ok": False, "type": type(e).__name__, "message": str(e), "trace": traceback.format_exc()[-2000:],
               "output": out.getvalue(), "error_output": err.getvalue()})
