"""Validate the contents of recording.yaml."""

from __future__ import annotations

import json
import math
from pathlib import Path
from typing import Any

import jsonschema
import numpy as np
from ruamel.yaml import YAML

from slam_dunk_dataset.format import FORMAT_NAME, FORMAT_VERSION, LEGACY_FORMAT_NAME, recording_schema

_VALIDATOR = jsonschema.Draft202012Validator(json.loads(recording_schema()))


class RecordingError(ValueError):
    """recording.yaml doesn't follow the format."""


def validate_recording(doc: Any) -> list[str]:
    """Return the problems with a recording.yaml document (empty if none)."""
    if not isinstance(doc, dict):
        return ["recording.yaml is not a mapping"]
    if doc.get("format") not in (FORMAT_NAME, LEGACY_FORMAT_NAME):
        return [f"format is {doc.get('format')!r}, expected {FORMAT_NAME!r}"]
    if doc.get("format_version") in (2, 3, 4):
        # Versions 3 to 5 only add optional fields and topics; frame metadata without
        # post_raw_gain reads as unknown.
        return [
            f"format_version is {doc['format_version']}; this tool reads version 5. "
            "Version 5 only adds optional fields and topics, so change format_version "
            "to 5 in recording.yaml."
        ]
    if doc.get("format_version") != FORMAT_VERSION:
        return [
            f"format_version is {doc.get('format_version')!r}; this tool reads "
            f"version {FORMAT_VERSION}. Convert the recording again with a "
            f"current importer."
        ]
    problems = [
        f"{where}: {value} is not a finite number"
        for where, value in _non_finite(
            {k: v for k, v in doc.items() if k != "extra"}
        )
    ]
    for err in sorted(_VALIDATOR.iter_errors(doc), key=lambda e: list(e.path)):
        where = ".".join(str(p) for p in err.path) or "(top level)"
        problems.append(f"{where}: {err.message}")
    if problems:
        return problems

    # What the schema can't express.
    camera = doc.get("camera", {})
    for part in ("device", "calibration"):
        T = camera.get(part, {}).get("T_imu_camera")
        if T is None:
            continue
        T = np.array(T, dtype=float)
        R = T[:3, :3]
        if not np.allclose(T[3], [0, 0, 0, 1]):
            problems.append(f"camera.{part}.T_imu_camera: last row must be [0, 0, 0, 1]")
        if not np.allclose(R @ R.T, np.eye(3), atol=1e-3) or np.linalg.det(R) < 0:
            problems.append(
                f"camera.{part}.T_imu_camera: top-left 3x3 is not a rotation"
            )
        intr = camera.get(part, {}).get("intrinsics")
        if intr is not None and (intr[0] <= 0 or intr[1] <= 0):
            problems.append(f"camera.{part}.intrinsics: fx and fy must be positive")
    return problems


def _non_finite(node: Any, where: str = ""):
    """Yield (path, value) of every NaN or infinite number in node.

    YAML can express .nan and .inf, and JSON Schema treats them as numbers.
    """
    if isinstance(node, dict):
        for k, v in node.items():
            yield from _non_finite(v, f"{where}.{k}" if where else str(k))
    elif isinstance(node, list):
        for i, v in enumerate(node):
            yield from _non_finite(v, f"{where}[{i}]")
    elif isinstance(node, float) and not math.isfinite(node):
        yield where, node


def load_recording(path: Path | str) -> dict:
    """Load and validate recording.yaml; raise RecordingError if invalid."""
    doc = YAML(typ="safe").load(Path(path).read_text())
    problems = validate_recording(doc)
    if problems:
        raise RecordingError("; ".join(problems))
    return doc
