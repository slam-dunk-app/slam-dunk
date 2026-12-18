/** The rules of calibrating (behaviour.md, "Calibration"). */

import { describe, expect, it } from "vitest";
import {
  boardSquareMm,
  calibrationCount,
  calibrationDetail,
  calibrationName,
  calibrationHint,
  calibrationValues,
  issues,
  ownValues,
  ownValuesDetail,
  overall,
  recordingCalibration,
  resultSummary,
  TEXT,
} from "./content.ts";
import {
  BOARD_SQUARE_MM,
  CALIBRATION_MIN_VIEWS,
  CALIBRATION_MOTION_MS,
  CALIBRATION_STILL_MS,
  CALIBRATION_VIEWS,
  chosenCalibration,
  handlesBack,
  pageDrop,
  pageOpen,
  shutterEnabled,
  type AppEvent,
  type AppState,
  type BoardSight,
  type Calibration,
  type CalibrationResult,
  type CalibrationValues,
  type ImuValues,
  type OwnValues,
} from "./state.ts";
import { run, state } from "./test-support.ts";

const lens: CalibrationValues = {
  model: "equidistant",
  intrinsics: [358.21, 357.9, 511.62, 383.12],
  distortion: [0.012, -0.0041, 0.0013, -0.0002],
  views: 30,
  testViews: 0,
  fitErrorPx: null,
  imu: null,
};
/** The same with five of its views kept out of the fit. */
const tested: CalibrationValues = { ...lens, testViews: 5, fitErrorPx: 0.19 };
// Nearly an exchange of axes, as a camera and an IMU mounted square to the phone give it: 0.3° off.
const imu: ImuValues = {
  transform: [
    [0.002, -0.99999, -0.004, 0.0118],
    [-0.99999, -0.002, -0.001, -0.0342],
    [0.001, 0.004, -0.99999, 0.0021],
    [0, 0, 0, 1],
  ],
  timeOffsetMs: 3.14,
  distanceMeasured: true,
  squareM: 0.0351,
  phoneDiffDeg: 0.42,
};
const desk: Calibration = {
  id: "desk",
  name: "Desk",
  createdAt: 1000,
  errorPx: 0.31,
  values: lens,
};
const wall: Calibration = { ...desk, id: "wall", name: "Wall", createdAt: 2000, errorPx: 0.62 };
const result: CalibrationResult = {
  errorPx: 0.4,
  ownErrorPx: null,
  values: lens,
  moved: false,
  imuProblem: null,
};

const progress = (views: number, sight: BoardSight = "seen"): AppEvent => ({
  type: "calibrationProgress",
  views,
  sight,
});

/** The calibration page, opened from the settings page. */
const onCalibrationPage = (s: AppState = state()) =>
  run(s, [
    [0, { type: "tapDrop", drop: "settings" }],
    [100, { type: "newCalibration" }],
  ]);

/** Views are collected, for the camera alone unless `withImu`. */
const collecting = (views: number, withImu = false, s: AppState = state()) =>
  run(onCalibrationPage(s), [
    [200, { type: "startCalibration", withImu }],
    [300, progress(views)],
  ]);

/** All views are in and the phone is moved about, since 400. */
const moving = () =>
  run(collecting(CALIBRATION_VIEWS - 1, true), [[400, progress(CALIBRATION_VIEWS)]]);

const computed = () =>
  run(collecting(CALIBRATION_VIEWS), [[400, { type: "calibrationComputed", result }]]);

const withCalibrations = (calibrations: Calibration[], chosen: string | null = null): AppState => {
  const s = state();
  return { ...s, calibrations, settings: { ...s.settings, calibration: chosen } };
};

describe("calibration page", () => {
  it("opens from the settings page only", () => {
    expect(run(state(), [[0, { type: "newCalibration" }]]).page).toBeNull();
    const fromStatus = run(state(), [
      [0, { type: "tapDrop", drop: "status" }],
      [100, { type: "newCalibration" }],
    ]);
    expect(fromStatus.page?.id).toBe("status");
    const s = onCalibrationPage();
    expect(s.page?.id).toBe("calibration");
    // The settings drop stays its close button.
    expect(pageDrop("calibration")).toBe("settings");
  });

  it("drops the result too when a pairing link closes the page", () => {
    const s = run(computed(), [
      [500, { type: "codeOpened", laptop: { id: "hub1", name: "charge" } }],
    ]);
    expect(s.page).toBeNull();
    expect(s.calibrationResult).toBeNull();
  });

  it("drops a result that wasn't saved when it closes", () => {
    const s = run(computed(), [[500, { type: "back" }]]);
    expect(s.calibrationResult).toBeNull();
    expect(pageOpen(s)).toBe(false);
  });
});

