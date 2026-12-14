# /// script
# requires-python = ">=3.10"
# ///
"""Writes the benchmark's results as a web page, with the videos beside it.

    uv run page.py out            # writes out/page/index.html and copies the videos there

Reads out/results.json (evaluate.py) and out/<phone>/video.mp4 (videos.py).
"""

import argparse
import html
import json
import math
import os
import shutil
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from phones import PHONES  # noqa: E402

AXES = ["right", "down", "forward"]


def f(v, digits=2, sign=False):
    if v is None:
        return "–"
    return f"{v:+.{digits}f}" if sign else f"{v:.{digits}f}"


def triple(v, digits=2):
    return "–" if v is None else ", ".join(f(x, digits, True) for x in v).replace("-", "−")


def minus(s):
    return s.replace("-", "−")


def error_chart(results):
    """Position error per axis with the fit's own ±2σ, one row per phone and axis."""
    rows = [(r, a) for r in results if r.get("kalibr") for a in range(3)]
    if not rows:
        return ""
    reach = max(max(abs(r["kalibr"]["imu_in_camera_error_mm"][a]) + 2 * r["kalibr"]["translation_std_mm"][a] for r, a in rows), 2.0)
    step = 1 if reach <= 4 else 2 if reach <= 9 else 5 if reach <= 22 else 10
    limit = step * (int(reach / step) + 1)
    left, right, top, row_h = 150, 24, 34, 26
    width = 720
    height = top + row_h * len(rows) + 8 * (len(results) - 1) + 30

    def x(mm):
        return left + (mm + limit) / (2 * limit) * (width - left - right)

    out = [f'<svg viewBox="0 0 {width} {height}" role="img" aria-label="Position error per axis in millimetres" class="chart">']
    tick = -limit
    while tick <= limit + 1e-9:
        out.append(f'<line x1="{x(tick):.1f}" x2="{x(tick):.1f}" y1="{top - 6}" y2="{height - 26}" class="{"zero" if abs(tick) < 1e-9 else "grid"}"/>')
        out.append(f'<text x="{x(tick):.1f}" y="{height - 10}" class="tick" text-anchor="middle">{minus(f"{tick:+g}") if tick else "0"}</text>')
        tick += step
    out.append(f'<text x="{width - right}" y="14" class="tick" text-anchor="end">found minus true, mm; bar: the fit\'s own ±2σ</text>')
    y = top
    last = None
    for r, a in rows:
        if last is not None and last is not r:
            y += 8
        if last is not r:
            out.append(f'<text x="0" y="{y + 5}" class="group">{html.escape(r["title"])}</text>')
        last = r
        error = r["kalibr"]["imu_in_camera_error_mm"][a]
        sigma = r["kalibr"]["translation_std_mm"][a]
        tip = f'{r["title"]}, {AXES[a]}: {minus(f"{error:+.2f}")} mm (±2σ {2 * sigma:.2f} mm)'
        out.append(f'<text x="{left - 12}" y="{y + 5}" class="axis" text-anchor="end">{AXES[a]}</text>')
        out.append(f'<g><title>{html.escape(tip)}</title>'
                   f'<line x1="{x(error - 2 * sigma):.1f}" x2="{x(error + 2 * sigma):.1f}" y1="{y}" y2="{y}" class="bar"/>'
                   f'<circle cx="{x(error):.1f}" cy="{y}" r="5" class="dot"/>'
                   f'<rect x="{left}" y="{y - row_h / 2}" width="{width - left - right}" height="{row_h}" fill="transparent"/></g>')
        y += row_h
    out.append("</svg>")
    return "\n".join(out)


def jpeg_size(path):
    """Width and height of a JPEG file."""
    with open(path, "rb") as fh:
        data = fh.read()
    i = 2
    while i < len(data):
        marker, length = data[i + 1], int.from_bytes(data[i + 2 : i + 4], "big")
        if 0xC0 <= marker <= 0xC3:
            return int.from_bytes(data[i + 7 : i + 9], "big"), int.from_bytes(data[i + 5 : i + 7], "big")
        i += 2 + length
    raise ValueError(f"{path} isn't a JPEG")


def spread(values, digits):
    """Smallest to largest, as one number where they agree."""
    values = [v for v in values if v is not None]
    if not values:
        return "–"
    low, high = f(min(values), digits), f(max(values), digits)
    return low if low == high else f"{low} to {high}"


def facts(r):
    """A test's result in a few numbers: true, found, off by."""
    k = r.get("kalibr")
    if not k:
        return f'<p>No camera–IMU result: {html.escape(str(r.get("imu_problem")))}.</p>'
    return f"""<div class="facts">
    <div><span class="k">IMU position, true</span><span class="v">{triple(r["truth"]["imu_in_camera_cm"])} cm</span></div>
    <div><span class="k">found</span><span class="v found">{triple(k["imu_in_camera_cm"])} cm</span></div>
    <div><span class="k">position off by</span><span class="v">{f(k["distance_error_mm"], 1)} mm</span></div>
    <div><span class="k">rotation off by</span><span class="v">{f(k["rotation_error_deg"], 2)}°</span></div>
    <div><span class="k">time offset off by</span><span class="v">{minus(f(abs(k["time_offset_error_ms"]), 2))} ms</span></div>
    <div><span class="k">focal length, true → found</span><span class="v">{f(r["truth"]["intrinsics"][0], 1)} → {f(r["camera"]["intrinsics"][0], 1)} px</span></div>
  </div>"""


