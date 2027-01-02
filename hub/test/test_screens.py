"""Tests for how large the calibration board's squares are on the screen."""

from pathlib import Path

import pytest

from slam_dunk_hub.screens import TYPICAL_MM, parse_edid, square_mm, unzoomed


def _edid(pixels: tuple[int, int], mm: tuple[int, int], cm: tuple[int, int] | None = None) -> bytes:
    e = bytearray(128)
    e[:8] = b"\x00\xff\xff\xff\xff\xff\xff\x00"
    e[21], e[22] = cm or (min(mm[0] // 10, 255), min(mm[1] // 10, 255))
    (w, h), (a, b) = pixels, mm
    e[54:56] = b"\x01\x1d"
    e[56], e[58] = w & 255, (w >> 8) << 4
    e[59], e[61] = h & 255, (h >> 8) << 4
    e[66], e[67], e[68] = a & 255, b & 255, (a >> 8) << 4 | b >> 8
    return bytes(e)


def _port(drm: Path, name: str, edid: bytes, enabled: bool = True, modes: str = "1920x1080\n") -> None:
    port = drm / name
    port.mkdir(parents=True)
    (port / "status").write_text("connected\n")
    (port / "enabled").write_text("enabled\n" if enabled else "disabled\n")
    (port / "edid").write_bytes(edid)
    (port / "modes").write_text(modes)


LAPTOP = _edid((1920, 1080), (309, 174))
MONITOR = _edid((2560, 1440), (597, 336))


def test_the_screen_tells_its_size(tmp_path: Path) -> None:
    _port(tmp_path, "card1-eDP-1", LAPTOP)
    mm, measured = square_mm(176, (1920, 1080), tmp_path)
    assert measured and mm == pytest.approx(28.325)
    # Scaled by the desktop, or turned: the same part of the same screen.
    assert square_mm(88, (960, 540), tmp_path) == (pytest.approx(28.325), True)
    assert square_mm(176, (1080, 1920), tmp_path) == (pytest.approx(28.325), True)


def test_without_a_size_it_is_a_typical_laptop(tmp_path: Path) -> None:
    typical = (pytest.approx(176 / 1920 * TYPICAL_MM), False)
    assert square_mm(176, (1920, 1080), tmp_path / "none") == typical
    _port(tmp_path, "card1-HDMI-A-1", _edid((1920, 1080), (160, 90)))
    assert square_mm(176, (1920, 1080), tmp_path) == typical
    # Another shape than the screen the page is on.
    _port(tmp_path / "b", "card1-eDP-1", LAPTOP)
    assert square_mm(176, (1920, 1200), tmp_path / "b")[1] is False


def test_of_several_screens_the_one_with_the_page_counts(tmp_path: Path) -> None:
    _port(tmp_path, "card1-eDP-1", LAPTOP)
    _port(tmp_path, "card1-DP-1", MONITOR, modes="2560x1440\n1920x1080i\n1920x1080\n")
    # The monitor may run at the laptop's resolution.
    assert square_mm(192, (1920, 1080), tmp_path)[1] is False
    assert square_mm(256, (2560, 1440), tmp_path) == (pytest.approx(59.7), True)
    # Scaled, they can't be told apart.
    assert square_mm(128, (1280, 720), tmp_path)[1] is False
    # One that is off doesn't count.
    _port(tmp_path / "b", "card1-eDP-1", LAPTOP, enabled=False)
    _port(tmp_path / "b", "card1-DP-1", MONITOR)
    assert square_mm(128, (1280, 720), tmp_path / "b") == (pytest.approx(59.7), True)
    # One that doesn't tell its size might be the one.
    _port(tmp_path / "b", "card1-DP-2", b"")
    assert square_mm(128, (1280, 720), tmp_path / "b")[1] is False


def test_implausible_sizes_are_not_believed() -> None:
    assert parse_edid(LAPTOP).mm == (309, 174)
    for mm, cm in [((0, 0), (0, 0)), ((309, 309), None), ((1600, 900), None), ((309, 174), (60, 34))]:
        assert parse_edid(_edid((1920, 1080), mm, cm)).mm is None
    assert parse_edid(b"").pixels is None


def test_the_pages_zoom_is_told_from_the_screens_resolution(tmp_path: Path) -> None:
    _port(tmp_path, "card1-eDP-1", LAPTOP)
    for zoom in (0.8, 1, 1.1, 1.25):
        assert unzoomed((1920 * zoom, 1080 * zoom), tmp_path) == pytest.approx((1920, 1080))
    assert unzoomed((1700, 956), tmp_path) is None
    # A large monitor may run at less than its own resolution: 2880 is that at 75 %, or 1920 at 150 %.
    _port(tmp_path / "b", "card1-DP-1", _edid((3840, 2160), (600, 340)), modes="3840x2160\n1920x1080\n")
    assert unzoomed((2880, 1620), tmp_path / "b") is None
    assert unzoomed((2112, 1188), tmp_path / "b") == pytest.approx((1920, 1080))