describe("collecting views", () => {
  it("starts with Camera: the page closes and every other control goes", () => {
    const s = run(onCalibrationPage(), [[200, { type: "startCalibration", withImu: false }]]);
    expect(pageOpen(s)).toBe(false);
    expect(s.calibrating).toEqual({
      startedAt: 200,
      withImu: false,
      views: 0,
      sight: "none",
      movingSince: null,
      still: false,
      computing: false,
      redoOf: null,
    });
    const withImu = run(onCalibrationPage(), [[200, { type: "startCalibration", withImu: true }]]);
    expect(withImu.calibrating?.withImu).toBe(true);
    expect(run(s, [[300, { type: "tapDrop", drop: "status" }]])).toEqual(s);
    expect(shutterEnabled(s)).toBe(true);
  });

  it("needs the camera", () => {
    const s = run(onCalibrationPage(), [
      [150, { type: "permissionsChanged", permissions: { camera: "denied" } }],
      [200, { type: "startCalibration", withImu: false }],
    ]);
    expect(s.calibrating).toBeNull();
  });

  it("ends by itself with all views and waits for the values", () => {
    let s = collecting(CALIBRATION_VIEWS - 1);
    expect(s.calibrating?.computing).toBe(false);
    s = run(s, [[400, progress(CALIBRATION_VIEWS)]]);
    expect(s.calibrating?.computing).toBe(true);
    // Later frames change nothing.
    expect(run(s, [[500, progress(CALIBRATION_VIEWS + 1)]])).toEqual(s);
    s = run(s, [[600, { type: "calibrationComputed", result }]]);
    expect(s.calibrating).toBeNull();
    expect(s.page?.id).toBe("calibration");
    expect(s.calibrationResult).toEqual(result);
  });

  it("ended by hand, is worked out with enough views and dropped with too few", () => {
    const enough = run(collecting(CALIBRATION_MIN_VIEWS), [[400, { type: "tapShutter" }]]);
    expect(enough.calibrating?.computing).toBe(true);
    const few = run(collecting(CALIBRATION_MIN_VIEWS - 1), [[400, { type: "tapShutter" }]]);
    expect(few.calibrating).toBeNull();
    // The tap ended the calibration and started nothing.
    expect(few.recording).toBeNull();
  });

  it("is given up by back, by leaving the app and by losing the camera", () => {
    const s = collecting(15);
    expect(handlesBack(s)).toBe(true);
    expect(run(s, [[400, { type: "back" }]]).calibrating).toBeNull();
    expect(run(s, [[400, { type: "appClosed" }]]).calibrating).toBeNull();
    const lost = run(s, [[400, { type: "permissionsChanged", permissions: { camera: "busy" } }]]);
    expect(lost.calibrating).toBeNull();
  });

  it("ends in a card if the views allow no calibration", () => {
    const s = run(collecting(CALIBRATION_VIEWS), [
      [400, { type: "calibrationComputed", result: null }],
    ]);
    expect(s.calibrating).toBeNull();
    expect(pageOpen(s)).toBe(false);
    expect(s.card?.text).toBe(TEXT.calibrationFailed);
  });

  it("ignores values that come after it was given up", () => {
    const s = run(collecting(CALIBRATION_VIEWS), [[400, { type: "back" }]]);
    expect(run(s, [[500, { type: "calibrationComputed", result }]])).toEqual(s);
  });

  it("counts the views in the pill and says what to do", () => {
    const c = collecting(12).calibrating;
    expect(c && calibrationCount(c, 350)).toBe("12 / 30");
    expect(c && calibrationHint(c)).toBe("Now another place or angle");
    const moving = run(collecting(12), [[400, progress(12, "moving")]]).calibrating;
    expect(moving && calibrationHint(moving)).toBe("Hold still");
    const done = run(collecting(12), [[400, progress(CALIBRATION_VIEWS)]]).calibrating;
    expect(done && calibrationHint(done)).toBe("Working it out…");
  });
});

