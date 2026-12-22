"""Launch the full SLAM Dunk demo stack: dataset player, OpenVINS wrapper, and Foxglove bridge."""

from launch import LaunchDescription
from launch.actions import (
    DeclareLaunchArgument,
    EmitEvent,
    ExecuteProcess,
    RegisterEventHandler,
)
from launch.conditions import IfCondition
from launch.event_handlers import OnProcessExit
from launch.events import Shutdown
from launch.substitutions import LaunchConfiguration, PythonExpression
from launch_ros.actions import Node
from launch_ros.parameter_descriptions import ParameterValue

# Topics saved with record:=<dir>: the backend's output, plus the recording's
# metadata so that a saved run says which recording it came from. (/slam/path
# would only repeat /slam/pose, in ever larger messages.)
RECORDED_TOPICS = ["/slam/pose", "/slam/features", "/slam/landmarks", "/recording/info"]



def generate_launch_description() -> LaunchDescription:
    dataset_dir = LaunchConfiguration("dataset_dir")
    rate = LaunchConfiguration("rate")
    loop = LaunchConfiguration("loop")
    foxglove_port = LaunchConfiguration("foxglove_port")
    bridge = LaunchConfiguration("bridge")
    record = LaunchConfiguration("record")
    exit_at_end = LaunchConfiguration("exit_at_end")

    # With exit_at_end, the wrapper exits once OpenVINS has processed the whole
    # input (and with an error if it couldn't), which shuts everything down.
    wrapper = Node(
        package="slam_dunk_openvins",
        executable="openvins_wrapper",
        name="slam_dunk_openvins_wrapper",
        output="screen",
        parameters=[
            {
                "exit_when_done": ParameterValue(exit_at_end, value_type=bool),
                "result_file": PythonExpression(
                    ["'", record, "/result.json' if '", record, "' else ''"]
                ),
            }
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
                "rate": ParameterValue(rate, value_type=float),
                "loop": ParameterValue(loop, value_type=bool),
            }
        ],
    )

    return LaunchDescription(
        [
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
                description="Shut everything down a few seconds after playback ends.",
            ),
            wrapper,
            player,
            Node(
                package="foxglove_bridge",
                executable="foxglove_bridge",
                name="foxglove_bridge",
                output="screen",
                parameters=[{"port": ParameterValue(foxglove_port, value_type=int)}],
                condition=IfCondition(bridge),
            ),
            ExecuteProcess(
                cmd=["ros2", "bag", "record", "-s", "mcap", "-o", [record, "/bag"], *RECORDED_TOPICS],
                output="screen",
                condition=IfCondition(PythonExpression(["'", record, "' != ''"])),
            ),
            # The player fails if the recording is incomplete or the backend never
            # subscribed; then there's nothing to wait for.
            RegisterEventHandler(
                OnProcessExit(
                    target_action=player,
                    on_exit=lambda event, _context: (
                        [EmitEvent(event=Shutdown(reason="playback failed"))]
                        if event.returncode != 0
                        else []
                    ),
                )
            ),
            RegisterEventHandler(
                OnProcessExit(
                    target_action=wrapper,
                    on_exit=[EmitEvent(event=Shutdown(reason="backend finished"))],
                ),
                condition=IfCondition(exit_at_end),
            ),
        ]
    )
