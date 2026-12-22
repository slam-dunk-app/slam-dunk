"""Unit tests for OpenVINS config generation and SE(3) transforms."""

from pathlib import Path

import numpy as np
import pytest

try:
    import yaml

    def _yaml_load(text: str) -> dict:
        return yaml.safe_load(text)
except ModuleNotFoundError:
    from ruamel.yaml import YAML

    def _yaml_load(text: str) -> dict:
        return YAML(typ="safe").load(text)

from slam_dunk_openvins.config_gen import feature_sigma_px, fit_radtan4, generate_openvins_configs
from slam_dunk_openvins.transforms import (
    quat_to_rot,
    rot_to_quat,
    transform_imu_pose_to_camera,
)

REPO_ROOT = Path(__file__).resolve().parents[4]


def _load_yaml_with_opencv_header(path: Path) -> dict:
    lines = path.read_text(encoding="utf-8").splitlines()
    assert lines[0] == "%YAML:1.0"
    return _yaml_load("\n".join(lines[1:]))


def test_generate_from_android_example(tmp_path: Path) -> None:
    rec = _yaml_load(
        (REPO_ROOT / "docs" / "examples" / "recording-android.yaml").read_text(
            encoding="utf-8"
        )
    )
    res = generate_openvins_configs(rec, image_width=1024, image_height=768, out_dir=tmp_path)

    assert res.warnings == ()
    est = _load_yaml_with_opencv_header(res.estimator_config_path)
    imu = _load_yaml_with_opencv_header(res.imu_chain_path)
    cam = _load_yaml_with_opencv_header(res.imucam_chain_path)

    assert est["max_cameras"] == 1
    assert est["use_stereo"] is False
    assert imu["imu0"]["rostopic"] == "/imu/data_raw"
    assert imu["imu0"]["update_rate"] == 460.0
    assert imu["imu0"]["Tg"] == [[0.0, 0.0, 0.0], [0.0, 0.0, 0.0], [0.0, 0.0, 0.0]]

    # Should prefer calibration over device
    assert cam["cam0"]["intrinsics"] == [501.7, 500.2, 359.5, 638.2]
    assert cam["cam0"]["resolution"] == [1024, 768]
    assert cam["cam0"]["timeshift_cam_imu"] == 0.016
    assert cam["cam0"]["rostopic"] == "/camera/image_raw"


def test_generate_without_imu_raises(tmp_path: Path) -> None:
    rec = _yaml_load(
        (REPO_ROOT / "docs" / "examples" / "recording-minimal.yaml").read_text(
            encoding="utf-8"
        )
    )
    with pytest.raises(ValueError, match="no 'imu' section"):
        generate_openvins_configs(rec, image_width=640, image_height=480, out_dir=tmp_path)


def test_radtan_5_coeffs_are_refit_to_4(tmp_path: Path) -> None:
    rec = {
        "format": "slam-dunk-dataset",
        "format_version": 5,
        "camera": {
            "device": {
                "intrinsics": [404.0, 404.0, 512.0, 383.0],
                "distortion": {
                    "model": "radtan",
                    "values": [0.0137, -0.0239, 0.00003, 0.00067, 0.0107],
                },
            }
        },
        "imu": {"rate_hz": 200},
    }
    res = generate_openvins_configs(rec, 1024, 768, tmp_path)
    cam = _load_yaml_with_opencv_header(res.imucam_chain_path)
    coeffs = cam["cam0"]["distortion_coeffs"]
    assert len(coeffs) == 4
    assert any("approximated the 5-coefficient" in w for w in res.warnings)

    # The 4-coefficient model reproduces the 5-coefficient one far better than
    # simply dropping k3 (which is off by tens of pixels in the corners).
    _, mean_px, max_px = fit_radtan4(rec["camera"]["device"]["distortion"]["values"],
                                     [404.0, 404.0, 512.0, 383.0], 1024, 768)
    assert mean_px < 1.5
    assert max_px < 10.0
    _, _, max_dropped = fit_radtan4([0.0137, -0.0239, 0.00003, 0.00067, 0.0], [404.0, 404.0, 512.0, 383.0], 1024, 768)
    assert max_dropped < 1e-6  # a model without k3 is reproduced exactly


def test_radtan_refit_refuses_a_model_that_cannot_be_inverted() -> None:
    # A strongly negative k3 makes the model fold over well inside the image, so
    # most of it can't be undistorted; a fit over the rest would mean nothing.
    with pytest.raises(ValueError, match="can't be inverted"):
        fit_radtan4([0.0, 0.0, 0.0, 0.0, -2.0], [404.0, 404.0, 512.0, 383.0], 1024, 768)


