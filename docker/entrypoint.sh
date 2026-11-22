#!/usr/bin/env bash
set -e

source /opt/ros/humble/setup.bash
if [ -f /opt/ov_ws/install/setup.bash ]; then
  source /opt/ov_ws/install/setup.bash
fi
if [ -f /opt/vamr_ws/install/setup.bash ]; then
  source /opt/vamr_ws/install/setup.bash
fi

exec "$@"
