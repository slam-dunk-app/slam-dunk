#!/usr/bin/env bash
# The calibration benchmark: simulates each phone being calibrated, runs the app's own calibration
# on what the phone would have recorded, and scores the result against what was simulated.
#
#   VAMR_OPENCV_NATIVE=/path/to/native ./run.sh                 # phones A, B and C
#   VAMR_OPENCV_NATIVE=/path/to/native ./run.sh phone-a         # one
#   SEED=2 OUT=out-seed2 ./run.sh                                # another hand, another noise
#
# VAMR_OPENCV_NATIVE is the folder build_opencv.sh puts OpenCV's native library in.
# A phone that is already simulated isn't simulated again: delete its folder to redo it.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
out=$(realpath -m "${OUT:-$here/out}")
seed=${SEED:-1}
: "${VAMR_OPENCV_NATIVE:?set VAMR_OPENCV_NATIVE to the folder with libopencv_java4.so (see build_opencv.sh)}"
export VAMR_OPENCV_NATIVE
phones=("$@")
[ ${#phones[@]} -gt 0 ] || phones=(phone-a phone-b phone-c)
mkdir -p "$out"

app_test() {
    (cd "$here/../android" && ./gradlew :app:testDebugUnitTest --tests "io.github.slam_dunk_app.slamdunk.calibration.SimulatedPhoneTest.$1" ${GRADLE_ARGS:-})
}

# While the app's calibration runs, nobody can read the true values: every truth folder is locked.
lock_truth() { chmod 000 "$out"/*/truth 2>/dev/null || true; }
unlock_truth() { chmod 755 "$out"/*/truth 2>/dev/null || true; }
trap unlock_truth EXIT

# The board, drawn by the app's code, for the simulation to print.
[ -f "$out/board.png" ] || VAMR_SIM_BOARD="$out/board.png" app_test "draws the board"

for phone in "${phones[@]}"; do
    if [ ! -f "$out/$phone/recording/done" ]; then
        uv run "$here/sim.py" "$phone" --out "$out/$phone" --board "$out/board.png" --seed "$seed" --workers "${WORKERS:-4}"
        touch "$out/$phone/recording/done"
    fi
    # The app's calibration sees the recording and nothing else.
    rm -rf "$out/$phone/result"
    lock_truth
    VAMR_SIM="$out/$phone/recording" VAMR_SIM_OUT="$out/$phone/result" app_test "calibrates a simulated phone"
    unlock_truth
done

uv run "$here/evaluate.py" "$out" ${TEX:+--tex "$TEX"}
