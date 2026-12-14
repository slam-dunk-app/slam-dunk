# syntax=docker/dockerfile:1

# The hub's web app (hub/app), built once on the host architecture so that
# running it needs no Node.js and cross-arch builds avoid QEMU overhead.
FROM --platform=$BUILDPLATFORM node:22-slim AS app
# The repository's layout: the web app imports its icons from design/.
WORKDIR /src/hub/app
COPY hub/app/package.json hub/app/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm \
    npm ci --no-audit --no-fund
COPY hub/app/ ./
COPY design/icons /src/design/icons
COPY design/app-icon/mark-dark.svg design/app-icon/favicon.svg /src/design/app-icon/
RUN npm run build

# Shared ROS 2 C++/colcon toolchain used by both builder stages in parallel.
FROM ros:humble-ros-base AS ros-build-tools

ENV DEBIAN_FRONTEND=noninteractive

RUN rm -f /etc/apt/apt.conf.d/docker-clean && \
    printf 'Binary::apt::APT::Keep-Downloaded-Packages "true";\n' > /etc/apt/apt.conf.d/keep-cache

RUN --mount=type=cache,target=/var/cache/apt,sharing=locked \
    --mount=type=cache,target=/var/lib/apt,sharing=locked \
    apt-get update && apt-get install -y --no-install-recommends \
      build-essential \
      cmake \
      ninja-build \
      python3-colcon-common-extensions

# Build OpenVINS (ov_core, ov_init, ov_msckf) in /opt/ov_ws.
# Pinned, since the generated config depends on how this version reads it.
FROM ros-build-tools AS openvins-builder

RUN --mount=type=cache,target=/var/cache/apt,sharing=locked \
    --mount=type=cache,target=/var/lib/apt,sharing=locked \
    apt-get update && apt-get install -y --no-install-recommends \
      git \
      libboost-date-time-dev \
      libboost-filesystem-dev \
      libboost-system-dev \
      libboost-thread-dev \
      libceres-dev \
      libeigen3-dev \
      libopencv-dev \
      ros-humble-cv-bridge \
      ros-humble-image-transport \
      ros-humble-tf2-geometry-msgs \
      ros-humble-tf2-ros

ARG OPENVINS_COMMIT=69488123ed9362dd44b6f28e7f4680abbff1442b
WORKDIR /opt/ov_ws/src
RUN git init -q open_vins && \
    git -C open_vins fetch -q --depth 1 https://github.com/rpng/open_vins.git ${OPENVINS_COMMIT} && \
    git -C open_vins checkout -q FETCH_HEAD

