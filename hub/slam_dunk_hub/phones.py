"""Paired phones: finding them, and fetching their recordings.

The laptop joins the phone's hotspot, so the phone is this laptop's gateway.
The hub connects to the recording app there (see docs/phone-transfer.md for
the protocol). Connecting out, rather than having the phone connect in, means
the laptop's firewall never gets in the way.

Pairing: the hub shows a QR code with its id, its name and a fresh key. The
phone scans it and keeps the key. The first request the hub signs with that
key pairs the two; from then on each phone has its own key, and the hub shows
a new code for the next phone.

hub.json in the library holds the hub's id, the key on show and the paired
phones with their keys, so it is only readable by its owner.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import http.client
import json
import os
import secrets
import socket
import threading
import time
import traceback
from dataclasses import asdict, dataclass, field
from pathlib import Path
from typing import Any, Callable
from urllib.parse import quote, urlencode

from slam_dunk_hub import screens
from slam_dunk_hub.library import Library

PORT = 47800
PROTOCOL = 2
# The phone's answer when it removed this laptop: signed with the old key.
UNPAIRED = 410
# The pairing code is a link: the camera app opens it in SLAM Dunk where it's installed, and in
# the browser at the app's download page where not. The fields are after the "#", so they never
# leave the phone (docs/phone-transfer.md).
PAIRING_LINK = "https://slam-dunk-app.github.io/pair#"
# How often the hub looks for the phone, and how long it waits for an answer.
POLL_S = 2.0
TIMEOUT_S = 2.0
# How often it asks during a transfer whether the phone is being calibrated.
HEAR_S = 1.0
# The page says twice a second how large the board is; older than this, it's closed.
BOARD_STALE_S = 5.0
# hub.sh writes the laptop's network every 2 s; older than this, it has stopped.
NETWORK_STALE_S = 10.0
CHUNK = 1 << 20
SHA256_TIMEOUT_S = 300.0


def body_hash(body: bytes) -> str:
    return hashlib.sha256(body).hexdigest()


def sign(key: bytes, method: str, target: str, hub: str, ts: str, nonce: str, body: bytes = b"") -> str:
    """The request's signature (X-SlamDunk-Auth), see docs/phone-transfer.md."""
    msg = "\n".join([method, target, hub, ts, nonce, body_hash(body)]).encode("utf-8")
    return hmac.new(key, msg, hashlib.sha256).hexdigest()


def proof(key: bytes, nonce: str, status: int, body: bytes | None) -> str:
    """The phone's answer (X-SlamDunk-Proof): it knows the key, and the answer is
    what it sent. A file (body None) is covered by its signed SHA-256 instead."""
    digest = "file" if body is None else body_hash(body)
    msg = "\n".join(["phone", nonce, str(status), digest]).encode("utf-8")
    return hmac.new(key, msg, hashlib.sha256).hexdigest()


def encode_key(key: bytes) -> str:
    return base64.urlsafe_b64encode(key).decode("ascii").rstrip("=")


def decode_key(text: str) -> bytes:
    return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


class PhoneError(Exception):
    """The phone answered, but not as hoped. status is the HTTP status."""

    def __init__(self, status: int, message: str) -> None:
        super().__init__(message)
        self.status = status


@dataclass
class Phone:
    id: str
    name: str
    key: str
    paired: float
    last_seen: float | None = None
    # The phone's recordings the hub has fetched or started fetching: never
    # fetched again, even if deleted here. Those from before pairing are only fetched when asked
    # (Phones.fetch).
    fetched: list[str] = field(default_factory=list)


@dataclass
class Identity:
    id: str
    name: str
    # The key the QR code shows; the next phone that uses it is paired.
    pending_key: str
    phones: list[Phone] = field(default_factory=list)


