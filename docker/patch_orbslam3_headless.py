#!/usr/bin/env python3
"""Patch a cloned UZ-SLAMLab/ORB_SLAM3 tree for headless multi-arch builds.

Changes applied:
1. Strip ``-march=native`` from ORB-SLAM3, DBoW2, and g2o CMakeLists so binaries
   built on CI or developer hosts are portable across amd64 and arm64 CPUs.
2. Upgrade C++11 flags to C++14 for GCC 11 / Ubuntu 22.04 / Eigen 3.4 / OpenCV 4.
3. Remove Pangolin and example executable targets from ORB-SLAM3's CMakeLists.txt
   so only ``libORB_SLAM3.so`` is built with no OpenGL/X11 dependencies.
4. Replace ``Viewer.{h,cc}`` and ``MapDrawer.{h,cc}`` with minimal headless
   no-op stubs preserving the exact public interfaces used by ORB-SLAM3.
5. Remove ``<pangolin/pangolin.h>`` and ``pangolin::`` calls from ``src/System.cc``
   and ``src/FrameDrawer.cc`` (if present), and guard any Pangolin include in
   other headers/sources.
6. Ensure ``Thirdparty/Sophus`` compiles cleanly with GCC 11 + Eigen 3.4 (fixing
   the well-known ``so2.cpp`` non-const ``.real()``/``.imag()`` assignment if present).
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

VIEWER_H = r"""#ifndef VIEWER_H
#define VIEWER_H

#include "FrameDrawer.h"
#include "MapDrawer.h"
#include "Tracking.h"
#include "Settings.h"

#include <mutex>
#include <string>

namespace ORB_SLAM3
{

class Tracking;
class FrameDrawer;
class MapDrawer;
class System;
class Settings;

class Viewer
{
public:
    EIGEN_MAKE_ALIGNED_OPERATOR_NEW
    Viewer(System* pSystem, FrameDrawer* pFrameDrawer, MapDrawer* pMapDrawer,
           Tracking* pTracking, const std::string& strSettingPath, Settings* settings);

    void newParameterLoader(Settings* settings);
    void Run();
    void RequestFinish();
    void RequestStop();
    bool isFinished();
    bool isStopped();
    bool isStepByStep();
    void Release();

    bool both;

private:
    bool ParseViewerParamFile(cv::FileStorage& fSettings);
    bool Stop();

    System* mpSystem;
    FrameDrawer* mpFrameDrawer;
    MapDrawer* mpMapDrawer;
    Tracking* mpTracker;

    bool mbFinished;
    bool mbFinishRequested;
    std::mutex mMutexFinish;

    bool mbStopped;
    bool mbStopRequested;
    std::mutex mMutexStop;

    bool mbStopTrack;
};

} // namespace ORB_SLAM3

#endif // VIEWER_H
"""

VIEWER_CC = r"""#include "Viewer.h"

namespace ORB_SLAM3
{

Viewer::Viewer(System* pSystem, FrameDrawer* pFrameDrawer, MapDrawer* pMapDrawer,
               Tracking* pTracking, const std::string& /*strSettingPath*/, Settings* /*settings*/)
    : both(false),
      mpSystem(pSystem),
      mpFrameDrawer(pFrameDrawer),
      mpMapDrawer(pMapDrawer),
      mpTracker(pTracking),
      mbFinished(true),
      mbFinishRequested(false),
      mbStopped(true),
      mbStopRequested(false),
      mbStopTrack(false)
{
}

void Viewer::newParameterLoader(Settings* /*settings*/) {}

void Viewer::Run()
{
    std::unique_lock<std::mutex> lock(mMutexFinish);
    mbFinished = true;
}

void Viewer::RequestFinish()
{
    std::unique_lock<std::mutex> lock(mMutexFinish);
    mbFinishRequested = true;
    mbFinished = true;
}

void Viewer::RequestStop()
{
    std::unique_lock<std::mutex> lock(mMutexStop);
    mbStopRequested = true;
    mbStopped = true;
}

bool Viewer::isFinished()
{
    std::unique_lock<std::mutex> lock(mMutexFinish);
    return mbFinished;
}

bool Viewer::isStopped()
{
    std::unique_lock<std::mutex> lock(mMutexStop);
    return mbStopped;
}

bool Viewer::isStepByStep()
{
    return false;
}

void Viewer::Release()
{
    std::unique_lock<std::mutex> lock(mMutexStop);
    mbStopped = false;
    mbStopRequested = false;
}

bool Viewer::ParseViewerParamFile(cv::FileStorage& /*fSettings*/)
{
    return true;
}

bool Viewer::Stop()
{
    return true;
}

} // namespace ORB_SLAM3
"""

MAP_DRAWER_H = r"""#ifndef MAPDRAWER_H
#define MAPDRAWER_H

