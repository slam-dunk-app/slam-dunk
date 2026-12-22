"""Dataset validation and diagnostic helpers for slam_dunk_player."""

from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import jsonschema

try:
    import yaml

    def _yaml_load(text: str) -> Any:
        return yaml.safe_load(text)
except ModuleNotFoundError:  # pragma: no cover - fallback for repo .venv using ruamel.yaml
    from ruamel.yaml import YAML

    def _yaml_load(text: str) -> Any:
        return YAML(typ="safe").load(text)


@dataclass(frozen=True)
class DatasetInfo:
    """Validated dataset paths, raw recording.yaml text, parsed metadata, and diagnostics."""

    dataset_dir: Path
    bag_dir: Path
    recording_yaml_text: str
    recording: dict[str, Any]
    warnings: tuple[str, ...]


def _find_schema_path() -> Path:
    """Locate recording.schema.json inside the installed package or repo workspace."""
    local_schema = Path(__file__).resolve().parent / "recording.schema.json"
    if local_schema.is_file():
        return local_schema

    for parent in Path(__file__).resolve().parents:
        repo_schema = parent / "slam_dunk_dataset" / "src" / "slam_dunk_dataset" / "recording.schema.json"
        if repo_schema.is_file():
            return repo_schema

    raise FileNotFoundError(
        "Could not locate recording.schema.json in package directory or slam_dunk_dataset."
    )


def _make_validator(schema: dict[str, Any]) -> Any:
    """Return a validator for the recording schema that works with old jsonschema too.

    The schema is draft 2020-12 with a relative ``$id``. ROS 2 Humble (Ubuntu 22.04)
    ships jsonschema 3.2, which has no 2020-12 validator and resolves the local
    ``$ref``s against that relative ``$id`` into a URL it can't fetch. The schema
    only uses keywords that draft 7 has as well, so there we validate it as draft 7
    with the ``$id`` removed, which makes ``#/$defs/...`` resolve within the document.
    """
    if hasattr(jsonschema, "Draft202012Validator"):
        return jsonschema.Draft202012Validator(schema)
    schema = {k: v for k, v in schema.items() if k not in ("$id", "$schema")}
    return jsonschema.Draft7Validator(schema)


def load_and_validate_dataset(dataset_dir: str | Path) -> DatasetInfo:
    """Validate a SLAM Dunk dataset directory and collect diagnostic warnings."""
    root = Path(dataset_dir).expanduser().resolve()
    if not root.is_dir():
        raise FileNotFoundError(f"Dataset directory does not exist: {root}")

    rec_path = root / "recording.yaml"
    if not rec_path.is_file():
        raise FileNotFoundError(f"Missing recording.yaml in dataset: {rec_path}")

    bag_dir = root / "bag"
    if not bag_dir.is_dir():
        raise FileNotFoundError(f"Missing bag/ directory in dataset: {bag_dir}")

    mcap_files = list(bag_dir.glob("*.mcap"))
    if not mcap_files:
        raise FileNotFoundError(f"No .mcap files found in {bag_dir}")

    raw_text = rec_path.read_text(encoding="utf-8")
    parsed = _yaml_load(raw_text)
    if not isinstance(parsed, dict):
        raise ValueError(f"recording.yaml must parse to a YAML mapping: {rec_path}")

    schema = json.loads(_find_schema_path().read_text(encoding="utf-8"))
    _make_validator(schema).validate(parsed)

    warnings: list[str] = []
    if "imu" not in parsed:
        warnings.append(
            "Dataset has no 'imu' section in recording.yaml (visual-only; VIO backends cannot run)."
        )
    elif parsed["imu"].get("bias_corrected") is True:
        warnings.append(
            "IMU has bias_corrected=true; platform bias jumps can degrade VIO accuracy."
        )

    cam = parsed.get("camera", {})
    if "calibration" not in cam:
        if "device" in cam:
            warnings.append(
                "No camera.calibration found; backends will fall back to uncalibrated camera.device parameters."
            )
        else:
            warnings.append(
                "Neither camera.calibration nor camera.device found; backends must estimate or use defaults."
            )

    if "imu" in parsed and "calibration" not in parsed["imu"]:
        warnings.append(
            "No imu.calibration noise parameters found; backends will use generic smartphone IMU defaults."
        )

    return DatasetInfo(
        dataset_dir=root,
        bag_dir=bag_dir,
        recording_yaml_text=raw_text,
        recording=parsed,
        warnings=tuple(warnings),
    )
