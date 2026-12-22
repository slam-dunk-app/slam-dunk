# Shared Docker image resolution (pull-first with local BuildKit fallback).
# Sourced by scripts/hub.sh, scripts/run_demo.sh, and scripts/run_tests.sh;
# requires REPO_ROOT to be set by the caller.

export SLAM_DUNK_IMAGE="${SLAM_DUNK_IMAGE:-ghcr.io/slam-dunk-app/slam-dunk:latest}"
export DOCKER_BUILDKIT=1
export COMPOSE_DOCKER_CLI_BUILD=1

_backend_arch() {
  case "$(uname -m)" in
    x86_64|amd64) echo "amd64" ;;
    arm64|aarch64) echo "arm64" ;;
    *) echo "" ;;
  esac
}

_backend_cache_ref() {
  local arch repo
  arch="$(_backend_arch)"
  if [ -z "${arch}" ]; then
    return 0
  fi
  repo="${SLAM_DUNK_IMAGE}"
  if [[ "${repo##*/}" == *:* ]]; then
    repo="${repo%:*}"
  fi
  if [[ "${repo}" == *.*/* ]]; then
    echo "${repo}:buildcache-${arch}"
  fi
}

build_backend_image() {
  local cache_ref cache_args=()
  echo "Building backend image (${SLAM_DUNK_IMAGE})..."
  if docker buildx version >/dev/null 2>&1; then
    cache_ref="$(_backend_cache_ref)"
    if [ -n "${cache_ref}" ] && docker manifest inspect "${cache_ref}" >/dev/null 2>&1; then
      cache_args=(--cache-from "type=registry,ref=${cache_ref}")
    fi
    docker buildx build \
      --load \
      --file "${REPO_ROOT}/docker/Dockerfile" \
      --tag "${SLAM_DUNK_IMAGE}" \
      ${cache_args[@]+"${cache_args[@]}"} \
      "${REPO_ROOT}"
  else
    docker compose -f "${REPO_ROOT}/docker/docker-compose.yml" build slam_dunk_backend
  fi
}

ensure_backend_image() {
  local mode="${1:-auto}"
  if [ "${mode}" = "auto" ] && [ "${SLAM_DUNK_BUILD:-0}" = "1" ]; then
    mode="build"
  fi

  case "${mode}" in
    build)
      build_backend_image
      ;;
    pull)
      echo "Pulling backend image (${SLAM_DUNK_IMAGE})..."
      docker pull "${SLAM_DUNK_IMAGE}"
      ;;
    auto)
      if docker image inspect "${SLAM_DUNK_IMAGE}" >/dev/null 2>&1; then
        if command -v git >/dev/null 2>&1 && \
           git -C "${REPO_ROOT}" rev-parse --is-inside-work-tree >/dev/null 2>&1 && \
           [ -n "$(git -C "${REPO_ROOT}" status --porcelain -- \
             docker ros2_ws hub slam_dunk_msgs slam_dunk_dataset/src/slam_dunk_dataset/recording.schema.json 2>/dev/null)" ]; then
          echo "Note: local backend files have uncommitted changes; pass --build to rebuild ${SLAM_DUNK_IMAGE}."
        fi
        return 0
      fi
      echo "Pulling pre-built backend image (${SLAM_DUNK_IMAGE})..."
      if ! docker pull "${SLAM_DUNK_IMAGE}"; then
        echo "Pre-built image unavailable (${SLAM_DUNK_IMAGE}); building locally instead..." >&2
        build_backend_image
      fi
      ;;
    *)
      echo "Unknown image mode: ${mode}" >&2
      return 1
      ;;
  esac
}
