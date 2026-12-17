from setuptools import find_packages, setup

package_name = "vamr_player"

setup(
    name=package_name,
    version="0.1.0",
    packages=find_packages(exclude=["test"]),
    data_files=[
        ("share/ament_index/resource_index/packages", ["resource/" + package_name]),
        ("share/" + package_name, ["package.xml"]),
    ],
    package_data={package_name: ["recording.schema.json"]},
    install_requires=["setuptools", "pyyaml", "jsonschema"],
    zip_safe=True,
    maintainer="SLAM Dunk Team",
    maintainer_email="vamr@uzh.ch",
    description="Replays VAMR datasets (recording.yaml + MCAP rosbag2).",
    license="MIT",
    tests_require=["pytest"],
    entry_points={
        "console_scripts": [
            "player_node = vamr_player.player_node:main",
        ],
    },
)
