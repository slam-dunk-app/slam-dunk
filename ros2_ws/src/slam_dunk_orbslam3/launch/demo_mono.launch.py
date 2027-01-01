"""Backwards-compatible launch wrapper delegating to slam_dunk_bringup (backend:=orbslam3-mono)."""

from ament_index_python.packages import get_package_share_directory
from launch import LaunchDescription
from launch.actions import DeclareLaunchArgument, IncludeLaunchDescription
from launch.launch_description_sources import PythonLaunchDescriptionSource
from launch.substitutions import LaunchConfiguration, PathJoinSubstitution


def generate_launch_description() -> LaunchDescription:
    bringup_launch = PathJoinSubstitution(
        [get_package_share_directory("slam_dunk_bringup"), "launch", "run.launch.py"]
    )
    return LaunchDescription(
        [
            DeclareLaunchArgument("dataset_dir"),
            DeclareLaunchArgument("rate", default_value="1.0"),
            DeclareLaunchArgument("loop", default_value="false"),
            DeclareLaunchArgument("foxglove_port", default_value="8765"),
            DeclareLaunchArgument("bridge", default_value="true"),
            DeclareLaunchArgument("record", default_value=""),
            DeclareLaunchArgument("exit_at_end", default_value="false"),
            IncludeLaunchDescription(
                PythonLaunchDescriptionSource(bringup_launch),
                launch_arguments={
                    "backend": "orbslam3-mono",
                    "dataset_dir": LaunchConfiguration("dataset_dir"),
                    "rate": LaunchConfiguration("rate"),
                    "loop": LaunchConfiguration("loop"),
                    "foxglove_port": LaunchConfiguration("foxglove_port"),
                    "bridge": LaunchConfiguration("bridge"),
                    "record": LaunchConfiguration("record"),
                    "exit_at_end": LaunchConfiguration("exit_at_end"),
                }.items(),
            ),
        ]
    )
