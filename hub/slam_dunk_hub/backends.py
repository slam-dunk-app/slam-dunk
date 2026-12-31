"""The SLAM backends the hub can run, re-exported from slam_dunk_bringup.

All backend metadata lives in ros2_ws/src/slam_dunk_bringup/slam_dunk_bringup/backends.py
so the ROS 2 launch pipeline, CLI scripts, and hub share one registry.
"""

from slam_dunk_bringup.backends import (
    DEFAULT_BACKEND,
    KNOWN,
    Backend,
    backends,
    find,
)

__all__ = ["Backend", "DEFAULT_BACKEND", "KNOWN", "backends", "find"]
