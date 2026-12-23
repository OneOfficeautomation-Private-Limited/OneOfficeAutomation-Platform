"""Small DocFlow API client for the DA test run; reads the token from config/local.env without printing it."""
import json, os, urllib.request, uuid, mimetypes
ENV = r"C:\OOA\oneoffice-docauto\config\local.env"
BASE = os.environ.get("DA_URL", "http://127.0.0.1:8085") + "/api/docs/v1"        # DA_URL and DA_TOKEN_FILE: another DocFlow, such as a test one
TOKEN = (open(os.environ["DA_TOKEN_FILE"]).read().strip() if os.environ.get("DA_TOKEN_FILE") else
         next(l.split("=", 1)[1].strip() for l in open(ENV, encoding="utf-8") if l.startswith("DOCAUTO_API_TOKEN=")))

def call(method, path, body=None, files=None, fields=None, raw=False, timeout=300):
    url = BASE + path
    headers = {"Authorization": "Bearer " + TOKEN}
    data = None
    if files is not None or fields is not None:
        b = uuid.uuid4().hex
        parts = []
        for k, v in (fields or {}).items():
            parts.append(f'--{b}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode())
        for k, path_ in (files or []):
            name = os.path.basename(path_)
            ct = mimetypes.guess_type(name)[0] or "application/octet-stream"
            parts.append(f'--{b}\r\nContent-Disposition: form-data; name="{k}"; filename="{name}"\r\nContent-Type: {ct}\r\n\r\n'.encode()
                         + open(path_, "rb").read() + b"\r\n")
        parts.append(f"--{b}--\r\n".encode())
        data = b"".join(parts)
        headers["Content-Type"] = "multipart/form-data; boundary=" + b
    elif body is not None:
        data = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            out = r.read()
            return (r.status, out if raw else (json.loads(out) if out else None))
    except urllib.error.HTTPError as e:
        txt = e.read().decode(errors="replace")
        try: return (e.code, json.loads(txt))
        except Exception: return (e.code, txt)