def test_values_derived_from_the_camera(tmp_path: Path) -> None:
    rec = {
        "format": "slam-dunk-dataset",
        "format_version": 5,
        "camera": {
            "timestamp_refers_to": "start_of_exposure",
            "rolling_shutter_readout_s": 0.032,
            "device": {"intrinsics": [400.0, 400.0, 512.0, 383.0]},
        },
        "imu": {"rate_hz": 200},
    }
    res = generate_openvins_configs(rec, 1024, 768, tmp_path)
    cam = _load_yaml_with_opencv_header(res.imucam_chain_path)
    est = _load_yaml_with_opencv_header(res.estimator_config_path)
    # Image time moved to the middle row.
    assert cam["cam0"]["timeshift_cam_imu"] == pytest.approx(0.016)
    # Stillness threshold scales with the focal length.
    assert est["init_max_disparity"] == pytest.approx(400.0 * 10.0 / 458.0, abs=0.1)
    # Rolling shutter inflates the feature noise.
    assert est["up_msckf_sigma_px"] == pytest.approx(feature_sigma_px(400.0, 0.032))
    assert feature_sigma_px(400.0, 0.032) > 3.0
    assert feature_sigma_px(400.0, None) == 1.0
    # Uncalibrated extrinsics are refined online.
    assert est["calib_cam_extrinsics"] is True


def test_transform_imu_pose_to_camera() -> None:
    # 90-degree rotation around Z for IMU in world
    q_wi = (0.0, 0.0, np.sqrt(0.5), np.sqrt(0.5))
    t_wi = (1.0, 2.0, 3.0)

    t_ic = np.array(
        [
            [1.0, 0.0, 0.0, 0.1],
            [0.0, -1.0, 0.0, 0.0],
            [0.0, 0.0, -1.0, 0.0],
            [0.0, 0.0, 0.0, 1.0],
        ]
    )
    pos_wc, quat_wc = transform_imu_pose_to_camera(t_wi, q_wi, t_ic)
    # R_wi rotates x=[0.1,0,0] to y=[0,0.1,0]
    assert np.allclose(pos_wc, (1.0, 2.1, 3.0), atol=1e-6)
    r_wc = quat_to_rot(*quat_wc)
    expected_r = quat_to_rot(*q_wi) @ t_ic[:3, :3]
    assert np.allclose(r_wc, expected_r, atol=1e-6)
    # Round-trip quaternion check
    q_back = rot_to_quat(r_wc)
    assert np.allclose(quat_to_rot(*q_back), expected_r, atol=1e-6)


# Keys that OpenVINS 2.7 requires in estimator_config.yaml (parse_config without
# required=false); OpenVINS exits if any is missing.
OPENVINS_REQUIRED_KEYS = """
verbosity use_fej integration use_stereo max_cameras calib_cam_extrinsics
calib_cam_intrinsics calib_cam_timeoffset calib_imu_intrinsics
calib_imu_g_sensitivity max_clones max_slam max_slam_in_update max_msckf_in_update
dt_slam_delay gravity_mag feat_rep_msckf feat_rep_slam feat_rep_aruco try_zupt
zupt_chi2_multipler zupt_max_velocity zupt_noise_multiplier zupt_max_disparity
zupt_only_at_beginning init_window_time init_imu_thresh init_max_disparity
init_max_features init_dyn_use init_dyn_mle_opt_calib init_dyn_mle_max_iter
init_dyn_mle_max_time init_dyn_mle_max_threads init_dyn_num_pose init_dyn_min_deg
init_dyn_inflation_ori init_dyn_inflation_vel init_dyn_inflation_bg
init_dyn_inflation_ba init_dyn_min_rec_cond init_dyn_bias_g init_dyn_bias_a
record_timing_information record_timing_filepath use_klt track_frequency
downsample_cameras num_opencv_threads use_aruco downsize_aruco up_msckf_sigma_px
up_msckf_chi2_multipler up_slam_sigma_px up_slam_chi2_multipler up_aruco_sigma_px
up_aruco_chi2_multipler use_mask relative_config_imu relative_config_imucam
""".split()


