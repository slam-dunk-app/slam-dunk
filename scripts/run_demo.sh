#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

if [ "$#" -lt 1 ]; then
  echo "Usage: $0 <path-to-vamr-dataset> [playback-rate]"
  echo ""
  echo "Example:"
  echo "  $0 ./datasets/2026-11-13_14-32-05 1.0"
  exit 1
fi

DATASET_HOST_PATH="$(cd "$1" && pwd)"
PLAYBACK_RATE="${2:-1.0}"

if [ ! -f "${DATASET_HOST_PATH}/recording.yaml" ]; then
  echo "Error: '${DATASET_HOST_PATH}/recording.yaml' not found."
  exit 1
fi

if [ ! -d "${DATASET_HOST_PATH}/bag" ]; then
  echo "Error: '${DATASET_HOST_PATH}/bag' directory not found."
  exit 1
fi

if ! command -v docker >/dev/null 2>&1; then
  echo "Error: 'docker' CLI not found."
  echo "On macOS, install OrbStack (recommended: 'brew install --cask orbstack') or Docker Desktop."
  exit 1
fi

if ! docker info >/dev/null 2>&1; then
  echo "Error: Docker daemon is not running. Start OrbStack or Docker Desktop and retry."
  exit 1
fi

DATASET_PARENT="$(dirname "${DATASET_HOST_PATH}")"
DATASET_NAME="$(basename "${DATASET_HOST_PATH}")"

export VAMR_DATASET_DIR="${DATASET_PARENT}"
export DATASET_PATH="/datasets/${DATASET_NAME}"
export PLAYBACK_RATE

echo "============================================================"
echo " VAMR Backend Demo (Dataset Player + OpenVINS + Lichtblick)"
echo " Dataset : ${DATASET_HOST_PATH}"
echo " Rate    : ${PLAYBACK_RATE}x"
echo " Viewer  : Open https://app.lichtblick.dev (or Foxglove)"
echo "           Connect -> Foxglove WebSocket -> ws://localhost:8765"
echo "============================================================"

docker compose -f "${REPO_ROOT}/docker/docker-compose.yml" up --build
