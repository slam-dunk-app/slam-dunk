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

Starts the hub on http://localhost:\${SLAM_DUNK_HUB_PORT:-8080} and opens it.
Pulls the pre-built backend image on first run unless --build is passed.

  --no-browser   only print the address
  --build        build the backend image locally instead of pulling
  --pull         pull the latest pre-built backend image before starting

Environment:
  SLAM_DUNK_HUB_PORT     port (default 8080)
  SLAM_DUNK_HUB_LIBRARY  where runs are kept (default ./library)
  SLAM_DUNK_HUB_RATE     playback speed for the backend (default 1.0; lower it if
                    this computer can't keep up)
  SLAM_DUNK_IMAGE        Docker image to use (default ${SLAM_DUNK_IMAGE})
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

export SLAM_DUNK_HUB_PORT="${SLAM_DUNK_HUB_PORT:-8080}"
export SLAM_DUNK_HUB_LIBRARY="${SLAM_DUNK_HUB_LIBRARY:-${REPO_ROOT}/library}"
mkdir -p "${SLAM_DUNK_HUB_LIBRARY}"
export SLAM_DUNK_HUB_LIBRARY="$(cd "${SLAM_DUNK_HUB_LIBRARY}" && pwd)"
# Run the container as the calling user, so that the library belongs to them.
# Rootless Docker already maps the container's root to the calling user.
if docker info --format '{{.SecurityOptions}}' 2>/dev/null | grep -q rootless; then
  export SLAM_DUNK_UID=0 SLAM_DUNK_GID=0
else
  export SLAM_DUNK_UID="$(id -u)" SLAM_DUNK_GID="$(id -g)"
fi

URL="http://localhost:${SLAM_DUNK_HUB_PORT}"
# The name phones show for this laptop.
export SLAM_DUNK_HUB_NAME="${SLAM_DUNK_HUB_NAME:-$(hostname 2>/dev/null || uname -n)}"

# The hub finds the phone at this laptop's gateway: the laptop is on the
# phone's hotspot, so the phone is its router. The container can't see the
# laptop's network, so report it every 2 s in the library.
network_json() {
  local entries="" gw dev metered vpn via
  if command -v ip >/dev/null 2>&1; then
    while read -r gw dev; do
      [ -n "${gw}" ] || continue
      metered=null
      if command -v nmcli >/dev/null 2>&1; then
        case "$(nmcli -t -f GENERAL.METERED dev show "${dev}" 2>/dev/null)" in
          *yes*) metered=true ;;
          *no*) metered=false ;;
        esac
      fi
      # A VPN that takes all traffic routes the gateway through itself.
      via="$(ip route get "${gw}" 2>/dev/null | sed -n 's/.* dev \([^ ]*\).*/\1/p' | head -n1)"
      vpn=false
      if [ -n "${via}" ] && [ "${via}" != "${dev}" ]; then vpn=true; fi
      if ip -d link show dev "${dev}" 2>/dev/null | grep -qE '\b(tun|wireguard|ppp)\b'; then vpn=true; fi
      entries="${entries:+${entries},}{\"ip\":\"${gw}\",\"dev\":\"${dev}\",\"metered\":${metered},\"vpn\":${vpn}}"
    done < <(ip -4 route show default 2>/dev/null | sed -n 's/^default via \([^ ]*\) dev \([^ ]*\).*/\1 \2/p')
  elif command -v route >/dev/null 2>&1; then
    # macOS
    gw="$(route -n get default 2>/dev/null | awk '/gateway:/ {print $2}')"
    dev="$(route -n get default 2>/dev/null | awk '/interface:/ {print $2}')"
    if [ -n "${gw}" ]; then entries="{\"ip\":\"${gw}\",\"dev\":\"${dev}\"}"; fi
  fi
  printf '{"time":%s,"gateways":[%s]}\n' "$(date +%s)" "${entries}"
}

report_network() {
  local target="${SLAM_DUNK_HUB_LIBRARY}/.network.json"
  while true; do
    network_json > "${target}.tmp" && mv "${target}.tmp" "${target}"
    sleep 2
  done
}

ensure_backend_image "${IMAGE_MODE}"
"${COMPOSE[@]}" --profile hub up -d --no-build hub

report_network &
REPORTER=$!

stop() {
  kill "${REPORTER}" 2>/dev/null || true
  echo
  echo "Stopping the hub..."
  "${COMPOSE[@]}" --profile hub stop hub >/dev/null
}
trap stop EXIT
trap 'exit 0' INT TERM

for _ in $(seq 1 60); do
  if curl -fsS "${URL}/api/recordings" >/dev/null 2>&1; then break; fi
  if [ "$(docker inspect -f '{{.State.Running}}' slam_dunk_hub 2>/dev/null)" != "true" ]; then
    "${COMPOSE[@]}" --profile hub logs hub
    echo "The hub didn't start (see above)."
    exit 1
  fi
  sleep 0.5
done

echo
echo "============================================================"
echo " SLAM Dunk Hub: ${URL}"
echo " Recordings and runs are kept in ${SLAM_DUNK_HUB_LIBRARY}"
echo " To pair a phone, connect this laptop to the phone's hotspot."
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
