#!/usr/bin/env bash
set -e

source /opt/ros/humble/setup.bash
if [ -f /opt/ov_ws/install/setup.bash ]; then
  source /opt/ov_ws/install/setup.bash
fi
if [ -f /opt/slam_dunk_ws/install/setup.bash ]; then
  source /opt/slam_dunk_ws/install/setup.bash
fi

exec "$@"
