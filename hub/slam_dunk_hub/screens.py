"""How large the calibration board's squares are on this laptop's screen.

The page knows how many pixels a square and the whole screen have; how large the
screen is, only the system knows. On Linux every screen's description (EDID) is
in /sys/class/drm, also inside the container. On macOS and Windows Docker runs in
a virtual machine that doesn't see the screens: there, a typical laptop's is assumed.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, replace
from pathlib import Path

DRM = Path("/sys/class/drm")
# The long side of a 14 inch laptop's screen; 13 to 16 inch ones are within a tenth or so.
TYPICAL_MM = 310.0
# The steps Chromium zooms a page in.
ZOOMS = (0.25, 1 / 3, 0.5, 2 / 3, 0.75, 0.8, 0.9, 1.0, 1.1, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0, 4.0, 5.0)
# What some TVs and projectors give instead of a size: only its proportions.
NOT_A_SIZE = {(16, 9), (16, 10), (160, 90), (160, 100), (1600, 900), (1600, 1000)}


@dataclass(frozen=True)
class Screen:
    # Pixels, and millimetres if the screen tells its size.
    pixels: tuple[int, int] | None
    mm: tuple[int, int] | None
    # Every resolution it can run at; which one it does, the system doesn't say here.
    modes: frozenset[tuple[int, int]] = frozenset()


def parse_edid(edid: bytes) -> Screen:
    """The preferred mode and the size, from the EDID's first detailed timing."""
    if len(edid) < 128 or edid[:8] != b"\x00\xff\xff\xff\xff\xff\xff\x00":
        return Screen(None, None)
    d = edid[54:72]
    if d[0] == 0 and d[1] == 0:  # not a timing
        return Screen(None, None)
    pixels = (d[2] | (d[4] >> 4) << 8, d[5] | (d[7] >> 4) << 8)
    mm = (d[12] | (d[14] >> 4) << 8, d[13] | (d[14] & 15) << 8)
    cm = (edid[21], edid[22])
    plausible = (
        all(pixels) and mm not in NOT_A_SIZE and 150 <= max(mm) <= 2000 and min(mm) > 0
        and _alike(mm[0] / mm[1], pixels[0] / pixels[1], 0.05)
        # The same size again, in whole centimetres (0 if it isn't given).
        and (not all(cm) or all(abs(a - b * 10) <= 15 for a, b in zip(mm, cm)))
    )
    return Screen(pixels if all(pixels) else None, mm if plausible else None)


def screens(drm: Path = DRM) -> list[Screen]:
    """The screens in use."""
    found = []
    for port in sorted(drm.glob("card*-*")):
        try:
            if (port / "status").read_text().strip() != "connected" or (port / "enabled").read_text().strip() != "enabled":
                continue
            # A virtual machine's screen has a made-up size.
            edid = b"" if "Virtual" in port.name else (port / "edid").read_bytes()
            modes = re.findall(r"^(\d+)x(\d+)", (port / "modes").read_text(), re.MULTILINE)
        except OSError:
            continue
        found.append(replace(parse_edid(edid), modes=frozenset((int(w), int(h)) for w, h in modes)))
    return found


def square_mm(square: float, screen: tuple[float, float], drm: Path = DRM) -> tuple[float, bool]:
    """A square's side in mm, from its side and the screen's size in the same pixels, and whether
    that is the screen's true size or a typical laptop's."""
    long = max(screen)
    ratio = long / min(screen)
    matches = [s for s in screens(drm) if s.pixels is None or _alike(max(s.pixels) / min(s.pixels), ratio, 0.02)]
    if len(matches) > 1:
        # Several of the same shape: those that can run at this resolution. A large monitor may run
        # at the laptop's, so its own resolution alone doesn't tell.
        page = sorted(round(p) for p in screen)
        matches = [s for s in matches if not s.modes or any(sorted(m) == page for m in s.modes)] or matches
    sizes = [max(s.mm) if s.mm else None for s in matches]
    if sizes and all(size is not None and _alike(size, sizes[0] or 0, 0.01) for size in sizes):
        return square / long * float(sizes[0] or 0), True
    return square / long * TYPICAL_MM, False


def unzoomed(screen: tuple[float, float], drm: Path = DRM) -> tuple[float, float] | None:
    """The screen's size in its own pixels, from one that may be multiplied by the page's zoom
    (Chromium doesn't tell): the zoom that gives a resolution of a real screen. None if none or
    several do."""
    zooms = {
        zoom for s in screens(drm) for mode in s.modes | {s.pixels or (0, 0)} for zoom in ZOOMS
        if all(_alike(a / zoom, b, 0.003) for a, b in zip(sorted(screen), sorted(mode)))
    }
    if len(zooms) != 1:
        return None
    [zoom] = zooms
    return screen[0] / zoom, screen[1] / zoom


def _alike(a: float, b: float, tolerance: float) -> bool:
    return abs(a - b) <= tolerance * b