#include "Atlas.h"
#include "MapPoint.h"
#include "KeyFrame.h"
#include "Settings.h"

#include <mutex>
#include <string>

#include <sophus/se3.hpp>

namespace ORB_SLAM3
{

class Settings;

class MapDrawer
{
public:
    EIGEN_MAKE_ALIGNED_OPERATOR_NEW
    MapDrawer(Atlas* pAtlas, const std::string& strSettingPath, Settings* settings);

    void newParameterLoader(Settings* settings);

    Atlas* mpAtlas;

    void DrawMapPoints();
    void DrawKeyFrames(const bool bDrawKF, const bool bDrawGraph, const bool bDrawInertialGraph, const bool bDrawOptLba);
    void DrawCurrentCamera(void* /*Twc*/ = nullptr);
    void SetCurrentCameraPose(const Sophus::SE3f& Tcw);
    void SetReferenceKeyFrame(KeyFrame* pKF);
    void GetCurrentOpenGLCameraMatrix(void* /*M*/ = nullptr, void* /*MOw*/ = nullptr);

private:
    bool ParseViewerParamFile(cv::FileStorage& fSettings);

    Sophus::SE3f mCameraPose;
    std::mutex mMutexCamera;
};

} // namespace ORB_SLAM3

#endif // MAPDRAWER_H
"""

MAP_DRAWER_CC = r"""#include "MapDrawer.h"

