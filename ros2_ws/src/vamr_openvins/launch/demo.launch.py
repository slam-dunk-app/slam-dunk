"""Launch the full VAMR demo stack: dataset player, OpenVINS wrapper, and Foxglove bridge."""

from launch import LaunchDescription
from launch.actions import DeclareLaunchArgument
from launch.substitutions import LaunchConfiguration
from launch_ros.actions import Node
from launch_ros.parameter_descriptions import ParameterValue


def generate_launch_description() -> LaunchDescription:
    dataset_dir = LaunchConfiguration("dataset_dir")
    rate = LaunchConfiguration("rate")
    loop = LaunchConfiguration("loop")
    foxglove_port = LaunchConfiguration("foxglove_port")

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
            Node(
                package="vamr_openvins",
                executable="openvins_wrapper",
                name="vamr_openvins_wrapper",
                output="screen",
            ),
            Node(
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
            ),
            Node(
                package="foxglove_bridge",
                executable="foxglove_bridge",
                name="foxglove_bridge",
                output="screen",
                parameters=[{"port": ParameterValue(foxglove_port, value_type=int)}],
            ),
        ]
    )
