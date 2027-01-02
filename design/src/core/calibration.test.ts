/** The rules of calibrating (behaviour.md, "Calibration"). */

import { describe, expect, it } from "vitest";
import {
  boardSquareMm,
  boardSquareText,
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
  calibrationInUse,
  calibrationSteps,
  type Fact,
} from "./content.ts";
import {
  BOARD_SQUARE_MM,
  type BoardSquareFrom,
  takesBoardSquare,
  CALIBRATION_MIN_VIEWS,
  CALIBRATION_MOTION_MS,
  CALIBRATION_STILL_MS,
  CALIBRATION_VIEWS,
  camera,
  chosenCalibration,
  factoryId,
  factoryValues,
  handlesBack,
  pageDrop,
  pageOpen,
  savedCalibrations,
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
  camera: camera(state())?.id ?? "",
  name: "Desk",
  createdAt: 1000,
  errorPx: 0.31,
  ownErrorPx: null,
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

/** The page a calibration starts from, opened through the settings and the calibration page. */
const onCalibrationPage = (s: AppState = state()) =>
  run(s, [
    [0, { type: "tapDrop", drop: "settings" }],
    [50, { type: "openPage", page: "calibration" }],
    [100, { type: "newCalibration", camera: desk.camera }],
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
  const chosenFor = chosen === null ? {} : { [desk.camera]: chosen };
  return { ...s, calibrations, settings: { ...s.settings, calibrations: chosenFor } };
};

describe("calibration page", () => {
  it("is a submenu of the settings, and starting one a submenu of it", () => {
    expect(run(state(), [[0, { type: "newCalibration", camera: desk.camera }]]).page).toBeNull();
    const fromStatus = run(state(), [
      [0, { type: "tapDrop", drop: "status" }],
      [100, { type: "newCalibration", camera: desk.camera }],
    ]);
    expect(fromStatus.page?.id).toBe("status");
    let s = onCalibrationPage();
    expect(s.page?.id).toBe("newCalibration");
    // The settings drop stays on top, as the back button.
    expect(pageDrop("calibration")).toBe("settings");
    expect(pageDrop("newCalibration")).toBe("settings");
    // It and the platform's back both lead one level up.
    s = run(s, [[200, { type: "tapDrop", drop: "settings" }]]);
    expect(s.page).toMatchObject({ id: "calibration", phase: "open" });
    s = run(s, [[300, { type: "back" }]]);
    expect(s.page).toMatchObject({ id: "settings", phase: "open" });
    expect(pageOpen(run(s, [[400, { type: "back" }]]))).toBe(false);
  });

  it("shows one calibration's details at a time, or the factory calibration", () => {
    const at = (s: AppState, id: string) => run(s, [[200, { type: "toggleDetails", id }]]);
    const on = run(withCalibrations([wall, desk]), [
      [0, { type: "openPage", page: "calibration" }],
    ]);
    const s = at(on, desk.id);
    expect(s.page?.selected).toBe(desk.id);
    expect(at(s, factoryId(desk.camera)).page?.selected).toBe(factoryId(desk.camera));
    expect(at(s, desk.id).page?.selected).toBeNull();
    // Showing details chooses nothing.
    expect(chosenCalibration(s)).toBeNull();
  });

  it("keeps what to calibrate for the next time", () => {
    const s = run(onCalibrationPage(), [[200, { type: "pickCalibrationKind", withImu: false }]]);
    expect(onCalibrationPage(s).settings.calibrationWithImu).toBe(false);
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
    expect(s.page?.id).toBe("calibration");
  });

  it("starts over from a poor result", () => {
    const s = run(computed(), [[500, { type: "tryAgain" }]]);
    expect(s.calibrationResult).toBeNull();
    expect(s.page).toMatchObject({ id: "newCalibration", phase: "open", since: 500 });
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
    expect(s.page?.id).toBe("newCalibration");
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
    expect(s.calibrating && calibrationHint(s.calibrating)).toBe("Keep turning and shifting");
    s = run(s, [[5000, progress(CALIBRATION_VIEWS, "none")]]);
    expect(s.calibrating && calibrationHint(s.calibrating)).toBe("Board lost – slow down");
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
  it("a laptop sends as a guess never replaces what the user entered", () => {
    expect(takesBoardSquare("guess", "guess")).toBe(true);
    const entered = run(state(), [[0, { type: "setBoardSquare", mm: BOARD_SQUARE_MM }]]).settings;
    expect(takesBoardSquare(entered.boardSquareFrom, "guess")).toBe(false);
    expect(takesBoardSquare(entered.boardSquareFrom, "screen")).toBe(true);
    expect(takesBoardSquare("screen", "guess")).toBe(true);
  });

  it("always shows a decimal if it is exact", () => {
    const { settings } = state();
    const text = (boardSquareMm: number, boardSquareFrom: BoardSquareFrom) =>
      boardSquareText({ ...settings, boardSquareMm, boardSquareFrom });
    expect(text(28, "screen")).toBe("28.0");
    expect(text(28, "guess")).toBe("28");
    expect(text(34.8, "user")).toBe("34.8");
  });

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

describe("calibrating a camera that isn't in use", () => {
  const settingsCamera = desk.camera;
  const onPage = () =>
    run(state(), [
      [0, { type: "openPage", page: "calibration" }],
      [50, { type: "toggleCalibrationCamera", camera: "0" }],
      [100, { type: "newCalibration", camera: "0" }],
    ]);

  it("switches to it until the result is saved, and shows it on the calibration page", () => {
    let s = onPage();
    expect(camera(s)?.id).toBe("0");
    s = run(s, [
      [200, { type: "startCalibration", withImu: false }],
      [300, progress(CALIBRATION_VIEWS)],
    ]);
    // The page has gone; the calibration goes on with that camera.
    s = run(s, [[5000, { type: "tick" }]]);
    expect(camera(s)?.id).toBe("0");
    s = run(s, [[5100, { type: "calibrationComputed", result }]]);
    expect(camera(s)?.id).toBe("0");
    const main = { ...desk, id: "main", camera: "0" };
    s = run(s, [[5200, { type: "calibrationSaved", calibration: main }]]);
    expect(camera(s)?.id).toBe(settingsCamera);
    expect(s.settings.camera).toBe("auto");
    expect(s.settings.calibrations).toEqual({ "0": "main" });
    expect(s.page).toMatchObject({ id: "calibration", camera: "0" });
  });

  it("switches back when it is given up, without a card", () => {
    const back = run(onPage(), [[200, { type: "back" }]]);
    expect(camera(back)?.id).toBe(settingsCamera);
    expect(back.page).toMatchObject({ id: "calibration", camera: "0" });
    const started = run(onPage(), [
      [200, { type: "startCalibration", withImu: false }],
      [5000, { type: "tick" }],
      [5100, { type: "back" }],
    ]);
    expect(started.calibrating).toBeNull();
    expect(camera(started)?.id).toBe(settingsCamera);
    expect(started.card).toBeNull();
  });

  it("records with the camera in use as soon as it is given up", () => {
    const s = run(onPage(), [
      [200, { type: "startCalibration", withImu: false }],
      // The page is still closing.
      [300, { type: "back" }],
      [400, { type: "tapShutter" }],
    ]);
    expect(s.recording?.cameraId).toBe(settingsCamera);
  });

  it("ends when no camera can record any more", () => {
    const none: AppEvent = { type: "frameRatesChanged", frameRates: [] };
    const only = (s: AppState): AppState => ({
      ...s,
      measurements: { ...s.measurements, cameras: s.measurements.cameras.slice(0, 1) },
    });
    expect(run(only(collecting(5)), [[600, none]]).calibrating).toBeNull();
    const s = run(only(computed()), [[600, none]]);
    expect(s.calibrationResult).toBeNull();
    expect(s.page?.id).toBe("calibration");
  });

  it("still says that the chosen camera has gone", () => {
    const manual = run(state(), [[0, { type: "toggleSetting", setting: "autoCamera" }]]);
    const s = run(collecting(5, false, manual), [[5000, { type: "tick" }]]);
    const cameras = s.measurements.cameras.filter((c) => c.id !== camera(s)?.id);
    const gone = run(s, [[5100, { type: "camerasChanged", cameras }]]);
    expect(gone.calibrating).toBeNull();
    expect(gone.card?.text).toContain("not available");
  });

  it("ends if that camera goes, not if the one in use does", () => {
    const without = (s: AppState, id: string) =>
      run(s, [
        [
          600,
          {
            type: "camerasChanged",
            cameras: s.measurements.cameras.filter((c) => c.id !== id),
          },
        ],
      ]);
    expect(without(onPage(), "0").page?.id).toBe("calibration");
    const started = run(onPage(), [[200, { type: "startCalibration", withImu: false }]]);
    expect(without(started, "0").calibrating).toBeNull();
    expect(without(started, settingsCamera).calibrating).not.toBeNull();
  });
});

describe("another camera in use", () => {
  it("drops a calibration in progress and one that isn't saved", () => {
    const change = (s: AppState) => {
      const cameras = s.measurements.cameras.filter((c) => c.id !== camera(s)?.id);
      return run(s, [[600, { type: "camerasChanged", cameras }]]);
    };
    expect(change(collecting(5)).calibrating).toBeNull();
    expect(change(computed()).calibrationResult).toBeNull();
    // The same camera in a new list changes nothing.
    const s = computed();
    const same = run(s, [[600, { type: "camerasChanged", cameras: s.measurements.cameras }]]);
    expect(same.calibrationResult).toEqual(result);
  });
});

describe("saved calibrations", () => {
  it("list a saved one newest first, choose it and go back to the calibration page", () => {
    const s = run({ ...computed(), calibrations: [desk] }, [
      [500, { type: "calibrationSaved", calibration: wall }],
    ]);
    expect(s.calibrations).toEqual([wall, desk]);
    expect(chosenCalibration(s)).toEqual(wall);
    expect(s.calibrationResult).toBeNull();
    expect(s.page?.id).toBe("calibration");
  });

  it("say if they know the IMU", () => {
    const now = Date.parse("2026-11-12T15:00:00+01:00");
    const withImu = { ...desk, createdAt: now - 60_000, values: { ...lens, imu } };
    expect(calibrationDetail(withImu, now)).toMatch(/ · 0\.31 px · with IMU$/);
  });

  it("can be an imported factory calibration, without error, views and time offset", () => {
    const now = Date.parse("2026-11-12T15:00:00+01:00");
    const values = { ...lens, views: 0, imu: { ...imu, timeOffsetMs: null, squareM: null } };
    const factory = { ...desk, createdAt: now - 60_000, errorPx: null, values };
    expect(calibrationDetail(factory, now)).toMatch(/^Today, \d\d:\d\d · with IMU$/);
    const labels = calibrationValues(values, undefined, factory).map((f) => f.label);
    expect(labels).toContain("Camera from IMU (cm)");
    for (const l of ["Error", "Views", "Time offset"]) expect(labels).not.toContain(l);
    const s = withCalibrations([factory], factory.id);
    expect(calibrationInUse(s)).toEqual({ text: "Desk", level: "info" });
  });

  it("are chosen for recordings, or the factory calibration is", () => {
    let s = withCalibrations([wall, desk]);
    expect(chosenCalibration(s)).toBeNull();
    s = run(s, [[0, { type: "chooseCalibration", id: desk.id }]]);
    expect(chosenCalibration(s)).toEqual(desk);
    // Only what is listed can be chosen.
    expect(run(s, [[100, { type: "chooseCalibration", id: "gone" }]])).toEqual(s);
    expect(
      chosenCalibration(run(s, [[100, { type: "chooseFactoryCalibration", camera: desk.camera }]])),
    ).toBeNull();
  });

  it("are deleted only after asking", () => {
    let s = run(withCalibrations([wall, desk], desk.id), [
      [0, { type: "openPage", page: "calibration" }],
      // Delete is among its details: nothing to ask about without them.
      [50, { type: "askDeleteCalibration", id: desk.id }],
      [60, { type: "toggleDetails", id: desk.id }],
    ]);
    expect(s.page?.confirming).toBe(false);
    s = run(s, [[100, { type: "askDeleteCalibration", id: desk.id }]]);
    expect(s.page?.confirming).toBe(true);
    expect(s.calibrations).toHaveLength(2);
    // Asked again, the question goes.
    const again = run(s, [[200, { type: "askDeleteCalibration", id: desk.id }]]);
    expect(again.page?.confirming).toBe(false);
    s = run(s, [[200, { type: "deleteCalibration", id: desk.id }]]);
    expect(s.calibrations).toEqual([wall]);
    expect(s.page?.selected).toBeNull();
    // The deleted one can't stay chosen.
    expect(s.settings.calibrations).toEqual({});
  });

  it("are of one camera, and each camera keeps its choice", () => {
    const main: Calibration = { ...desk, id: "main", name: "Main", camera: "0" };
    const use = (s: AppState, id: string) => run(s, [[0, { type: "pickCamera", id }]]);
    const manual = run(withCalibrations([wall, desk, main], desk.id), [
      [0, { type: "toggleSetting", setting: "autoCamera" }],
    ]);
    let s = use(manual, "0");
    expect(savedCalibrations(s)).toEqual([main]);
    // None is chosen for it yet.
    expect(chosenCalibration(s)).toBeNull();
    s = run(s, [[0, { type: "chooseCalibration", id: main.id }]]);
    expect(chosenCalibration(s)).toEqual(main);
    // Another camera's is chosen for that one, whichever is in use.
    const other = run(s, [[0, { type: "chooseCalibration", id: wall.id }]]);
    expect(chosenCalibration(other)).toEqual(main);
    expect(chosenCalibration(use(other, desk.camera))).toEqual(wall);
    expect(factoryValues(s)).not.toEqual(factoryValues(state()));
    s = use(s, desk.camera);
    expect(savedCalibrations(s)).toEqual([wall, desk]);
    expect(chosenCalibration(s)).toEqual(desk);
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

/** "Label: value | factory": details as one line each, to compare. */
const lines = (facts: readonly Fact[]) =>
  facts.map(
    (f) => `${f.label}: ${f.value.join(", ")}${f.factory ? ` | ${f.factory.join(", ")}` : ""}`,
  );

const NOTHING: OwnValues = { intrinsics: null, distortion: null, transform: null };

describe("what the phone itself reports", () => {
  it("is shown, and what it doesn't report is named", () => {
    const all: OwnValues = {
      intrinsics: [347.5, 347.4, 512, 384.2],
      distortion: [0.0137, -0.0239, 0, 0.0007],
      transform: imu.transform,
    };
    expect(ownValuesDetail(all)).toBe("Reported by the phone");
    expect(lines(ownValues(all))).toEqual([
      "Focal length (px): 347.5 × 347.4",
      "Optical centre (px): 512.0, 384.2",
      "Lens model: radtan",
      "Distortion: k1 0.0137, k2 -0.0239, p1 0.0000, p2 0.0007",
      "Camera axes in IMU's: x = -y, y = -x, z = -z",
      "Off square: 0.3°",
      "Camera from IMU (cm): 1.2, -3.4, 0.2",
    ]);
    // A phone that says how the camera sits to the IMU but not where, and nothing of the lens.
    const turned: OwnValues = {
      ...NOTHING,
      transform: imu.transform.map((row, r) => (r < 3 ? [...row.slice(0, 3), 0] : row)),
    };
    expect(ownValuesDetail(turned)).toBe("This phone reports no lens values");
    expect(lines(ownValues(turned))).toEqual([
      "Focal length (px): not reported",
      "Optical centre (px): not reported",
      "Distortion: not reported",
      "Camera axes in IMU's: x = -y, y = -x, z = -z",
      "Off square: 0.3°",
      "Camera from IMU (cm): not reported",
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
    expect(problem(s)).toMatchObject({
      level: "warning",
      action: "Calibrate",
      opens: "calibration",
    });
    expect(calibrationInUse(s)).toEqual({ text: TEXT.notCalibrated, level: "warning" });
    expect(overall(s)).toBe("warning");
    s = run(s, [[0, { type: "chooseCalibration", id: desk.id }]]);
    expect(problem(s)).toBeUndefined();
    expect(calibrationInUse(s)).toEqual({ text: "Desk · 0.31 px", level: "info" });
  });
});

describe("a result", () => {
  it("is judged by its error and shows what was found", () => {
    expect(resultSummary({ ...result, errorPx: 0.31 })).toEqual({
      level: "ok",
      verdict: "Good calibration",
      error: "0.31 px",
      lines: ["Error on the views. Below 0.5 px is good."],
      missing: null,
      facts: calibrationValues(lens),
    });
    expect(resultSummary({ ...result, errorPx: 0.7 })).toMatchObject({
      level: "warning",
      verdict: "Usable calibration",
    });
    expect(resultSummary({ ...result, errorPx: 1.8, ownErrorPx: 2.4 })).toMatchObject({
      level: "error",
      verdict: "Poor calibration",
      lines: [
        "Error on the views. Below 0.5 px is good.",
        "Factory calibration: 2.40 px.",
        "Better try again, with more varied views.",
      ],
    });
  });

  it("says what moving about didn't tell of the IMU, and what to do", () => {
    const advice = [
      ["fewFrames", "Move slower"],
      ["littleTurning", "Turn the phone more"],
      ["noMatch", "Move more smoothly"],
    ] as const;
    for (const [imuProblem, words] of advice) {
      const { missing } = resultSummary({ ...result, moved: true, imuProblem });
      expect(missing?.detail).toContain(words);
    }
    const noDistance = { ...lens, imu: { ...imu, distanceMeasured: false } };
    expect(resultSummary({ ...result, moved: true, values: noDistance }).missing?.title).toBe(
      TEXT.distanceNotFound,
    );
    const all = { ...lens, imu };
    expect(resultSummary({ ...result, moved: true, values: all }).missing).toBeNull();
  });
});

describe("the steps", () => {
  it("are only those the kind of calibration needs", () => {
    expect(calibrationSteps(true, "guess").map((s) => s.id)).toEqual([
      "board",
      "square",
      "point",
      "views",
      "move",
    ]);
    expect(calibrationSteps(false, "guess").map((s) => s.id)).toEqual(["board", "point", "views"]);
  });

  it("need no ruler for a size worked out from the screen", () => {
    const step = (from: BoardSquareFrom) =>
      calibrationSteps(true, from).find((s) => s.id === "square")?.name;
    expect(step("screen")).toBe("Check square size");
    expect(step("guess")).toBe("Measure square size");
    expect(step("user")).toBe("Measure square size");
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
    expect(s.page?.id).toBe("newCalibration");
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
      expect(s.page?.id).toBe("newCalibration");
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
    const summary = resultSummary({ ...result, errorPx: 0.31, values: tested });
    expect(summary.lines[0]).toBe("Error on views kept for testing. Below 0.5 px is good.");
    expect(lines(summary.facts).slice(4)).toEqual([
      "Views: 25 + 5 to test",
      "Error on the other views: 0.19 px",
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
    expect(recordingCalibration(state())).toBe("Calibration: factory");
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
    const errors = { errorPx: 0.31, ownErrorPx: 1.84 };
    expect(lines(calibrationValues({ ...lens, imu }, own, errors))).toEqual([
      "Error: 0.31 px | 1.84 px",
      "Focal length (px): 358.2 × 357.9 | 357.4 × 357.4",
      "Optical centre (px): 511.6, 383.1 | 512.2, 384.8",
      "Lens model: equidistant | radtan",
      // The models' coefficients mean different things, so they are named.
      "Distortion: k1 0.0120, k2 -0.0041, k3 0.0013, k4 -0.0002 | k1 -0.0007, k2 -0.0003, p1 0.0003, p2 -0.0006, k3 0.0004",
      "Camera axes in IMU's: x = -y, y = -x, z = -z | x = -y, y = -x, z = -z",
      "Off square: 0.3° | 0.3°",
      "Rotation from factory's: 0.4°",
      // The phone doesn't say where the camera is, so nothing stands beside it.
      "Camera from IMU (cm): 1.2, -3.4, 0.2",
      "Time offset: 3.1 ms",
      "Views: 30",
      "Board squares: 35.1 mm",
    ]);
  });

  it("stand alone where the phone reports nothing or the IMU wasn't looked for", () => {
    expect(lines(calibrationValues(lens))).toEqual([
      "Focal length (px): 358.2 × 357.9",
      "Optical centre (px): 511.6, 383.1",
      "Lens model: equidistant",
      "Distortion: k1 0.0120, k2 -0.0041, k3 0.0013, k4 -0.0002",
      "Views: 30",
    ]);
    // Without a factory rotation to set it against, nor a square size.
    const noDistance = { ...imu, distanceMeasured: false, squareM: null, phoneDiffDeg: null };
    expect(lines(calibrationValues({ ...lens, imu: noDistance })).slice(4)).toEqual([
      "Camera axes in IMU's: x = -y, y = -x, z = -z",
      "Off square: 0.3°",
      "Camera from IMU (cm): not found",
      "Time offset: 3.1 ms",
      "Views: 30",
    ]);
  });
});
