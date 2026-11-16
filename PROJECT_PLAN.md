# Zero-Friction Smartphone VIO/SLAM — Project Master Plan & Reference

> **Course**: Vision Algorithms for Mobile Robotics (VAMR) — UZH  
> **Mission**: *"It's 2026 — why can't I just record a dataset with my smartphone and demonstrate visual odometry/SLAM in five minutes?"*  
> **Core Deliverable**: A zero-friction, demonstration-oriented repository and pipeline that allows anyone with a smartphone and a laptop to record, calibrate, stream/process data, and benchmark state-of-the-art V(I)O/SLAM backends out-of-the-box.

---

## Table of Contents
1. [Project Overview & Core Philosophy](#1-project-overview--core-philosophy)
2. [High-Level Architecture](#2-high-level-architecture)
3. [Component Deep-Dive](#3-component-deep-dive)
   - [3.1 Frontend: Phone Data Capture (The "Dumb Sensor")](#31-frontend-phone-data-capture-the-dumb-sensor)
   - [3.2 Bridge & Transport Layer (QR Code Pairing & Ingestion)](#32-bridge--transport-layer-qr-code-pairing--ingestion)
   - [3.3 Laptop Environment (Dockerized ROS 2 Stack)](#33-laptop-environment-dockerized-ros-2-stack)
   - [3.4 Calibration Subsystem (Kalibr)](#34-calibration-subsystem-kalibr)
   - [3.5 VIO/SLAM Backends & Benchmark Engine](#35-vioslam-backends--benchmark-engine)
4. [Critical Technical Challenges & Mitigation](#4-critical-technical-challenges--mitigation)
5. [Development Phases & Checklist](#5-development-phases--checklist)
6. [Comprehensive Reference & Prior Art Directory](#6-comprehensive-reference--prior-art-directory)
7. [Context & Guidelines for AI/LLM Assistants](#7-context--guidelines-for-aillm-assistants)

---

## 1. Project Overview & Core Philosophy

### The Goal
Eliminate the steep setup barrier of mobile Visual-Inertial Odometry (VIO) and Simultaneous Localization and Mapping (SLAM). The user experience should be:
1. **Laptop**: Run `docker compose up` (or a single setup script). A web dashboard opens with a QR code.
2. **Phone**: Scan the QR code or open a companion app/web-app.
3. **Action**: Calibrate (or select a pre-calibrated phone profile), then record/stream.
4. **Result**: Within minutes, see a 3D trajectory and sparse/dense map rendered in real-time or from recorded sequences, with the ability to switch between backends (OpenVINS, ORB-SLAM3, VINS-Mono).

### Design Principles
- **Phone as a Dumb Sensor**: The phone only collects and transmits high-fidelity sensor data (camera frames with fixed exposure/focus and monotonic hardware timestamps, plus 200–500 Hz IMU readings). No heavy compute on the mobile device.
- **Laptop-Agnostic Setup**: Entire robotics and SLAM toolchain encapsulated inside containerized ROS 2 (supporting macOS Apple Silicon / Linux x86_64).
- **Two-Tier Operation**:
  - **Tier 1 (Reliable Baseline)**: Record on phone $\rightarrow$ transfer dataset bundle (e.g., via local HTTP upload) $\rightarrow$ convert to `rosbag2` $\rightarrow$ replay through SLAM pipeline. Zero packet loss, deterministic evaluation.
  - **Tier 2 (Real-Time Live Demo)**: Low-latency streaming over local Wi-Fi (WebSockets / WebRTC / UDP) feeding directly into ROS 2 topics for live trajectory rendering.
- **Swappable Backends for Evaluation**: Standardized ROS 2 message interface (`sensor_msgs/msg/Image`, `sensor_msgs/msg/Imu`) allowing seamless comparison between filter-based and optimization-based VIO algorithms.

---

## 2. High-Level Architecture

```mermaid
flowchart TD
    subgraph MobileDevice ["Mobile Device (iOS / Android)"]
        Cam["Camera Sensor\n- Locked focus/exposure\n- Hardware timestamps\n- Rolling shutter metadata"]
        IMU["IMU (Gyro + Accel)\n- 200-500 Hz\n- Monotonic timestamps"]
        MobileClient["Capture App / Web Client\n- Recording mode (Local storage)\n- Live Stream mode (WebSocket/WebRTC)"]
        Cam --> MobileClient
        IMU --> MobileClient
    end

    subgraph Transport ["Transfer & Ingestion Layer"]
        QR["QR Code Pairing\n- Wi-Fi IP / Port / Session Token"]
        HTTPUpload["Local HTTP Upload\n(Recorded Zip/Folder)"]
        StreamServer["Streaming Bridge Server\n(Low-latency WebSockets)"]
    end

    subgraph LaptopHost ["Laptop (Host / Browser)"]
        BrowserUI["Web Dashboard\n- QR code display\n- Upload & status monitor\n- 3D Trajectory viewer / Foxglove"]
    end

    subgraph DockerEnv ["Docker Container (ROS 2 Humble / Iron)"]
        IngestNode["Data Ingestion Node\n(rosbag2 generator / bridge)"]
        RosTopics["Standard ROS 2 Topics\n- /camera/image_raw\n- /imu/data_raw\n- /tf, /tf_static"]
        
        Calib["Kalibr Pipeline\n- Camera-IMU extrinsics\n- Intrinsics & time delay"]
        
        subgraph SLAMBackends ["Swappable VIO/SLAM Backends"]
            OpenVINS["OpenVINS (EKF-based)"]
            ORBSLAM3["ORB-SLAM3 (Optimization / Graph)"]
            VINSMono["VINS-Mono / Fusion"]
        end
        
        Eval["Evaluation Engine\n- evo (ATE / RPE)\n- Trajectory visualizer"]
    end

    MobileClient -- "Scan QR" --> QR
    MobileClient -- "Offline Batch" --> HTTPUpload
    MobileClient -- "Live Stream" --> StreamServer
    
    QR --> BrowserUI
    HTTPUpload --> IngestNode
    StreamServer --> IngestNode
    
    IngestNode --> RosTopics
    Calib -. "Generates Calib YAML" .-> SLAMBackends
    RosTopics --> SLAMBackends
    
    OpenVINS --> Eval
    ORBSLAM3 --> Eval
    VINSMono --> Eval
    Eval --> BrowserUI
```

---

## 3. Component Deep-Dive

### 3.1 Frontend: Phone Data Capture (The "Dumb Sensor")

#### Requirements for VIO/SLAM:
- **Locked Parameters**: Auto-focus, auto-exposure, and auto-white-balance **must** be disabled during capture. Focal length changes invalidate intrinsic calibration; exposure changes alter feature tracking and cause photometric inconsistencies.
- **Hardware Time Synchronization**: Camera frame capture timestamps and IMU measurement timestamps must come from the same monotonic clock source (e.g., `CLOCK_BOOTTIME` on Android, `mach_absolute_time` on iOS).
- **High IMU Sampling Rate**: Minimum 200 Hz for accelerometer and gyroscope.
- **Frame Rate**: Constant 30 Hz (or 60 Hz) video stream/frames.

#### Implementation Options:
1. **Existing Baseline (Recommended for Phase 1)**:  
   - [Mobile AR Sensor Logger](https://github.com/OSUPCVLab/mobile-ar-sensor-logger) (Huai et al.): Mature iOS/Android app built explicitly for Kalibr, VINS-Mono, and OpenVINS. Logs synced images, IMU, and camera metadata.
2. **Custom Lightweight Web App (WebAssembly / WebRTC)**:  
   - Pros: Zero installation (just open browser via QR code).
   - Cons: Mobile web browsers often limit IMU access to $\leq 60$ Hz, lack manual camera focus/exposure locks, and lack microsecond-accurate hardware shutter synchronization.
3. **Custom Native Mini-App (Flutter / Swift / Kotlin)**:  
   - iOS: AVFoundation (`AVCaptureSession` with locked focus/exposure) + CoreMotion (`CMHeadphoneMotionManager` / `CMMotionManager` at 200 Hz).
   - Android: Camera2 API (fixed lens position, fixed exposure) + SensorManager direct sensor channel.

### 3.2 Bridge & Transport Layer (QR Code Pairing & Ingestion)

#### Zero-Friction Handshake Workflow:
1. Laptop starts a local web server (e.g., lightweight Python FastAPI / Node.js server inside Docker or host).
2. The web server generates a dynamic QR code containing:
   ```json
   {
     "ip": "192.168.1.120",
     "port": 8080,
     "token": "vamr-session-xyz",
     "mode": "upload"
   }
   ```
3. Phone scans the QR code.
4. **Upload Mode (Batch)**:
   - Phone records the run into a local `.zip` or `.tar.gz` (images + `imu.csv`).
   - On completion, phone uploads the bundle over local Wi-Fi directly to the laptop.
   - An ingestion script automatically converts the bundle into a `rosbag2` file.
5. **Live Stream Mode (Real-Time)**:
   - Phone establishes a WebSocket / WebRTC connection to the laptop bridge.
   - Bridge unpacks MJPEG/H.264 frames and binary IMU packets into ROS 2 topics:
     - `/camera/image_raw` (`sensor_msgs/msg/Image`)
     - `/imu/data_raw` (`sensor_msgs/msg/Imu`)

### 3.3 Laptop Environment (Dockerized ROS 2 Stack)

#### Why Docker + ROS 2?
- **Zero Host Pollution**: No need to manually build OpenCV, Ceres Solver, Eigen, g2o, Pangolin, or ROS packages on the host machine.
- **Multi-Platform Consistency**: Works seamlessly on team members' laptops (macOS M1/M2/M3 via multi-arch build or Rosetta emulation, Linux Ubuntu x86_64, Windows with WSL2).
- **Built-in Logging & Modularity**: Free recording (`ros2 bag record`), playback (`ros2 bag play`), visualization (Foxglove Studio / RViz / Webviz), and node lifecycle management.

#### Repository Structure Plan:
```text
.
├── docker/
│   ├── Dockerfile.ros2_humble
│   ├── docker-compose.yml
│   └── entrypoint.sh
├── frontend/
│   ├── web_dashboard/          # Browser UI: QR code, uploader, live viewer
│   └── mobile_client/          # Native app or integration scripts
├── ros2_ws/
│   └── src/
│       ├── vamr_sensor_bridge/ # Ingests phone data & publishes ROS 2 topics
│       ├── vamr_calibration/   # Kalibr scripts & format converters
│       ├── vamr_evaluation/    # evo trajectory evaluation scripts
│       └── third_party/        # Submodules for OpenVINS, ORB-SLAM3, VINS-Mono
├── scripts/
│   ├── quickstart.sh           # One-command bootstrap script
│   ├── convert_dataset_to_bag.py
│   └── run_benchmark.sh
├── configs/
│   ├── phone_profiles/         # Pre-calibrated iPhone / Galaxy / Pixel configs
│   └── kalibr/                 # Kalibr targets (AprilTag / checkerboard)
├── docs/                       # Architecture notes & setup guides
├── README.md
└── PROJECT_PLAN.md
```

### 3.4 Calibration Subsystem (Kalibr)

VIO will fail catastrophically without accurate calibration. The pipeline addresses:
1. **Camera Intrinsics**: Focal lengths $(f_x, f_y)$, principal point $(c_x, c_y)$, and lens distortion parameters (RadTan / Equidistant).
2. **Rolling Shutter Readout Time**: Smartphone CMOS sensors expose line-by-line. The line delay must be calibrated or accounted for in the VIO model (OpenVINS has native rolling shutter support).
3. **IMU Noise Intrinsics**: Gyroscope/accelerometer white noise and random walk (Allan Variance parameters $\sigma_g, \sigma_a, \sigma_{bg}, \sigma_{ba}$).
4. **Camera-IMU Extrinsics**: Spatial transformation $T_{c\_i} = \begin{bmatrix} R & t \\ 0 & 1 \end{bmatrix}$ between optical center and IMU accelerometer origin.
5. **Temporal Offset ($t_d$)**: Small hardware or buffering delay between image timestamp and IMU clock.

#### Tooling:
- Use the original [Kalibr](https://github.com/ethz-asl/kalibr) (ROS 1) in its own Docker container, built from the repo's `Dockerfile_ros1_20_04` (Noetic), for both camera and camera-IMU calibration. See *Kalibr choice* below.
- Our datasets are rosbag2/MCAP. Convert the calibration recording to a ROS 1 bag with [`rosbags`](https://gitlab.com/ternaris/rosbags), the library `vamr_dataset` already uses (`rosbags-convert`, or a `rosbag1.Writer` in our own script). Only the calibration container sees ROS 1; the SLAM side stays on ROS 2.
- Kalibr's camera-IMU model assumes a global shutter. Record the calibration sequence with slow, smooth motion and good light (short exposure) to keep rolling-shutter error small. Rolling shutter is handled downstream: OpenVINS models it, using the readout time from `recording.yaml`.
- Kalibr needs IMU noise parameters (`imu.yaml`). Start from typical smartphone values (inflated, as the Kalibr wiki recommends) rather than a multi-hour Allan-variance recording.
- Pre-generate an AprilGrid PDF target (e.g., $6 \times 6$ AprilTag grid) printable on standard A4 paper.
- Provide a guided 30-second camera-IMU excitation protocol (pitch, roll, yaw rotations and XYZ translations in front of the target).

#### Kalibr choice (checked 2026-11-12)

| Option | State | Verdict |
|---|---|---|
| [ethz-asl/kalibr](https://github.com/ethz-asl/kalibr) | ROS 1 only. Last commit March 2024, but stable and widely used (5.8k stars), with an official Docker setup. Camera, camera-IMU and rolling-shutter calibration. | **Use this.** |
| [ToyotaResearchInstitute/kalibr](https://github.com/ToyotaResearchInstitute/kalibr) ("Kalibr2") | ROS 2 Jazzy port in C++. Actively maintained, with weekly CI passing, and reads MCAP directly. **Camera-only calibration**: camera-IMU is not ported, and the maintainers say it isn't on their roadmap ([issue #49](https://github.com/ToyotaResearchInstitute/kalibr/issues/49)). | Doesn't cover camera-IMU. Revisit if #49 is resolved. |
| [roboticsmick/kalibr_ros2](https://github.com/roboticsmick/kalibr_ros2) | Personal fork of Kalibr2 that adds camera-IMU calibration. One author, 8 commits in April 2026 ("debugging", "progress"), no commits since, 6 stars, no CI of its own. Configs and README are specific to one OAK-FFC-3P camera. | Not mature enough to depend on. |

### 3.5 VIO/SLAM Backends & Benchmark Engine

To maximize project quality and secure bonus points, we integrate multiple backends:

| Backend | Methodology | Strengths | Rolling Shutter Support | ROS 2 Ready Repo |
| :--- | :--- | :--- | :--- | :--- |
| **OpenVINS** | Multi-State Constraint Kalman Filter (MSCKF) | Extremely fast, lightweight, natively estimates time offset & rolling shutter | ✅ Yes | [OpenVINS](https://docs.openvins.com/gs-installing.html) |
| **ORB-SLAM3** | Non-linear bundle adjustment, factor graph | High accuracy, multi-map, loop closure & re-localization | ⚠️ Requires global shutter or approximation | [Mechazo11/ros2_orb_slam3](https://github.com/Mechazo11/ros2_orb_slam3) |
| **VINS-Mono / Fusion** | Sliding-window optimization | High accuracy, well-studied benchmark, online calibration | ⚠️ Rolling shutter in VINS-Fusion | [dongbo19/VINS-MONO-ROS2](https://github.com/dongbo19/VINS-MONO-ROS2) |

#### Benchmarking with `evo`:
Automated script evaluating:
- **Absolute Trajectory Error (ATE)**: Root-mean-square error against ground truth (e.g., ARKit/ARCore trajectory or loop closures).
- **Relative Pose Error (RPE)**: Odometry drift per meter traveled.
- **Compute Latency & Memory Footprint**: Crucial for evaluating suitability for mobile robotics.

---

## 4. Critical Technical Challenges & Mitigation

| Challenge | Impact on VIO | Mitigation Strategy |
| :--- | :--- | :--- |
| **Rolling Shutter Distortion** | Warps straight features during fast motion; breaks standard epipolar geometry. | 1. Use **OpenVINS** which models line-by-line rolling shutter delay.<br>2. Calibrate readout time using Kalibr's rolling shutter camera model. |
| **Camera-IMU Asynchrony** | Temporal misalignment leads to diverged scale and invalid IMU pre-integration. | 1. Use hardware monotonic timestamps from device OS.<br>2. Enable online time offset estimation ($t_d$) in OpenVINS / VINS-Mono. |
| **Auto-Focus / Auto-Exposure** | Focus shifts change focal length $(f_x, f_y)$; exposure changes cause feature tracking dropouts. | Enforce manual lens lock (focus locked at $\infty$ or fixed distance) and locked exposure in capture software. |
| **Coordinate System Discrepancies** | ROS REP-103 expects $X$-forward, $Y$-left, $Z$-up; OpenCV uses $X$-right, $Y$-down, $Z$-forward; Android/iOS IMUs differ. | Implement explicit coordinate transformation matrix in `vamr_sensor_bridge` node with sanity-check unit tests. |
| **Docker GUI / OpenGL on Mac/WSL** | RViz2 / Pangolin GUI rendering fails in container without X11/Wayland pass-through. | 1. Decouple backend from GUI: run SLAM headless in Docker, stream poses/pointclouds out.<br>2. Use **Foxglove Studio** (native app or browser-based) connected via WebSocket bridge. |

---

## 5. Development Phases & Checklist

A lean, outcome-driven progression focused on rapid prototypes over administrative overhead:

### Phase 1: Minimum Viable Pipeline (Record & Playback)
- [ ] Spin up Docker with ROS 2 Humble.
- [ ] Record a test sequence on a phone using [Mobile AR Sensor Logger](https://github.com/OSUPCVLab/mobile-ar-sensor-logger).
- [ ] Write a Python converter script to package the recording into a standard `rosbag2` (`/camera/image_raw`, `/imu/data_raw`).
- [ ] Run a baseline VIO backend (OpenVINS) on the bag and view the estimated trajectory in Foxglove / Web viewer.

### Phase 2: Ingestion & Calibration Automation
- [ ] Build a lightweight laptop server that shows a QR code for direct Wi-Fi upload of the phone's recording bundle.
- [ ] Set up a containerized Kalibr pipeline with an AprilGrid target to generate camera-IMU calibration YAMLs.
- [ ] Create pre-configured calibration profiles for the team's test phones.

### Phase 3: Real-Time Streaming & Live Demo
- [ ] Implement low-latency WebSocket/WebRTC streaming from phone directly to ROS 2 topics.
- [ ] Package the startup into a single one-command script (`quickstart.sh` or `docker compose up`).
- [ ] Add sanity-check diagnostics (sensor frequency monitor, timestamp sync warning).

### Phase 4: Multi-Backend Benchmark (Bonus Points)
- [ ] Hook up ORB-SLAM3 and VINS-Mono alongside OpenVINS using the same ROS 2 topic interface.
- [ ] Script automated trajectory evaluation with `evo` (calculating ATE, RPE, and drift metrics).
- [ ] Document comparative findings and prepare final demo.

---

## 6. Comprehensive Reference & Prior Art Directory

### 6.1 Key Academic Literature
- **Mobile AR Sensor Logger**: Huai, J., et al. *"The mobile AR sensor logger for Android and iOS devices."* IEEE SENSORS 2019. [Paper](https://ieeexplore.ieee.org/document/8987995) | [GitHub](https://github.com/OSUPCVLab/mobile-ar-sensor-logger)
- **Kalibr**: Rehder, J., et al. *"Extending Kalibr: Calibrating the extrinsics of multiple IMUs and of individual axes."* ICRA 2016. [GitHub](https://github.com/ethz-asl/kalibr)
- **ORB-SLAM3**: Campos, C., et al. *"ORB-SLAM3: An accurate open-source library for visual, visual–inertial, and multimap SLAM."* IEEE T-RO 2021. [Paper](https://arxiv.org/abs/2007.11898) | [GitHub](https://github.com/UZ-SLAMLab/ORB_SLAM3)
- **OpenVINS**: Geneva, P., et al. *"OpenVINS: A research platform for visual-inertial estimation."* IROS 2020. [Docs](https://docs.openvins.com/) | [GitHub](https://github.com/rpng/open_vins)
- **ADVIO Benchmark**: Cortés, S., et al. *"ADVIO: An open visual-inertial dataset for benchmark of mobile devices."* ECCV 2018.

### 6.2 Sensor Capture & Streaming Tools
- [Mobile AR Sensor Logger (iOS/Android)](https://github.com/OSUPCVLab/mobile-ar-sensor-logger) — Gold standard open-source mobile logger for VIO datasets.
- [ros2-mobile-sensor-bridge](https://github.com/VedantC2307/ros2-mobile-sensor-bridge) — Lightweight sensor bridge for mobile devices.
- [visloc-rs](https://rsasaki0109.github.io/visloc-rs/) — In-browser Rust visual localization reference.
- [Apple ARKit Documentation](https://developer.apple.com/documentation/arkit) — Ground-truth comparison and pose references.
- [Google ARCore Documentation](https://developers.google.com/ar) — Android pose estimation reference.

### 6.3 ROS 2 Packages & Backends
- **OpenVINS**: [OpenVINS Official Installation Guide](https://docs.openvins.com/gs-installing.html)
- **ORB-SLAM3 ROS 2**: [Mechazo11/ros2_orb_slam3](https://github.com/Mechazo11/ros2_orb_slam3)
- **VINS-Mono ROS 2**: [dongbo19/VINS-MONO-ROS2](https://github.com/dongbo19/VINS-MONO-ROS2)
- **Kalibr**: [ethz-asl/kalibr](https://github.com/ethz-asl/kalibr) (ROS 1, run in Docker; see [Kalibr choice](#kalibr-choice-checked-2026-11-12)). ROS 2 ports: [ToyotaResearchInstitute/kalibr](https://github.com/ToyotaResearchInstitute/kalibr) (camera-only), [roboticsmick/kalibr_ros2](https://github.com/roboticsmick/kalibr_ros2) (experimental camera-IMU)
- **Trajectory Evaluation**: [evo: Python package for the evaluation of odometry and SLAM](https://github.com/MichaelGrupp/evo)
- **Visualization**: [Foxglove Studio ROS 2 Bridge](https://github.com/foxglove/ros-foxglove-bridge)

---

## 7. Context & Guidelines for AI/LLM Assistants

> **Notice to LLMs & Coding Agents collaborating on this repository**:
> - **Supervisor's FAQ**: The project description, grading criteria and the supervisor's answers to our questions live in a [Google Doc](https://docs.google.com/document/d/1UZMFMlPbsW2nUMbi_L9CFvf7PW4Wn4dcIYOyNWpaLNY/edit) that the supervisor keeps updating. Read the current version before making scope or design decisions; it is public and can be fetched as Markdown from `https://docs.google.com/document/d/1UZMFMlPbsW2nUMbi_L9CFvf7PW4Wn4dcIYOyNWpaLNY/export?format=md`. Do not commit a copy, since it would go stale.
> - **Primary Objective**: Maintain focus on the "5-minute zero-friction" user experience. Always prioritize scripts and designs that minimize manual human intervention.
> - **Coordinate Frames**: Adhere strictly to **ROS REP-103** ($X$ forward, $Y$ left, $Z$ up) for robot bodies and standard optical frames ($Z$ forward, $X$ right, $Y$ down) for camera sensors.
> - **Docker Conventions**: Keep containers headless where possible to ensure cross-platform compatibility across macOS (Apple Silicon ARM64) and Linux (x86_64). Use web-based visualizers (Foxglove WebSocket or lightweight web interfaces) rather than forcing native X11 windows.
> - **Time Representation**: All timestamps must be handled in nanoseconds (`builtin_interfaces/msg/Time` or `uint64_t` nanoseconds) to prevent floating-point precision loss.
> - **Robust Failure Reporting**: Any script or node must validate its inputs (e.g., check that image and IMU topics are publishing at expected rates) and provide clear diagnostic messages if sensor rates drop or timestamps desynchronize.