class Client:
    """One phone at one address, using one key."""

    def __init__(self, host: str, port: int = PORT, hub_id: str = "", key: bytes = b"") -> None:
        self.host, self.port, self.hub_id, self.key = host, port, hub_id, key

    def _request(
        self, method: str, target: str, *, auth: bool = True, headers: dict[str, str] | None = None,
        body: bytes | None = None, timeout: float = TIMEOUT_S, stream: bool = False,
    ) -> tuple[http.client.HTTPResponse, bytes | None]:
        """Send a request. Returns the response and, unless stream, its whole body,
        checked against the phone's proof."""
        conn = http.client.HTTPConnection(self.host, self.port, timeout=timeout)
        h = dict(headers or {})
        nonce = secrets.token_hex(16)
        if auth:
            ts = str(int(time.time()))
            h.update({
                "X-SlamDunk-Hub": self.hub_id, "X-SlamDunk-Time": ts, "X-SlamDunk-Nonce": nonce,
                "X-SlamDunk-Auth": sign(self.key, method, target, self.hub_id, ts, nonce, body or b""),
            })
        if body is not None:
            h["Content-Type"] = "application/json"
        conn.request(method, target, body=body, headers=h)
        res = conn.getresponse()
        data = None if stream and res.status < 300 else res.read()
        if res.status >= 400:
            conn.close()
            try:
                message = json.loads(data or b"").get("error") or ""
            except ValueError:
                message = ""
            # "Removed": only believed if signed with the key, or anybody could unpair us.
            if res.status == UNPAIRED and not (auth and self._proven(res, nonce, data)):
                raise PhoneError(401, "The phone couldn't prove it is the paired phone.")
            raise PhoneError(res.status, message or f"The phone answered {res.status}.")
        if auth and not self._proven(res, nonce, data):
            conn.close()
            raise PhoneError(401, "The phone couldn't prove it is the paired phone.")
        return res, data

    def _proven(self, res: http.client.HTTPResponse, nonce: str, data: bytes | None) -> bool:
        return hmac.compare_digest(res.getheader("X-SlamDunk-Proof") or "", proof(self.key, nonce, res.status, data))

    def _json(
        self, method: str, target: str, *, auth: bool = True, body: Any = None, timeout: float = TIMEOUT_S,
    ) -> Any:
        data = None if body is None else json.dumps(body).encode("utf-8")
        res, answer = self._request(method, target, auth=auth, body=data, timeout=timeout)
        res.close()
        return json.loads(answer or b"{}")

    def hello(self) -> dict[str, Any]:
        """Who is there. Not signed: it tells which key to use."""
        return self._json("GET", "/v1/hello", auth=False)

    def connect(self, hub_name: str, board: dict[str, Any] | None = None) -> dict[str, Any]:
        body = {"hub_name": hub_name, **({"board": board} if board else {})}
        return self._json("POST", "/v1/connect", body=body)

    def recordings(self) -> list[dict[str, Any]]:
        return self._json("GET", "/v1/recordings")["recordings"]

    def files(self, recording: str) -> list[dict[str, Any]]:
        return self._json("GET", f"/v1/recordings/{quote(recording)}/files")["files"]

    def sha256(self, recording: str, path: str) -> str:
        # The phone may have to read the whole file first: that takes a while.
        res = self._json("GET", f"/v1/recordings/{quote(recording)}/sha256/{quote(path)}", timeout=SHA256_TIMEOUT_S)
        return str(res["sha256"])

    def received(self, recording: str) -> None:
        self._json("POST", f"/v1/recordings/{quote(recording)}/received", body={})

    def unpair(self) -> None:
        self._json("DELETE", "/v1/pairing")

    def wait(self, seconds: float) -> bool:
        """Wait at the phone until something changes there, or seconds pass. True on a change."""
        return bool(self._json("GET", f"/v1/wait?s={seconds:g}", timeout=seconds + TIMEOUT_S).get("changed"))

    def download(self, recording: str, path: str, dest: Path, progress: Callable[[int], None]) -> str:
        """Fetch one file into dest, continuing a partial download. Returns its SHA-256."""
        have = dest.stat().st_size if dest.exists() else 0
        digest = hashlib.sha256()
        headers = {"Range": f"bytes={have}-"} if have else {}
        target = f"/v1/recordings/{quote(recording)}/files/{quote(path)}"
        try:
            res, _ = self._request("GET", target, headers=headers, timeout=10.0, stream=True)
        except PhoneError as exc:
            if exc.status != 416:  # 416: we have it all already
                raise
            return _sha256(dest)
        with res:
            if res.status == 206:
                _hash_into(digest, dest)
            else:
                have = 0
            with open(dest, "ab" if res.status == 206 else "wb") as f:
                progress(have)
                while True:
                    chunk = res.read(CHUNK)
                    if not chunk:
                        break
                    f.write(chunk)
                    digest.update(chunk)
                    have += len(chunk)
                    progress(have)
        return digest.hexdigest()


