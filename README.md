# Zero-Friction Smartphone VIO / SLAM

> **Vision Algorithms for Mobile Robotics (VAMR) — UZH (Fall 2026)**  
> *“It’s 2026—why can’t I just record a dataset with my smartphone and demonstrate visual odometry/SLAM in five minutes?”*

---

## 🎯 Project Overview

This project builds an end-to-end, zero-friction pipeline enabling anyone with a standard smartphone and a laptop to:
1. Capture synchronized camera frames (with locked focus & exposure) and high-rate IMU streams.
2. Transfer or stream the dataset directly to a laptop via a simple QR code pairing mechanism.
3. Automatically calibrate or use pre-calibrated sensor profiles via Kalibr.
4. Execute and benchmark state-of-the-art Visual-Inertial Odometry / SLAM backends (**OpenVINS**, **ORB-SLAM3**, **VINS-Mono**) inside a containerized ROS 2 environment with a single command.
5. Quantitatively evaluate trajectory accuracy (ATE / RPE) using [`evo`](https://github.com/MichaelGrupp/evo).

---

## 📖 Key Documentation

For the full architectural blueprint, technical specifications, roadmap, and reference catalog, see:
👉 **[PROJECT_PLAN.md](PROJECT_PLAN.md)**

The plan covers:
- **System Architecture**: High-level flow, phone sensor interface, transfer layer, ROS 2 data backbone, and web dashboard.
- **VIO/SLAM Challenges**: Rolling shutter compensation, camera-IMU hardware synchronization, auto-focus/exposure locks, and coordinate frame alignment.
- **Backends**: Comparison between OpenVINS (filter-based, native rolling shutter), ORB-SLAM3 (graph-based optimization), and VINS-Mono.
- **Phased Checklist**: Pragmatic, milestone-driven steps from initial prototype to final benchmark.
- **LLM Context & Guidelines**: Explicit instructions for AI agents working in this codebase.

---

## 🚀 Vision: Target User Workflow

```
[ Laptop: ./quickstart.sh ]  -->  Opens Web Dashboard with QR Code
              |
[ Smartphone Scans QR ]     -->  Connects to Local Bridge
              |
[ Capture / Stream Run ]    -->  Synced frames (30fps) + IMU (200Hz)
              |
[ Dockerized ROS 2 Stack ]  -->  Runs Kalibr (if needed) & SLAM Backend
              |
[ Interactive Output ]      -->  Real-time 3D trajectory in Foxglove / Web UI
```

---

## 📚 Core References & Useful Links

- **Course Project Brief**: [project_description.md](project_description.md)
- **Sensor Logging**: [Mobile AR Sensor Logger](https://github.com/OSUPCVLab/mobile-ar-sensor-logger) (Huai et al., IEEE SENSORS 2019)
- **Calibration**: [Kalibr](https://github.com/ethz-asl/kalibr) | [Kalibr ROS 2](https://github.com/roboticsmick/kalibr_ros2)
- **SLAM Backends**:
  - [OpenVINS (Documentation & Install)](https://docs.openvins.com/gs-installing.html)
  - [ORB-SLAM3 ROS 2](https://github.com/Mechazo11/ros2_orb_slam3)
  - [VINS-MONO ROS 2](https://github.com/dongbo19/VINS-MONO-ROS2)
- **Prior Art / Prototypes**:
  - [visloc-rs](https://rsasaki0109.github.io/visloc-rs/) (Visual localization in Rust / WebAssembly)
  - [Apple ARKit](https://developer.apple.com/documentation/arkit) & [Google ARCore](https://developers.google.com/ar)
  - [ros2-mobile-sensor-bridge](https://github.com/VedantC2307/ros2-mobile-sensor-bridge)
