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
    JOBS=$(( MEM_GB / 4 )) && \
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

# Build ORB-SLAM3 headlessly (no Pangolin/OpenGL/X11) in /opt/orbslam3.
# Pinned commit for reproducible builds across amd64 and arm64.
FROM ros-build-tools AS orbslam3-builder

RUN --mount=type=cache,target=/var/cache/apt,sharing=locked \
    --mount=type=cache,target=/var/lib/apt,sharing=locked \
    apt-get update && apt-get install -y --no-install-recommends \
      git \
      libboost-serialization-dev \
      libeigen3-dev \
      libopencv-dev \
      libssl-dev \
      python3

ARG ORBSLAM3_COMMIT=4452a3c4ab75b1cde34e5505a36ec3f9edcdc4c4
WORKDIR /opt/orbslam3_src
RUN git init -q . && \
    git fetch -q --depth 1 https://github.com/UZ-SLAMLab/ORB_SLAM3.git ${ORBSLAM3_COMMIT} && \
    git checkout -q FETCH_HEAD

COPY docker/patch_orbslam3_headless.py /tmp/patch_orbslam3_headless.py
RUN python3 /tmp/patch_orbslam3_headless.py /opt/orbslam3_src && \
    rm /tmp/patch_orbslam3_headless.py

RUN MEM_GB=$(awk '/MemTotal/ {print int($2/1024/1024)}' /proc/meminfo) && \
    CPUS=$(nproc) && \
    JOBS=$(( MEM_GB / 4 )) && \
    if [ "${JOBS}" -lt 1 ]; then JOBS=1; fi && \
    if [ "${JOBS}" -gt "${CPUS}" ]; then JOBS="${CPUS}"; fi && \
    echo "Building ORB-SLAM3 with JOBS=${JOBS} (MEM_GB=${MEM_GB}, CPUS=${CPUS})" && \
    cmake -S /opt/orbslam3_src/Thirdparty/DBoW2 -B /opt/orbslam3_src/Thirdparty/DBoW2/build \
      -G Ninja -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_C_FLAGS_RELEASE="-O3 -DNDEBUG -g0" \
      -DCMAKE_CXX_FLAGS_RELEASE="-O3 -DNDEBUG -g0" && \
    cmake --build /opt/orbslam3_src/Thirdparty/DBoW2/build --parallel "${JOBS}" && \
    cmake -S /opt/orbslam3_src/Thirdparty/g2o -B /opt/orbslam3_src/Thirdparty/g2o/build \
      -G Ninja -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_C_FLAGS_RELEASE="-O3 -DNDEBUG -g0" \
      -DCMAKE_CXX_FLAGS_RELEASE="-O3 -DNDEBUG -g0" && \
    cmake --build /opt/orbslam3_src/Thirdparty/g2o/build --parallel "${JOBS}" && \
    cmake -S /opt/orbslam3_src -B /opt/orbslam3_src/build \
      -G Ninja -DCMAKE_BUILD_TYPE=Release \
      -DCMAKE_C_FLAGS_RELEASE="-O3 -DNDEBUG -g0" \
      -DCMAKE_CXX_FLAGS_RELEASE="-O3 -DNDEBUG -g0" && \
    cmake --build /opt/orbslam3_src/build --parallel "${JOBS}" && \
    mkdir -p /opt/orbslam3/lib /opt/orbslam3/include /opt/orbslam3/Vocabulary && \
    cp /opt/orbslam3_src/Thirdparty/DBoW2/lib/libDBoW2.so /opt/orbslam3/lib/ && \
    cp /opt/orbslam3_src/Thirdparty/g2o/lib/libg2o.so /opt/orbslam3/lib/ && \
    cp /opt/orbslam3_src/lib/libORB_SLAM3.so /opt/orbslam3/lib/ && \
    strip --strip-unneeded /opt/orbslam3/lib/*.so && \
    cp -r /opt/orbslam3_src/include/. /opt/orbslam3/include/ && \
    cp -r /opt/orbslam3_src/Thirdparty/DBoW2/DBoW2 /opt/orbslam3/include/ && \
    cp -r /opt/orbslam3_src/Thirdparty/DBoW2/DUtils /opt/orbslam3/include/ && \
    cp -r /opt/orbslam3_src/Thirdparty/g2o/g2o /opt/orbslam3/include/ && \
    if [ -f /opt/orbslam3_src/Thirdparty/g2o/build/g2o/config.h ]; then \
      cp /opt/orbslam3_src/Thirdparty/g2o/build/g2o/config.h /opt/orbslam3/include/g2o/config.h; \
    fi && \
    cp -r /opt/orbslam3_src/Thirdparty/Sophus/sophus /opt/orbslam3/include/ && \
    tar -xzf /opt/orbslam3_src/Vocabulary/ORBvoc.txt.tar.gz -C /opt/orbslam3/Vocabulary && \
    test -s /opt/orbslam3/Vocabulary/ORBvoc.txt && \
    rm -rf /opt/orbslam3_src

# Build SLAM Dunk ROS 2 packages in parallel with openvins-builder and orbslam3-builder.
# Do NOT use --symlink-install: only /opt/slam_dunk_ws/install is copied to runtime.
FROM ros-build-tools AS slam-dunk-builder

RUN --mount=type=cache,target=/var/cache/apt,sharing=locked \
    --mount=type=cache,target=/var/lib/apt,sharing=locked \
    apt-get update && apt-get install -y --no-install-recommends \
      libboost-serialization-dev \
      libeigen3-dev \
      libopencv-dev \
      libssl-dev \
      ros-humble-cv-bridge \
      ros-humble-geometry-msgs \
      ros-humble-nav-msgs \
      ros-humble-sensor-msgs \
      ros-humble-tf2-geometry-msgs \
      ros-humble-tf2-ros

COPY --from=orbslam3-builder /opt/orbslam3 /opt/orbslam3
# ORB-SLAM3 public headers include "Thirdparty/{DBoW2,g2o,Sophus}/..." relative to repo root.
# Copy rather than symlink so relative includes like "../../config.h" resolve inside Thirdparty/g2o.
RUN mkdir -p /opt/orbslam3/include/Thirdparty/DBoW2 /opt/orbslam3/include/Thirdparty/g2o /opt/orbslam3/include/Thirdparty/Sophus && \
    cp -r /opt/orbslam3/include/DBoW2 /opt/orbslam3/include/Thirdparty/DBoW2/DBoW2 && \
    cp -r /opt/orbslam3/include/DUtils /opt/orbslam3/include/Thirdparty/DBoW2/DUtils && \
    cp -r /opt/orbslam3/include/g2o /opt/orbslam3/include/Thirdparty/g2o/g2o && \
    cp -r /opt/orbslam3/include/sophus /opt/orbslam3/include/Thirdparty/Sophus/sophus && \
    if [ -f /opt/orbslam3/include/g2o/config.h ]; then \
      cp /opt/orbslam3/include/g2o/config.h /opt/orbslam3/include/Thirdparty/g2o/config.h; \
      cp /opt/orbslam3/include/g2o/config.h /opt/orbslam3/include/config.h; \
    else \
      printf '#ifndef G2O_CONFIG_H\n#define G2O_CONFIG_H\n#endif\n' > /opt/orbslam3/include/Thirdparty/g2o/config.h; \
      cp /opt/orbslam3/include/Thirdparty/g2o/config.h /opt/orbslam3/include/config.h; \
    fi

WORKDIR /opt/slam_dunk_ws/src
COPY slam_dunk_msgs ./slam_dunk_msgs

WORKDIR /opt/slam_dunk_ws
RUN . /opt/ros/humble/setup.sh && \
    colcon build \
      --packages-select slam_dunk_msgs \
      --cmake-args -G Ninja -DCMAKE_BUILD_TYPE=Release

WORKDIR /opt/slam_dunk_ws/src
COPY ros2_ws/src/slam_dunk_player ./slam_dunk_player
COPY ros2_ws/src/slam_dunk_bringup ./slam_dunk_bringup
COPY ros2_ws/src/slam_dunk_openvins ./slam_dunk_openvins
COPY ros2_ws/src/slam_dunk_orbslam3 ./slam_dunk_orbslam3
COPY slam_dunk_dataset/src/slam_dunk_dataset/recording.schema.json ./slam_dunk_player/slam_dunk_player/recording.schema.json

WORKDIR /opt/slam_dunk_ws
RUN . /opt/ros/humble/setup.sh && \
    . /opt/slam_dunk_ws/install/setup.sh && \
    colcon build \
      --packages-select slam_dunk_player slam_dunk_bringup slam_dunk_openvins slam_dunk_orbslam3 \
      --cmake-args -DCMAKE_BUILD_TYPE=Release && \
    rm -rf /opt/slam_dunk_ws/build /opt/slam_dunk_ws/log /opt/slam_dunk_ws/src

# Slim runtime image: only runtime libraries, ROS 2 nodes, hub, and built UI.
FROM ros:humble-ros-base AS runtime

ENV DEBIAN_FRONTEND=noninteractive

RUN --mount=type=cache,target=/var/cache/apt,sharing=locked \
    --mount=type=cache,target=/var/lib/apt/lists,sharing=locked \
    apt-get update && apt-get install -y --no-install-recommends \
      libboost-date-time1.74.0 \
      libboost-filesystem1.74.0 \
      libboost-serialization1.74.0 \
      libboost-system1.74.0 \
      libboost-thread1.74.0 \
      libceres2 \
      libssl3 \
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
COPY --from=orbslam3-builder /opt/orbslam3/lib /opt/orbslam3/lib
COPY --from=orbslam3-builder /opt/orbslam3/Vocabulary /opt/orbslam3/Vocabulary
COPY --from=slam-dunk-builder /opt/slam_dunk_ws/install /opt/slam_dunk_ws/install

RUN echo "/opt/orbslam3/lib" > /etc/ld.so.conf.d/orbslam3.conf && ldconfig

# The hub (scripts/hub.sh): its server and the built web app
COPY hub/slam_dunk_hub /opt/slam_dunk/hub/slam_dunk_hub
COPY --from=app /src/hub/app/dist /opt/slam_dunk/hub/app

COPY docker/entrypoint.sh /entrypoint.sh
RUN chmod +x /entrypoint.sh

# Verify native libraries, ROS 2 Python packages, schema file, and hub imports.
RUN . /opt/ros/humble/setup.sh && \
    . /opt/ov_ws/install/setup.sh && \
    . /opt/slam_dunk_ws/install/setup.sh && \
    test -s /opt/orbslam3/Vocabulary/ORBvoc.txt && \
    for target in \
      /opt/ov_ws/install/ov_msckf/lib/ov_msckf/run_subscribe_msckf \
      /opt/ov_ws/install/*/lib/*.so \
      /opt/orbslam3/lib/*.so \
      /opt/slam_dunk_ws/install/slam_dunk_orbslam3/lib/slam_dunk_orbslam3/orbslam3_node; do \
      if ldd "${target}" | grep -q "not found"; then \
        echo "Missing shared library for ${target}:" >&2; \
        ldd "${target}" | grep "not found" >&2; \
        exit 1; \
      fi; \
    done && \
    python3 -c "import cv2, jsonschema, numpy, pytest, rclpy, rosbag2_py, tf2_ros, yaml, slam_dunk_msgs.msg, slam_dunk_bringup.backends, slam_dunk_openvins, slam_dunk_orbslam3, slam_dunk_orbslam3.config_gen, slam_dunk_player; from slam_dunk_player.validation import _find_schema_path; assert _find_schema_path().is_file(); assert [b.id for b in slam_dunk_bringup.backends.backends()] == [b.id for b in slam_dunk_bringup.backends.KNOWN]" && \
    PYTHONPATH="/opt/slam_dunk/hub:${PYTHONPATH}" python3 -c "import slam_dunk_hub.backends, slam_dunk_hub.library, slam_dunk_hub.server, slam_dunk_hub.viewer_file; assert slam_dunk_hub.backends.backends()"

ENTRYPOINT ["/entrypoint.sh"]
CMD ["bash"]
