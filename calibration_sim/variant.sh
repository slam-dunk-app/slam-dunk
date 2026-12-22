#!/usr/bin/env bash
# A phone's frames again with other IMU data: the IMU at another place (a control: the answer has
# to follow the IMU's data), or with more noise (how much the method stands). Fast: nothing is
# rendered. The phone itself must have been run first.
#
#   VAMR_OPENCV_NATIVE=/path/to/native ./variant.sh phone-a phone-a-moved --imu-in-camera 0.03,-0.015,-0.006 --title Control
#   VAMR_OPENCV_NATIVE=/path/to/native ./variant.sh phone-d phone-d-noise-3 --imu-noise 3
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
out=$(realpath -m "${OUT:-$here/out}")
: "${VAMR_OPENCV_NATIVE:?set VAMR_OPENCV_NATIVE to the folder with libopencv_java4.so (see build_opencv.sh)}"
export VAMR_OPENCV_NATIVE
phone=$1
name=$2
shift 2
[ -f "$out/$phone/recording/done" ] || { echo "run $phone first (./run.sh $phone)" >&2; exit 1; }

rm -rf "$out/$name"
uv run "$here/sim.py" "$phone" --out "$out/$name" --board "$out/board.png" --seed "${SEED:-1}" --no-frames "$@"
# In place of the empty folder for frames, the phone's own.
[ ! -d "$out/$name/recording/frames" ] || rmdir "$out/$name/recording/frames"
ln -s "../../$phone/recording/frames" "$out/$name/recording/frames"
touch "$out/$name/recording/done"
# While the app's calibration runs, nobody can read the true values: every truth folder is locked.
unlock_truth() { chmod 755 "$out"/*/truth 2>/dev/null || true; }
trap unlock_truth EXIT
chmod 000 "$out"/*/truth 2>/dev/null || true
(cd "$here/../android" && VAMR_SIM="$out/$name/recording" VAMR_SIM_OUT="$out/$name/result" \
    ./gradlew :app:testDebugUnitTest --tests "io.github.slam_dunk_app.slamdunk.calibration.SimulatedPhoneTest.calibrates a simulated phone" ${GRADLE_ARGS:-})
unlock_truth
uv run "$here/evaluate.py" "$out"
