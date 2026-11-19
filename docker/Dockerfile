# The hub's web app (hub/app), built once here so that running it needs no Node.js.
FROM node:22-slim AS app
WORKDIR /app
COPY hub/app/package.json hub/app/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY hub/app/ ./
RUN npm run build

FROM ros:humble-ros-base

ENV DEBIAN_FRONTEND=noninteractive

# Core ROS 2 tools, MCAP bag storage, Foxglove/Lichtblick bridge, and OpenVINS build deps
RUN apt-get update && apt-get install -y --no-install-recommends \
    build-essential \
    cmake \
    git \
    libboost-all-dev \
    libceres-dev \
    libeigen3-dev \
    libopencv-dev \
    python3-colcon-common-extensions \
    python3-jsonschema \
    python3-numpy \
    python3-pip \
    python3-yaml \
    ros-humble-cv-bridge \
    ros-humble-foxglove-bridge \
    ros-humble-rosbag2-storage-mcap \
    ros-humble-tf2-ros \
    && rm -rf /var/lib/apt/lists/*

# Build OpenVINS (ov_core, ov_init, ov_msckf) in /opt/ov_ws
# Limit parallelism to avoid OOM on laptop Docker VMs (especially macOS arm64).
# Pinned, since the generated config depends on how this version reads it.
ARG OPENVINS_COMMIT=69488123ed9362dd44b6f28e7f4680abbff1442b
WORKDIR /opt/ov_ws/src
RUN git init -q open_vins && \
    git -C open_vins fetch -q --depth 1 https://github.com/rpng/open_vins.git ${OPENVINS_COMMIT} && \
    git -C open_vins checkout -q FETCH_HEAD

WORKDIR /opt/ov_ws
RUN apt-get update && \
    apt-get install -y --no-install-recommends python3-rosdep && \
    (rosdep init || true) && \
    rosdep update && \
    rosdep install --from-paths \
      src/open_vins/ov_core \
      src/open_vins/ov_init \
      src/open_vins/ov_msckf \
      --ignore-src -r -y && \
    rm -rf /var/lib/apt/lists/*

RUN . /opt/ros/humble/setup.sh && \
    MAKEFLAGS="-j2" colcon build \
      --parallel-workers 2 \
      --packages-select ov_core ov_init ov_msckf \
      --cmake-args -DCMAKE_BUILD_TYPE=Release && \
    rm -rf /opt/ov_ws/build /opt/ov_ws/log /opt/ov_ws/src

# Copy and build VAMR ROS 2 workspace packages
WORKDIR /opt/vamr_ws/src
COPY vamr_msgs ./vamr_msgs
COPY ros2_ws/src/vamr_player ./vamr_player
COPY ros2_ws/src/vamr_openvins ./vamr_openvins
COPY vamr_dataset/src/vamr_dataset/recording.schema.json ./vamr_player/vamr_player/recording.schema.json

WORKDIR /opt/vamr_ws
RUN . /opt/ros/humble/setup.sh && \
    . /opt/ov_ws/install/setup.sh && \
    colcon build --symlink-install

# The hub (scripts/hub.sh): its server and the built web app
COPY hub/vamr_hub /opt/vamr/hub/vamr_hub
COPY --from=app /app/dist /opt/vamr/hub/app

COPY docker/entrypoint.sh /entrypoint.sh
RUN chmod +x /entrypoint.sh

ENTRYPOINT ["/entrypoint.sh"]
CMD ["bash"]
