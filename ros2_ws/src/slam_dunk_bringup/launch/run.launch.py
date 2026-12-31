"""Shared ROS 2 launch pipeline: dataset player, selected SLAM backend, and optional bridge/recorder."""

from __future__ import annotations

from launch import LaunchContext, LaunchDescription
from launch.actions import (
    DeclareLaunchArgument,
    EmitEvent,
    ExecuteProcess,
    OpaqueFunction,
    RegisterEventHandler,
)
from launch.event_handlers import OnProcessExit
from launch.events import Shutdown
from launch.substitutions import LaunchConfiguration
from launch_ros.actions import Node

from slam_dunk_bringup.backends import DEFAULT_BACKEND, KNOWN, find

# Topics saved with record:=<dir>: the backend's output, plus the recording's
# metadata so that a saved run says which recording it came from. (/slam/path
# would only repeat /slam/pose, in ever larger messages.)
RECORDED_TOPICS = ["/slam/pose", "/slam/features", "/slam/landmarks", "/recording/info"]


def _as_bool(value: str) -> bool:
    return value.strip().lower() in ("1", "true", "yes", "on")


def _launch_setup(context: LaunchContext) -> list:
    backend_id = LaunchConfiguration("backend").perform(context).strip()
    dataset_dir = LaunchConfiguration("dataset_dir").perform(context)
    rate = float(LaunchConfiguration("rate").perform(context))
    loop = _as_bool(LaunchConfiguration("loop").perform(context))
    foxglove_port = int(LaunchConfiguration("foxglove_port").perform(context))
    bridge = _as_bool(LaunchConfiguration("bridge").perform(context))
    record = LaunchConfiguration("record").perform(context).strip()
    exit_at_end = _as_bool(LaunchConfiguration("exit_at_end").perform(context))

    spec = find(backend_id)

    # With exit_at_end, the wrapper exits once the backend has processed the
    # whole input (and with an error if it couldn't), which shuts everything down.
    wrapper = Node(
        package=spec.package,
        executable=spec.executable,
        name=spec.node_name,
        output="screen",
        parameters=[
            spec.node_parameters(
                exit_when_done=exit_at_end,
                result_file=f"{record}/result.json" if record else "",
            )
        ],
    )

    player = Node(
        package="slam_dunk_player",
        executable="player_node",
        name="slam_dunk_player",
        output="screen",
        parameters=[
            {
                "dataset_dir": dataset_dir,
                "rate": rate,
                "loop": loop,
                "wait_for_topics": list(spec.wait_for_topics),
            }
        ],
    )

    actions: list = [wrapper, player]

    if bridge:
        actions.append(
            Node(
                package="foxglove_bridge",
                executable="foxglove_bridge",
                name="foxglove_bridge",
                output="screen",
                parameters=[{"port": foxglove_port}],
            )
        )

    if record:
        actions.append(
            ExecuteProcess(
                cmd=[
                    "ros2",
                    "bag",
                    "record",
                    "-s",
                    "mcap",
                    "-o",
                    f"{record}/bag",
                    *RECORDED_TOPICS,
                ],
                output="screen",
            )
        )

    # The player fails if the recording is incomplete or the backend never
    # subscribed; then there's nothing to wait for.
    actions.append(
        RegisterEventHandler(
            OnProcessExit(
                target_action=player,
                on_exit=lambda event, _context: (
                    [EmitEvent(event=Shutdown(reason="playback failed"))]
                    if event.returncode != 0
                    else []
                ),
            )
        )
    )

    if exit_at_end:
        actions.append(
            RegisterEventHandler(
                OnProcessExit(
                    target_action=wrapper,
                    on_exit=[EmitEvent(event=Shutdown(reason="backend finished"))],
                )
            )
        )

    return actions


def generate_launch_description() -> LaunchDescription:
    backend_list = ", ".join(b.id for b in KNOWN)
    return LaunchDescription(
        [
            DeclareLaunchArgument(
                "backend",
                default_value=DEFAULT_BACKEND,
                description=f"SLAM/VIO backend to run ({backend_list}).",
            ),
            DeclareLaunchArgument(
                "dataset_dir",
                description="Path to a SLAM Dunk dataset directory containing recording.yaml and bag/.",
            ),
            DeclareLaunchArgument(
                "rate",
                default_value="1.0",
                description="Playback speed multiplier (1.0 = real-time).",
            ),
            DeclareLaunchArgument(
                "loop",
                default_value="false",
                description="Whether to loop the dataset playback.",
            ),
            DeclareLaunchArgument(
                "foxglove_port",
                default_value="8765",
                description="WebSocket port for Foxglove/Lichtblick browser visualization.",
            ),
            DeclareLaunchArgument(
                "bridge",
                default_value="true",
                description="Whether to serve the topics to Lichtblick/Foxglove (foxglove_bridge).",
            ),
            DeclareLaunchArgument(
                "record",
                default_value="",
                description=(
                    "If set, a directory to save the run in: the output topics as an MCAP "
                    "bag in bag/, and with exit_at_end, result.json saying whether the run "
                    "is complete."
                ),
            ),
            DeclareLaunchArgument(
                "exit_at_end",
                default_value="false",
                description="Shut everything down once the backend finishes processing the recording.",
            ),
            OpaqueFunction(function=_launch_setup),
        ]
    )
