#!/usr/bin/env bash
# Start the hub: a web app to add recordings, process them with the backend
# and view the runs. Opens it in the browser; Ctrl-C stops it.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "${REPO_ROOT}/scripts/_backend_image.sh"
COMPOSE=(docker compose -f "${REPO_ROOT}/docker/docker-compose.yml")

usage() {
  cat <<USAGE
Usage: $0 [--no-browser] [--build | --pull]

Starts the hub on http://localhost:\${VAMR_HUB_PORT:-8080} and opens it.
Pulls the pre-built backend image on first run unless --build is passed.

  --no-browser   only print the address
  --build        build the backend image locally instead of pulling
  --pull         pull the latest pre-built backend image before starting

Environment:
  VAMR_HUB_PORT     port (default 8080)
  VAMR_HUB_LIBRARY  where runs are kept (default ./library)
  VAMR_HUB_RATE     playback speed for the backend (default 1.0; lower it if
                    this computer can't keep up)
  VAMR_IMAGE        Docker image to use (default ${VAMR_IMAGE})
USAGE
}

OPEN_BROWSER=true
IMAGE_MODE="auto"
for arg in "$@"; do
  case "${arg}" in
    -h|--help) usage; exit 0 ;;
    --no-browser) OPEN_BROWSER=false ;;
    --build) IMAGE_MODE="build" ;;
    --pull) IMAGE_MODE="pull" ;;
    *) usage; exit 1 ;;
  esac
done

if ! command -v docker >/dev/null 2>&1; then
  echo "Error: 'docker' not found. Install Docker (on macOS: OrbStack or Docker Desktop)."
  exit 1
fi
if ! docker info >/dev/null 2>&1; then
  echo "Error: the Docker daemon isn't running. Start it and try again."
  exit 1
fi

export VAMR_HUB_PORT="${VAMR_HUB_PORT:-8080}"
export VAMR_HUB_LIBRARY="${VAMR_HUB_LIBRARY:-${REPO_ROOT}/library}"
mkdir -p "${VAMR_HUB_LIBRARY}"
export VAMR_HUB_LIBRARY="$(cd "${VAMR_HUB_LIBRARY}" && pwd)"
# Run the container as the calling user, so that the library belongs to them.
# Rootless Docker already maps the container's root to the calling user.
if docker info --format '{{.SecurityOptions}}' 2>/dev/null | grep -q rootless; then
  export VAMR_UID=0 VAMR_GID=0
else
  export VAMR_UID="$(id -u)" VAMR_GID="$(id -g)"
fi

URL="http://localhost:${VAMR_HUB_PORT}"

ensure_backend_image "${IMAGE_MODE}"
"${COMPOSE[@]}" --profile hub up -d --no-build hub

stop() {
  echo
  echo "Stopping the hub..."
  "${COMPOSE[@]}" --profile hub stop hub >/dev/null
}
trap stop EXIT
trap 'exit 0' INT TERM

for _ in $(seq 1 60); do
  if curl -fsS "${URL}/api/runs" >/dev/null 2>&1; then break; fi
  if [ "$(docker inspect -f '{{.State.Running}}' vamr_hub 2>/dev/null)" != "true" ]; then
    "${COMPOSE[@]}" --profile hub logs hub
    echo "The hub didn't start (see above)."
    exit 1
  fi
  sleep 0.5
done

echo
echo "============================================================"
echo " SLAM Dunk Hub: ${URL}"
echo " Runs are kept in ${VAMR_HUB_LIBRARY}"
echo " Ctrl-C stops it."
echo "============================================================"
echo

if [ "${OPEN_BROWSER}" = true ]; then
  if command -v xdg-open >/dev/null 2>&1; then
    xdg-open "${URL}" >/dev/null 2>&1 || true
  elif command -v open >/dev/null 2>&1; then
    open "${URL}" || true
  else
    echo "Open ${URL} in your browser."
  fi
fi

"${COMPOSE[@]}" --profile hub logs -f --no-log-prefix --since 0s hub