describe("moving about, with the IMU", () => {
  it("follows the views, for a set time, held still at first", () => {
    let s = moving();
    const c = s.calibrating;
    expect(c?.movingSince).toBe(400);
    expect(c?.computing).toBe(false);
    expect(c && calibrationCount(c, 400)).toBe("01:00");
    expect(c && calibrationCount(c, 400 + CALIBRATION_MOTION_MS - 4500)).toBe("00:05");
    expect(c && calibrationHint(c)).toBe("Hold still");
    s = run(s, [[1000, progress(CALIBRATION_VIEWS + 3, "moving")]]);
    // No more views are taken.
    expect(s.calibrating?.views).toBe(CALIBRATION_VIEWS);
    expect(s.calibrating && calibrationHint(s.calibrating)).toBe("Hold still");
    s = run(s, [[400 + CALIBRATION_STILL_MS - 1, { type: "tick" }]]);
    expect(s.calibrating?.still).toBe(true);
    s = run(s, [[400 + CALIBRATION_STILL_MS, { type: "tick" }]]);
    expect(s.calibrating?.still).toBe(false);
    expect(s.calibrating && calibrationHint(s.calibrating)).toBe(
      "Keep moving: turn and shift the phone",
    );
    s = run(s, [[5000, progress(CALIBRATION_VIEWS, "none")]]);
    expect(s.calibrating && calibrationHint(s.calibrating)).toBe(
      "Board lost: slow down, keep it in view",
    );
    s = run(s, [[400 + CALIBRATION_MOTION_MS - 1, { type: "tick" }]]);
    expect(s.calibrating?.computing).toBe(false);
    s = run(s, [[400 + CALIBRATION_MOTION_MS, { type: "tick" }]]);
    expect(s.calibrating?.computing).toBe(true);
  });

  it("is ended early by the record button, even while held still", () => {
    for (const at of [1000, 5000]) {
      const s = run(moving(), [[at, { type: "tapShutter" }]]);
      expect(s.calibrating?.computing).toBe(true);
      expect(s.calibrating?.still).toBe(false);
    }
  });

  it("is left out for the camera alone, even with a usable IMU", () => {
    const c = collecting(CALIBRATION_VIEWS).calibrating;
    expect(c?.movingSince).toBeNull();
    expect(c?.computing).toBe(true);
  });

  it("is left out without a usable IMU: the camera alone is calibrated", () => {
    const base = state();
    const m = base.measurements;
    const unusable: AppState[] = [
      { ...base, settings: { ...base.settings, imu: false } },
      { ...base, permissions: { ...base.permissions, motion: "denied" } },
      { ...base, measurements: { ...m, imu: { ...m.imu, available: false } } },
      { ...base, measurements: { ...m, imu: { ...m.imu, onCameraClock: false } } },
    ];
    for (const s of unusable) {
      const c = collecting(CALIBRATION_VIEWS, true, s).calibrating;
      expect(c?.movingSince).toBeNull();
      expect(c?.computing).toBe(true);
    }
  });
});

describe("the square size", () => {
  it("is the printed one until it is measured, and is kept", () => {
    const s = onCalibrationPage();
    expect(s.settings.boardSquareMm).toBe(BOARD_SQUARE_MM);
    expect(run(s, [[150, { type: "setBoardSquare", mm: 34.8 }]]).settings.boardSquareMm).toBe(34.8);
  });

  it("is read from what is typed, with a point or a comma", () => {
    expect(boardSquareMm("34.8")).toBe(34.8);
    expect(boardSquareMm(" 34,8 ")).toBe(34.8);
    expect(boardSquareMm("35")).toBe(35);
    for (const text of ["", "0", "-3", "3 cm", "1e3", ","]) expect(boardSquareMm(text)).toBeNull();
  });
});