# Scale Ninja jobs safely with available RAM (~3 GB/job for Ceres+Eigen C++
# templates) and CPU count to avoid OOM on laptop Docker VMs while saturating
# beefier CI builders. CMake Ninja job pools enforce the cap even when colcon
# invokes Ninja with all CPUs. Passing -g0 in CMAKE_CXX_FLAGS_RELEASE overrides
# OpenVINS's hardcoded -g3.
WORKDIR /opt/ov_ws
RUN . /opt/ros/humble/setup.sh && \
    MEM_GB=$(awk '/MemTotal/ {print int($2/1024/1024)}' /proc/meminfo) && \
    CPUS=$(nproc) && \
    JOBS=$(( MEM_GB / 3 )) && \
    if [ "${JOBS}" -lt 1 ]; then JOBS=1; fi && \
    if [ "${JOBS}" -gt "${CPUS}" ]; then JOBS="${CPUS}"; fi && \
    echo "Building OpenVINS with JOBS=${JOBS} (MEM_GB=${MEM_GB}, CPUS=${CPUS})" && \
    colcon build \
      --parallel-workers 1 \
      --packages-select ov_core ov_init ov_msckf \
      --cmake-args \
        -G Ninja \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_CXX_FLAGS_RELEASE="-O3 -DNDEBUG -g0" \
        -DCMAKE_JOB_POOLS="compile=${JOBS};link=1" \
        -DCMAKE_JOB_POOL_COMPILE=compile \
        -DCMAKE_JOB_POOL_LINK=link \
        -DDISABLE_MATPLOTLIB=ON && \
    rm -rf /opt/ov_ws/build /opt/ov_ws/log /opt/ov_ws/src \
      /opt/ov_ws/install/*/include \
      /opt/ov_ws/install/ov_core/lib/ov_core/test_webcam \
      /opt/ov_ws/install/ov_core/lib/ov_core/test_profile \
      /opt/ov_ws/install/ov_init/lib/ov_init/test_simulation \
      /opt/ov_ws/install/ov_init/lib/ov_init/test_dynamic_mle \
      /opt/ov_ws/install/ov_init/lib/ov_init/test_dynamic_init \
      /opt/ov_ws/install/ov_msckf/lib/ov_msckf/run_simulation \
      /opt/ov_ws/install/ov_msckf/lib/ov_msckf/test_sim_meas \
      /opt/ov_ws/install/ov_msckf/lib/ov_msckf/test_sim_repeat && \
    strip --strip-unneeded /opt/ov_ws/install/*/lib/*.so && \
    strip --strip-all /opt/ov_ws/install/ov_msckf/lib/ov_msckf/run_subscribe_msckf

# Build VAMR ROS 2 packages in parallel with openvins-builder.
# Do NOT use --symlink-install: only /opt/vamr_ws/install is copied to runtime.
FROM ros-build-tools AS vamr-builder

WORKDIR /opt/vamr_ws/src
COPY vamr_msgs ./vamr_msgs

WORKDIR /opt/vamr_ws
RUN . /opt/ros/humble/setup.sh && \
    colcon build \
      --packages-select vamr_msgs \
      --cmake-args -G Ninja -DCMAKE_BUILD_TYPE=Release

WORKDIR /opt/vamr_ws/src
COPY ros2_ws/src/vamr_player ./vamr_player
COPY ros2_ws/src/vamr_openvins ./vamr_openvins
COPY vamr_dataset/src/vamr_dataset/recording.schema.json ./vamr_player/vamr_player/recording.schema.json

WORKDIR /opt/vamr_ws
RUN . /opt/ros/humble/setup.sh && \
    . /opt/vamr_ws/install/setup.sh && \
    colcon build --packages-select vamr_player vamr_openvins && \
    rm -rf /opt/vamr_ws/build /opt/vamr_ws/log /opt/vamr_ws/src

# Slim runtime image: only runtime libraries, ROS 2 nodes, hub, and built UI.
FROM ros:humble-ros-base AS runtime

ENV DEBIAN_FRONTEND=noninteractive

RUN --mount=type=cache,target=/var/cache/apt,sharing=locked \
    --mount=type=cache,target=/var/lib/apt/lists,sharing=locked \
    apt-get update && apt-get install -y --no-install-recommends \
      libboost-date-time1.74.0 \
      libboost-filesystem1.74.0 \
      libboost-system1.74.0 \
      libboost-thread1.74.0 \
      libceres2 \
      python3-jsonschema \
      python3-numpy \
      python3-opencv \
      python3-pytest \
      python3-yaml \
      ros-humble-cv-bridge \
      ros-humble-foxglove-bridge \
      ros-humble-image-transport \
      ros-humble-rosbag2-storage-mcap \
      ros-humble-tf2-geometry-msgs \
      ros-humble-tf2-ros

COPY --from=openvins-builder /opt/ov_ws/install /opt/ov_ws/install
COPY --from=vamr-builder /opt/vamr_ws/install /opt/vamr_ws/install

# The hub (scripts/hub.sh): its server and the built web app
COPY hub/vamr_hub /opt/vamr/hub/vamr_hub
COPY --from=app /src/hub/app/dist /opt/vamr/hub/app

COPY docker/entrypoint.sh /entrypoint.sh
RUN chmod +x /entrypoint.sh

# Verify native libraries, ROS 2 Python packages, schema file, and hub imports.
RUN . /opt/ros/humble/setup.sh && \
    . /opt/ov_ws/install/setup.sh && \
    . /opt/vamr_ws/install/setup.sh && \
    for target in \
      /opt/ov_ws/install/ov_msckf/lib/ov_msckf/run_subscribe_msckf \
      /opt/ov_ws/install/*/lib/*.so; do \
      if ldd "${target}" | grep -q "not found"; then \
        echo "Missing shared library for ${target}:" >&2; \
        ldd "${target}" | grep "not found" >&2; \
        exit 1; \
      fi; \
    done && \
    python3 -c "import cv2, jsonschema, numpy, pytest, rclpy, rosbag2_py, tf2_ros, yaml, vamr_msgs.msg, vamr_openvins, vamr_player; from vamr_player.validation import _find_schema_path; assert _find_schema_path().is_file()" && \
    PYTHONPATH="/opt/vamr/hub:${PYTHONPATH}" python3 -c "import vamr_hub.library, vamr_hub.server, vamr_hub.viewer_file"

ENTRYPOINT ["/entrypoint.sh"]
CMD ["bash"]