def test_configs_are_readable_by_opencv(tmp_path: Path) -> None:
    """OpenVINS reads its configs with OpenCV's YAML parser, which is stricter than PyYAML."""
    cv2 = pytest.importorskip("cv2")
    rec = _yaml_load(
        (REPO_ROOT / "docs" / "examples" / "recording-android.yaml").read_text(encoding="utf-8")
    )
    res = generate_openvins_configs(rec, 1024, 768, tmp_path)

    est = cv2.FileStorage(str(res.estimator_config_path), cv2.FILE_STORAGE_READ)
    missing = [k for k in OPENVINS_REQUIRED_KEYS if est.getNode(k).empty()]
    assert missing == []
    assert est.getNode("max_cameras").real() == 1
    assert est.getNode("relative_config_imu").string() == "kalibr_imu_chain.yaml"

    # Keep each FileStorage alive while its nodes are used.
    cam_fs = cv2.FileStorage(str(res.imucam_chain_path), cv2.FILE_STORAGE_READ)
    cam = cam_fs.getNode("cam0")
    t_imu_cam = cam.getNode("T_imu_cam")
    assert t_imu_cam.size() == 4
    assert t_imu_cam.at(1).at(3).real() == pytest.approx(-0.009)
    assert cam.getNode("distortion_model").string() == "radtan"
    assert cam.getNode("resolution").at(0).real() == 1024

    imu_fs = cv2.FileStorage(str(res.imu_chain_path), cv2.FILE_STORAGE_READ)
    imu = imu_fs.getNode("imu0")
    assert imu.getNode("gyroscope_noise_density").real() == pytest.approx(0.002)
    assert imu.getNode("rostopic").string() == "/imu/data_raw"


def test_loop_feats_become_features_and_landmarks() -> None:
    from slam_dunk_openvins.outputs import pack_landmarks, split_loop_feats

    points = [(1.0, 2.0, 3.0), (4.0, 5.0, 6.0)]
    # [0, 0, u, v, id]; the second feature has no measurement in this image.
    channels = [[0, 0, 100.5, 200.25, 7], [0, 0, 0.0, 0.0, 8]]
    ids, us, vs, landmarks = split_loop_feats(points, channels)
    assert (ids, us, vs) == ([7], [100.5], [200.25])
    assert landmarks == [(1.0, 2.0, 3.0, 7), (4.0, 5.0, 6.0, 8)]
    data = pack_landmarks(landmarks)
    assert len(data) == 32
    assert np.frombuffer(data[12:16], "<u4")[0] == 7


def test_camera_pose_from_loop_topics() -> None:
    from slam_dunk_openvins.outputs import camera_pose, pose_matrix

    # IMU 1 m along x, turned 90 degrees about z; camera 0.1 m along the IMU's x.
    t_world_imu = pose_matrix((1.0, 0.0, 0.0), (0.0, 0.0, np.sqrt(0.5), np.sqrt(0.5)))
    t_imu_camera = pose_matrix((0.1, 0.0, 0.0), (0.0, 0.0, 0.0, 1.0))
    t_world_camera = camera_pose(t_world_imu, t_imu_camera)
    assert np.allclose(t_world_camera[:3, 3], (1.0, 0.1, 0.0))


def test_poses_are_paired_with_their_own_extrinsic_in_any_order() -> None:
    import itertools

    from slam_dunk_openvins.outputs import PosePairer

    # Each topic arrives in order (one publisher, reliable); the two topics
    # interleave in any way. Try every interleaving.
    stamps = [10, 20, 30, 40, 50]
    n = len(stamps)
    orders = []
    for pose_slots in itertools.combinations(range(2 * n), n):
        poses, exts = iter(stamps), iter(stamps)
        orders.append(
            [("pose", next(poses)) if i in pose_slots else ("ext", next(exts)) for i in range(2 * n)]
        )
    for order in orders:
        pairer = PosePairer(max_waiting=10)
        released = []
        for kind, s in order:
            if kind == "pose":
                released += pairer.add_pose(s, f"pose{s}")
            else:
                released += pairer.add_extrinsic(s, np.full((4, 4), s))
        # Every pose comes out once, in stamp order, with its own extrinsic.
        assert [r[0] for r in released] == stamps, order
        assert all(r[1] == f"pose{r[0]}" and r[2][0, 0] == r[0] for r in released), order
        assert pairer.substituted == 0


def test_a_lost_extrinsic_is_replaced_after_a_bounded_wait() -> None:
    from slam_dunk_openvins.outputs import PosePairer

    pairer = PosePairer(max_waiting=2)
    released = pairer.add_extrinsic(5, np.full((4, 4), 5))
    released += pairer.add_pose(10, "p10")  # its extrinsic never comes
    for s in (20, 30):
        released += pairer.add_pose(s, f"p{s}")
        released += pairer.add_extrinsic(s, np.full((4, 4), s))
    assert [r[0] for r in released] == [10, 20, 30]
    assert pairer.substituted == 1
    assert released[0][2][0, 0] == 20  # the latest extrinsic at that point
