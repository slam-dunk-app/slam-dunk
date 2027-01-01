"""Single registry of SLAM/VIO backends implementing docs/backend-interface.md.

Used by:
  - ros2_ws/src/slam_dunk_bringup/launch/run.launch.py (ROS 2 launch)
  - hub/slam_dunk_hub/backends.py (the hub's API and worker)
  - scripts/run_demo.sh and scripts/compare_backends.sh (host CLI validation)

Keep this module standard-library only so host scripts can run it directly with
system python3 outside the Docker image.

To add a backend, see docs/backend-interface.md ("Adding a backend"):
  1. Add a ROS 2 wrapper package under ros2_ws/src/slam_dunk_<name>/.
  2. Add a Backend entry to KNOWN below.
  3. Build and install it in docker/Dockerfile.
"""

from __future__ import annotations

import argparse
import os
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any

VALID_IMU_MODES = ("required", "optional", "unused")


@dataclass(frozen=True)
class Backend:
    id: str
    name: str
    # One line on what it uses, for the hub web app's tooltip.
    description: str
    # Whether it needs the recording's IMU data: "required", "optional" (uses it
    # if the recording has it) or "unused" (camera only).
    imu: str
    package: str
    executable: str
    node_name: str
    # Extra static ROS 2 node parameters passed alongside exit_when_done and result_file.
    parameters: tuple[tuple[str, Any], ...] = ()
    # Topics the dataset player waits for the backend to subscribe to before playback starts.
    wait_for_topics: tuple[str, ...] = ("/camera/image_raw", "/imu/data_raw")

    def __post_init__(self) -> None:
        if self.imu not in VALID_IMU_MODES:
            raise ValueError(
                f"Backend {self.id!r} has invalid imu mode {self.imu!r} "
                f"(expected one of {', '.join(VALID_IMU_MODES)})."
            )

    def inertial(self, recording_has_imu: bool) -> bool:
        """Whether a run on such a recording uses the IMU. Then its world frame's z points up and
        its positions are in metres (docs/backend-interface.md, "Conventions"); otherwise both
        orientation and scale are arbitrary."""
        return self.imu == "required" or (self.imu == "optional" and recording_has_imu)

    def node_parameters(
        self, *, exit_when_done: bool = False, result_file: str = ""
    ) -> dict[str, Any]:
        """ROS 2 parameters for launching this backend's wrapper node."""
        params: dict[str, Any] = dict(self.parameters)
        params["exit_when_done"] = exit_when_done
        params["result_file"] = result_file
        return params

    def command(self, dataset: Path, output: Path, rate: float) -> list[str]:
        """Command the hub runs to process a recording with this backend."""
        return [
            "ros2", "launch", "slam_dunk_bringup", "run.launch.py",
            f"backend:={self.id}",
            f"dataset_dir:={dataset}",
            f"record:={output}",
            "exit_at_end:=true",
            "bridge:=false",
            f"rate:={rate}",
        ]

    def public(self) -> dict[str, Any]:
        """What the hub web app sees from GET /api/backends."""
        return {"id": self.id, "name": self.name, "description": self.description, "imu": self.imu}


# In the order the hub lists them; the first is the default.
KNOWN: tuple[Backend, ...] = (
    Backend(
        id="openvins",
        name="OpenVINS",
        description="Visual-inertial odometry: camera and IMU.",
        imu="required",
        package="slam_dunk_openvins",
        executable="openvins_wrapper",
        node_name="slam_dunk_openvins_wrapper",
    ),
    Backend(
        id="orbslam3",
        name="ORB-SLAM3",
        description="Visual-inertial SLAM; camera only without IMU data.",
        imu="optional",
        package="slam_dunk_orbslam3",
        executable="orbslam3_node",
        node_name="slam_dunk_orbslam3_wrapper",
        parameters=(("mode", "auto"),),
    ),
    Backend(
        id="orbslam3-mono",
        name="ORB-SLAM3 mono",
        description="Camera only: no scale, and no up.",
        imu="unused",
        package="slam_dunk_orbslam3",
        executable="orbslam3_node",
        node_name="slam_dunk_orbslam3_wrapper",
        parameters=(("mode", "mono"),),
        # Monocular mode never subscribes to /imu/data_raw even if the bag has it.
        wait_for_topics=("/camera/image_raw",),
    ),
)

DEFAULT_BACKEND = KNOWN[0].id


def _installed(b: Backend) -> bool:
    prefixes = os.environ.get("AMENT_PREFIX_PATH")
    if prefixes is None:
        return True  # no ROS environment (tests, development): offer them all
    return any(
        (Path(p) / "lib" / b.package / b.executable).is_file()
        for p in prefixes.split(os.pathsep)
        if p
    )


def backends() -> list[Backend]:
    """The registered backends installed in this environment."""
    return [b for b in KNOWN if _installed(b)]


def find(backend_id: str) -> Backend:
    """The installed backend with this id; ValueError if unknown or not installed."""
    for b in KNOWN:
        if b.id == backend_id:
            if not _installed(b):
                raise ValueError(
                    f"Backend {backend_id!r} isn't installed in this environment "
                    f"(missing {b.package}/{b.executable})."
                )
            return b
    known_ids = ", ".join(b.id for b in KNOWN)
    raise ValueError(f"There's no backend {backend_id!r} (expected one of: {known_ids}).")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Inspect registered SLAM Dunk backends.")
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--list", action="store_true", help="Print registered backend ids.")
    group.add_argument("--check", metavar="ID", help="Exit 0 if ID is a registered backend.")
    parser.add_argument("--csv", action="store_true", help="With --list, print comma-separated ids.")
    args = parser.parse_args(argv)

    if args.list:
        ids = [b.id for b in KNOWN]
        print(",".join(ids) if args.csv else "\n".join(ids))
        return 0

    if any(b.id == args.check for b in KNOWN):
        return 0
    known_ids = ", ".join(b.id for b in KNOWN)
    print(f"Error: unknown backend '{args.check}' (expected: {known_ids}).", file=sys.stderr)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