describe("saved calibrations", () => {
  it("list a saved one newest first, choose it and go back to the settings", () => {
    const s = run({ ...computed(), calibrations: [desk] }, [
      [500, { type: "calibrationSaved", calibration: wall }],
    ]);
    expect(s.calibrations).toEqual([wall, desk]);
    expect(chosenCalibration(s)).toEqual(wall);
    expect(s.calibrationResult).toBeNull();
    expect(s.page?.id).toBe("settings");
  });

  it("say if they know the IMU", () => {
    const now = Date.parse("2026-11-12T15:00:00+01:00");
    const withImu = { ...desk, createdAt: now - 60_000, values: { ...lens, imu } };
    expect(calibrationDetail(withImu, now)).toMatch(/ · 0\.31 px · with IMU$/);
  });

  it("are chosen for recordings, or the phone's own values are", () => {
    let s = withCalibrations([wall, desk]);
    expect(chosenCalibration(s)).toBeNull();
    s = run(s, [[0, { type: "chooseCalibration", id: desk.id }]]);
    expect(chosenCalibration(s)).toEqual(desk);
    // Only what is listed can be chosen.
    expect(run(s, [[100, { type: "chooseCalibration", id: "gone" }]])).toEqual(s);
    expect(chosenCalibration(run(s, [[100, { type: "chooseCalibration", id: null }]]))).toBeNull();
  });

  it("are deleted only after asking", () => {
    let s = run(withCalibrations([wall, desk], desk.id), [
      [0, { type: "tapDrop", drop: "settings" }],
      [100, { type: "askDeleteCalibration", id: desk.id }],
    ]);
    expect(s.page?.selected).toBe(desk.id);
    expect(s.calibrations).toHaveLength(2);
    // Asked again, the question goes.
    const again = run(s, [[200, { type: "askDeleteCalibration", id: desk.id }]]);
    expect(again.page?.selected).toBeNull();
    s = run(s, [[200, { type: "deleteCalibration", id: desk.id }]]);
    expect(s.calibrations).toEqual([wall]);
    expect(s.page?.selected).toBeNull();
    // The deleted one can't stay chosen.
    expect(s.settings.calibration).toBeNull();
  });

  it("give way to a card when a file isn't a calibration of this camera", () => {
    const s = run(state(), [
      [0, { type: "tapDrop", drop: "settings" }],
      [100, { type: "importFailed" }],
    ]);
    expect(pageOpen(s)).toBe(false);
    expect(s.card?.text).toBe(TEXT.importFailed);
  });
});

const NOTHING: OwnValues = { intrinsics: null, distortion: null, transform: null };

describe("what the phone itself reports", () => {
  it("is shown, and what it doesn't report is named", () => {
    const all: OwnValues = {
      intrinsics: [347.5, 347.4, 512, 384.2],
      distortion: [0.0137, -0.0239, 0, 0.0007],
      transform: imu.transform,
    };
    expect(ownValuesDetail(all)).toBe("As the phone reports them");
    expect(ownValues(all)).toEqual([
      "Focal length: 347.5 × 347.4 px",
      "Optical centre: 512.0, 384.2 px",
      "Distortion: 0.0137, -0.0239, 0.0000, 0.0007",
      "Camera axes along the IMU's: x = -y, y = -x, z = -z (0.3° off)",
      "Camera from IMU: 1.2, -3.4, 0.2 cm",
    ]);
    // A phone that says how the camera sits to the IMU but not where, and nothing of the lens.
    const turned: OwnValues = {
      ...NOTHING,
      transform: imu.transform.map((row, r) => (r < 3 ? [...row.slice(0, 3), 0] : row)),
    };
    expect(ownValuesDetail(turned)).toBe("This phone reports no intrinsics");
    expect(ownValues(turned)).toEqual([
      "Intrinsics: not reported",
      "Distortion: not reported",
      "Camera axes along the IMU's: x = -y, y = -x, z = -z (0.3° off)",
      "Camera from IMU: not reported",
    ]);
    expect(ownValuesDetail(NOTHING)).toBe("This phone reports none");
    expect(ownValues(NOTHING)).toEqual([]);
  });
});

describe("a camera without values of its own", () => {
  const problem = (s: AppState) => issues(s).find((i) => i.title === "Camera not calibrated");

  it("is a problem until a calibration is chosen", () => {
    expect(problem(state())).toBeUndefined();
    const m = state().measurements;
    let s: AppState = {
      ...withCalibrations([desk]),
      measurements: { ...m, camera: { ...m.camera, own: NOTHING } },
    };
    expect(problem(s)?.level).toBe("warning");
    expect(overall(s)).toBe("warning");
    s = run(s, [[0, { type: "chooseCalibration", id: desk.id }]]);
    expect(problem(s)).toBeUndefined();
  });
});