namespace ORB_SLAM3
{

MapDrawer::MapDrawer(Atlas* pAtlas, const std::string& /*strSettingPath*/, Settings* /*settings*/)
    : mpAtlas(pAtlas)
{
}

void MapDrawer::newParameterLoader(Settings* /*settings*/) {}

void MapDrawer::DrawMapPoints() {}

void MapDrawer::DrawKeyFrames(const bool /*bDrawKF*/, const bool /*bDrawGraph*/,
                              const bool /*bDrawInertialGraph*/, const bool /*bDrawOptLba*/)
{
}

void MapDrawer::DrawCurrentCamera(void* /*Twc*/) {}

void MapDrawer::SetCurrentCameraPose(const Sophus::SE3f& Tcw)
{
    std::unique_lock<std::mutex> lock(mMutexCamera);
    mCameraPose = Tcw;
}

void MapDrawer::SetReferenceKeyFrame(KeyFrame* /*pKF*/) {}

void MapDrawer::GetCurrentOpenGLCameraMatrix(void* /*M*/, void* /*MOw*/) {}

bool MapDrawer::ParseViewerParamFile(cv::FileStorage& /*fSettings*/)
{
    return true;
}

} // namespace ORB_SLAM3
"""


def _read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def _write(path: Path, text: str) -> None:
    path.write_text(text, encoding="utf-8")


def patch_cmake_flags(path: Path) -> None:
    if not path.is_file():
        return
    text = _read(path)
    orig = text

    # Strip -march=native for multi-arch portability (amd64 / arm64)
    text = text.replace("-march=native", "")

    # Remove standalone debug flags (-g, -g1, -g2, -g3) to keep peak RAM low
    text = re.sub(r"(?<!\S)-g[0-3]?(?!\S)", "", text)

    # Upgrade C++11 to C++14
    text = text.replace("-std=c++11", "-std=c++14")
    text = text.replace("-std=c++0x", "-std=c++14")
    text = re.sub(
        r"set\s*\(\s*CMAKE_CXX_STANDARD\s+11\s*\)",
        "set(CMAKE_CXX_STANDARD 14)",
        text,
    )

    # Collapse any double spaces left by removing flags inside quotes
    text = re.sub(r"  +", " ", text)

    if text != orig:
        _write(path, text)
        print(f"Patched CMake flags: {path}")


def patch_root_cmakelists(path: Path) -> None:
    text = _read(path)

    # 1. Strip -march=native, debug flags, and upgrade C++11 -> C++14
    text = text.replace("-march=native", "")
    text = re.sub(r"(?<!\S)-g[0-3]?(?!\S)", "", text)
    text = text.replace("-std=c++11", "-std=c++14")
    text = text.replace("-std=c++0x", "-std=c++14")
    text = re.sub(
        r"check_cxx_compiler_flag\s*\(\s*\"-std=c\+\+11\"",
        'check_cxx_compiler_flag("-std=c++14"',
        text,
    )
    text = re.sub(r"COMPILER_SUPPORTS_CXX11", "COMPILER_SUPPORTS_CXX14", text)

    # 2. Ensure OpenCV 4 works cleanly
    text = re.sub(
        r"find_package\s*\(\s*OpenCV\s+4\.4\s*\)",
        "find_package(OpenCV 4 QUIET)",
        text,
    )

    # 3. Remove Pangolin dependency and includes/links
    text = re.sub(r"find_package\s*\(\s*Pangolin[^)]*\)", "# Pangolin removed (headless)", text)
    text = text.replace("${Pangolin_INCLUDE_DIRS}", "")
    text = text.replace("${Pangolin_LIBRARIES}", "")

    # 4. Disable building all standalone example executables (after shared library)
    marker = "# Build examples"
    if marker in text:
        head, _ = text.split(marker, 1)
        text = head + "# Examples disabled for headless library build\n"
    else:
        m = re.search(
            r"^\s*(?:set\s*\(\s*CMAKE_RUNTIME_OUTPUT_DIRECTORY\b|add_executable\s*\()",
            text,
            flags=re.MULTILINE,
        )
        if m:
            text = text[: m.start()] + "# Examples disabled for headless library build\n"

    # Also truncate before any remaining add_executable/CMAKE_RUNTIME_OUTPUT_DIRECTORY
    m_exec = re.search(
        r"^\s*(?:set\s*\(\s*CMAKE_RUNTIME_OUTPUT_DIRECTORY\b|add_executable\s*\()",
        text,
        flags=re.MULTILINE,
    )
    if m_exec:
        text = text[: m_exec.start()] + "# Examples disabled for headless library build\n"

    # Safety check: no add_executable calls remain outside comments
    active_lines = [
        line for line in text.splitlines() if not line.lstrip().startswith("#")
    ]
    assert not any("add_executable" in line for line in active_lines), (
        "Failed to strip all add_executable targets from ORB_SLAM3/CMakeLists.txt"
    )

    _write(path, text)
    print(f"Patched root CMakeLists.txt: {path}")


def patch_system_cc(path: Path) -> None:
    text = _read(path)
    orig = text

    # Remove pangolin include
    text = re.sub(r'^\s*#include\s*[<"]pangolin/pangolin\.h[>"]\s*$', "", text, flags=re.MULTILINE)
    # Remove pangolin::BindToContext(...) or similar calls in System::Shutdown()
    text = re.sub(r"^\s*pangolin::[^\n]*;\s*$", "", text, flags=re.MULTILINE)

    if text != orig:
        _write(path, text)
        print(f"Patched pangolin usage in: {path}")


def patch_other_pangolin_refs(root: Path) -> None:
    # Remove any stray #include <pangolin/pangolin.h> in include/ and src/
    for sub in ("include", "src"):
        base = root / sub
        if not base.is_dir():
            continue
        for p in sorted(base.rglob("*")):
            if p.suffix not in (".h", ".hpp", ".cc", ".cpp"):
                continue
            if p.name in ("Viewer.h", "Viewer.cc", "MapDrawer.h", "MapDrawer.cc"):
                continue
            text = _read(p)
            if "pangolin" in text.lower():
                new_text = re.sub(
                    r'^\s*#include\s*[<"]pangolin/pangolin\.h[>"]\s*$',
                    "",
                    text,
                    flags=re.MULTILINE,
                )
                if new_text != text:
                    _write(p, new_text)
                    print(f"Removed pangolin include in: {p}")
                else:
                    print(f"NOTE: 'pangolin' still mentioned in: {p}")


def patch_sophus_eigen34(root: Path) -> None:
    so2_cpp = root / "Thirdparty" / "Sophus" / "sophus" / "so2.cpp"
    if so2_cpp.is_file():
        text = _read(so2_cpp)
        new_text = text.replace(
            "unit_complex_.real() = 1.;",
            "unit_complex_ = std::complex<double>(1., 0.);",
        ).replace(
            "unit_complex_.imag() = 0.;",
            "",
        )
        if new_text != text:
            _write(so2_cpp, new_text)
            print(f"Patched Sophus so2.cpp for C++14/Eigen 3.4: {so2_cpp}")

    # Also patch rxso2.hpp / so2.hpp if they assign to .real() / .imag()
    for fname in ("so2.hpp", "rxso2.hpp"):
        p = root / "Thirdparty" / "Sophus" / "sophus" / fname
        if p.is_file():
            text = _read(p)
            orig = text
            text = re.sub(
                r"(\w+)\.real\(\)\s*=\s*([^;]+);\s*(\1)\.imag\(\)\s*=\s*([^;]+);",
                r"\1 = std::complex<Scalar>(\2, \4);",
                text,
            )
            if text != orig:
                _write(p, text)
                print(f"Patched Sophus {fname} for C++14/Eigen 3.4: {p}")


def patch_gl_types(root: Path) -> None:
    """Replace OpenGL typedefs (e.g. GLubyte) left after removing Pangolin."""
    for sub in ("include", "src"):
        base = root / sub
        if not base.is_dir():
            continue
        for p in sorted(base.rglob("*")):
            if p.suffix not in (".h", ".hpp", ".cc", ".cpp"):
                continue
            text = _read(p)
            if "GLubyte" in text:
                new_text = re.sub(r"\bGLubyte\b", "unsigned char", text)
                if new_text != text:
                    _write(p, new_text)
                    print(f"Replaced GLubyte with unsigned char in: {p}")


def patch_framedrawer_if_needed(root: Path) -> None:
    """Check if FrameDrawer or Tracking calls anything removed from our stubs."""
    # Ensure Tracking.cc doesn't fail on Viewer/MapDrawer usage
    tracking_cc = root / "src" / "Tracking.cc"
    if tracking_cc.is_file():
        text = _read(tracking_cc)
        if "mpMapDrawer->DrawCurrentCamera" in text:
            print("Note: Tracking.cc calls mpMapDrawer->DrawCurrentCamera (stubbed).")


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print(f"Usage: {argv[0]} <orbslam3-source-dir>", file=sys.stderr)
        return 2
    root = Path(argv[1]).resolve()
    if not (root / "CMakeLists.txt").is_file():
        print(f"Error: {root}/CMakeLists.txt not found.", file=sys.stderr)
        return 1

    # 1. Patch CMakeLists files
    patch_root_cmakelists(root / "CMakeLists.txt")
    for rel in (
        "Thirdparty/DBoW2/CMakeLists.txt",
        "Thirdparty/g2o/CMakeLists.txt",
        "Thirdparty/Sophus/CMakeLists.txt",
    ):
        patch_cmake_flags(root / rel)

    # 2. Replace Viewer & MapDrawer with headless no-op stubs
    _write(root / "include" / "Viewer.h", VIEWER_H)
    _write(root / "src" / "Viewer.cc", VIEWER_CC)
    _write(root / "include" / "MapDrawer.h", MAP_DRAWER_H)
    _write(root / "src" / "MapDrawer.cc", MAP_DRAWER_CC)
    print("Wrote headless Viewer.{h,cc} and MapDrawer.{h,cc} stubs.")

    # 3. Remove pangolin from System.cc and any other files
    patch_system_cc(root / "src" / "System.cc")
    patch_other_pangolin_refs(root)
    patch_gl_types(root)

    # 4. Patch Sophus for GCC 11 / Eigen 3.4
    patch_sophus_eigen34(root)
    patch_framedrawer_if_needed(root)

    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
