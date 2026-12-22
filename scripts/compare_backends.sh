#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
source "${REPO_ROOT}/scripts/_backend_image.sh"

usage() {
  cat <<USAGE
Usage: $0 <path-to-slam-dunk-dataset> [--backends openvins,orbslam3] [--rate 1.0] [--output <dir>] [--ground-truth <tum-file>] [--build | --pull]

Runs multiple SLAM backends sequentially on the same dataset, saves each run
and its log into <output>/<backend>/, exports TUM trajectories, and prints a
comparison summary table (also saved as <output>/summary.json).

  --backends      comma-separated list of backends (default: openvins,orbslam3)
                  supported: openvins, orbslam3, orbslam3-mono
  --rate          playback speed multiplier (default: 1.0)
  --output        output directory (default: ./runs/<dataset>_compare_<date>)
  --ground-truth  optional ground-truth trajectory in TUM format
  --build         build the backend image locally instead of pulling
  --pull          pull the latest pre-built backend image before running

Environment:
  SLAM_DUNK_IMAGE      Docker image to use (default ${SLAM_DUNK_IMAGE})

Example:
  $0 ./datasets/shapes_translation --backends openvins,orbslam3,orbslam3-mono --rate 0.5
USAGE
}

DATASET_ARG=""
BACKENDS_CSV="openvins,orbslam3"
PLAYBACK_RATE="1.0"
OUTPUT_DIR=""
GT_ARG=""
IMAGE_MODE="auto"

while [ "$#" -gt 0 ]; do
  case "$1" in
    -h|--help) usage; exit 0 ;;
    --backends)
      if [ "$#" -lt 2 ]; then echo "Error: --backends requires a value."; exit 1; fi
      BACKENDS_CSV="$2"; shift ;;
    --rate)
      if [ "$#" -lt 2 ]; then echo "Error: --rate requires a value."; exit 1; fi
      PLAYBACK_RATE="$2"; shift ;;
    --output)
      if [ "$#" -lt 2 ]; then echo "Error: --output requires a value."; exit 1; fi
      OUTPUT_DIR="$2"; shift ;;
    --ground-truth)
      if [ "$#" -lt 2 ]; then echo "Error: --ground-truth requires a value."; exit 1; fi
      GT_ARG="$2"; shift ;;
    --build) IMAGE_MODE="build" ;;
    --pull) IMAGE_MODE="pull" ;;
    *)
      if [ -z "${DATASET_ARG}" ]; then
        DATASET_ARG="$1"
      else
        echo "Error: unexpected argument '$1'."
        usage
        exit 1
      fi
      ;;
  esac
  shift
done

if [ -z "${DATASET_ARG}" ]; then
  usage
  exit 1
fi

DATASET_HOST_PATH="$(cd "${DATASET_ARG}" && pwd)"
DATASET_NAME="$(basename "${DATASET_HOST_PATH}")"
if [ ! -f "${DATASET_HOST_PATH}/recording.yaml" ] || [ ! -d "${DATASET_HOST_PATH}/bag" ]; then
  echo "Error: '${DATASET_HOST_PATH}' is not a SLAM Dunk dataset (missing recording.yaml or bag/)."
  exit 1
fi

GT_HOST_PATH=""
if [ -n "${GT_ARG}" ]; then
  if [ ! -f "${GT_ARG}" ]; then
    echo "Error: ground-truth file '${GT_ARG}' not found."
    exit 1
  fi
  GT_HOST_PATH="$(cd "$(dirname "${GT_ARG}")" && pwd)/$(basename "${GT_ARG}")"
fi

if [ -z "${OUTPUT_DIR}" ]; then
  OUTPUT_DIR="${REPO_ROOT}/runs/${DATASET_NAME}_compare_$(date +%Y-%m-%d_%H-%M-%S)"
fi
mkdir -p "${OUTPUT_DIR}"
OUTPUT_HOST_PATH="$(cd "${OUTPUT_DIR}" && pwd)"

IFS=',' read -r -a BACKENDS <<< "${BACKENDS_CSV}"
if [ "${#BACKENDS[@]}" -eq 0 ]; then
  echo "Error: no backends specified."
  exit 1
fi

for backend in "${BACKENDS[@]}"; do
  case "${backend}" in
    openvins|orbslam3|orbslam3-mono) ;;
    *)
      echo "Error: unknown backend '${backend}' (expected: openvins, orbslam3, orbslam3-mono)."
      exit 1
      ;;
  esac
done

if ! command -v docker >/dev/null 2>&1; then
  echo "Error: 'docker' CLI not found."
  exit 1