class Phones:
    """The paired phones, and the thread that talks to them."""

    def __init__(self, library: Library, hub_name: str, gateways: list[str] | None = None) -> None:
        self.library = library
        self.path = library.root / "hub.json"
        self._lock = threading.Lock()
        self.identity = self._load(hub_name)
        # Fixed addresses instead of the network hub.sh reports (tests, development).
        self.fixed_gateways = gateways
        self.port = PORT
        self.status: dict[str, Any] = {"state": "starting"}
        self._wake = threading.Event()
        # The connected phone's client, to wait at between rounds (see _pause).
        self._client: Client | None = None
        self._fetch_requests: set[tuple[str, str]] = set()
        # Whether the connected phone is being calibrated, as it last said: the page shows the board.
        self._calibrating = False
        # The calibration board on the page, and when the page last said so: {"square_mm", "measured"}.
        self._board: tuple[float, dict[str, Any]] | None = None
        # Whether the phone took the board's true size: nobody needs to measure it then.
        self._board_known = False

    # -- identity and pairing ---------------------------------------------------

    def _load(self, hub_name: str) -> Identity:
        try:
            data = json.loads(self.path.read_text(encoding="utf-8"))
            ident = Identity(
                id=data["id"], name=hub_name or data.get("name") or "Laptop",
                pending_key=data["pending_key"], phones=[Phone(**p) for p in data.get("phones", [])],
            )
        except FileNotFoundError:
            ident = Identity(id=secrets.token_hex(8), name=hub_name or "Laptop",
                             pending_key=encode_key(secrets.token_bytes(32)))
        self._save(ident)
        return ident

    def _save(self, ident: Identity | None = None) -> None:
        ident = ident or self.identity
        tmp = self.path.with_suffix(".tmp")
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            json.dump(asdict(ident), f, indent=2)
            f.write("\n")
        tmp.replace(self.path)

    def pairing_code(self) -> str:
        """What the QR code says: everything the phone needs to pair."""
        i = self.identity
        return PAIRING_LINK + urlencode({"v": PROTOCOL, "hub": i.id, "name": i.name, "key": i.pending_key})

    def renew_code(self) -> None:
        with self._lock:
            self.identity.pending_key = encode_key(secrets.token_bytes(32))
            self._save()

    def phone(self, phone_id: str) -> Phone:
        for p in self.identity.phones:
            if p.id == phone_id:
                return p
        raise KeyError(phone_id)

    def forget(self, phone_id: str, tell: bool = True) -> None:
        """Unpair. If the phone is connected, it forgets this laptop too, unless it was the
        phone that removed this laptop (tell=False)."""
        with self._lock:
            phone = self.phone(phone_id)
            self.identity.phones.remove(phone)
            self._save()
        status = self.status
        if tell and status.get("phone", {}).get("id") == phone_id and status.get("gateway"):
            try:
                Client(status["gateway"], self.port, self.identity.id, decode_key(phone.key)).unpair()
            except (OSError, PhoneError):
                pass
        for rec in self.library.recordings():
            if rec.status == "receiving" and rec.source.get("phone_id") == phone_id:
                self.library.fail(rec.id, "The phone was unpaired during the transfer.")
        self._wake.set()

    def fetch(self, phone_id: str, recording: str) -> None:
        """Fetch one of the phone's older recordings (from before pairing)."""
        self.phone(phone_id)
        self._fetch_requests.add((phone_id, recording))
        self._wake.set()

    def overview(self) -> dict[str, Any]:
        return {
            "hub": {"id": self.identity.id, "name": self.identity.name},
            "code": self.pairing_code(),
            "phones": [
                {k: v for k, v in asdict(p).items() if k not in ("key", "fetched")}
                for p in self.identity.phones
            ],
            "status": {**self.status, "board_square_mm": self._board_on_phone()},
        }

    # -- the calibration board --------------------------------------------------

    def board(self) -> dict[str, Any] | None:
        """The board on the page, if it's open."""
        board = self._board
        return board[1] if board and time.monotonic() - board[0] < BOARD_STALE_S else None

    def _board_on_phone(self) -> float | None:
        """The squares' true size, if the connected phone took it: nobody needs to measure it then."""
        board = self.board()
        connected = self.status.get("state") in ("connected", "busy")
        return board["square_mm"] if board and self._board_known and connected else None

    def show_board(self, square: float, screen: tuple[float, float], zoomed: bool) -> None:
        """The page shows the board: a square's side and the screen's size, in the same pixels;
        zoomed if the screen's may be multiplied by the page's zoom."""
        if not (0 < square < min(screen) and max(screen) < 1e5):
            raise ValueError("These aren't a board's sizes.")
        true_screen = screens.unzoomed(screen) if zoomed else screen
        mm, measured = screens.square_mm(square, true_screen or screen)
        measured = measured and true_screen is not None
        before, board = self.board(), {"square_mm": round(mm, 1 if measured else None), "measured": measured}
        self._board = (time.monotonic(), board)
        client = self._client
        if board != before:
            self._board_known = False  # until the phone has this one
        if board != before and client is not None:
            # At once, not when the worker is back from waiting at the phone.
            try:
                self._connect(client)
            except (OSError, PhoneError, ValueError, http.client.HTTPException):
                pass  # the worker sends it again

    def _connect(self, client: Client) -> bool:
        """Say hello to the phone, and how large the board is. Returns whether it's being calibrated."""
        board = self.board()
        answer = client.connect(self.identity.name, board)
        # Older apps don't say either. The page may show another size by now.
        self._board_known = bool(board and board["measured"] and answer.get("takes_board") and board == self.board())
        return bool(answer.get("calibrating"))

    # -- the network ------------------------------------------------------------

    def network(self) -> dict[str, Any]:
        """The laptop's gateways, as hub.sh reports them (see scripts/hub.sh)."""
        if self.fixed_gateways is not None:
            return {"gateways": [{"ip": ip} for ip in self.fixed_gateways]}
        try:
            data = json.loads((self.library.root / ".network.json").read_text(encoding="utf-8"))
        except (FileNotFoundError, ValueError):
            return {"error": "stale"}
        if time.time() - float(data.get("time", 0)) > NETWORK_STALE_S:
            return {"error": "stale"}
        return data

    # -- the worker ---------------------------------------------------------------

    def start(self) -> None:
        threading.Thread(target=self._loop, daemon=True, name="phones").start()

    def _loop(self) -> None:
        while True:
            try:
                self._step()
            except (OSError, PhoneError, http.client.HTTPException) as exc:
                # The phone went away mid-way (hotspot off, app closed): look again.
                self.status = {"state": "interrupted", "message": str(exc) or type(exc).__name__}
            except Exception:  # noqa: BLE001 - keep looking
                print(traceback.format_exc(), flush=True)
                self.status = {"state": "error", "message": "Something went wrong; trying again."}
            self._pause()
            self._wake.clear()

    def _pause(self) -> None:
        """Until the next round: POLL_S, or less when the connected phone says something changed."""
        client = self._client
        if client is None:
            self._wake.wait(POLL_S)
            return
        try:
            client.wait(POLL_S)
        except PhoneError as exc:
            # Removed on the phone: the next round forgets it. Otherwise (an app without /v1/wait,
            # say) just wait.
            if exc.status != UNPAIRED:
                self._wake.wait(POLL_S)
        except (OSError, http.client.HTTPException):
            pass  # gone: the next round finds out

    def _step(self) -> None:
        self._client = None
        net = self.network()
        if net.get("error") == "stale":
            self.status = {"state": "no-network-info"}
            return
        gateways = [g["ip"] for g in net.get("gateways", []) if g.get("ip")]
        if not gateways:
            self.status = {"state": "offline"}
            return
        vpn = [g for g in net.get("gateways", []) if g.get("vpn")]
        found = None
        for ip in gateways:
            try:
                hello = Client(ip, self.port).hello()
            except (OSError, PhoneError, ValueError, http.client.HTTPException):
                continue
            if hello.get("app") == "SLAM Dunk":
                found = (ip, hello)
                break
        if found is None:
            self.status = {
                "state": "searching",
                "vpn": bool(vpn) or bool(net.get("vpn")),
                "hotspot": any(g.get("metered") for g in net.get("gateways", [])),
            }
            return
        ip, hello = found
        if int(hello.get("protocol", 0)) != PROTOCOL:
            self.status = {"state": "incompatible", "gateway": ip, "phone": hello.get("phone", {})}
            return
        info = hello.get("phone", {})
        client = self._pair(ip, info)
        if client is None:
            self.status = {"state": "not-paired", "gateway": ip, "phone": info}
            return
        # What the last round found stays on show until this one has looked again.
        before = self.status
        same = before.get("phone", {}).get("id") == info.get("id")
        self._client = client
        self.status = {"state": "connected", "gateway": ip, "phone": info, "calibrating": self._calibrating,
                       **{k: before[k] for k in ("older", "transfer") if same and k in before}}
        try:
            self._sync(client, info)
        except PhoneError as exc:
            if exc.status == UNPAIRED:  # removed on the phone just now
                self._client = None
                self.forget(str(info.get("id")), tell=False)
                self.status = {"state": "not-paired", "gateway": ip, "phone": info}
                return
            if exc.status != 503:
                raise
            # Recording: the phone sends nothing meanwhile, and the rest comes after.
            self.status = {"state": "busy", "gateway": ip, "phone": info, "calibrating": self._calibrating}

    def _pair(self, ip: str, info: dict[str, Any]) -> Client | None:
        """A client with the key the phone accepts: its own, or the one on show."""
        phone_id = str(info.get("id") or "")
        if not phone_id:
            return None
        hub = self.identity
        known = next((p for p in hub.phones if p.id == phone_id), None)
        keys = ([known.key] if known else []) + [hub.pending_key]
        for key in keys:
            client = Client(ip, self.port, hub.id, decode_key(key))
            try:
                self._calibrating = self._connect(client)
            except PhoneError as exc:
                if exc.status == UNPAIRED and known is not None and key == known.key:
                    # The phone removed this laptop: forget it here too, and offer the code.
                    self.forget(phone_id, tell=False)
                    known = None
                    continue
                if exc.status == 401:
                    continue
                raise
            with self._lock:
                now = time.time()
                if known is None:
                    # Paired. What was on the phone before isn't fetched unasked (see _sync).
                    hub.phones.append(Phone(id=phone_id, name=str(info.get("name") or "Phone"),
                                            key=key, paired=now, last_seen=now))
                    hub.pending_key = encode_key(secrets.token_bytes(32))
                else:
                    if key != known.key:  # it scanned the code again
                        known.key = key
                        hub.pending_key = encode_key(secrets.token_bytes(32))
                    known.name = str(info.get("name") or known.name)
                    known.last_seen = now
                self._save()
            return client
        return None

    def _hear(self, client: Client) -> None:
        """During a transfer, which can take minutes: is the phone being calibrated now?"""
        try:
            self._calibrating = self._connect(client)
        except (OSError, PhoneError, ValueError, http.client.HTTPException):
            return  # the transfer itself finds out what's wrong
        self.status = {**self.status, "calibrating": self._calibrating}

    def _sync(self, client: Client, info: dict[str, Any]) -> None:
        phone = self.phone(str(info["id"]))
        on_phone = client.recordings()
        # Fetched under this pairing, or under an earlier one (the library has it, checked; a
        # failed one is offered again).
        fetched = set(phone.fetched) | {
            r.source.get("phone_recording") for r in self.library.recordings()
            if r.source.get("phone_id") == phone.id and r.status == "ready"
        }
        # Started fetching (before a restart, say): carry on, whatever its age.
        started = {r.source.get("phone_recording") for r in self.library.recordings()
                   if r.status == "receiving" and r.source.get("phone_id") == phone.id}
        waiting = [r for r in on_phone if r["id"] not in fetched or r["id"] in started]
        older = [r for r in waiting if (phone.id, r["id"]) not in self._fetch_requests
                 and r["id"] not in started and float(r.get("created") or 0) < phone.paired]
        new = [r for r in waiting if r not in older]
        # status is read by the server's threads: replace it, never change its keys.
        self.status = {**self.status, "older": [
            {"id": r["id"], "name": r.get("name"), "created": r.get("created"), "size": r.get("size")}
            for r in older
        ]}
        # Here and checked, but the phone never heard (the acknowledgement got lost): tell it again.
        ready = {r.source.get("phone_recording") for r in self.library.recordings()
                 if r.status == "ready" and r.source.get("phone_id") == phone.id}
        for r in on_phone:
            if r["id"] in fetched and r["id"] in ready and r.get("received") is False:
                try:
                    client.received(r["id"])
                except (OSError, PhoneError):
                    pass  # next round
        for r in sorted(new, key=lambda r: float(r.get("created") or 0)):
            try:
                self._fetch_one(client, phone, r)
            except KeyError:
                # Deleted here while it came over: don't fetch it again.
                self._mark_fetched(phone, r["id"])
            self.status = {k: v for k, v in self.status.items() if k != "transfer"}

    def _mark_fetched(self, phone: Phone, recording: str) -> None:
        with self._lock:
            if recording not in phone.fetched:
                phone.fetched.append(recording)
            self._save()
        self._fetch_requests.discard((phone.id, recording))

    def _fetch_one(self, client: Client, phone: Phone, rec: dict[str, Any]) -> None:
        lib = self.library
        # The hub's recording for it: resume one that was cut off.
        mine = next(
            (r for r in lib.recordings() if r.status == "receiving"
             and r.source.get("phone_id") == phone.id and r.source.get("phone_recording") == rec["id"]),
            None,
        )
        if mine is None:
            mine = lib.create(str(rec.get("name") or rec["id"]), {
                "kind": "phone", "phone_id": phone.id, "phone_name": phone.name, "phone_recording": rec["id"],
            })
            # Taken from now on: if it is deleted here before it's complete, it
            # isn't fetched again either.
            self._mark_fetched(phone, rec["id"])
        files = client.files(rec["id"])
        total = sum(int(f["size"]) for f in files) or 1
        transfer = {"recording_id": mine.id, "name": mine.name, "done": 0, "total": total}
        self.status = {**self.status, "transfer": transfer}
        done_before = 0
        last = 0.0
        heard = time.monotonic()
        for f in files:
            dest = lib.upload_path(mine.id, f["path"])
            part = dest.with_name(dest.name + ".part")
            if dest.exists() and dest.stat().st_size == int(f["size"]):
                done_before += int(f["size"])
                continue

            def progress(have: int, before: int = done_before) -> None:
                nonlocal last, heard
                transfer["done"] = before + have
                now = time.monotonic()
                if now - last > 0.5:
                    last = now
                    lib.update_recording(mine.id, progress=(before + have) / total)
                if now - heard > HEAR_S:
                    self._hear(client)
                    heard = time.monotonic()

            digest = client.download(rec["id"], f["path"], part, progress)
            if part.stat().st_size != int(f["size"]):
                raise OSError(f"{f['path']} arrived incomplete.")
            if digest != client.sha256(rec["id"], f["path"]):
                part.unlink()
                raise OSError(f"{f['path']} arrived damaged; fetching it again.")
            part.replace(dest)
            done_before += int(f["size"])
        if lib.finish(mine.id).status != "ready":
            # Shown on the hub's page. Not acknowledged: the phone must keep
            # showing it as not on the laptop.
            return
        try:
            client.received(rec["id"])
        except (OSError, PhoneError):
            pass  # sent again on a later round (see _sync)


def _hash_into(digest: Any, path: Path) -> None:
    with open(path, "rb") as f:
        while chunk := f.read(CHUNK):
            digest.update(chunk)


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    _hash_into(h, path)
    return h.hexdigest()


def hostname() -> str:
    return os.environ.get("SLAM_DUNK_HUB_NAME") or socket.gethostname()
