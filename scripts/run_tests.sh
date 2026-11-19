#!/usr/bin/env bash
# Run the ROS 2 packages' unit tests inside the backend's Docker image, with the
# Python packages the nodes actually run with (ROS 2 Humble / Ubuntu 22.04).
# The tests import the packages from this checkout; the ROS environment is not
# sourced, so the image's installed copies don't shadow them.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IMAGE="vamr-ros2-backend:humble"

if ! docker image inspect "${IMAGE}" >/dev/null 2>&1; then
  docker compose -f "${REPO_ROOT}/docker/docker-compose.yml" build
fi

docker run --rm \
  -v "${REPO_ROOT}:/repo:ro" -w /repo \
  -e PYTHONDONTWRITEBYTECODE=1 \
  -e PYTHONPATH=ros2_ws/src/vamr_player:ros2_ws/src/vamr_openvins:hub \
  --entrypoint python3 \
  "${IMAGE}" \
  -m pytest -p no:cacheprovider "$@" ros2_ws/src/vamr_player/test ros2_ws/src/vamr_openvins/test hub/test
