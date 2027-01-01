from glob import glob
import os
from setuptools import find_packages, setup

package_name = "slam_dunk_bringup"

setup(
    name=package_name,
    version="0.1.0",
    packages=find_packages(exclude=["test"]),
    data_files=[
        ("share/ament_index/resource_index/packages", ["resource/" + package_name]),
        ("share/" + package_name, ["package.xml"]),
        (os.path.join("share", package_name, "launch"), glob("launch/*.launch.py")),
    ],
    install_requires=["setuptools"],
    zip_safe=True,
    maintainer="SLAM Dunk Team",
    maintainer_email="mail@nicolabruhin.com",
    description="Backend registry and shared ROS 2 launch pipeline for SLAM Dunk.",
    license="MIT",
    tests_require=["pytest"],
)
