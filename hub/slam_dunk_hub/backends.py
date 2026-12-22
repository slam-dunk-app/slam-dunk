"""The SLAM backends the hub can run, and how to start each.

A backend is a ROS 2 launch file that implements the backend interface
(docs/backend-interface.md) and takes the arguments scripts/run_demo.sh passes:
dataset_dir, record, rate, bridge and exit_at_end. The web app only knows the
backends from GET /api/backends, so a new one needs an entry here and nothing
else in the hub.

Only the backends whose launch file is installed are offered.
"""

from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path
from typing import Any


@dataclass(frozen=True)
class Backend:
    id: str
    name: str
    # One line on what it uses, for the web app's tooltip.
    description: str
    # Whether it needs the recording's IMU data: "required", "optional" (uses it
    # if the recording has it) or "unused" (camera only).
    imu: str
    package: str
    launch: str

    def inertial(self, recording_has_imu: bool) -> bool:
        """Whether a run on such a recording uses the IMU. Then its world frame's z points up and
        its positions are in metres (docs/backend-interface.md, "Conventions"); otherwise both
        orientation and scale are arbitrary."""
        return self.imu == "required" or (self.imu == "optional" and recording_has_imu)

    def command(self, dataset: Path, output: Path, rate: float) -> list[str]:
        return [
            "ros2", "launch", self.package, self.launch,
            f"dataset_dir:={dataset}",
            f"record:={output}",
            "exit_at_end:=true",
            "bridge:=false",
            f"rate:={rate}",
        ]

    def public(self) -> dict[str, Any]:
        """What the web app sees."""
        return {"id": self.id, "name": self.name, "description": self.description, "imu": self.imu}


# In the order the web app lists them; the first is the default.
KNOWN = (
    Backend(
        id="openvins",
        name="OpenVINS",
        description="Visual-inertial odometry: camera and IMU.",
        imu="required",
        package="slam_dunk_openvins",
        launch="demo.launch.py",
    ),
    Backend(
        id="orbslam3",
        name="ORB-SLAM3",
        description="Visual-inertial SLAM; camera only without IMU data.",
        imu="optional",
        package="slam_dunk_orbslam3",
        launch="demo.launch.py",
    ),
    Backend(
        id="orbslam3-mono",
        name="ORB-SLAM3 mono",
        description="Camera only: no scale, and no up.",
        imu="unused",
        package="slam_dunk_orbslam3",
        launch="demo_mono.launch.py",
    ),
)


def _installed(b: Backend) -> bool:
    prefixes = os.environ.get("AMENT_PREFIX_PATH")
    if prefixes is None:
        return True  # no ROS environment (tests, development): offer them all
    return any(
        (Path(p) / "share" / b.package / "launch" / b.launch).is_file()
        for p in prefixes.split(os.pathsep)
        if p
    )


def backends() -> list[Backend]:
    """The backends this hub can run."""
    return [b for b in KNOWN if _installed(b)]


def find(backend_id: str) -> Backend:
    """The backend with this id, if this hub can run it; ValueError if not."""
    for b in backends():
        if b.id == backend_id:
            return b
    raise ValueError(f"There's no backend {backend_id!r}.")