def tests(everything, videos):
    """One card per test: what it is, what came out, and the video of the run."""
    cards = []
    for r in everything:
        if r.get("control") or r.get("imu_noise") is not None:
            continue
        name = r["phone"]
        what = PHONES.get(name, {}).get("test") or r["about"][0].upper() + r["about"][1:] + "."
        video = ""
        if name in videos:
            video = f'<video controls preload="none" playsinline poster="{name}.jpg" src="{name}.mp4" width="{videos[name][0]}" height="{videos[name][1]}"></video>'
        cards.append(f"""
<article class="test" id="{name}">
  <h3>{html.escape(r["title"])}</h3>
  <p>{html.escape(what)}</p>
  {facts(r)}
  {video}
</article>""")
    cards = ['<div class="cards">' + "".join(cards) + "</div>"]
    for r in everything:
        if r.get("control") and r.get("kalibr"):
            cards.append(f"""
<article class="test" id="{r["phone"]}">
  <h3>Control: does the answer come from the data?</h3>
  <p>{html.escape(r["about"])}. If the calibration only repeated something it was told, it would give the first answer again. It follows the IMU's data.</p>
  {facts(r)}
</article>""")
    noisy = [r for r in everything if r.get("imu_noise") is not None]
    base = [r for r in everything if r.get("harder") and r.get("imu_noise") is None and not r.get("control")]
    if noisy and base:
        rows = []
        for v in base[:1] + noisy:
            k = v.get("kalibr")
            label = "The real phone's noise" if v.get("imu_noise") is None else f'{v["imu_noise"]:g} times as much'
            if not k:
                rows.append(f'<tr class="pair"><th scope="row">{label}</th><td colspan="4">no camera–IMU result ({html.escape(str(v.get("imu_problem")))})</td></tr>')
                continue
            rows.append(
                f'<tr class="pair"><th scope="row">{label}</th><td class="num found">{triple(k["imu_in_camera_cm"])}</td><td class="num">{f(k["distance_error_mm"], 1)}</td>'
                f'<td class="num">{f(k["rotation_error_deg"], 2)}</td><td class="num">{minus(f(abs(k["time_offset_error_ms"]), 2))}</td></tr>')
        cards.append(f"""
<article class="test" id="noise">
  <h3>More IMU noise: when does it break?</h3>
  <p>{html.escape(base[0]["title"])}'s frames again, with the IMU's noise and bias drift multiplied. True IMU position: {triple(base[0]["truth"]["imu_in_camera_cm"])} cm.</p>
  <div class="scroll"><table>
    <thead><tr><th>IMU noise</th><th>IMU position, found (cm)</th><th>Position off by (mm)</th><th>Rotation off by (°)</th><th>Time offset off by (ms)</th></tr></thead>
    <tbody>
{chr(10).join(rows)}
    </tbody>
  </table></div>
</article>""")
    return "".join(cards)


REAL_ROWS = [
    "Turning speed", "Fastest turning", "Gyroscope, 5 to 15 Hz", "Gyroscope, 50 to 200 Hz", "Accelerometer, 5 to 15 Hz",
    "Frames that reached", "Still views: how well", "Spline fit: corners", "Spline fit: gyroscope",
]


def real_table(r, only=None):
    def number(v):
        return "–" if v is None else minus(f"{v:g}")

    lines = "".join(
        f'<tr class="pair"><th scope="row">{html.escape(x["label"])}{" (" + html.escape(x["unit"]) + ")" if x["unit"] else ""}</th>'
        f'<td class="num">{number(x["real"])}</td><td class="num">{number(x["sim"])}</td></tr>'
        for x in r["real"]["rows"] if only is None or any(x["label"].startswith(o) for o in only))
    return f"""<div class="scroll"><table>
    <thead><tr><th></th><th scope="col">Real phone</th><th scope="col">{html.escape(r["title"])}</th></tr></thead>
    <tbody>
{lines}
    </tbody>
  </table></div>"""


