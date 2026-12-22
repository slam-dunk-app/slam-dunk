"""Unit tests for slam_dunk_player dataset validation."""

from pathlib import Path

import jsonschema
import pytest

from slam_dunk_player.validation import load_and_validate_dataset

REPO_ROOT = Path(__file__).resolve().parents[4]


def _make_fake_dataset(tmp_path: Path, yaml_text: str, with_mcap: bool = True) -> Path:
    ds = tmp_path / "ds"
    ds.mkdir()
    (ds / "recording.yaml").write_text(yaml_text, encoding="utf-8")
    bag = ds / "bag"
    bag.mkdir()
    if with_mcap:
        (bag / "bag.mcap").write_bytes(b"")
    return ds


def test_valid_android_recording_has_no_warnings(tmp_path: Path) -> None:
    sample_yaml = (REPO_ROOT / "docs" / "examples" / "recording-android.yaml").read_text(
        encoding="utf-8"
    )
    ds = _make_fake_dataset(tmp_path, sample_yaml)
    info = load_and_validate_dataset(ds)
    assert info.recording["format"] == "slam-dunk-dataset"
    assert info.warnings == ()


def test_recording_with_the_old_format_name_is_valid(tmp_path: Path) -> None:
    sample_yaml = (REPO_ROOT / "docs" / "examples" / "recording-android.yaml").read_text(
        encoding="utf-8"
    )
    old_yaml = sample_yaml.replace("format: slam-dunk-dataset", "format: vamr-dataset", 1)
    assert old_yaml != sample_yaml
    info = load_and_validate_dataset(_make_fake_dataset(tmp_path, old_yaml))
    assert info.recording["format"] == "vamr-dataset"


def test_minimal_recording_warns_about_missing_imu_and_calibration(tmp_path: Path) -> None:
    minimal_yaml = (REPO_ROOT / "docs" / "examples" / "recording-minimal.yaml").read_text(
        encoding="utf-8"
    )
    ds = _make_fake_dataset(tmp_path, minimal_yaml)
    info = load_and_validate_dataset(ds)
    assert len(info.warnings) >= 2
    assert any("no 'imu'" in w for w in info.warnings)


def test_missing_mcap_raises(tmp_path: Path) -> None:
    minimal_yaml = (REPO_ROOT / "docs" / "examples" / "recording-minimal.yaml").read_text(
        encoding="utf-8"
    )
    ds = _make_fake_dataset(tmp_path, minimal_yaml, with_mcap=False)
    with pytest.raises(FileNotFoundError, match="No .mcap files"):
        load_and_validate_dataset(ds)


def test_invalid_camera_parameters_are_rejected(tmp_path: Path) -> None:
    # camera.device is checked through a $ref into the schema's $defs.
    bad_yaml = (
        "format: slam-dunk-dataset\n"
        "format_version: 5\n"
        "camera:\n"
        "  device:\n"
        "    intrinsics: [500.0, 500.0, 320.0]\n"
    )
    ds = _make_fake_dataset(tmp_path, bad_yaml)
    with pytest.raises(jsonschema.ValidationError):
        load_and_validate_dataset(ds)
