#!/usr/bin/env bash
# Run the ROS 2 packages' unit tests inside the backend's Docker image, with the
# Python packages the nodes actually run with (ROS 2 Humble / Ubuntu 22.04).
# The tests import the packages from this checkout; the ROS environment is not
# sourced, so the image's installed copies don't shadow them.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "${REPO_ROOT}/scripts/_backend_image.sh"

usage() {
  cat <<USAGE
Usage: $0 [--build | --pull] [pytest-args...]

Runs the ROS 2 and hub unit tests inside the backend Docker image.

  --build   build the backend image locally before running tests
  --pull    pull the latest pre-built backend image before running tests

Environment:
  SLAM_DUNK_IMAGE  Docker image to test against (default ${SLAM_DUNK_IMAGE})
USAGE
}

IMAGE_MODE="auto"
PYTEST_ARGS=()
while [ "$#" -gt 0 ]; do
  case "$1" in
    -h|--help) usage; exit 0 ;;
    --build) IMAGE_MODE="build" ;;
    --pull) IMAGE_MODE="pull" ;;
    *) PYTEST_ARGS+=("$1") ;;
  esac
  shift
done

ensure_backend_image "${IMAGE_MODE}"

docker run --rm \
  -v "${REPO_ROOT}:/repo:ro" -w /repo \
  -e PYTHONDONTWRITEBYTECODE=1 \
  -e PYTHONPATH=ros2_ws/src/slam_dunk_player:ros2_ws/src/slam_dunk_bringup:ros2_ws/src/slam_dunk_openvins:ros2_ws/src/slam_dunk_orbslam3:hub:scripts \
  --entrypoint python3 \
  "${SLAM_DUNK_IMAGE}" \
  -m pytest -p no:cacheprovider ${PYTEST_ARGS[@]+"${PYTEST_ARGS[@]}"} ros2_ws/src/slam_dunk_player/test ros2_ws/src/slam_dunk_bringup/test ros2_ws/src/slam_dunk_openvins/test ros2_ws/src/slam_dunk_orbslam3/test hub/test scripts/tests