describe("a result", () => {
  it("is judged by its error and shows what was found", () => {
    expect(resultSummary({ ...result, errorPx: 0.31 })).toEqual({
      verdict: "Good calibration",
      facts: ["Accuracy: 0.31 px (below 0.5 is good)", ...calibrationValues(lens)],
    });
    expect(resultSummary({ ...result, errorPx: 0.7 }).verdict).toBe("Usable calibration");
    const poor = resultSummary({ ...result, errorPx: 1.8, ownErrorPx: 2.4 });
    expect(poor.verdict).toBe("Poor calibration – better try again");
    expect(poor.facts.slice(0, 2)).toEqual([
      "Accuracy: 1.80 px (below 0.5 is good)",
      "With the phone's own values: 2.40 px",
    ]);
  });

  it("says why moving about told nothing of the IMU", () => {
    const notFound = (r: CalibrationResult) =>
      resultSummary(r).facts.find((f) => f.startsWith("Camera to IMU: not found"));
    expect(notFound(result)).toBeUndefined();
    const advice = [
      ["fewFrames", "move slower"],
      ["littleTurning", "Turn the phone more"],
      ["noMatch", "move more smoothly"],
    ] as const;
    for (const [imuProblem, words] of advice) {
      expect(notFound({ ...result, moved: true, imuProblem })).toContain(words);
    }
  });
});

describe("moving again", () => {
  const found: CalibrationResult = {
    ...result,
    values: { ...lens, views: 27 },
    moved: true,
    imuProblem: "fewFrames",
  };
  const onResult = () =>
    run(moving(), [
      [5000, { type: "tapShutter" }],
      [5100, { type: "calibrationComputed", result: found }],
    ]);

  it("does only the moving about again, with the views as they are", () => {
    let s = run(onResult(), [[6000, { type: "moveAgain" }]]);
    expect(pageOpen(s)).toBe(false);
    expect(s.calibrationResult).toBeNull();
    expect(s.calibrating).toEqual({
      startedAt: 6000,
      withImu: true,
      views: 27,
      sight: "none",
      movingSince: 6000,
      still: true,
      computing: false,
      redoOf: found,
    });
    // It ends as the first time, and the new result takes the old one's place.
    s = run(s, [[6000 + CALIBRATION_MOTION_MS, { type: "tick" }]]);
    expect(s.calibrating?.computing).toBe(true);
    const better: CalibrationResult = {
      ...found,
      values: { ...found.values, imu },
      imuProblem: null,
    };
    s = run(s, [[30_000, { type: "calibrationComputed", result: better }]]);
    expect(s.calibrationResult).toEqual(better);
    expect(s.page?.id).toBe("calibration");
  });

  it("brings the result back when it is given up", () => {
    const again = run(onResult(), [[6000, { type: "moveAgain" }]]);
    const givenUp: AppEvent[] = [
      { type: "back" },
      { type: "appClosed" },
      { type: "permissionsChanged", permissions: { camera: "busy" } },
    ];
    for (const e of givenUp) {
      const s = run(again, [[7000, e]]);
      expect(s.calibrating).toBeNull();
      expect(s.calibrationResult).toEqual(found);
      expect(s.page?.id).toBe("calibration");
    }
  });

  it("needs a result that was moved for", () => {
    const still = run(collecting(CALIBRATION_VIEWS), [
      [400, { type: "calibrationComputed", result }],
    ]);
    // The camera alone was calibrated.
    expect(run(still, [[500, { type: "moveAgain" }]])).toEqual(still);
    // Nothing is worked out yet.
    expect(run(onCalibrationPage(), [[500, { type: "moveAgain" }]])).toEqual(onCalibrationPage());
  });
});

describe("a calibration tested on views kept out of the fit", () => {
  it("says so", () => {
    const { facts } = resultSummary({ ...result, errorPx: 0.31, values: tested });
    expect(facts[0]).toBe("Accuracy: 0.31 px on the test views (below 0.5 is good)");
    expect(calibrationValues(tested).slice(4)).toEqual([
      "Views: 25 to calibrate, 5 to test",
      "Fit to the views calibrated with: 0.19 px",
    ]);
  });
});