def page(everything, videos, date):
    # The runs with more IMU noise have a table of their own.
    results = [r for r in everything if r.get("imu_noise") is None]
    phones = [r for r in results if not r.get("control")]
    count = {1: "One", 2: "Two", 3: "Three", 4: "Four", 5: "Five"}.get(len(phones), str(len(phones)))
    done = [r for r in phones if r.get("kalibr")]
    tidy = [r for r in done if not r.get("harder")]
    hard = [r for r in done if r.get("harder")]
    real = next((r for r in hard if r.get("real")), None)

    def worst(get, among=done):
        return max((abs(get(r)) for r in among), default=None)

    def cells(get, cls, among):
        out = []
        for r in among:
            try:
                out.append(get(r))
            except (KeyError, TypeError):
                out.append("–")
        return "".join(f'<td class="{cls}">{c}</td>' for c in out)

    def row(name, get, cls="", head_cls="", among=results):
        return f'<tr class="{head_cls}"><th scope="row">{name}</th>{cells(get, cls, among)}</tr>'

    heads = "".join(f'<th scope="col">{html.escape(r["title"])}</th>' for r in results)
    # At a glance: a row per phone; the control has its card.
    glance = "\n".join(
        f'<tr class="pair"><th scope="row">{html.escape(r["title"])}</th><td class="num">{triple(r["truth"]["imu_in_camera_cm"])}</td>'
        f'<td class="num found">{triple(r["kalibr"]["imu_in_camera_cm"])}</td><td class="num">{f(r["kalibr"]["distance_error_mm"], 1)}</td>'
        f'<td class="num">{f(r["kalibr"]["rotation_error_deg"], 2)}</td><td class="num">{f(abs(r["kalibr"]["time_offset_error_ms"]), 2)}</td>'
        f'<td class="num">{f(abs(r["kalibr"]["readout_error_ms"]), 2)}</td><td class="num">{f(abs(r["camera"]["focal_error_percent"]), 2)}</td></tr>'
        for r in done)
    def coefficients(r):
        true = r["truth"].get("distortion")
        if not true:
            return "–"
        return minus(", ".join(f"{name} {value:+.4f}" for name, value in true.items()))

    table = "\n".join([
        row("IMU from camera, true (cm)", lambda r: triple(r["truth"]["imu_in_camera_cm"]), "num", "pair"),
        row("IMU from camera, found (cm)", lambda r: triple(r["kalibr"]["imu_in_camera_cm"]), "num found"),
        row("Position off by (mm)", lambda r: f(r["kalibr"]["distance_error_mm"], 1), "num"),
        row("Lens turned off nominal, true (°)", lambda r: f(r["truth"]["mounting_deg"]), "num", "pair"),
        row("Rotation off by (°)", lambda r: f(r["kalibr"]["rotation_error_deg"], 3), "num"),
        row("Rotation off by, without the lens centre's part (°)", lambda r: f(r["kalibr"]["rotation_error_beyond_centre_deg"], 3), "num"),
        row("Time offset between the clocks, true (ms)", lambda r: minus(f(r["truth"]["time_offset_ms"], 2, True)), "num", "pair"),
        row("Time offset as the app defines it, true (ms)", lambda r: minus(f(r["truth"]["time_offset_expected_ms"], 2, True)), "num"),
        row("Time offset, found (ms)", lambda r: minus(f(r["kalibr"]["time_offset_ms"], 2, True)), "num found"),
        row("Readout time, true (ms)", lambda r: f(r["truth"]["readout_ms"]), "num", "pair"),
        row("Readout time, phone reported (ms)", lambda r: f(r["truth"]["reported_readout_ms"]), "num"),
        row("Readout time, found (ms)", lambda r: f(r["kalibr"]["readout_ms"]), "num found"),
        row("Focal length, true (px)", lambda r: f(r["truth"]["intrinsics"][0], 1), "num", "pair"),
        row("Focal length, found (px)", lambda r: f'{f(r["camera"]["intrinsics"][0], 1)} ({minus(f(r["camera"]["focal_error_percent"], 2, True))} %)', "num found"),
        row("Lens centre off by (px right, down)", lambda r: minus(f'{f(r["camera"]["intrinsics_error_px"][2], 1, True)}, {f(r["camera"]["intrinsics_error_px"][3], 1, True)}'), "num"),
        row("Lens model, true", lambda r: r["truth"]["lens_model"], "", "pair"),
        row("Lens model, found", lambda r: r["camera"]["lens_model"], "found"),
        row("Distortion, true", coefficients, "num"),
        row("Distortion, found", lambda r: minus(", ".join(f"{v:+.4f}" for v in r["camera"]["distortion"])), "num found"),
        row("Lens off where the board was shown (px RMS, max)", lambda r: f'{f(r["camera"]["lens_error_shown_rms_px"])}, {f(r["camera"]["lens_error_shown_max_px"])}', "num"),
        row("Lens off over the whole image (px RMS, max)", lambda r: f'{f(r["camera"]["lens_error_rms_px"])}, {f(r["camera"]["lens_error_max_px"])}', "num"),
        row("Part of the image the board was shown in", lambda r: f'{100 * r["camera"]["shown_part"]:.0f} %', "num"),
        row("App's own test error (px)", lambda r: f(r["camera"]["test_error_px"]), "num", "pair"),
        row("Views taken, tested on", lambda r: f'{r["camera"]["views"]}, {r["camera"]["test_views"]}', "num"),
        row("Corners found while moving, off by (px RMS)", lambda r: f(r["corners"]["error_rms_px"], 3), "num"),
        row("Distance kept by the app", lambda r: "yes" if r["distance_kept"] else "no"),
        row("Camera–IMU fit time on the laptop (s)", lambda r: f(r["kalibr"]["seconds"], 0), "num"),
    ])

    def arrow(r, i):
        true, found = r["truth"]["intrinsics"][i], r["camera"]["intrinsics"][i]
        return f'{f(true, 1)} → {f(found, 1)} <span class="off">({minus(f(found - true, 1, True))})</span>'

    intrinsics = "\n".join(
        f'<tr class="pair"><th scope="row">{html.escape(r["title"])}</th>' + "".join(f'<td class="num">{arrow(r, i)}</td>' for i in range(4))
        + f'<td class="num">{f(r["camera"]["lens_error_shown_rms_px"], 1)}</td></tr>'
        for r in phones if r.get("camera"))

    def method_rows(name, key):
        position = (lambda r: f(r[key]["distance_error_mm"], 1)) if key != "pose_fit" else (lambda r: "–")
        return "\n".join([
            f'<tr class="pair method"><th scope="row" colspan="{len(results) + 1}"><strong>{name}</strong></th></tr>',
            row("IMU position off by (mm)", position, "num"),
            row("Rotation off by (°)", lambda r: f(r[key]["rotation_error_deg"], 3), "num"),
            row("Time offset off by (ms)", lambda r: minus(f(r[key]["time_offset_error_ms"], 2, True)), "num"),
        ])

    methods_full = "\n".join([method_rows("Kalibr-faithful fit", "kalibr"), method_rows("Spline fit", "spline"), method_rows("Pose fit", "pose_fit")])

    def method(name, key, what, kept=False):
        got = [r[key] for r in done if r.get(key)]
        position = spread([m["distance_error_mm"] for m in got], 1) if key != "pose_fit" else "not measured"
        seconds = spread([m["seconds"] for m in got], 0) if key != "pose_fit" else "under 1"
        tag = ' <span class="tag">kept by the app</span>' if kept else ""
        return (f'<tr class="pair"><th scope="row"><strong>{name}</strong>{tag}<br><span class="what">{what}</span></th>'
                f'<td class="num">{position}</td><td class="num">{spread([m["rotation_error_deg"] for m in got], 2)}</td>'
                f'<td class="num">{spread([abs(m["time_offset_error_ms"]) for m in got], 2)}</td><td class="num">{seconds}</td></tr>')

    methods = "\n".join([
        method("Kalibr-faithful fit", "kalibr", "One smooth path through the whole run, every IMU sample, every corner at its own row time; also finds the readout time.", True),
        method("Spline fit", "spline", "The same idea made fast: a coarser path, every fourth IMU sample."),
        method("Pose fit", "pose_fit", "The camera's rotation from the board in each frame, against the gyroscope. Rotation and time offset only; it gives the other two their start."),
    ])

    def tile(name, get, digits, unit):
        if not done:
            return (name, "–", unit, "")
        ranked = sorted(done, key=lambda r: abs(get(r)), reverse=True)
        note = f"largest error, on {html.escape(ranked[0]['title'])}"
        if len(ranked) > 1:
            note += f"; {f(abs(get(ranked[1])), digits)}{unit} at most on the others"
        return (name, f(abs(get(ranked[0])), digits), unit, note)

    tiles = "".join(
        f'<div class="tile"><div class="k">{k}</div><div class="v">{v}<span>{u}</span></div><div class="n">{n}</div></div>'
        for k, v, u, n in [
            tile("IMU position", lambda r: r["kalibr"]["distance_error_mm"], 1, " mm"),
            tile("Rotation", lambda r: r["kalibr"]["rotation_error_deg"], 2, "°"),
            tile("Time offset", lambda r: r["kalibr"]["time_offset_error_ms"], 2, " ms"),
            tile("Focal length", lambda r: r["camera"]["focal_error_percent"], 1, " %"),
        ]
    )

    # What the runs showed beyond the numbers.
    findings = [
        "<li><strong>The time offset is tied to the readout time the phone reports.</strong> The app times a frame by its middle row, which it reaches with the phone's reported readout time, as Kalibr does. The stored offset is therefore the clocks' offset plus half of what the reported readout time is off by. That is right for a backend that uses the same reported readout time. The readout time the fit finds itself is not saved.</li>"
    ]
    if tidy:
        findings.append(
            f"<li><strong>The app's own test error flatters the lens.</strong> On the tidy phones it shows {spread([r['camera']['test_error_px'] for r in tidy], 2)} px, "
            f"while the lens itself is {spread([r['camera']['lens_error_shown_rms_px'] for r in tidy], 1)} px RMS off the true one where the board was shown, and more in image corners the board never reached.</li>")
    for r in hard[:1]:
        c, k = r["camera"], r["kalibr"]
        if k["rotation_error_beyond_centre_deg"] < k["rotation_error_deg"]:
            findings.append(
                f"<li><strong>A print that isn't flat shifts the lens centre, and the rotation with it.</strong> On {html.escape(r['title'])} the lens centre came out "
                f"{f(max(abs(c['intrinsics_error_px'][2]), abs(c['intrinsics_error_px'][3])), 1)} px off, which looks like the camera turned by {f(c['centre_as_turn_deg'], 2)}°. "
                f"The camera–IMU fit turns the camera to make up for it: of its rotation error of {f(k['rotation_error_deg'], 2)}°, {f(k['rotation_error_beyond_centre_deg'], 2)}° is left without that. "
                f"The two errors largely cancel when lens and rotation are used together. The IMU's position is hardly touched.</li>")

    worst_focal = max(done, key=lambda r: abs(r["camera"]["focal_error_percent"]), default=None)
    if worst_focal and abs(worst_focal["camera"]["focal_error_percent"]) > 1 and abs(worst_focal["kalibr"]["imu_in_camera_error_mm"][2]) > 2:
        r = worst_focal
        findings.append(
            f"<li><strong>A focal length that is off pushes the IMU along the lens's axis.</strong> On {html.escape(r['title'])} the still views put the focal length "
            f"{f(abs(r['camera']['focal_error_percent']), 1)} % off, and the kept fit's IMU position is {f(abs(r['kalibr']['imu_in_camera_error_mm'][2]), 1)} mm off along the lens's axis, "
            f"{f(max(abs(v) for v in r['kalibr']['imu_in_camera_error_mm'][:2]), 1)} mm at most sideways. Across the phones that forward error grows with the focal length's error. "
            f"The spline fit was {f(r['spline']['distance_error_mm'], 1)} mm off on the same run. Reruns with a third of the IMU noise and without the accelerometer's lag changed nothing, so neither of those is the cause.</li>")

    noisiest = max((r for r in everything if r.get("imu_noise") and r.get("kalibr")), key=lambda r: r["imu_noise"], default=None)
    if noisiest and noisiest["kalibr"]["distance_error_mm"] > 3 * max(noisiest["kalibr"]["translation_std_mm"]):
        k = noisiest["kalibr"]
        findings.append(
            f"<li><strong>The fit's own uncertainty doesn't see the noise.</strong> At {noisiest['imu_noise']:g} times the IMU noise the position is {f(k['distance_error_mm'], 1)} mm off, "
            f"but the fit still reports ±{f(max(k['translation_std_mm']), 1)} mm, the same as without the extra noise: it comes from the noise the app assumes, not from the noise in the data.</li>")

    like_real = ""
    pace = ""
    if real:
        speed = {x["label"]: x for x in real["real"]["rows"]}
        turning, fastest = speed.get("Turning speed"), speed.get("Fastest turning")
        if turning and fastest:
            pace = (f" In {html.escape(real['title'])}'s run the phone turns at {math.degrees(turning['sim']):.0f}°/s on average and {math.degrees(fastest['sim']):.0f}°/s at its fastest; "
                    f"in a real run it was {math.degrees(turning['real']):.0f} and {math.degrees(fastest['real']):.0f}°/s.")
        like_real = f"""
<section>
  <h2>Is {html.escape(real["title"])} like the real phone?</h2>
  <p>A real calibration run (Pixel 9 Pro, ultra-wide camera, 17 November 2026) beside {html.escape(real["title"])}'s, both measured the same way from what the app saved of the run. Below 2 Hz the IMU's signal is the movement itself, from 2 to 50 Hz the hand's shake, above 50 Hz mostly the sensor's noise. The last rows are what the fit could not explain: about as much as on the real phone, or more.</p>
  {real_table(real, REAL_ROWS)}
</section>
"""

    details = f"""
<section>
  <h2>Details</h2>
  <details>
    <summary>Every value, found against true</summary>
    <div class="key"><span><i></i>found by the calibration</span><span>all other rows: simulated truth, or the error between the two</span></div>
    <div class="scroll"><table>
      <thead><tr><th></th>{heads}</tr></thead>
      <tbody>
{table}
      </tbody>
    </table></div>
    <h3>IMU position error per axis</h3>
    {error_chart(results)}
  </details>
  <details>
    <summary>The three fits, phone by phone</summary>
    <div class="scroll"><table>
      <thead><tr><th></th>{heads}</tr></thead>
      <tbody>
{methods_full}
      </tbody>
    </table></div>
  </details>
  {f'<details><summary>The real phone beside {html.escape(real["title"])}, every row</summary>{real_table(real)}</details>' if real else ""}
  {"".join(f'<details><summary>What {html.escape(h["title"])} adds to the tidy phones</summary><ul>' + "".join(f"<li>{html.escape(w[0].upper() + w[1:])}.</li>" for w in h["harder"]) + "</ul></details>" for h in hard)}
  <details>
    <summary>How the phones are simulated</summary>
    <ul>
      <li><strong>Scene:</strong> the board, drawn by the app's own code, as a print on an A4 sheet on a table.</li>
      <li><strong>Hand:</strong> a smooth path with a tremor and a slow drift on top. It is made of sines and smooth steps, not of the B-splines the calibration models it with.</li>
      <li><strong>IMU:</strong> its readings follow exactly from the path at the place the IMU has in the phone, with gravity, noise, drifting biases and jitter on the timestamps.</li>
      <li><strong>Camera:</strong> each frame is ray-traced through the lens's distortion, every image row at its own time (rolling shutter), over the exposure time (motion blur), then blurred as a lens does, with sensor noise. The frames' clock is off the IMU's by the time offset.</li>
    </ul>
    <p>MuJoCo was not used for the camera: its cameras have neither lens distortion nor a rolling shutter, and those are what the calibration has to estimate.</p>
  </details>
</section>
"""

    return f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Calibration benchmark</title>
