"""Two made-up outside agents (Agent2Agent protocol), for the "UT Agent to agent" agent.

    /a2a/quotes          version 1.0 (SendMessage, GetTask); wants "Authorization: Bearer <anything>"
    /a2a-earlier/quotes  the earlier 0.3 form (message/send, tasks/get)
    /.well-known/agent-card.json   the card

A task is "working" for one second. "Quote 20 chairs" completes with a price of 75 each; a quote without a number asks
back; a text with "fail" fails.
"""
import re
import time
import uuid

TASKS, SEEN = {}, {}


def card(h, m, path, q):
    base = "http://" + h.headers.get("Host", "127.0.0.1")
    return h.send(200, {"name": "UT quotes agent", "description": "Gives made-up quotes.", "version": "2.1",
                        "supportedInterfaces": [{"url": base + "/a2a/quotes", "protocolBinding": "JSONRPC", "protocolVersion": "1.0"}],
                        "skills": [{"id": "quote", "name": "Quote", "description": "A price for a number of items.", "tags": ["sales"]}]})


def _task(t, old):
    done = time.time() >= t["ready"]
    state = t["state"] if done else "working"
    part = (lambda p: dict(p, kind="data" if "data" in p else "text")) if old else (lambda p: p)
    name = state.replace("_", "-") if old else "TASK_STATE_" + state.upper()
    out = {"id": t["id"], "contextId": t["context"], "status": {"state": name}}
    if old:
        out["kind"] = "task"
    if done and state != "completed":
        out["status"]["message"] = {"messageId": "m", "role": "agent" if old else "ROLE_AGENT", "parts": [part({"text": t["text"]})]}
    if done and state == "completed":
        out["artifacts"] = [{"artifactId": "a", "parts": [part({"text": t["text"]})] + ([part({"data": t["data"]})] if t["data"] else [])}]
    return out


def rpc(old):
    def handle(h, m, path, q):
        b = h.body()
        if not old and not (h.headers.get("Authorization") or "").startswith("Bearer "):
            return h.send(401, {"error": "token needed"})
        err = lambda c, s: h.send(200, {"jsonrpc": "2.0", "id": b.get("id"), "error": {"code": c, "message": s}})
        method, p = b.get("method"), b.get("params") or {}
        if method == ("tasks/get" if old else "GetTask"):
            t = TASKS.get(p.get("id"))
            return h.send(200, {"jsonrpc": "2.0", "id": b.get("id"), "result": _task(t, old)}) if t else err(-32001, "Task not found")
        if method != ("message/send" if old else "SendMessage"):
            return err(-32601, "Method not found")
        msg = p.get("message") or {}
        text = " ".join(x.get("text", "") for x in msg.get("parts") or [])
        ctx = msg.get("contextId") or uuid.uuid4().hex
        SEEN[ctx] = SEEN.get(ctx, 0) + 1
        n = re.search(r"(\d+)\s+(\w+)", text)
        state, answer, data = "completed", "", None
        if "fail" in text.lower():
            state, answer = "failed", "This request cannot be done"
        elif n:
            answer, data = f"{n.group(0)}: {int(n.group(1)) * 75}", {"total": int(n.group(1)) * 75, "currency": "EUR"}
        elif SEEN[ctx] > 1:
            answer = f"The same quote again (message {SEEN[ctx]})"
        else:
            state, answer = "input_required", "How many?"
        t = {"id": msg.get("taskId") or uuid.uuid4().hex, "context": ctx, "ready": time.time() + 1, "state": state, "text": answer, "data": data}
        TASKS[t["id"]] = t
        r = _task(t, old)
        return h.send(200, {"jsonrpc": "2.0", "id": b.get("id"), "result": r if old else {"task": r}})
    return handle


ROUTES = [("/.well-known/agent-card.json", card, None), ("/a2a/quotes", rpc(False), None), ("/a2a-earlier/quotes", rpc(True), None)]