describe("naming and showing a calibration", () => {
  it("names a new one by what it calibrated and when", () => {
    const at = new Date(2026, 10, 17, 16, 11).getTime();
    expect(calibrationName(result, at)).toBe("Camera, 17 Nov 16:11");
    expect(calibrationName({ ...result, moved: true }, at)).toBe("Camera and IMU, 17 Nov 16:11");
  });

  it("says while recording which calibration the recording carries", () => {
    expect(recordingCalibration(state())).toBe("Calibration: phone's own values");
    expect(recordingCalibration(withCalibrations([desk], desk.id))).toBe("Calibration: Desk");
    const m = state().measurements;
    expect(
      recordingCalibration({
        ...state(),
        measurements: { ...m, camera: { ...m.camera, own: NOTHING } },
      }),
    ).toBe("Calibration: none");
  });
});

describe("a calibration's values", () => {
  it("are each shown beside what the phone reports for it", () => {
    // A phone that reports its lens and how the camera is turned, but not where it is.
    const turnedOnly = imu.transform.map((row, r) => (r < 3 ? [...row.slice(0, 3), 0] : row));
    const own: OwnValues = {
      intrinsics: [357.43, 357.43, 512.19, 384.77],
      distortion: [-0.0007, -0.0003, 0.0003, -0.0006, 0.0004],
      transform: turnedOnly,
    };
    expect(calibrationValues({ ...lens, imu }, own)).toEqual([
      "Lens model: fisheye (equidistant)",
      "Focal length: 358.2 × 357.9 px (phone: 357.4 × 357.4)",
      "Optical centre: 511.6, 383.1 px (phone: 512.2, 384.8, 1.7 px apart)",
      "Distortion: 0.0120, -0.0041, 0.0013, -0.0002 (phone: -0.0007, -0.0003, 0.0003, -0.0006, 0.0004)",
      "Views: 30",
      "Camera axes along the IMU's: x = -y, y = -x, z = -z (0.3° off)",
      "Against the phone's rotation: 0.4° apart",
      "Camera from IMU: 1.2, -3.4, 0.2 cm (phone: not reported)",
      "Time offset: 3.1 ms (phone: not reported)",
      "Board squares: 35.1 mm",
    ]);
    // A phone that reports nothing: nothing to set beside the values.
    expect(calibrationValues({ ...lens, imu }, NOTHING)).toEqual(
      calibrationValues({ ...lens, imu }),
    );
    // One that reports its lens only.
    expect(
      calibrationValues(
        { ...lens, imu: { ...imu, phoneDiffDeg: null } },
        { ...own, transform: null },
      )[6],
    ).toBe("Against the phone's rotation: not reported");
  });

  it("are shown a line each", () => {
    expect(calibrationValues(lens)).toEqual([
      "Lens model: fisheye (equidistant)",
      "Focal length: 358.2 × 357.9 px",
      "Optical centre: 511.6, 383.1 px",
      "Distortion: 0.0120, -0.0041, 0.0013, -0.0002",
      "Views: 30",
    ]);
    expect(calibrationValues({ ...lens, model: "radtan" })[0]).toBe(
      "Lens model: standard (radtan)",
    );
    expect(calibrationValues({ ...lens, imu }).slice(5)).toEqual([
      "Camera axes along the IMU's: x = -y, y = -x, z = -z (0.3° off)",
      "Against the phone's rotation: 0.4° apart",
      "Camera from IMU: 1.2, -3.4, 0.2 cm",
      "Time offset: 3.1 ms",
      "Board squares: 35.1 mm",
    ]);
    // Without the phone's own rotation to set it against, nor a square size.
    const noDistance = { ...imu, distanceMeasured: false, squareM: null, phoneDiffDeg: null };
    expect(calibrationValues({ ...lens, imu: noDistance }).slice(5)).toEqual([
      "Camera axes along the IMU's: x = -y, y = -x, z = -z (0.3° off)",
      "Camera from IMU: distance not found – shift the phone further, to and fro",
      "Time offset: 3.1 ms",
    ]);
  });
});