<meta name="claude:search" content="Results of a benchmark that calibrates simulated phones with a recording app's camera and camera-IMU calibration and compares what it finds with the simulated truth. One card per test with a video of the simulated calibration run, a results table, a comparison of three camera-IMU fits, a real phone beside the simulated one, and how to move the phone. A technical report page.">
<link rel="preconnect" href="https://fonts.googleapis.com">
<link href="https://fonts.googleapis.com/css2?family=Archivo:wght@500;700&family=Source+Sans+3:wght@400;600&family=JetBrains+Mono:wght@400;500&display=swap" rel="stylesheet">
<style>
/* Layout: one reading column, 46rem; tables and videos may use the full 60rem. */
:root {{
  --paper: #f5f6f3; --panel: #ffffff; --ink: #1a221e; --muted: #5a6860; --line: #d3d9d4;
  --true: #257de0; --found: #b5531a; --mark: #257de0;
  --display: "Archivo", "Helvetica Neue", Arial, sans-serif;
  --body: "Source Sans 3", "Segoe UI", system-ui, sans-serif;
  --mono: "JetBrains Mono", ui-monospace, "SF Mono", Menlo, monospace;
}}
@media (prefers-color-scheme: dark) {{
  :root:not([data-theme="light"]) {{ color-scheme: dark; --paper: #141917; --panel: #1c2320; --ink: #e8ece9; --muted: #9aa8a0; --line: #323c37; --true: #338ced; --found: #f0a070; --mark: #338ced; }}
}}
:root[data-theme="dark"] {{ color-scheme: dark; --paper: #141917; --panel: #1c2320; --ink: #e8ece9; --muted: #9aa8a0; --line: #323c37; --true: #338ced; --found: #f0a070; --mark: #338ced; }}
* {{ box-sizing: border-box; }}
html {{ -webkit-text-size-adjust: 100%; }}
body {{ margin: 0; background: var(--paper); color: var(--ink); font: 17px/1.55 var(--body); }}
main {{ max-width: 60rem; margin: 0 auto; padding: 2.5rem 1.25rem 4rem; display: flex; flex-direction: column; gap: 2.5rem; }}
section, header {{ display: flex; flex-direction: column; gap: 0.9rem; }}
h1, h2, h3 {{ font-family: var(--display); text-wrap: balance; margin: 0; line-height: 1.15; }}
h1 {{ font-size: 2.2rem; font-weight: 700; letter-spacing: -0.01em; }}
h2 {{ font-size: 1.35rem; font-weight: 700; padding-top: 1.2rem; border-top: 1px solid var(--line); }}
h3 {{ font-size: 1.05rem; font-weight: 500; }}
p, ul, ol {{ margin: 0; max-width: 46rem; }}
ul, ol {{ padding-left: 1.2rem; display: flex; flex-direction: column; gap: 0.35rem; }}
.lede {{ font-size: 1.15rem; }}
.meta {{ color: var(--muted); font-size: 0.92rem; }}
.tiles {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(12.5rem, 1fr)); gap: 0.75rem; }}
.tile {{ background: var(--panel); border: 1px solid var(--line); border-radius: 6px; padding: 0.9rem 1rem; display: flex; flex-direction: column; gap: 0.15rem; }}
.tile .k {{ font: 500 0.82rem var(--display); text-transform: uppercase; letter-spacing: 0.06em; color: var(--muted); }}
.tile .v {{ font: 500 2rem/1.1 var(--mono); font-variant-numeric: tabular-nums; }}
.tile .v span {{ font-size: 1rem; color: var(--muted); }}
.tile .n {{ font-size: 0.88rem; color: var(--muted); }}
.scroll {{ overflow-x: auto; border: 1px solid var(--line); border-radius: 6px; background: var(--panel); }}
table {{ border-collapse: collapse; width: 100%; font-size: 0.95rem; }}
th, td {{ padding: 0.42rem 0.6rem; text-align: left; vertical-align: baseline; }}
thead th {{ font: 700 0.86rem var(--display); border-bottom: 1px solid var(--line); vertical-align: bottom; }}
tbody th {{ font-weight: 400; min-width: 5.5rem; }}
details tbody th, .wide tbody th {{ min-width: 11rem; }}
tr.pair > * {{ border-top: 1px solid var(--line); }}
tr.method th {{ padding-top: 0.7rem; color: var(--muted); }}
tr.method strong {{ color: var(--ink); font-family: var(--display); }}
td.num {{ font: 400 0.82rem var(--mono); font-variant-numeric: tabular-nums; white-space: nowrap; }}
td.found {{ box-shadow: inset 3px 0 0 var(--found); }}
.key {{ display: flex; gap: 1.2rem; flex-wrap: wrap; font-size: 0.9rem; color: var(--muted); }}
.key i {{ display: inline-block; width: 3px; height: 0.95em; background: var(--found); vertical-align: -0.12em; margin-right: 0.4rem; }}
.chart {{ width: 100%; height: auto; max-width: 46rem; background: var(--panel); border: 1px solid var(--line); border-radius: 6px; padding: 0.8rem; }}
.chart .grid {{ stroke: var(--line); stroke-width: 1; }}
.chart .zero {{ stroke: var(--muted); stroke-width: 1; }}
.chart .tick {{ fill: var(--muted); font: 11px var(--mono); }}
.chart .axis {{ fill: var(--muted); font: 12.5px var(--body); }}
.chart .group {{ fill: var(--ink); font: 700 12.5px var(--display); }}
.chart .bar {{ stroke: var(--mark); stroke-width: 2; opacity: 0.45; stroke-linecap: round; }}
.chart .dot {{ fill: var(--mark); stroke: var(--panel); stroke-width: 2; }}
.clip {{ margin: 0; display: flex; flex-direction: column; gap: 0.5rem; }}
.clip video {{ max-width: 100%; height: auto; background: #000; border-radius: 6px; }}
.clip figcaption {{ font-size: 0.95rem; color: var(--muted); max-width: 46rem; }}
.clip figcaption strong {{ color: var(--ink); }}
.two {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(17rem, 1fr)); gap: 1.5rem; }}
.two > div {{ display: flex; flex-direction: column; gap: 0.6rem; }}
code {{ font: 0.88em var(--mono); }}
a {{ color: inherit; }}
:focus-visible {{ outline: 2px solid var(--mark); outline-offset: 2px; }}
.test {{ background: var(--panel); border: 1px solid var(--line); border-radius: 6px; padding: 1rem 1.1rem 1.1rem; display: flex; flex-direction: column; gap: 0.7rem; }}
.cards {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 25rem), 1fr)); gap: 0.9rem; }}
.test {{ min-width: 0; }}
.cards .facts > div:nth-child(-n+2) {{ flex-basis: 100%; flex-direction: row; align-items: baseline; gap: 0.6rem; }}
.cards .facts > div:nth-child(-n+2) .k {{ min-width: 7.5rem; }}
.test video {{ width: 100%; max-width: 100%; height: auto; background: #000; border-radius: 4px; }}
.test .scroll {{ background: transparent; }}
.facts {{ display: flex; flex-wrap: wrap; gap: 0.5rem 1.6rem; }}
.facts > div {{ display: flex; flex-direction: column; }}
.facts .k {{ font-size: 0.82rem; color: var(--muted); }}
.facts .v {{ font: 500 0.98rem var(--mono); font-variant-numeric: tabular-nums; white-space: nowrap; }}
.facts .v.found {{ box-shadow: inset 0 -2px 0 var(--found); }}
.off {{ color: var(--muted); }}
.tag {{ font: 500 0.72rem var(--display); text-transform: uppercase; letter-spacing: 0.05em; color: var(--found); border: 1px solid currentColor; border-radius: 3px; padding: 0.05rem 0.35rem; margin-left: 0.4rem; vertical-align: 0.1em; }}
.what {{ color: var(--muted); font-size: 0.9rem; }}
details {{ border: 1px solid var(--line); border-radius: 6px; background: var(--panel); padding: 0.6rem 0.9rem; }}
details[open] {{ display: flex; flex-direction: column; gap: 0.8rem; }}
details .scroll {{ border: 0; }}
summary {{ cursor: pointer; font: 500 1rem var(--display); }}
</style>
</head>
<body>
<main>
<header>
  <p class="meta">VAMR mini project · recording app · run of {date}</p>
  <h1>Does the calibration find the right values?</h1>
  <p class="lede">On a real phone nobody knows where the IMU sits behind the lens, so the answer can't be checked. Here {count.lower()} phones are simulated, where it is known. The app's own calibration code gets only the camera frames and the IMU samples, and what it finds is compared with the truth.</p>
  <div class="tiles">{tiles}</div>
</header>

<section>
  <h2>The tests</h2>
  <p>Each video is one whole calibration at its true speed: 30 still views for the camera, then 60 seconds of moving for the IMU. Left is what the phone shows, right the phone over the table. Positions are where the IMU sits as seen from the camera: right, down, and forward out of the lens.</p>
  {tests(everything, videos)}
</section>

<section>
  <h2>Results at a glance</h2>
  <div class="scroll"><table>
    <thead><tr><th></th><th>IMU position, true (cm)</th><th>found (cm)</th><th>Position off (mm)</th><th>Rotation off (°)</th><th>Time offset off (ms)</th><th>Readout time off (ms)</th><th>Focal length off (%)</th></tr></thead>
    <tbody>
{glance}
    </tbody>
  </table></div>
</section>

<section>
  <h2>Camera intrinsics: simulated against found</h2>
  <p>The lens values set in the simulation and what the calibration found from the still views, in pixels, with the difference in brackets. The distortion is compared as how far a pixel's viewing ray is off, where the board was shown.</p>
  <div class="scroll"><table>
    <thead><tr><th></th><th>Focal length x</th><th>Focal length y</th><th>Centre x</th><th>Centre y</th><th>Rays off (px RMS)</th></tr></thead>
    <tbody>
{intrinsics}
    </tbody>
  </table></div>
</section>

<section>
  <h2>Three methods, one kept</h2>
  <p>The app computes three camera–IMU fits of the same run. Every number above is the Kalibr-faithful fit's. Errors over the {count.lower()} phones, smallest to largest:</p>
  <div class="scroll"><table>
    <thead><tr><th></th><th>Position off by (mm)</th><th>Rotation off by (°)</th><th>Time offset off by (ms)</th><th>Time on the laptop (s)</th></tr></thead>
    <tbody>
{methods}
    </tbody>
  </table></div>
</section>
{like_real}
<section>
  <h2>What the calibration is given</h2>
  <div class="two">
    <div>
      <h3>Given, as on a phone</h3>
      <ul>
        <li>The camera's frames, each with its timestamp, exposure time and the readout time the phone reports.</li>
        <li>The IMU's samples with their timestamps.</li>
        <li>The image size and which way round the camera sits in the phone.</li>
        <li>The side of the board's squares, as measured with a ruler.</li>
      </ul>
    </div>
    <div>
      <h3>Not given</h3>
      <ul>
        <li>Where the IMU sits.</li>
        <li>The lens's focal length, centre and distortion.</li>
        <li>How far the lens is turned off its nominal mounting.</li>
        <li>The time offset between the clocks, and the true readout time.</li>
      </ul>
    </div>
  </div>
  <p>The code that runs is the app's own. The true values are kept in folders of their own, which only the scoring reads. Checked three ways: those folders are locked while the calibration runs; a calibration from a copy of a recording alone, elsewhere on the disk, gave the same result to the last digit; and the frames are plain images with nothing stored beside the pixels.</p>
  <p>Kinder than a real phone in two ways: the square's side is exact, where a ruler is a few tenths of a percent off (which scales the IMU's distance by as much), and the frames' timestamps are exact.</p>
</section>

<section>
  <h2>How to move the phone</h2>
  <div class="two">
    <div>
      <h3>Part 1: views for the camera (65 to 80 s)</h3>
      <ul>
        <li>Go from pose to pose and hold still for about a second at each; the app takes the view by itself.</li>
        <li>Near and far, tilted up to 40° in every direction, twisted up to 25°.</li>
        <li>The board in every part of the picture, the edges and corners too. Always somewhere the dots aren't yet.</li>
      </ul>
    </div>
    <div>
      <h3>Part 2: moving for the IMU (60 s)</h3>
      <ul>
        <li>Hold still for the first 3 seconds.</li>
        <li>Then tip the phone forward and back and left and right, about 20° each way, while keeping it pointed at the board.</li>
        <li>Twist it about the lens, go closer and further, shift a few centimetres sideways. All at once, without pause.</li>
        <li>Keep the green dots on the board.</li>
      </ul>
    </div>
  </div>
  <p>A slow swing every 3 to 4 seconds with quicker ones of about a second on top.{pace}</p>
</section>

<section>
  <h2>What the runs revealed</h2>
  <ul>{"".join(findings)}</ul>
</section>

<section>
  <h2>What this does not show</h2>
  <p>A simulation shows that the method and its code are right. It does not show everything a real phone does: a lens that refocuses or stabilises optically while calibrating, temperature drift, flickering light, a print bent in some other way than an even bowl. Each phone was run once; other hand motions and noise draws would give the spread.</p>
</section>
{details}
</main>
</body>
</html>
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("out")
    parser.add_argument("--date", default=None)
    args = parser.parse_args()
    with open(os.path.join(args.out, "results.json")) as fh:
        results = json.load(fh)
    target = os.path.join(args.out, "page")
    os.makedirs(target, exist_ok=True)
    videos = {}
    for r in results:
        # A real run put beside this phone (compare_real.py).
        real = os.path.join(args.out, r["phone"], "real.json")
        if os.path.exists(real):
            with open(real) as fh:
                r["real"] = json.load(fh)
        video = os.path.join(args.out, r["phone"], "video.mp4")
        if os.path.exists(video):
            shutil.copy(video, os.path.join(target, r["phone"] + ".mp4"))
            shutil.copy(os.path.join(args.out, r["phone"], "poster.jpg"), os.path.join(target, r["phone"] + ".jpg"))
            videos[r["phone"]] = jpeg_size(os.path.join(target, r["phone"] + ".jpg"))
    import datetime

    date = args.date or datetime.date.today().strftime("%-d %B %Y")
    with open(os.path.join(target, "index.html"), "w") as fh:
        fh.write(page(results, videos, date))
    print(os.path.join(target, "index.html"))


if __name__ == "__main__":
    main()
