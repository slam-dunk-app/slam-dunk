"""Unit tests for the SLAM Dunk backend registry."""

from __future__ import annotations

from pathlib import Path

import pytest

from slam_dunk_bringup import backends


def test_known_backends_have_unique_ids_and_valid_defaults() -> None:
    ids = [b.id for b in backends.KNOWN]
    assert len(ids) == len(set(ids))
    assert backends.DEFAULT_BACKEND == ids[0] == "openvins"
    assert ids == ["openvins", "orbslam3", "orbslam3-mono"]


def test_invalid_imu_mode_is_rejected() -> None:
    with pytest.raises(ValueError, match="imu mode"):
        backends.Backend(
            id="bad",
            name="Bad",
            description="",
            imu="maybe",
            package="pkg",
            executable="exe",
            node_name="node",
        )


def test_inertial_depends_on_imu_mode_and_recording() -> None:
    ov = backends.find("openvins")
    orb = backends.find("orbslam3")
    mono = backends.find("orbslam3-mono")

    assert ov.inertial(True) is True
    assert ov.inertial(False) is True
    assert orb.inertial(True) is True
    assert orb.inertial(False) is False
    assert mono.inertial(True) is False
    assert mono.inertial(False) is False


def test_node_parameters_merge_static_and_run_params() -> None:
    ov = backends.find("openvins")
    assert ov.node_parameters(exit_when_done=True, result_file="/out/result.json") == {
        "exit_when_done": True,
        "result_file": "/out/result.json",
    }

    mono = backends.find("orbslam3-mono")
    assert mono.node_parameters(exit_when_done=False, result_file="") == {
        "mode": "mono",
        "exit_when_done": False,
        "result_file": "",
    }
    assert mono.wait_for_topics == ("/camera/image_raw",)


def test_command_uses_shared_bringup_launch() -> None:
    orb = backends.find("orbslam3")
    cmd = orb.command(Path("/data/rec"), Path("/out/run"), 0.5)
    assert cmd == [
        "ros2", "launch", "slam_dunk_bringup", "run.launch.py",
        "backend:=orbslam3",
        "dataset_dir:=/data/rec",
        "record:=/out/run",
        "exit_at_end:=true",
        "bridge:=false",
        "rate:=0.5",
    ]


def test_installed_checks_executable_in_ament_prefix_path(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    # Outside a ROS environment (unset), all registered backends are offered.
    monkeypatch.delenv("AMENT_PREFIX_PATH", raising=False)
    assert [b.id for b in backends.backends()] == ["openvins", "orbslam3", "orbslam3-mono"]

    # Inside a ROS environment with only OpenVINS installed.
    prefix = tmp_path / "install"
    exe = prefix / "lib" / "slam_dunk_openvins" / "openvins_wrapper"
    exe.parent.mkdir(parents=True)
    exe.write_text("#!/bin/sh\n", encoding="utf-8")
    monkeypatch.setenv("AMENT_PREFIX_PATH", str(prefix))

    assert [b.id for b in backends.backends()] == ["openvins"]
    assert backends.find("openvins").id == "openvins"
    with pytest.raises(ValueError, match="isn't installed"):
        backends.find("orbslam3")


def test_find_unknown_backend_raises_value_error(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.delenv("AMENT_PREFIX_PATH", raising=False)
    with pytest.raises(ValueError, match="openvins"):
        backends.find("nonexistent")


def test_cli_list_and_check(capsys: pytest.CaptureFixture[str]) -> None:
    assert backends.main(["--list"]) == 0
    assert capsys.readouterr().out.splitlines() == ["openvins", "orbslam3", "orbslam3-mono"]

    assert backends.main(["--list", "--csv"]) == 0
    assert capsys.readouterr().out.strip() == "openvins,orbslam3,orbslam3-mono"

    assert backends.main(["--check", "orbslam3"]) == 0
    assert capsys.readouterr().err == ""

    assert backends.main(["--check", "nope"]) == 1
    assert "unknown backend 'nope'" in capsys.readouterr().err
