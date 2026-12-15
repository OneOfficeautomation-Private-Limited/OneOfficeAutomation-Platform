"""A stand-in for OneChat's model server, for the cloud scripts' test only (ci/scenario-onechat.sh).

It takes the same command line as OneChat's assistant/app.py and answers the routes onechat.sh and Studio's assistant
use: /health, /ready, /v1/models and /v1/chat/completions (bearer token from OOA_ASSISTANT_TOKEN). With
STANDIN_BROKEN in its folder it never becomes ready, to test that a bad pack is undone.
"""
import argparse, json, os, sys, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ap = argparse.ArgumentParser()
ap.add_argument("--host", default="127.0.0.1")
ap.add_argument("--port", type=int, default=8765)
ap.add_argument("--data-dir", default="data")
args, _ = ap.parse_known_args()
token = os.environ.get("OOA_ASSISTANT_TOKEN") or ""
broken = (Path(__file__).resolve().parent / "STANDIN_BROKEN").exists()
version = (Path(__file__).resolve().parents[2] / "VERSION").read_text().strip()
data = Path(args.data_dir)
data.mkdir(parents=True, exist_ok=True)


class H(BaseHTTPRequestHandler):
    def _send(self, code, body):
        b = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def _authorised(self):
        if self.headers.get("Authorization") == f"Bearer {token}":
            return True
        self._send(401, {"error": {"message": "token required"}})
        return False

    def do_GET(self):
        if self.path == "/health":
            self._send(200, {"ok": True})
        elif self.path == "/ready":
            self._send(503 if broken else 200, {"ready": not broken, "version": version})
        elif self.path == "/v1/models":
            if self._authorised():
                self._send(200, {"data": [{"id": "ooa-flow-assistant"}], "version": version})
        else:
            self._send(404, {})

    def do_POST(self):
        if self.path == "/v1/chat/completions" and self._authorised():
            n = int(self.headers.get("Content-Length") or 0)
            req = json.loads(self.rfile.read(n) or b"{}")
            with open(data / "feedback.jsonl", "a", encoding="utf-8") as f:
                f.write(json.dumps({"at": time.time(), "model": req.get("model")}) + "\n")
            flow = {"variables": [], "steps": [{"action": "core/comment", "args": {"text": "stand-in"}}], "notes": ""}
            self._send(200, {"model": req.get("model"), "choices": [{"index": 0, "message": {"role": "assistant", "content": json.dumps(flow)}, "finish_reason": "stop"}]})
        elif self.path != "/v1/chat/completions":
            self._send(404, {})

    def log_message(self, *a):
        pass


print(f"stand-in {version} on {args.host}:{args.port}", flush=True)
ThreadingHTTPServer((args.host, args.port), H).serve_forever()
