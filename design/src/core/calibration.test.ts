/** The rules of calibrating (behaviour.md, "Calibration"). */

import { describe, expect, it } from "vitest";
import {
  calibrationCount,
  calibrationDetail,
  calibrationHint,
  issues,
  overall,
  resultSummary,
  TEXT,
} from "./content.ts";
import {
  CALIBRATION_MIN_VIEWS,
  CALIBRATION_MOTION_MS,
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
} from "./state.ts";
import { run, state } from "./test-support.ts";

const desk: Calibration = {
  id: "desk",
  name: "Desk",
  createdAt: 1000,
  errorPx: 0.31,
  withImu: false,
};
const wall: Calibration = { ...desk, id: "wall", name: "Wall", createdAt: 2000, errorPx: 0.62 };
const result: CalibrationResult = { errorPx: 0.4, ownErrorPx: null, imu: null, moved: false };

/** A phone without an IMU that could be used: the calibration is of the camera alone. */
const cameraOnly = (): AppState => {
  const s = state();
  return { ...s, settings: { ...s.settings, imu: false } };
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

const collecting = (views: number, s: AppState = cameraOnly()) =>
  run(onCalibrationPage(s), [
    [200, { type: "startCalibration" }],
    [300, progress(views)],
  ]);

/** All views are in and the phone is moved about, since 400. */
const moving = () =>
  run(collecting(CALIBRATION_VIEWS - 1, state()), [[400, progress(CALIBRATION_VIEWS)]]);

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

  it("drops a result that wasn't saved when it closes", () => {
    const s = run(computed(), [[500, { type: "back" }]]);
    expect(s.calibrationResult).toBeNull();
    expect(pageOpen(s)).toBe(false);
  });
});

describe("collecting views", () => {
  it("starts with Start: the page closes and every other control goes", () => {
    const s = run(onCalibrationPage(), [[200, { type: "startCalibration" }]]);
    expect(pageOpen(s)).toBe(false);
    expect(s.calibrating).toEqual({
      startedAt: 200,
      views: 0,
      sight: "none",
      movingSince: null,
      computing: false,
    });
    expect(run(s, [[300, { type: "tapDrop", drop: "status" }]])).toEqual(s);
    expect(shutterEnabled(s)).toBe(true);
  });

  it("needs the camera", () => {
    const s = run(onCalibrationPage(), [
      [150, { type: "permissionsChanged", permissions: { camera: "denied" } }],
      [200, { type: "startCalibration" }],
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
    const s = collecting(20);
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

describe("moving about, with an IMU", () => {
  it("follows the views, for a set time", () => {
    let s = moving();
    const c = s.calibrating;
    expect(c?.movingSince).toBe(400);
    expect(c?.computing).toBe(false);
    expect(c && calibrationCount(c, 400)).toBe("00:20");
    expect(c && calibrationCount(c, 400 + CALIBRATION_MOTION_MS - 4500)).toBe("00:05");
    expect(c && calibrationHint(c)).toBe("Keep the board in view");
    s = run(s, [[1000, progress(CALIBRATION_VIEWS + 3, "moving")]]);
    // No more views are taken.
    expect(s.calibrating?.views).toBe(CALIBRATION_VIEWS);
    expect(s.calibrating && calibrationHint(s.calibrating)).toBe(
      "Keep moving: turn and shift the phone",
    );
    s = run(s, [[400 + CALIBRATION_MOTION_MS - 1, { type: "tick" }]]);
    expect(s.calibrating?.computing).toBe(false);
    s = run(s, [[400 + CALIBRATION_MOTION_MS, { type: "tick" }]]);
    expect(s.calibrating?.computing).toBe(true);
  });

  it("is ended early by the record button", () => {
    const s = run(moving(), [[5000, { type: "tapShutter" }]]);
    expect(s.calibrating?.computing).toBe(true);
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
      const c = collecting(CALIBRATION_VIEWS, s).calibrating;
      expect(c?.movingSince).toBeNull();
      expect(c?.computing).toBe(true);
    }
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
    expect(calibrationDetail({ ...desk, createdAt: now - 60_000, withImu: true }, now)).toMatch(
      / · 0\.31 px · with IMU$/,
    );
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

describe("a camera without values of its own", () => {
  const problem = (s: AppState) => issues(s).find((i) => i.title === "Camera not calibrated");

  it("is a problem until a calibration is chosen", () => {
    expect(problem(state())).toBeUndefined();
    const m = state().measurements;
    let s: AppState = {
      ...withCalibrations([desk]),
      measurements: { ...m, camera: { ...m.camera, ownCalibration: false } },
    };
    expect(problem(s)?.level).toBe("warning");
    expect(overall(s)).toBe("warning");
    s = run(s, [[0, { type: "chooseCalibration", id: desk.id }]]);
    expect(problem(s)).toBeUndefined();
  });
});

describe("a result", () => {
  it("is judged by its error", () => {
    expect(resultSummary({ ...result, errorPx: 0.31 })).toEqual({
      verdict: "Good calibration",
      facts: ["Error: 0.31 px"],
    });
    expect(resultSummary({ ...result, errorPx: 0.7 }).verdict).toBe("Usable calibration");
    expect(resultSummary({ ...result, errorPx: 1.8, ownErrorPx: 2.4 })).toEqual({
      verdict: "Poor calibration – better try again",
      facts: ["Error: 1.80 px", "The phone's own values: 2.40 px"],
    });
  });

  it("says what was found about the IMU", () => {
    const imuLine = (r: CalibrationResult) =>
      resultSummary(r).facts.find((f) => f.startsWith("Camera to IMU"));
    expect(imuLine(result)).toBeUndefined();
    expect(imuLine({ ...result, moved: true })).toBe(
      "Camera to IMU: not found – too little motion",
    );
    expect(
      imuLine({ ...result, moved: true, imu: { timeOffsetMs: 3.2, distanceMeasured: true } }),
    ).toBe("Camera to IMU: rotation, distance, time offset 3 ms");
    expect(
      imuLine({ ...result, moved: true, imu: { timeOffsetMs: -12.4, distanceMeasured: false } }),
    ).toBe("Camera to IMU: rotation, time offset -12 ms; too little motion for the distance");
  });
});