fi

if ! docker info >/dev/null 2>&1; then
  echo "Error: Docker daemon is not running."
  exit 1
fi

if docker info --format '{{.SecurityOptions}}' 2>/dev/null | grep -q rootless; then
  SLAM_DUNK_UID=0
  SLAM_DUNK_GID=0
else
  SLAM_DUNK_UID="$(id -u)"
  SLAM_DUNK_GID="$(id -g)"
fi

echo "============================================================"
echo " SLAM Dunk Multi-Backend Comparison"
echo " Dataset  : ${DATASET_HOST_PATH}"
echo " Backends : ${BACKENDS_CSV}"
echo " Rate     : ${PLAYBACK_RATE}x"
echo " Output   : ${OUTPUT_HOST_PATH}"
if [ -n "${GT_HOST_PATH}" ]; then
  echo " GT (TUM) : ${GT_HOST_PATH}"
fi
echo "============================================================"

ensure_backend_image "${IMAGE_MODE}"

SUCCEEDED=0
DOMAIN_ID="${ROS_DOMAIN_ID:-10}"
for backend in "${BACKENDS[@]}"; do
  case "${backend}" in
    openvins)      pkg="slam_dunk_openvins"; launch="demo.launch.py" ;;
    orbslam3)      pkg="slam_dunk_orbslam3"; launch="demo.launch.py" ;;
    orbslam3-mono) pkg="slam_dunk_orbslam3"; launch="demo_mono.launch.py" ;;
  esac

  RUN_DIR="${OUTPUT_HOST_PATH}/${backend}"
  mkdir -p "${RUN_DIR}"
  LOG_FILE="${RUN_DIR}/log.txt"
  echo ""
  echo ">>> Running ${backend} (${pkg} ${launch}) -> ${RUN_DIR}"

  set +e
  docker run --rm \
    --user "${SLAM_DUNK_UID}:${SLAM_DUNK_GID}" \
    -e "HOME=/tmp" \
    -e "ROS_LOCALHOST_ONLY=1" \
    -e "ROS_DOMAIN_ID=${DOMAIN_ID}" \
    -v "${DATASET_HOST_PATH}:/dataset:ro" \
    -v "${OUTPUT_HOST_PATH}:/output" \
    "${SLAM_DUNK_IMAGE}" \
    ros2 launch "${pkg}" "${launch}" \
      dataset_dir:=/dataset \
      rate:="${PLAYBACK_RATE}" \
      loop:=false \
      bridge:=false \
      record:="/output/${backend}" \
      exit_at_end:=true \
    2>&1 | tee "${LOG_FILE}"
  RUN_RC="${PIPESTATUS[0]}"
  set -e

  DOMAIN_ID=$(( (DOMAIN_ID + 1) % 200 ))
  if [ -f "${RUN_DIR}/result.json" ]; then
    if python3 -c 'import json, sys; sys.exit(0 if json.load(open(sys.argv[1])).get("ok") else 1)' "${RUN_DIR}/result.json"; then
      SUCCEEDED=$((SUCCEEDED + 1))
    else
      echo ">>> ${backend} reported failure (see ${RUN_DIR}/result.json and ${LOG_FILE})."
    fi
  else
    echo ">>> ${backend} exited with code ${RUN_RC} without result.json (see ${LOG_FILE})."
  fi
done

COMPARE_ARGS=(/output --dataset /dataset)
DOCKER_GT_ARGS=()
if [ -n "${GT_HOST_PATH}" ]; then
  DOCKER_GT_ARGS=(-v "${GT_HOST_PATH}:/gt.tum:ro")
  COMPARE_ARGS+=(--ground-truth /gt.tum)
fi

docker run --rm \
  --user "${SLAM_DUNK_UID}:${SLAM_DUNK_GID}" \
  -e "HOME=/tmp" \
  -e "PYTHONDONTWRITEBYTECODE=1" \
  -v "${OUTPUT_HOST_PATH}:/output" \
  -v "${DATASET_HOST_PATH}:/dataset:ro" \
  -v "${REPO_ROOT}/scripts/compare_runs.py:/tmp/compare_runs.py:ro" \
  ${DOCKER_GT_ARGS[@]+"${DOCKER_GT_ARGS[@]}"} \
  "${SLAM_DUNK_IMAGE}" \
  python3 /tmp/compare_runs.py "${COMPARE_ARGS[@]}"

echo "Saved comparison summary to ${OUTPUT_HOST_PATH}/summary.json"

if [ "${SUCCEEDED}" -eq 0 ]; then
  echo "All backends failed."
  exit 1
fi
