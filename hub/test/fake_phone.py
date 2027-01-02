"""A stand-in for the recording app's server (docs/phone-transfer.md), for tests.

It keeps recordings as folders under a directory and implements the phone's
side of the protocol the way the app does: pairing by scanned code, signed
requests, files with Range, checksums, "received" marks.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, unquote, urlsplit

from slam_dunk_hub.phones import PROTOCOL, decode_key, proof, sign


class FakePhone:
    def __init__(
        self, root: Path, phone_id: str = "fakephone0001", name: str = "Fake Phone",
        host: str = "127.0.0.1", port: int = 0,
    ) -> None:
        self.root = root
        root.mkdir(parents=True, exist_ok=True)
        self.id, self.name = phone_id, name
        # hub id -> {"name", "key"}: what scanning the hub's code stores.
        self.hubs: dict[str, dict[str, Any]] = {}
        # hub id -> the same, for laptops removed in the app.
        self.removed: dict[str, dict[str, Any]] = {}
        # Wakes laptops waiting at /v1/wait.
        self._changes = threading.Condition()
        self._version = 0
        self.received: dict[str, set[str]] = {}
        self.created: dict[str, float] = {}
        self.requests: list[str] = []
        # Changes answers after they are signed, as a machine in between could.
        self.tamper: Any = None
        self._nonces: dict[str, float] = {}
        # Answer "busy" (503) to everything about recordings, as while recording.
        self.recording = False
        # The user is calibrating the camera.
        self.calibrating = False
        # The board's size as the laptop last sent it; None for an app that can't take it.
        self.takes_board = True
        self.board: dict[str, Any] | None = None
        # Cut each file download off after this many bytes (to test resuming).
        self.cut_after: int | None = None
        self.server = ThreadingHTTPServer((host, port), self._handler())
        self.server.daemon_threads = True
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self) -> None:
        self.server.shutdown()
        self.server.server_close()

    def scan(self, code: str) -> None:
        """What the app does with a scanned pairing code."""
        q = parse_qs(urlsplit(code).fragment)
        assert code.startswith("https://slam-dunk-app.github.io/pair#") and q["v"] == [str(PROTOCOL)]
        self.hubs[q["hub"][0]] = {"name": q["name"][0], "key": q["key"][0]}
        self.removed.pop(q["hub"][0], None)

    def remove(self, hub: str) -> None:
        """Remove a laptop in the app: its key is kept to tell it so."""
        self.removed[hub] = self.hubs.pop(hub)
        self.changed()

    def changed(self) -> None:
        with self._changes:
            self._version += 1
            self._changes.notify_all()

    def add_recording(self, rec_id: str, files: dict[str, bytes], created: float | None = None) -> None:
        for path, data in files.items():
            p = self.root / rec_id / path
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_bytes(data)
        self.created[rec_id] = created if created is not None else time.time()

    # -- the server -------------------------------------------------------------

    def _handler(self) -> type[BaseHTTPRequestHandler]:
        phone = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args: Any) -> None:
                pass

            def do_GET(self) -> None:  # noqa: N802
                self._route("GET")

            def do_POST(self) -> None:  # noqa: N802
                self._route("POST")

            def do_DELETE(self) -> None:  # noqa: N802
                self._route("DELETE")

            def _json(self, data: Any, status: int = 200, key: bytes | None = None) -> None:
                body = json.dumps(data).encode()
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                if key is not None:
                    self.send_header("X-SlamDunk-Proof", proof(key, self.headers["X-SlamDunk-Nonce"], status, body))
                if phone.tamper:
                    body = phone.tamper(body)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def _auth(self, method: str) -> tuple[str, bytes] | None:
                h = self.headers
                hub = h.get("X-SlamDunk-Hub") or ""
                entry = phone.hubs.get(hub)
                ts, nonce, mac = h.get("X-SlamDunk-Time") or "0", h.get("X-SlamDunk-Nonce") or "", h.get("X-SlamDunk-Auth") or ""
                removed = phone.removed.get(hub)
                if entry is None and removed is None:
                    self._json({"error": "This laptop isn't paired with the phone."}, 401)
                    return None
                key = decode_key((entry or removed)["key"])
                length = int(h.get("Content-Length") or 0)
                body = self.body = self.rfile.read(length) if length else b""
                if not hmac.compare_digest(mac, sign(key, method, self.path, hub, ts, nonce, body)):
                    self._json({"error": "Wrong key."}, 401)
                    return None
                now = time.time()
                if abs(now - int(ts)) > 300:
                    self._json({"error": "The phone's and the laptop's clocks differ."}, 401)
                    return None
                if nonce in phone._nonces:
                    self._json({"error": "Replayed request."}, 401)
                    return None
                phone._nonces[nonce] = now
                if entry is None:
                    self._json({"error": "This phone removed the laptop."}, 410, key)
                    return None
                return hub, key

            def _route(self, method: str) -> None:
                path = unquote(urlsplit(self.path).path)
                phone.requests.append(f"{method} {path} {self.headers.get('Range') or ''}".strip())
                if path == "/v1/hello" and method == "GET":
                    return self._json({"app": "SLAM Dunk", "protocol": PROTOCOL,
                                       "phone": {"id": phone.id, "name": phone.name}})
                auth = self._auth(method)
                if auth is None:
                    return
                hub, key = auth
                if path == "/v1/wait" and method == "GET":
                    seconds = min(float(parse_qs(urlsplit(self.path).query).get("s", ["0"])[0]), 5.0)
                    with phone._changes:
                        since = phone._version
                        phone._changes.wait_for(lambda: phone._version != since, timeout=seconds)
                        changed = phone._version != since
                    if hub not in phone.hubs:
                        return self._json({"error": "This phone removed the laptop."}, 410, key)
                    return self._json({"changed": changed}, key=key)
                if path == "/v1/connect" and method == "POST":
                    answer = {"phone": {"id": phone.id, "name": phone.name}, "calibrating": phone.calibrating}
                    if phone.takes_board:
                        phone.board = json.loads(self.body or b"{}").get("board")
                        answer["takes_board"] = phone.calibrating and phone.board is not None
                    return self._json(answer, key=key)
                if path == "/v1/pairing" and method == "DELETE":
                    phone.hubs.pop(hub, None)
                    return self._json({}, key=key)
                if phone.recording and path.startswith("/v1/recordings"):
                    return self._json({"error": "The phone is recording."}, 503, key)
                if path == "/v1/recordings" and method == "GET":
                    recs = [
                        {"id": d.name, "name": d.name,
                         # Added by hand: when it appeared in the folder.
                         "created": phone.created.get(d.name, d.lstat().st_mtime),
                         "size": sum(f.stat().st_size for f in d.rglob("*") if f.is_file()),
                         "received": d.name in phone.received.get(hub, set())}
                        for d in sorted(phone.root.iterdir()) if d.is_dir()
                    ]
                    return self._json({"recordings": recs}, key=key)
                m = re.match(r"^/v1/recordings/([^/]+)/(files|sha256|received)(?:/(.+))?$", path)
                if not m or not (phone.root / m.group(1)).is_dir():
                    return self._json({"error": "Not found."}, 404, key)
                rec = phone.root / m.group(1)
                kind, rel = m.group(2), m.group(3)
                if kind == "received" and method == "POST":
                    phone.received.setdefault(hub, set()).add(rec.name)
                    return self._json({}, key=key)
                if kind == "files" and rel is None:
                    files = [{"path": str(f.relative_to(rec)), "size": f.stat().st_size}
                             for f in sorted(rec.rglob("*")) if f.is_file()]
                    return self._json({"files": files}, key=key)
                f = (rec / rel).resolve() if rel else rec
                if not f.is_file() or rec.resolve() not in f.parents:
                    return self._json({"error": "Not found."}, 404, key)
                if kind == "sha256":
                    h = hashlib.sha256()
                    with open(f, "rb") as fh:
                        while chunk := fh.read(1 << 20):
                            h.update(chunk)
                    return self._json({"sha256": h.hexdigest()}, key=key)
                size = f.stat().st_size
                start = 0
                if r := re.match(r"^bytes=(\d+)-$", self.headers.get("Range") or ""):
                    start = int(r.group(1))
                    if start >= size:
                        return self._json({"error": "Range not satisfiable."}, 416, key)
                self.send_response(206 if start else 200)
                self.send_header("Content-Length", str(size - start))
                if start:
                    self.send_header("Content-Range", f"bytes {start}-{size - 1}/{size}")
                self.send_header("X-SlamDunk-Proof", proof(key, self.headers["X-SlamDunk-Nonce"], 206 if start else 200, None))
                self.end_headers()
                left = size - start if phone.cut_after is None else min(phone.cut_after, size - start)
                with open(f, "rb") as fh:
                    fh.seek(start)
                    while left > 0 and (chunk := fh.read(min(1 << 20, left))):
                        self.wfile.write(chunk)
                        left -= len(chunk)
                if phone.cut_after is not None:
                    self.close_connection = True

        return Handler


if __name__ == "__main__":
    # A fake phone for trying the hub by hand: serves the recordings (folders)
    # in a directory on port 47800 and pairs with the code given.
    import sys

    fake = FakePhone(Path(sys.argv[1]), host="0.0.0.0", port=47800)
    if len(sys.argv) > 2:
        fake.scan(sys.argv[2])
    print(f"Fake phone on port {fake.port}, serving {sys.argv[1]}", flush=True)
    threading.Event().wait()
