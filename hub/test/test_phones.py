"""Tests for pairing with a phone and fetching its recordings (against FakePhone)."""

import json
import threading
import time
from pathlib import Path

import pytest
from fake_phone import FakePhone
from test_library import _recording

from slam_dunk_hub.library import Library
from slam_dunk_hub.phones import POLL_S, Client, PhoneError, Phones, decode_key


@pytest.fixture
def lib(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> Library:
    library = Library(tmp_path / "library")
    monkeypatch.setattr(library._queue, "put", lambda run_id: None)
    return library


@pytest.fixture
def phone(tmp_path: Path):
    p = FakePhone(tmp_path / "phone")
    yield p
    p.close()


def _hub(lib: Library, phone: FakePhone) -> Phones:
    hub = Phones(lib, "Test Laptop", gateways=["127.0.0.1"])
    hub.port = phone.port
    return hub


def test_an_unpaired_phone_is_found_but_not_trusted(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    hub._step()
    assert hub.status["state"] == "not-paired"
    assert hub.status["phone"]["name"] == "Fake Phone"
    assert hub.identity.phones == []


def test_scanning_the_code_pairs(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    code = hub.pairing_code()
    phone.scan(code)
    hub._step()
    assert hub.status["state"] == "connected"
    [paired] = hub.identity.phones
    assert paired.id == phone.id and paired.name == "Fake Phone"
    assert phone.hubs[hub.identity.id]["name"] == "Test Laptop"
    # The code on show is new, so a photo of the old one pairs nothing.
    assert hub.pairing_code() != code
    # It's remembered across restarts, and only its owner can read it.
    assert Phones(lib, "Test Laptop").identity.phones[0].key == paired.key
    assert (lib.root / "hub.json").stat().st_mode & 0o077 == 0


def test_a_wrong_key_is_refused_both_ways(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    good = decode_key(hub.identity.pending_key)
    with pytest.raises(PhoneError) as exc:
        Client("127.0.0.1", phone.port, hub.identity.id, b"x" * 32).recordings()
    assert exc.value.status == 401
    # A phone that doesn't know the key can't pass as the paired phone either.
    phone.hubs[hub.identity.id]["key"] = "A" * 43
    with pytest.raises(PhoneError):
        Client("127.0.0.1", phone.port, hub.identity.id, good).recordings()


def test_new_recordings_are_fetched_checked_and_marked(lib: Library, phone: FakePhone, monkeypatch) -> None:
    monkeypatch.setattr("slam_dunk_hub.library._describe", lambda path: {"duration_s": 2.5})
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    phone.add_recording("2026-12-11_14-00-00", _recording())
    hub._step()
    [rec] = lib.recordings()
    assert rec.status == "ready", rec.message
    assert rec.source == {"kind": "phone", "phone_id": phone.id, "phone_name": "Fake Phone",
                          "phone_recording": "2026-12-11_14-00-00"}
    data = lib.recording_dir(rec.id) / "data"
    assert (data / "bag" / "metadata.yaml").read_bytes() == _recording()["bag/metadata.yaml"]
    assert phone.received[hub.identity.id] == {"2026-12-11_14-00-00"}
    # Deleting it here doesn't fetch it again.
    lib.delete_recording(rec.id)
    hub._step()
    assert lib.recordings() == []


def test_older_recordings_wait_to_be_asked_for(lib: Library, phone: FakePhone, monkeypatch) -> None:
    monkeypatch.setattr("slam_dunk_hub.library._describe", lambda path: {})
    phone.add_recording("old", _recording(), created=time.time() - 3600)
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    hub._step()
    assert lib.recordings() == []
    assert [r["id"] for r in hub.status["older"]] == ["old"]
    hub.fetch(phone.id, "old")
    phone.cut_after = 100
    with pytest.raises(Exception):  # noqa: B017
        hub._step()
    # A hub restarted mid-way carries on without being asked again.
    phone.cut_after = None
    again = _hub(lib, phone)
    again._step()
    assert [r.status for r in lib.recordings()] == ["ready"]


def test_a_cut_off_transfer_resumes(lib: Library, phone: FakePhone, monkeypatch) -> None:
    monkeypatch.setattr("slam_dunk_hub.library._describe", lambda path: {})
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    files = _recording()
    files["bag/bag.mcap"] = bytes(range(256)) * 400
    phone.add_recording("big", files)
    phone.cut_after = 10_000
    with pytest.raises(Exception):  # noqa: B017 - the connection breaks mid-file
        hub._step()
    [rec] = lib.recordings()
    assert rec.status == "receiving"
    phone.cut_after = None
    phone.requests.clear()
    hub._step()
    [rec] = lib.recordings()
    assert rec.status == "ready", rec.message
    assert (lib.recording_dir(rec.id) / "data" / "bag" / "bag.mcap").read_bytes() == files["bag/bag.mcap"]
    # Only the rest of the cut-off file was fetched again.
    mcap = [r for r in phone.requests if r.startswith("GET /v1/recordings/big/files/bag/bag.mcap")]
    assert mcap == ["GET /v1/recordings/big/files/bag/bag.mcap bytes=10000-"]


def test_scanning_again_replaces_the_key(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    first = hub.identity.phones[0].key
    phone.scan(hub.pairing_code())
    hub._step()
    assert hub.status["state"] == "connected"
    assert len(hub.identity.phones) == 1 and hub.identity.phones[0].key != first


def test_unpairing_tells_the_phone(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    hub.forget(phone.id)
    assert hub.identity.phones == [] and phone.hubs == {}
    hub._step()
    assert hub.status["state"] == "not-paired"


def test_removing_the_laptop_on_the_phone_unpairs_here_too(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    phone.remove(hub.identity.id)
    hub._step()
    assert hub.identity.phones == []
    assert hub.status["state"] == "not-paired"
    # The code on show pairs again.
    phone.scan(hub.pairing_code())
    hub._step()
    assert hub.status["state"] == "connected" and len(hub.identity.phones) == 1


def test_a_removal_that_isnt_signed_is_not_believed(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    phone.remove(hub.identity.id)
    phone.tamper = lambda body: body + b" "
    hub._step()
    assert len(hub.identity.phones) == 1
    assert hub.status["state"] == "not-paired"


def test_network_from_hub_sh(lib: Library) -> None:
    hub = Phones(lib, "x")
    assert hub.network() == {"error": "stale"}
    (lib.root / ".network.json").write_text(json.dumps({"time": time.time(), "gateways": [{"ip": "10.0.0.1"}]}))
    assert hub.network()["gateways"] == [{"ip": "10.0.0.1"}]
    (lib.root / ".network.json").write_text(json.dumps({"time": time.time() - 60, "gateways": []}))
    assert hub.network() == {"error": "stale"}


def test_a_recording_deleted_while_it_comes_over_isnt_fetched_again(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    phone.add_recording("r", _recording())
    phone.cut_after = 100
    with pytest.raises(Exception):  # noqa: B017
        hub._step()
    [rec] = lib.recordings()
    lib.delete_recording(rec.id)
    phone.cut_after = None
    hub._step()
    hub._step()
    assert lib.recordings() == []


def test_a_recording_that_fails_the_check_isnt_acknowledged(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    phone.add_recording("bad", {"notes.txt": b"not a recording"})
    hub._step()
    hub._step()
    [rec] = lib.recordings()
    assert rec.status == "failed" and "recording.yaml" in (rec.message or "")
    assert hub.identity.id not in phone.received


def test_answers_changed_on_the_way_are_refused(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    phone.add_recording("r", _recording())
    phone.tamper = lambda body: body.replace(b'"sha256": "', b'"sha256": "0')
    with pytest.raises(PhoneError):
        hub._step()
    assert [r.status for r in lib.recordings()] == ["receiving"]


def test_a_recording_phone_is_busy_not_lost(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    phone.recording = True
    hub._step()
    assert hub.status["state"] == "busy"
    phone.recording = False
    hub._step()
    assert hub.status["state"] == "connected"


def test_older_recordings_stay_on_show_between_rounds(lib: Library, phone: FakePhone, monkeypatch) -> None:
    phone.add_recording("old", _recording(), created=time.time() - 3600)
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    seen_mid_round = []
    sync = hub._sync
    monkeypatch.setattr(hub, "_sync", lambda *a: (seen_mid_round.append(hub.status.get("older")), sync(*a)))
    hub._step()
    assert [r["id"] for r in seen_mid_round[0]] == ["old"]


def test_a_lost_acknowledgement_is_sent_again(lib: Library, phone: FakePhone, monkeypatch) -> None:
    monkeypatch.setattr("slam_dunk_hub.library._describe", lambda path: {})
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    phone.add_recording("2026-12-11_14-00-00", _recording())
    received = Client.received
    monkeypatch.setattr(Client, "received", lambda self, rec: (_ for _ in ()).throw(OSError("cut off")))
    hub._step()
    assert [r.status for r in lib.recordings()] == ["ready"]
    assert phone.received.get(hub.identity.id, set()) == set()
    monkeypatch.setattr(Client, "received", received)
    hub._step()
    assert phone.received[hub.identity.id] == {"2026-12-11_14-00-00"}


def test_the_hub_hears_of_a_removal_at_once(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    threading.Timer(0.3, phone.remove, [hub.identity.id]).start()
    start = time.monotonic()
    hub._pause()  # waits at the phone, up to POLL_S
    assert time.monotonic() - start < 1.0
    hub._step()
    assert hub.identity.phones == [] and hub.status["state"] == "not-paired"


def test_without_changes_the_hub_waits_a_round(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    start = time.monotonic()
    hub._pause()
    assert time.monotonic() - start >= POLL_S - 0.1


def test_pairing_again_doesnt_offer_what_the_library_has(lib: Library, phone: FakePhone, monkeypatch) -> None:
    monkeypatch.setattr("slam_dunk_hub.library._describe", lambda path: {})
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    phone.add_recording("2026-12-11_14-00-00", _recording())
    hub._step()
    hub.forget(phone.id)
    phone.scan(hub.pairing_code())
    hub._step()
    hub._step()
    assert hub.status.get("older") == []
    assert len(lib.recordings()) == 1


def test_a_failed_transfer_is_offered_again_after_pairing_again(lib: Library, phone: FakePhone, monkeypatch) -> None:
    monkeypatch.setattr("slam_dunk_hub.library._describe", lambda path: {})
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    phone.add_recording("2026-12-11_14-00-00", _recording(), created=time.time() - 3600)
    hub.fetch(phone.id, "2026-12-11_14-00-00")
    hub._step()
    [rec] = lib.recordings()
    lib.fail(rec.id, "broken on the way")
    hub.forget(phone.id)
    phone.scan(hub.pairing_code())
    hub._step()
    hub._step()
    assert [r["id"] for r in hub.status.get("older", [])] == ["2026-12-11_14-00-00"]


def test_the_hub_hears_of_a_calibration_at_once(lib: Library, phone: FakePhone) -> None:
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    assert hub.status["calibrating"] is False

    def calibrate() -> None:
        phone.calibrating = True
        phone.changed()

    threading.Timer(0.2, calibrate).start()
    start = time.monotonic()
    hub._pause()
    assert time.monotonic() - start < POLL_S / 2
    hub._step()
    assert hub.status["calibrating"] is True
    phone.calibrating = False
    hub._step()
    assert hub.status["calibrating"] is False


def test_the_hub_hears_of_a_calibration_during_a_transfer(lib: Library, phone: FakePhone, monkeypatch) -> None:
    monkeypatch.setattr("slam_dunk_hub.library._describe", lambda path: {})
    monkeypatch.setattr("slam_dunk_hub.phones.HEAR_S", 0.0)
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    phone.add_recording("new", _recording())
    sha256 = Client.sha256
    during = []

    def spy(self: Client, recording: str, path: str) -> str:
        during.append((hub.status["calibrating"], "transfer" in hub.status))
        phone.calibrating = True
        return sha256(self, recording, path)

    monkeypatch.setattr(Client, "sha256", spy)
    hub._step()
    assert during[0] == (False, True)
    assert during[-1] == (True, True)
    assert [r.status for r in lib.recordings()] == ["ready"]


def test_the_phone_hears_how_large_the_board_is(lib: Library, phone: FakePhone, monkeypatch) -> None:
    size = [28.325, True]
    monkeypatch.setattr("slam_dunk_hub.screens.square_mm", lambda square, screen: tuple(size))
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    phone.calibrating = True
    hub._step()
    assert phone.board is None and hub.overview()["status"]["board_square_mm"] is None
    # At once, without another round.
    hub.show_board(176, (1920, 1080), False)
    assert phone.board == {"square_mm": 28.3, "measured": True}
    assert hub.overview()["status"]["board_square_mm"] == 28.3
    # Only a guess: still to be measured.
    size[1] = False
    hub.show_board(176, (1920, 1080), False)
    assert phone.board == {"square_mm": 28, "measured": False}
    assert hub.overview()["status"]["board_square_mm"] is None
    # The page isn't sure of the screen's pixels (zoomed, say): a guess too.
    size[1] = True
    monkeypatch.setattr("slam_dunk_hub.screens.unzoomed", lambda screen: None)
    hub.show_board(176, (1920, 1080), True)
    assert phone.board == {"square_mm": 28, "measured": False}
    # A new size that doesn't get through: the phone still has the old one.
    hub.show_board(176, (1920, 1080), False)
    assert hub.overview()["status"]["board_square_mm"] == 28.3
    size[0] = 23.2
    with monkeypatch.context() as m:
        m.setattr(Client, "connect", lambda *args: (_ for _ in ()).throw(TimeoutError()))
        hub.show_board(144, (1920, 1080), False)
    assert hub.overview()["status"]["board_square_mm"] is None
    hub._step()
    assert phone.board["square_mm"] == 23.2 and hub.overview()["status"]["board_square_mm"] == 23.2
    # Closed: the page says nothing more.
    monkeypatch.setattr("slam_dunk_hub.phones.BOARD_STALE_S", 0.0)
    hub._step()
    assert phone.board is None
    with pytest.raises(ValueError):
        hub.show_board(float("nan"), (1920, 1080), False)


def test_an_older_app_needs_the_board_measured(lib: Library, phone: FakePhone, monkeypatch) -> None:
    monkeypatch.setattr("slam_dunk_hub.screens.square_mm", lambda square, screen: (28.3, True))
    phone.takes_board = False
    hub = _hub(lib, phone)
    phone.scan(hub.pairing_code())
    hub._step()
    hub.show_board(176, (1920, 1080), False)
    assert hub.overview()["status"]["board_square_mm"] is None
