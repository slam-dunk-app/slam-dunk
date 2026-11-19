"""The hub's web server: the web app and a small JSON API over the library.

    GET    /api/runs                    all runs, newest first
    POST   /api/runs                    {"name": ...} -> a new run, ready for upload
    PUT    /api/runs/<id>/files/<path>  one file of the recording (or a .zip of it)
    POST   /api/runs/<id>/start         the upload is complete: check it and queue it
    DELETE /api/runs/<id>               delete the run (stops it if it's processing)
    GET    /api/runs/<id>/viewer.mcap   the file the viewer opens (supports Range)
    GET    /api/runs/<id>/log           the backend's log

Everything else is the web app (hub/app, built). Standard library only.
"""

from __future__ import annotations

import json
import mimetypes
import re
from dataclasses import asdict
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import unquote, urlsplit

from vamr_hub.library import Library

CHUNK = 1 << 20


class Handler(BaseHTTPRequestHandler):
    library: Library
    app_dir: Path
    server_version = "vamr-hub"

    # -- routing ----------------------------------------------------------------

    def do_GET(self) -> None:  # noqa: N802 - http.server's naming
        self._route("GET")

    def do_HEAD(self) -> None:  # noqa: N802
        self._route("HEAD")

    def do_POST(self) -> None:  # noqa: N802
        self._route("POST")

    def do_PUT(self) -> None:  # noqa: N802
        self._route("PUT")

    def do_DELETE(self) -> None:  # noqa: N802
        self._route("DELETE")

    def _route(self, method: str) -> None:
        path = unquote(urlsplit(self.path).path)
        try:
            if path == "/api/runs" and method == "GET":
                return self._json([asdict(r) for r in self.library.list()])
            if path == "/api/runs" and method == "POST":
                body = self._read_json()
                return self._json(asdict(self.library.create(str(body.get("name", "")))), HTTPStatus.CREATED)
            m = re.match(r"^/api/runs/([^/]+)(?:/(.*))?$", path)
            if m:
                return self._run_route(method, m.group(1), m.group(2) or "")
            if path.startswith("/api/"):
                return self._error(HTTPStatus.NOT_FOUND, "No such API.")
            if method in ("GET", "HEAD"):
                return self._static(path)
            self._error(HTTPStatus.METHOD_NOT_ALLOWED, "Not allowed.")
        except KeyError:
            self._error(HTTPStatus.NOT_FOUND, "No such run.")
        except PermissionError as exc:
            self._error(HTTPStatus.CONFLICT, str(exc))
        except ValueError as exc:
            self._error(HTTPStatus.BAD_REQUEST, str(exc))
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _run_route(self, method: str, run_id: str, rest: str) -> None:
        lib = self.library
        if rest == "" and method == "GET":
            return self._json(asdict(lib.get(run_id)))
        if rest == "" and method == "DELETE":
            lib.delete(run_id)
            return self._json({"deleted": run_id})
        if rest.startswith("files/") and method == "PUT":
            return self._receive(lib.upload_path(run_id, rest[len("files/"):]))
        if rest == "start" and method == "POST":
            return self._json(asdict(lib.start(run_id)))
        if rest == "viewer.mcap" and method in ("GET", "HEAD"):
            return self._file(lib.viewer_file(run_id), "application/octet-stream")
        if rest == "log" and method in ("GET", "HEAD"):
            log = lib.dir(run_id) / "log.txt"
            if not log.is_file():
                raise KeyError(run_id)
            return self._file(log, "text/plain; charset=utf-8")
        self._error(HTTPStatus.NOT_FOUND, "No such API.")

    # -- requests ---------------------------------------------------------------

    def _read_json(self) -> dict[str, Any]:
        length = int(self.headers.get("Content-Length") or 0)
        if length > 1 << 16:
            raise ValueError("Request too large.")
        try:
            body = json.loads(self.rfile.read(length) or b"{}")
        except ValueError:
            raise ValueError("The request isn't valid JSON.") from None
        if not isinstance(body, dict):
            raise ValueError("The request isn't a JSON object.")
        return body

    def _receive(self, dest: Path) -> None:
        """Stream the request body to a file."""
        length = self.headers.get("Content-Length")
        if length is None:
            raise ValueError("Uploads need a Content-Length.")
        remaining = int(length)
        tmp = dest.with_name(dest.name + ".part")
        with open(tmp, "wb") as f:
            while remaining > 0:
                chunk = self.rfile.read(min(CHUNK, remaining))
                if not chunk:
                    tmp.unlink(missing_ok=True)
                    raise ValueError("The upload was cut off.")
                f.write(chunk)
                remaining -= len(chunk)
        tmp.replace(dest)
        self._json({"received": int(length)}, HTTPStatus.CREATED)

    # -- responses --------------------------------------------------------------

    def _json(self, data: Any, status: HTTPStatus = HTTPStatus.OK) -> None:
        body = json.dumps(data).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def _error(self, status: HTTPStatus, message: str) -> None:
        # Drop an unread body, so the connection stays usable.
        if self.command in ("PUT", "POST"):
            self.close_connection = True
        self._json({"error": message}, status)

    def _static(self, path: str) -> None:
        rel = Path(*[p for p in path.split("/") if p not in ("", ".", "..")])
        target = (self.app_dir / rel).resolve()
        if not str(target).startswith(str(self.app_dir.resolve())) or not target.is_file():
            target = self.app_dir / "index.html"  # the app routes the rest itself
        if not target.is_file():
            return self._error(HTTPStatus.NOT_FOUND, "The web app isn't built.")
        ctype = mimetypes.guess_type(target.name)[0] or "application/octet-stream"
        # Built assets have content hashes in their names; index.html doesn't.
        cache = "public, max-age=31536000, immutable" if "/assets/" in path else "no-cache"
        self._file(target, ctype, cache)

    def _file(self, path: Path, ctype: str, cache: str = "no-cache") -> None:
        size = path.stat().st_size
        start, end = 0, size - 1
        status = HTTPStatus.OK
        m = re.match(r"^bytes=(\d*)-(\d*)$", self.headers.get("Range") or "")
        if m and (m.group(1) or m.group(2)):
            if m.group(1):
                start = int(m.group(1))
                end = min(int(m.group(2)), size - 1) if m.group(2) else size - 1
            else:
                start = max(0, size - int(m.group(2)))
            if start > end or start >= size:
                self.send_response(HTTPStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                self.send_header("Content-Range", f"bytes */{size}")
                self.end_headers()
                return
            status = HTTPStatus.PARTIAL_CONTENT
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(end - start + 1))
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Cache-Control", cache)
        if status == HTTPStatus.PARTIAL_CONTENT:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        if self.command == "HEAD":
            return
        with open(path, "rb") as f:
            f.seek(start)
            remaining = end - start + 1
            while remaining > 0:
                chunk = f.read(min(CHUNK, remaining))
                if not chunk:
                    break
                self.wfile.write(chunk)
                remaining -= len(chunk)

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
        pass  # the API is polled every second; don't flood the terminal


def serve(library: Library, app_dir: Path, host: str, port: int) -> ThreadingHTTPServer:
    handler = type("BoundHandler", (Handler,), {"library": library, "app_dir": app_dir})
    server = ThreadingHTTPServer((host, port), handler)
    server.daemon_threads = True
    return server

