"""Launch the full VAMR demo stack: dataset player, OpenVINS wrapper, and Foxglove bridge."""

from launch import LaunchDescription
from launch.actions import (
    DeclareLaunchArgument,
    EmitEvent,
    ExecuteProcess,
    RegisterEventHandler,
    TimerAction,
)
from launch.conditions import IfCondition
from launch.event_handlers import OnProcessExit
from launch.events import Shutdown
from launch.substitutions import LaunchConfiguration, PythonExpression
from launch_ros.actions import Node
from launch_ros.parameter_descriptions import ParameterValue

# Topics saved with record:=<dir>: the backend's output, plus the recording's
# metadata so that a saved run says which recording it came from.
RECORDED_TOPICS = ["/slam/pose", "/slam/landmarks", "/slam/path", "/recording/info"]

# Seconds to keep running after playback ends with exit_at_end:=true, so that
# the backend can process the last messages and the recorder can write them.
DRAIN_S = 5.0


def generate_launch_description() -> LaunchDescription:
    dataset_dir = LaunchConfiguration("dataset_dir")
    rate = LaunchConfiguration("rate")
    loop = LaunchConfiguration("loop")
    foxglove_port = LaunchConfiguration("foxglove_port")
    record = LaunchConfiguration("record")
    exit_at_end = LaunchConfiguration("exit_at_end")

    player = Node(
        package="vamr_player",
        executable="player_node",
        name="vamr_player",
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
                description="Path to a VAMR dataset directory containing recording.yaml and bag/.",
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
                "record",
                default_value="",
                description="If set, record the output topics to an MCAP bag at this path.",
            ),
            DeclareLaunchArgument(
                "exit_at_end",
                default_value="false",
                description="Shut everything down a few seconds after playback ends.",
            ),
            Node(
                package="vamr_openvins",
                executable="openvins_wrapper",
                name="vamr_openvins_wrapper",
                output="screen",
            ),
            player,
            Node(
                package="foxglove_bridge",
                executable="foxglove_bridge",
                name="foxglove_bridge",
                output="screen",
                parameters=[{"port": ParameterValue(foxglove_port, value_type=int)}],
            ),
            ExecuteProcess(
                cmd=["ros2", "bag", "record", "-s", "mcap", "-o", record, *RECORDED_TOPICS],
                output="screen",
                condition=IfCondition(PythonExpression(["'", record, "' != ''"])),
            ),
            RegisterEventHandler(
                OnProcessExit(
                    target_action=player,
                    on_exit=[
                        TimerAction(
                            period=DRAIN_S,
                            actions=[EmitEvent(event=Shutdown(reason="playback finished"))],
                        )
                    ],
                ),
                condition=IfCondition(exit_at_end),
            ),
        ]
    )
