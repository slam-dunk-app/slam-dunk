# /// script
# requires-python = ">=3.10"
# dependencies = ["numpy", "opencv-python-headless"]
# ///
"""Checks that the three phones are what the README says they are: Phones 1 and 2 with one lens
and one set of movements, Phone 3 another phone, and the IMU's noise the one stated.

    uv run check_phones.py            # prints what it compared; fails if something differs

Nothing is rendered: it takes a few seconds.
"""

import sys

import numpy as np

from phones import PHONES
from sim import Camera, Path, Scene, frame_plan, imu_from_camera, imu_samples, imu_truth


def main():
    seed = 1
    assert list(PHONES) == ["phone-1", "phone-2", "phone-3"]
    phones = list(PHONES.values())
    paths = [Path(phone, seed) for phone in phones]
    one, two, three = phones

    # Phones 1 and 2: one lens, the IMU at one place.
    assert two["lens"] == one["lens"] and (two["width"], two["height"]) == (one["width"], one["height"]), "Phones 1 and 2 have other lenses"
    assert two["imu_in_camera_m"] == one["imu_in_camera_m"] and (imu_from_camera(two) == imu_from_camera(one)).all(), "Phones 1 and 2 differ in where the IMU sits"
    assert two["time_offset_s"] == one["time_offset_s"]
    # Phone 3: another lens, of the other model, and the IMU elsewhere.
    assert three["lens"]["model"] == "equidistant" and one["lens"]["model"] == "radtan"
    place = [np.array(phone["imu_in_camera_m"]) for phone in phones]
    print(f"lens: Phones 1 and 2 the same ({one['lens']['model']}), Phone 3 another ({three['lens']['model']})")
    print(f"IMU: Phones 1 and 2 at {(1000 * place[0]).round(1)} mm from the lens ({1000 * np.linalg.norm(place[0]):.1f} mm), "
          f"Phone 3 at {(1000 * place[2]).round(1)} mm ({1000 * np.linalg.norm(place[2]):.1f} mm)")
    print(f"clocks: the camera's is off the IMU's by {1000 * one['time_offset_s']:+.1f} ms on Phones 1 and 2, {1000 * three['time_offset_s']:+.1f} ms on Phone 3")

    # Phones 1 and 2 move identically: the camera's pose every millisecond, from the first view to the end.
    t = np.arange(0.0, paths[0].move_end + 0.5, 0.001)
    r0, p0 = paths[0].pose(t)
    r, p = paths[1].pose(t)
    assert float(np.abs(r - r0).max()) == 0.0 and float(np.abs(p - p0).max()) == 0.0, "Phone 2 moves differently"
    print(f"movements: the camera's pose at {len(t)} instants over {t[-1]:.1f} s is identical for Phones 1 and 2 (largest difference 0)")
    plans = [frame_plan(phone, path, seed) for phone, path in zip(phones, paths)]
    assert plans[1] == plans[0], "Phones 1 and 2 take their frames at other instants"
    still = [sum(1 for f in plan if f[0] == "still") for plan in plans]
    print(f"frames: Phones 1 and 2 take {still[0]} while going through the views and {len(plans[0]) - still[0]} while moving, at the same instants")

    # Phone 3 follows the same script from the same seed. The script places the camera by what
    # its lens sees, so the poses themselves are its own.
    assert len(paths[2].views) == len(paths[0].views) and Path.STILL_S == 3.0 and Path.MOVING_S == 60.0
    assert abs((paths[2].move_end - paths[2].move_start) - (paths[0].move_end - paths[0].move_start)) < 1e-9
    distance = [100 * path.views[:, 5] for path in paths]
    print(f"Phone 3: the same script and seed ({len(paths[2].views)} views to hold, then {Path.STILL_S:g} s still and {Path.MOVING_S - Path.STILL_S:g} s moving), "
          f"placed for its own lens: {distance[2].min():.0f} to {distance[2].max():.0f} cm from the board "
          f"against {distance[0].min():.0f} to {distance[0].max():.0f} cm; {still[2]} frames while going through the views, {len(plans[2]) - still[2]} while moving")

    # Where a view is held, the camera doesn't move at all.
    for path in paths:
        hold = np.linspace(path.arrive[5], path.leave[5], 50)
        r, p = path.pose(hold)
        assert np.abs(r - r[0]).max() == 0.0 and np.abs(p - p[0]).max() == 0.0, "the camera moves while a view is held"
    print("still views: the camera does not move while a view is held")

    # Phone 1's IMU reads exactly what happens to it, each sample at the instant of its stamp.
    start, end = paths[0].move_start - 0.5, paths[0].move_end + 0.5
    stamps1, gyro1, accel1, clean1 = imu_samples(one, paths[0], start, end, seed)
    assert (gyro1 == clean1["rate"]).all() and (accel1 == clean1["force"]).all(), "Phone 1's IMU isn't ideal"
    rate, force = imu_truth(one, paths[0], stamps1)
    assert (rate == gyro1).all() and (force == accel1).all(), "Phone 1's IMU stamps are off its readings"
    # Phones 2 and 3: the stated noise, drawn anew for each draw.
    stamps2, gyro2, accel2, clean2 = imu_samples(two, paths[1], start, end, seed)
    assert (stamps2 == stamps1).all() and (clean2["rate"] == clean1["rate"]).all() and (clean2["force"] == clean1["force"]).all(), "Phone 2's IMU would read other than Phone 1's without noise"
    assert two["imu"] == three["imu"], "Phones 2 and 3 have other IMUs"
    rate_hz = two["imu"]["rate_hz"]
    density = (np.degrees(two["imu"]["gyro_noise"]) / np.sqrt(rate_hz), two["imu"]["accel_noise"] / np.sqrt(rate_hz) / 9.80665e-6)
    assert abs(density[0] - 0.008) < 1e-9 and abs(density[1] - 160) < 1e-6, "the IMU's noise isn't the BMI260's"
    _, again, _, _ = imu_samples(two, paths[1], start, end, seed, draw=2)
    assert not (again[:100] == gyro2[:100]).all(), "another draw gives the same noise"
    print(f"IMU readings: Phone 1 exact. Phones 2 and 3: white noise {density[0]:.3f} °/s/√Hz and {density[1]:.0f} µg/√Hz, "
          f"at {rate_hz:g} Hz {two['imu']['gyro_noise']:.4f} rad/s and {two['imu']['accel_noise']:.3f} m/s² a sample; "
          f"with the biases, Phone 2 reads {np.sqrt(((gyro2 - clean2['rate']) ** 2).mean()):.4f} rad/s and {np.sqrt(((accel2 - clean2['force']) ** 2).mean()):.3f} m/s² RMS off")

    # A rolling shutter changes where a corner lies in a moving frame; a global shutter's corner
    # is where the middle of the exposure puts it.
    scene = None  # corners need no scene
    cameras = [Camera(phone, path, scene) for phone, path in zip(phones, paths)]
    moving = [f for f in plans[0] if f[0] == "move"][900]
    ids1, x1, y1 = cameras[0].corners(moving[2], moving[3])
    ids2, x2, y2 = cameras[1].corners(moving[2], moving[3])
    both = np.intersect1d(ids1, ids2)
    skew = np.hypot(x1[np.isin(ids1, both)] - x2[np.isin(ids2, both)], y1[np.isin(ids1, both)] - y2[np.isin(ids2, both)])
    print(f"rolling shutter: in one moving frame it shifts the board's corners by up to {skew.max():.1f} px against the global shutter's")
    assert one["readout_s"] == 0.0 and two["readout_s"] > 0.0 and three["readout_s"] == two["readout_s"] and skew.max() > 0.5
    print("ok")


if __name__ == "__main__":
    sys.exit(main())
