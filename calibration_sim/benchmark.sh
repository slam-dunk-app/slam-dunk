#!/usr/bin/env bash
# The calibration benchmark: three simulated phones, calibrated by the app's own code, and tables
# of how far what it found is from what was simulated.
#
#   VAMR_OPENCV_NATIVE=/path/to/native ./benchmark.sh            # the three phones
#   VAMR_OPENCV_NATIVE=/path/to/native ./benchmark.sh phone-1    # one
#
# Phones 2 and 3 have IMU noise: each is calibrated five times, on the same pictures, with the
# noise drawn anew (DRAWS=1 for once). Pictures that are already rendered aren't rendered again:
# delete a phone's folder to redo it. Writes out-report/table.md (the tables), results.md (every
# number), one folder a run and logs/ (what the app's build and tests printed).
# See README.md for what to install.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
out=$(realpath -m "${OUT:-$here/out-report}")
draws=${DRAWS:-5}
# Rendering takes all processors but two.
workers=${WORKERS:-$(($(nproc) > 3 ? $(nproc) - 2 : 1))}
: "${VAMR_OPENCV_NATIVE:?set VAMR_OPENCV_NATIVE to the folder with libopencv_java4.so (see build_opencv.sh)}"
export VAMR_OPENCV_NATIVE
phones=("$@")
[ ${#phones[@]} -gt 0 ] || phones=(phone-1 phone-2 phone-3)
mkdir -p "$out/logs"
started=$SECONDS

say() { echo "[$(date +%H:%M:%S)] $*"; }

# One of the benchmark's tests in the app, with what Gradle prints kept in a log.
app_test() {
    if ! (cd "$here/../android" && ./gradlew :app:testDebugUnitTest --console=plain --tests "io.github.slam_dunk_app.slamdunk.calibration.SimulatedPhoneTest.$1" ${GRADLE_ARGS:-}) > "$2" 2>&1; then
        tail -n 40 "$2"
        echo "failed: the whole output is in $2" >&2
        exit 1
    fi
}

# While the app's calibration runs, nobody can read the true values: every truth folder is locked.
lock_truth() { chmod 000 "$out"/*/truth 2>/dev/null || true; }
unlock_truth() { chmod 755 "$out"/*/truth 2>/dev/null || true; }
trap unlock_truth EXIT

# The app's calibration on one run's recording. It sees the recording and nothing else.
calibrate() {
    rm -rf "$out/$1/result"
    lock_truth
    VAMR_SIM="$out/$1/recording" VAMR_SIM_OUT="$out/$1/result" app_test "calibrates a simulated phone" "$out/logs/$1.log"
    unlock_truth
}

# The phones are what the README says they are.
say "checking the phones"
uv run -q "$here/check_phones.py" > "$out/logs/check_phones.log" || { cat "$out/logs/check_phones.log"; exit 1; }

# The board, drawn by the app's code, for the simulation to print.
if [ ! -f "$out/board.png" ]; then
    say "drawing the board with the app's code"
    VAMR_SIM_BOARD="$out/board.png" app_test "draws the board" "$out/logs/board.log"
fi

for phone in "${phones[@]}"; do
    # Phone 1 has no noise: one run. The others: one run a draw of the IMU's noise.
    runs=$draws
    [ "$phone" != phone-1 ] || runs=1
    for draw in $(seq "$runs"); do
        name=$phone
        [ "$draw" = 1 ] || name=$phone-draw-$draw
        if [ "$draw" = 1 ] && [ ! -f "$out/$phone/recording/done" ]; then
            say "$phone: rendering its pictures (about a quarter of an hour)"
            uv run -q "$here/sim.py" "$phone" --out "$out/$phone" --board "$out/board.png" --workers "$workers" > "$out/logs/$phone-render.log"
            touch "$out/$phone/recording/done"
        else
            # Everything but the pictures, written anew: the IMU's samples with this draw's noise.
            uv run -q "$here/sim.py" "$phone" --out "$out/$name" --board "$out/board.png" --no-frames --draw "$draw" > /dev/null
            if [ "$draw" != 1 ]; then
                # The pictures are the phone's own: a link, not a copy.
                [ -L "$out/$name/recording/frames" ] || { rmdir "$out/$name/recording/frames"; ln -s "../../$phone/recording/frames" "$out/$name/recording/frames"; }
            fi
        fi
        say "$phone: the app calibrates it$([ "$runs" = 1 ] || echo " (noise draw $draw of $runs)")"
        calibrate "$name"
    done
done

uv run -q "$here/evaluate.py" "$out" --tables-only
cat <<EOF
Done in $(((SECONDS - started) / 60)) min $(((SECONDS - started) % 60)) s. The files:
  $out/table.md      the two tables above, with their rows as LaTeX
  $out/table.csv     the short table's numbers; draws.csv: the full table's
  $out/results.md    every number of each phone (results.json: the same for a program)
  $out/<phone>/      recording/ what the phone recorded, truth/ what was simulated, result/ what the app found
  $out/logs/         what the app's build and tests printed
EOF
