from glob import glob
import os
from setuptools import find_packages, setup

package_name = "vamr_openvins"

setup(
    name=package_name,
    version="0.1.0",
    packages=find_packages(exclude=["test"]),
    data_files=[
        ("share/ament_index/resource_index/packages", ["resource/" + package_name]),
        ("share/" + package_name, ["package.xml"]),
        (os.path.join("share", package_name, "launch"), glob("launch/*.launch.py")),
    ],
    install_requires=["setuptools", "pyyaml", "numpy"],
    zip_safe=True,
    maintainer="SLAM Dunk Team",
    maintainer_email="vamr@uzh.ch",
    description="OpenVINS wrapper implementing docs/backend-interface.md.",
    license="MIT",
    tests_require=["pytest"],
    entry_points={
        "console_scripts": [
            "openvins_wrapper = vamr_openvins.wrapper_node:main",
        ],
    },
)
