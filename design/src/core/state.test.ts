/**
 * The behaviour rules, as scenarios. Each platform should port these tests.
 */

import { describe, expect, it } from "vitest";
import { T } from "../tokens/index.ts";
import { overall } from "./content.ts";
import { cameraSet } from "../scenarios/index.ts";
import {
  type AppEvent,
  camera,
  canRecord,
  exposureFits,
  forgotten,
  frameRate,
  grid,
  handlesBack,
  heldExposure,
  possibleRates,
  pageOpen,
  update,
} from "./state.ts";
import { context, run, scenarios, state } from "./test-support.ts";

const CLOSE = T.motion.pageClose;
const UNDO = T.motion.recordings.undoWindow;
const tap = (drop: "status" | "recordings" | "settings") => ({ type: "tapDrop", drop }) as const;

describe("pages", () => {
  it("open from their drop and close from the same drop", () => {
    let s = run(state(), [[0, tap("recordings")]]);
    expect(s.page).toMatchObject({ id: "recordings", phase: "open" });
    s = run(s, [[1000, tap("recordings")]]);
    expect(s.page?.phase).toBe("closing");
    s = run(s, [[1000 + CLOSE, { type: "tick" }]]);
    expect(s.page).toBeNull();
  });

  it("close with the platform's back, which otherwise isn't ours", () => {
    let s = state();
    expect(handlesBack(s)).toBe(false);
    s = run(s, [[0, tap("settings")]]);
    expect(handlesBack(s)).toBe(true);
    s = run(s, [[500, { type: "back" }]]);
    expect(pageOpen(s)).toBe(false);
    expect(handlesBack(s)).toBe(false);
  });

  it("can be opened again while the previous one is still closing", () => {
    const s = run(state(), [
      [0, tap("status")],
      [500, tap("status")],
      [600, tap("settings")],
    ]);
    expect(s.page).toMatchObject({ id: "settings", phase: "open" });
  });

  it("can't open while recording", () => {
    const s = run(state({ recordingFor: 5 }), [[0, tap("status")]]);
    expect(s.page).toBeNull();
  });

  it("dismiss the card when one opens", () => {
    let s = run(state(), [[0, { type: "permissionsChanged", permissions: { motion: "denied" } }]]);
    expect(s.card).not.toBeNull();
    s = run(s, [[100, tap("status")]]);
    expect(s.card).toBeNull();
  });
});

describe("recording", () => {
  it("starts and stops with the record button and keeps the recording", () => {
    const s = run(state(), [
      [0, { type: "tapShutter" }],
      [42_000, { type: "tapShutter" }],
    ]);
    expect(s.recording).toBeNull();
    expect(s.recordings[0]).toMatchObject({ durationMs: 42_000 });
    expect(s.recordings).toHaveLength(6);
    expect(s.card).toBeNull();
  });

  it("is impossible without the camera", () => {
    for (const camera of ["denied", "busy"] as const) {
      const s = run(state({ camera }), [[0, { type: "tapShutter" }]]);
      expect(s.recording).toBeNull();
      expect(overall(s)).toBe("error");
    }
  });

  it("stops cleanly when storage runs out, and says so until dismissed", () => {
    let s = run(state(), [
      [0, { type: "tapShutter" }],
      [42_000, { type: "storageFull" }],
    ]);
    expect(s.recording).toBeNull();
    expect(s.recordings[0]?.durationMs).toBe(42_000);
    expect(s.card).toMatchObject({
      level: "error",
      sticky: true,
      text: "Recording stopped: storage full. 42 s saved.",
    });
    s = run(s, [[600_000, { type: "tick" }]]);
    expect(s.card).not.toBeNull();
    s = run(s, [[600_001, { type: "dismissCard" }]]);
    expect(s.card).toBeNull();
  });

  it("stops cleanly when the user leaves the app", () => {
    const s = run(state(), [
      [0, { type: "tapShutter" }],
      [7_000, { type: "appClosed" }],
    ]);
    expect(s.recording).toBeNull();
    expect(s.recordings).toHaveLength(6);
    expect(s.card).toMatchObject({
      level: "error",
      sticky: true,
      text: "Recording stopped: app closed. 7 s saved.",
    });
  });

  it("stops cleanly when writing fails", () => {
    const s = run(state(), [
      [0, { type: "tapShutter" }],
      [3_000, { type: "writeFailed" }],
    ]);
    expect(s.recording).toBeNull();
    expect(s.card?.text).toBe("Recording stopped: can't write to storage. 3 s saved.");
  });

  it("stops and discards a recording whose exposure can't be fixed", () => {
    const before = state();
    const s = run(before, [
      [0, { type: "tapShutter" }],
      [3_000, { type: "exposureNotFixed" }],
    ]);
    expect(s.recording).toBeNull();
    expect(s.recordings).toEqual(before.recordings);
    expect(s.measurements.freeBytes).toBe(before.measurements.freeBytes);
    expect(s.card).toMatchObject({
      level: "error",
      sticky: true,
      text: "Recording stopped: couldn't fix the exposure. Nothing saved. Try Automatic exposure.",
    });
  });

  it("ignores leaving the app when not recording", () => {
    const before = state();
    expect(run(before, [[0, { type: "appClosed" }]])).toEqual(before);
  });

  it("stops cleanly when the camera is lost", () => {
    const s = run(state(), [
      [0, { type: "tapShutter" }],
      [10_000, { type: "permissionsChanged", permissions: { camera: "busy" } }],
    ]);
    expect(s.recording).toBeNull();
    expect(s.card?.text).toBe("Recording stopped: camera lost. 10 s saved.");
  });

  it("uses up storage, and deleting gives it back", () => {
    const before = state();
    const s = run(before, [
      [0, { type: "tapShutter" }],
      [60_000, { type: "tapShutter" }],
    ]);
    const used = before.measurements.freeBytes - s.measurements.freeBytes;
    expect(used).toBe(s.recordings[0]?.sizeBytes);
    const id = s.recordings[0]?.id ?? "";
    const deleted = run(s, [
      [61_000, { type: "deleteRecording", id }],
      [61_000 + UNDO, { type: "tick" }],
    ]);
    expect(deleted.measurements.freeBytes).toBe(before.measurements.freeBytes);
  });
});

describe("storage", () => {
  /** A state with room for `seconds` of recording. */
  const room = (seconds: number) => {
    const s = state();
    return {
      ...s,
      measurements: { ...s.measurements, freeBytes: Math.round(seconds * s.measurements.dataRate) },
    };
  };

  it("goes down while recording and stops the recording when full", () => {
    const start = room(10);
    let s = run(start, [
      [0, { type: "tapShutter" }],
      [5_000, { type: "tick" }],
    ]);
    expect(s.measurements.freeBytes).toBeCloseTo(start.measurements.freeBytes / 2, -2);
    s = run(s, [[12_000, { type: "tick" }]]);
    expect(s.recording).toBeNull();
    expect(s.recordings[0]?.durationMs).toBeCloseTo(10_000, -1);
    expect(s.recordings[0]?.sizeBytes).toBeLessThanOrEqual(start.measurements.freeBytes);
    expect(s.measurements.freeBytes).toBeGreaterThanOrEqual(0);
    expect(s.card).toMatchObject({
      level: "error",
      text: "Recording stopped: storage full. 10 s saved.",
    });
  });

  it("can't record when not even a second fits", () => {
    const s = run(room(0.5), [[0, { type: "tapShutter" }]]);
    expect(s.recording).toBeNull();
    expect(overall(s)).toBe("error");
  });

  it("warns once when less than two minutes are left", () => {
    let s = run(room(150), [[0, { type: "tapShutter" }]]);
    expect(s.card).toBeNull();
    s = run(s, [[31_000, { type: "tick" }]]);
    expect(s.card).toMatchObject({ level: "warning", text: "2 min of storage left" });
    expect(overall(s)).toBe("warning");
  });

  it("never gives back more than a recording used", () => {
    const before = room(60);
    let s = run(before, [
      [0, { type: "tapShutter" }],
      [20_000, { type: "storageFull" }],
    ]);
    expect(s.measurements.freeBytes).toBe(0);
    const r = s.recordings[0];
    s = run(s, [
      [21_000, { type: "deleteRecording", id: r?.id ?? "" }],
      [21_000 + UNDO, { type: "tick" }],
    ]);
    expect(s.measurements.freeBytes).toBe(r?.sizeBytes);
    expect(s.measurements.freeBytes).toBeLessThanOrEqual(before.measurements.freeBytes);
  });
});

describe("problems", () => {
  it("announce themselves once with a card that fades", () => {
    let s = run(state(), [[0, { type: "permissionsChanged", permissions: { motion: "denied" } }]]);
    expect(s.card).toMatchObject({ level: "warning", sticky: false });
    expect(overall(s)).toBe("warning");
    s = run(s, [[T.motion.card.autoDismiss, { type: "tick" }]]);
    expect(s.card).toBeNull();
    expect(overall(s)).toBe("warning");
  });

  it("don't show a card while a page is open", () => {
    const s = run(state({ page: "settings" }), [
      [0, { type: "permissionsChanged", permissions: { location: "denied" } }],
    ]);
    expect(s.card).toBeNull();
  });

  it("go away when the sensor is turned off, and come back when it's turned on", () => {
    let s = state({ motion: "denied" });
    expect(overall(s)).toBe("warning");
    s = run(s, [[0, { type: "toggleSetting", setting: "imu" }]]);
    expect(overall(s)).toBe("ok");
    s = run(s, [[0, { type: "toggleSetting", setting: "imu" }]]);
    expect(overall(s)).toBe("warning");
  });

  it("are solved by their fix", () => {
    const s = run(state({ camera: "denied", location: "denied" }), [
      [0, { type: "requestAccess", sensor: "camera" }],
      [0, { type: "requestAccess", sensor: "gps" }],
    ]);
    expect(overall(s)).toBe("ok");
  });
});

describe("recordings page", () => {
  it("selects one recording at a time and deselects on a second tap", () => {
    const s = state({ page: "recordings" });
    const [a, b] = s.recordings;
    const ctx = context(0);
    const one = update(s, { type: "selectRecording", id: a?.id ?? "" }, ctx);
    expect(one.page?.selected).toBe(a?.id);
    const other = update(one, { type: "selectRecording", id: b?.id ?? "" }, ctx);
    expect(other.page?.selected).toBe(b?.id);
    expect(update(other, { type: "selectRecording", id: b?.id ?? "" }, ctx).page?.selected).toBe(
      null,
    );
  });

  it("hides a deleted recording at once and forgets it after the undo window", () => {
    let s = state({ page: "recordings" });
    const [a] = s.recordings;
    const free = s.measurements.freeBytes;
    s = run(s, [
      [0, { type: "selectRecording", id: a?.id ?? "" }],
      [100, { type: "deleteRecording", id: a?.id ?? "" }],
    ]);
    expect(s.recordings.map((r) => r.id)).not.toContain(a?.id);
    expect(s.deleted?.recording.id).toBe(a?.id);
    expect(s.page?.selected).toBeNull();
    expect(s.measurements.freeBytes).toBe(free);
    const later = run(s, [[100 + UNDO - 1, { type: "tick" }]]);
    expect(later.deleted).not.toBeNull();
    const gone = run(later, [[100 + UNDO, { type: "tick" }]]);
    expect(gone.deleted).toBeNull();
    expect(gone.measurements.freeBytes).toBe(free + (a?.sizeBytes ?? 0));
    expect(forgotten(later, gone)).toBe(a?.id);
  });

  it("puts an undone recording back where it was", () => {
    const before = state({ page: "recordings" });
    const middle = before.recordings[1];
    const s = run(before, [
      [0, { type: "deleteRecording", id: middle?.id ?? "" }],
      [1000, { type: "undoDelete" }],
    ]);
    expect(s.recordings).toEqual(before.recordings);
    expect(s.deleted).toBeNull();
    expect(
      forgotten(run(before, [[0, { type: "deleteRecording", id: middle?.id ?? "" }]]), s),
    ).toBeNull();
  });

  it("forgets the previous deletion when another recording is deleted", () => {
    const [a, b] = state().recordings;
    const one = run(state({ page: "recordings" }), [
      [0, { type: "deleteRecording", id: a?.id ?? "" }],
    ]);
    const two = run(one, [[1000, { type: "deleteRecording", id: b?.id ?? "" }]]);
    expect(two.deleted?.recording.id).toBe(b?.id);
    expect(forgotten(one, two)).toBe(a?.id);
    expect(run(two, [[2000, { type: "undoDelete" }]]).recordings.map((r) => r.id)).toContain(b?.id);
  });

  it("forgets a deletion when the page closes", () => {
    const [a] = state().recordings;
    const one = run(state({ page: "recordings" }), [
      [0, { type: "deleteRecording", id: a?.id ?? "" }],
    ]);
    const closed = run(one, [[1000, { type: "back" }]]);
    expect(closed.deleted).toBeNull();
    expect(forgotten(one, closed)).toBe(a?.id);
    expect(run(closed, [[1100, { type: "undoDelete" }]])).toBe(closed);
  });
});

describe("storage full", () => {
  it("is announced with an error card that stays", () => {
    const s = run(state(), [[0, { type: "storageFull" }]]);
    expect(s.card).toMatchObject({
      level: "error",
      sticky: true,
      text: "Storage full – free up space to record",
    });
    expect(run(s, [[600_000, { type: "tick" }]]).card).not.toBeNull();
  });

  it("replaces a low-storage warning when the storage then fills up", () => {
    const s0 = state();
    const low = {
      ...s0,
      measurements: { ...s0.measurements, freeBytes: 60 * s0.measurements.dataRate },
    };
    const s = run(low, [[0, { type: "storageFull" }]]);
    expect(s.card).toMatchObject({ level: "error", sticky: true });
  });
});

describe("exposure", () => {
  const toggleAuto = { type: "toggleSetting", setting: "autoExposure" } as const;
  const pick = (choice: "start" | 1 | 2) => ({ type: "pickExposure", choice }) as const;

  it("is one flicker period by default and takes taps on the choices", () => {
    let s = state();
    expect(s.settings.exposure).toEqual({ auto: false, choice: 1 });
    expect(heldExposure(s)).toBe(10);
    s = run(s, [[0, pick(2)]]);
    expect(s.settings.exposure).toEqual({ auto: false, choice: 2 });
    expect(heldExposure(s)).toBe(20);
    s = run(s, [[0, pick("start")]]);
    expect(s.settings.exposure).toEqual({ auto: false, choice: "start" });
    expect(heldExposure(s)).toBeNull();
  });

  it("keeps the choice while automatic, and ignores taps meanwhile", () => {
    let s = run(state(), [
      [0, pick(2)],
      [0, toggleAuto],
      [0, pick(1)],
    ]);
    expect(s.settings.exposure).toEqual({ auto: true, choice: 2 });
    s = run(s, [[0, toggleAuto]]);
    expect(s.settings.exposure).toEqual({ auto: false, choice: 2 });
  });

  it("takes no times without manual exposure", () => {
    const s = run(
      state({ profile: "laptop", web: {}, exposure: { auto: false, choice: "start" } }),
      [[0, pick(1)]],
    );
    expect(s.settings.exposure.choice).toBe("start");
  });

  it("limits the frame rates to the phone's while the phone exposes", () => {
    const pixel = { frameRates: [10, 15, 30, 60] as const, autoFrameRates: [10, 15, 30] as const };
    let s = state(pixel);
    expect(frameRate(s)).toBe(60);
    s = run(s, [[0, toggleAuto]]);
    expect(frameRate(s)).toBe(30);
    s = run(s, [
      [0, toggleAuto],
      [0, pick("start")],
    ]);
    expect(frameRate(s)).toBe(30);
    s = run(s, [[0, pick(1)]]);
    expect(frameRate(s)).toBe(60);
  });
});

describe("power grid", () => {
  const toggleAuto = { type: "toggleSetting", setting: "autoGrid" } as const;
  const pick = (mains: 50 | 60) => ({ type: "pickGrid", mains }) as const;

  it("is automatic by default: the grid guessed, which taps don't change", () => {
    let s = run(state({ mainsHz: 60 }), [[0, pick(50)]]);
    expect(s.settings.grid).toBe("auto");
    expect(grid(s)).toBe(60);
    expect(heldExposure(s)).toBeCloseTo(1000 / 120, 12);
    s = run(s, [[100, { type: "mainsChanged", mainsHz: 50 }]]);
    expect(grid(s)).toBe(50);
  });

  it("keeps the grid in use when automatic is turned off, and takes taps then", () => {
    let s = run(state({ mainsHz: 60 }), [[0, toggleAuto]]);
    expect(s.settings.grid).toBe(60);
    s = run(s, [
      [100, pick(50)],
      [200, { type: "mainsChanged", mainsHz: 60 }],
    ]);
    expect(grid(s)).toBe(50);
    s = run(s, [[300, toggleAuto]]);
    expect(grid(s)).toBe(60);
  });

  it("changes the exposure time, not the choice", () => {
    const s = run(state({ grid: 50, exposure: { auto: false, choice: 2 } }), [[0, pick(60)]]);
    expect(s.settings.exposure.choice).toBe(2);
    expect(heldExposure(s)).toBeCloseTo(1000 / 60, 12);
  });
});

describe("frame rate and exposure time", () => {
  const pickRate = (rate: 10 | 15 | 30 | 60) => ({ type: "pickFrameRate", rate }) as const;
  const pickTime = (choice: 1 | 2) => ({ type: "pickExposure", choice }) as const;

  it("automatic picks the fastest rate the time fits", () => {
    expect(frameRate(state())).toBe(60);
    expect(frameRate(state({ exposure: { auto: false, choice: 2 } }))).toBe(30);
    expect(frameRate(state({ mainsHz: 60, exposure: { auto: false, choice: 2 } }))).toBe(30);
    // With automatic, any time can be picked; the rate follows.
    const s = run(state(), [[0, pickTime(2)]]);
    expect(s.settings.exposure.choice).toBe(2);
    expect(frameRate(s)).toBe(30);
  });

  it("at a manual 60 fps, two periods can't be picked", () => {
    const s = run(state({ frameRate: 60 }), [[0, pickTime(2)]]);
    expect(s.settings.exposure.choice).toBe(1);
    expect(exposureFits(s, 2)).toBe(false);
    expect(exposureFits(s, 1)).toBe(true);
  });

  it("at two periods, a manual 60 fps can't be picked", () => {
    const s = run(state({ frameRate: 30, exposure: { auto: false, choice: 2 } }), [
      [0, pickRate(60)],
    ]);
    expect(s.settings.frameRate).toBe(30);
    expect(possibleRates(s)).toEqual([10, 15, 30]);
  });

  it("puts the time first where both are set and conflict, keeping the rate chosen", () => {
    const s = state({ frameRate: 60, exposure: { auto: false, choice: 2 } });
    expect(s.settings.frameRate).toBe(60);
    expect(frameRate(s)).toBe(30);
    expect(heldExposure(s)).toBe(20);
    expect(overall(s)).toBe("warning");
  });

  it("puts no limit on the rate while the phone exposes", () => {
    const s = state({ frameRate: 60, exposure: { auto: true, choice: 2 } });
    expect(frameRate(s)).toBe(60);
  });
});

describe("frame rate", () => {
  const toggleAuto = { type: "toggleSetting", setting: "autoFrameRate" } as const;
  const pick = (rate: 10 | 15 | 30 | 60) => ({ type: "pickFrameRate", rate }) as const;

  it("is automatic by default and ignores taps on the rates", () => {
    const s = run(state(), [[0, pick(15)]]);
    expect(s.settings.frameRate).toBe("auto");
    expect(frameRate(s)).toBe(60);
  });

  it("keeps the rate in use when automatic is turned off", () => {
    const s = run(state({ frameRates: [10, 15, 30] }), [[0, toggleAuto]]);
    expect(s.settings.frameRate).toBe(30);
  });

  it("takes a rate the camera can do, and only such a rate", () => {
    let s = run(state({ frameRate: 30, frameRates: [10, 15, 30] }), [[0, pick(15)]]);
    expect(frameRate(s)).toBe(15);
    s = run(s, [[100, pick(60)]]);
    expect(s.settings.frameRate).toBe(15);
  });

  it("keeps a manual choice the camera can no longer do, and uses it again when it can", () => {
    let s = run(state({ frameRate: 60 }), [
      [0, { type: "frameRatesChanged", frameRates: [10, 15, 30] }],
    ]);
    expect(s.settings.frameRate).toBe(60);
    expect(frameRate(s)).toBe(30);
    s = run(s, [[100, { type: "frameRatesChanged", frameRates: [10, 15, 30, 60] }]]);
    expect(frameRate(s)).toBe(60);
  });

  it("goes back to automatic, which takes the fastest again", () => {
    let s = run(state({ frameRate: 15 }), [[0, toggleAuto]]);
    expect(s.settings.frameRate).toBe("auto");
    expect(frameRate(s)).toBe(60);
    s = run(s, [[100, { type: "mainsChanged", mainsHz: 60 }]]);
    expect(frameRate(s)).toBe(60);
  });

  it("scales the data written per second with the rate", () => {
    const s0 = state({ frameRate: 30 });
    const s = run(s0, [[0, pick(15)]]);
    expect(s.measurements.camera.fps).toBe(15);
    expect(s.measurements.dataRate).toBe(Math.round(s0.measurements.dataRate / 2));
  });

  it("can't record with a camera that can do none of the rates", () => {
    // A webcam: its one camera is the only one to fall back on.
    const s = run(state({ cameraSet: "webcam" }), [
      [0, { type: "frameRatesChanged", frameRates: [] }],
      [100, { type: "tapShutter" }],
    ]);
    expect(s.recording).toBeNull();
    expect(overall(s)).toBe("error");
  });

  it("keeps the rate a recording started with; a change takes effect when it stops", () => {
    const s0 = state({ frameRate: 30 });
    let s = run(s0, [
      [0, { type: "tapShutter" }],
      [10_000, { type: "frameRatesChanged", frameRates: [10, 15] }],
    ]);
    expect(s.measurements.camera.fps).toBe(30);
    expect(s.measurements.dataRate).toBe(s0.measurements.dataRate);
    s = run(s, [[20_000, { type: "tapShutter" }]]);
    expect(s.recordings[0]?.sizeBytes).toBe(20 * s0.measurements.dataRate);
    expect(s.measurements.camera.fps).toBe(15);
  });

  it("warns once when a manual choice becomes unavailable outside the settings page", () => {
    const s = run(state({ frameRate: 60 }), [
      [0, { type: "frameRatesChanged", frameRates: [10, 15, 30] }],
    ]);
    expect(overall(s)).toBe("warning");
    expect(s.card?.text).toBe("60 fps not available – recording at 30 fps");
  });

  it("warns without a card when the choice is made unavailable on the settings page", () => {
    let s = run(state({ frameRate: 60, page: "settings" }), [
      [0, { type: "frameRatesChanged", frameRates: [10, 15, 30] }],
      [100, { type: "tapDrop", drop: "settings" }],
    ]);
    s = run(s, [[100 + CLOSE, { type: "tick" }]]);
    expect(s.page).toBeNull();
    expect(overall(s)).toBe("warning");
    expect(s.card).toBeNull();
  });

  it("stops warning once the choice is available again or automatic is on", () => {
    const s = run(state({ frameRate: 60, frameRates: [10, 15, 30] }), [
      [0, { type: "toggleSetting", setting: "autoFrameRate" }],
    ]);
    expect(overall(s)).toBe("ok");
  });

  it("leads from the warning on the status page straight to settings", () => {
    let s = run(state({ frameRate: 60, frameRates: [10, 15, 30], page: "status" }), [
      [0, { type: "openPage", page: "settings" }],
    ]);
    expect(s.page).toMatchObject({ id: "settings", phase: "open" });
    // No stack: closing it leads to the main screen.
    s = run(s, [
      [500, { type: "back" }],
      [500 + CLOSE, { type: "tick" }],
    ]);
    expect(s.page).toBeNull();
  });
});

describe("web", () => {
  it("shows the first-time card on the first start, until Got it", () => {
    let s = state({ web: { firstStart: true } });
    expect(s.card).toMatchObject({ kind: "intro", level: "warning", sticky: true });
    expect(overall(s)).toBe("ok");
    s = run(s, [[600_000, { type: "tick" }]]);
    expect(s.card?.kind).toBe("intro");
    s = run(s, [[600_001, { type: "dismissCard" }]]);
    expect(s.card).toBeNull();
    expect(s.web?.introDismissed).toBe(true);
  });

  it("puts the first-time card away for now when a page opens, without remembering it", () => {
    const s = run(state({ web: { firstStart: true } }), [[0, tap("status")]]);
    expect(s.card).toBeNull();
    expect(s.web?.introDismissed).toBe(false);
  });

  it("starts without a card once the first-time card was dismissed, and natively", () => {
    expect(state({ web: {} }).card).toBeNull();
    expect(state().card).toBeNull();
  });

  it("offers the download when a recording stops and the browser may clear it", () => {
    let s = run(state({ web: {}, profile: "firefox-android" }), [
      [0, { type: "tapShutter" }],
      [5_000, { type: "tapShutter" }],
    ]);
    const id = s.recordings[0]?.id ?? "";
    expect(s.recordings[0]?.downloaded).toBe(false);
    expect(s.card).toMatchObject({ kind: "download", recordingId: id, sticky: false });
    s = run(s, [[5_100, { type: "downloadRecording", id }]]);
    expect(s.card).toBeNull();
    expect(s.recordings[0]?.downloaded).toBe(true);
  });

  it("doesn't offer it where the browser keeps the recordings", () => {
    const s = run(state({ web: {}, profile: "chrome-android" }), [
      [0, { type: "tapShutter" }],
      [5_000, { type: "tapShutter" }],
    ]);
    expect(s.card).toBeNull();
    expect(s.recordings[0]?.downloaded).toBe(false);
  });

  it("solves storage the browser may clear with its fix", () => {
    const s = run(state({ web: { keepFix: "allow" }, profile: "firefox-android" }), [
      [0, { type: "keepStorage" }],
    ]);
    expect(s.measurements.storageKept).toBe(true);
    expect(overall(s)).toBe("ok");
  });

  it("can't record in a browser it doesn't support", () => {
    expect(canRecord(state({ web: { unsupported: "safari" } }))).toBe(false);
    expect(state({ web: { unsupported: "safari", firstStart: true } }).card).toBeNull();
  });
});

describe("camera", () => {
  const toggleAuto = { type: "toggleSetting", setting: "autoCamera" } as const;
  const pick = (id: string) => ({ type: "pickCamera", id }) as const;

  it("is automatic by default, picks the widest back camera and ignores taps", () => {
    const s = run(state(), [[0, pick("0")]]);
    expect(s.settings.camera).toBe("auto");
    expect(camera(s)?.id).toBe("0/3");
  });

  it("keeps the camera in use, with its name, when automatic is turned off", () => {
    const s = run(state(), [[0, toggleAuto]]);
    expect(s.settings.camera).toEqual({ id: "0/3", name: "Ultra-wide" });
  });

  it("takes a camera that can record, and only such a camera", () => {
    let s = run(state(), [
      [0, toggleAuto],
      [100, pick("1")],
    ]);
    expect(camera(s)?.facing).toBe("front");
    s = run(s, [[200, { type: "frameRatesChanged", frameRates: [] }]]);
    s = run(s, [[300, pick("1")]]);
    expect(camera(s)?.id).toBe("0/3");
  });

  it("brings the frame rate along: automatic picks again for the new camera", () => {
    const s = run(state(), [
      [0, toggleAuto],
      [100, pick("1")],
    ]);
    // The front camera does 10, 15 and 30: automatic takes the fastest.
    expect(frameRate(s)).toBe(30);
    expect(s.measurements.camera.fps).toBe(30);
  });

  it("falls back to the next camera when automatic's can't record", () => {
    const s = run(state(), [[0, { type: "frameRatesChanged", frameRates: [] }]]);
    expect(camera(s)?.id).toBe("0");
    expect(overall(s)).toBe("ok");
  });

  it("keeps a choice that isn't on the phone, records with automatic's, and warns once", () => {
    let s = run(state({ cameraChoice: { id: "0/5", name: "Telephoto 3×" } }), []);
    expect(camera(s)?.id).toBe("0/3");
    expect(overall(s)).toBe("warning");
    s = run(s, [[0, { type: "camerasChanged", cameras: cameraSet(scenarios, "flagship") }]]);
    expect(camera(s)?.id).toBe("0/5");
    s = run(s, [
      [100, { type: "camerasChanged", cameras: scenarios.fixtures.measurements.cameras }],
    ]);
    expect(s.settings.camera).toEqual({ id: "0/5", name: "Telephoto 3×" });
    expect(s.card?.text).toBe("Telephoto 3× not available – recording with the ultra-wide");
  });

  it("can't record on a device without a camera", () => {
    const s = run(state(), [
      [0, { type: "camerasChanged", cameras: [] }],
      [100, { type: "tapShutter" }],
    ]);
    expect(s.recording).toBeNull();
    expect(overall(s)).toBe("error");
  });

  it("keeps the camera a recording started with, whatever happens to the cameras meanwhile", () => {
    let s = run(state(), [
      [0, { type: "tapShutter" }],
      [1000, { type: "frameRatesChanged", frameRates: [] }],
    ]);
    // The ultra-wide failed its check mid-recording: the recording goes on with it.
    expect(camera(s)?.id).toBe("0/3");
    s = run(s, [[2000, { type: "tapShutter" }]]);
    expect(camera(s)?.id).toBe("0");
  });

  it("doesn't take a restored choice for another phone's camera with the same id", () => {
    // On the flagship, "0/5" is the 3× telephoto; on the single-camera phone there is none.
    const s = state({ cameraSet: "single", cameraChoice: { id: "0", name: "Telephoto 3×" } });
    expect(camera(s)?.id).toBe("0");
    expect(overall(s)).toBe("warning");
  });
});

describe("laptops", () => {
  const REOFFER = T.motion.pairing.reofferAfter;
  const charge = { id: "hub1", name: "charge" };
  const seen = { type: "codeSeen", laptop: charge } as const;

  it("a pairing code in the feed offers to pair, without turning the status dot", () => {
    const s = run(state(), [[0, seen]]);
    expect(s.card).toMatchObject({ kind: "pair", text: "Pair with charge?", laptop: charge });
    expect(overall(s)).toBe("ok");
  });

  it("isn't offered while recording, with a page open, or on the web", () => {
    expect(run(state({ recordingFor: 5 }), [[0, seen]]).card).toBeNull();
    expect(run(state({ page: "settings" }), [[0, seen]]).card).toBeNull();
    expect(run(state({ web: {} }), [[0, seen]]).card).toBeNull();
  });

  it("the card stays while its code is in view, and goes once it isn't", () => {
    const AUTO = T.motion.card.autoDismiss;
    const inView = Array.from({ length: 12 }, (_, i) => [i * 500, seen] as [number, AppEvent]);
    let s = run(state(), inView);
    expect(5500).toBeGreaterThan(AUTO);
    expect(s.card?.kind).toBe("pair");
    s = run(s, [[5500 + AUTO, { type: "tick" }]]);
    expect(s.card).toBeNull();
  });

  it("a code that stays in view is offered once; again after it was gone a while", () => {
    let s = run(state(), [[0, seen]]);
    s = run(s, [[100, { type: "dismissCard" }]]);
    s = run(s, [
      [300, seen],
      [600, seen],
    ]);
    expect(s.card).toBeNull();
    s = run(s, [[600 + REOFFER, seen]]);
    expect(s.card?.kind).toBe("pair");
  });

  const opened = { type: "codeOpened", laptop: charge } as const;

  it("a pairing link offers the code at once, over a page, and longer than a code in view", () => {
    const AUTO = T.motion.card.autoDismiss;
    const FOR = T.motion.pairing.openedOfferFor;
    let s = run(state({ page: "settings" }), [[0, opened]]);
    expect(s.page).toBeNull();
    expect(s.card).toMatchObject({ kind: "pair", text: "Pair with charge?", laptop: charge });
    expect(FOR).toBeGreaterThan(AUTO);
    s = run(s, [[AUTO + 100, { type: "tick" }]]);
    expect(s.card?.kind).toBe("pair");
    s = run(s, [[FOR, { type: "tick" }]]);
    expect(s.card).toBeNull();
  });

  it("a pairing link keeps a deleted recording's undo window", () => {
    let s = state({ page: "recordings" });
    const id = s.recordings[0]?.id ?? "";
    s = run(s, [
      [0, { type: "deleteRecording", id }],
      [200, opened],
    ]);
    expect(s.page).toBeNull();
    expect(s.deleted?.recording.id).toBe(id);
    expect(run(s, [[UNDO, { type: "tick" }]]).deleted).toBeNull();
  });

  it("a pairing link isn't offered while recording or on the web", () => {
    expect(run(state({ recordingFor: 5 }), [[0, opened]]).card).toBeNull();
    expect(run(state({ web: {} }), [[0, opened]]).card).toBeNull();
  });

  it("a pairing link says so when only the settings can allow network access", () => {
    const s = run(state({ localNetwork: "blocked" }), [[0, opened]]);
    expect(s.card).toMatchObject({ kind: "localNetwork", laptop: charge, opened: true });
  });

  it("a pairing link of a connected laptop says it's paired", () => {
    let s = run(state(), [[0, seen], [500, { type: "pair" }], reaches(600)]);
    s = run(s, [[60_000, opened]]);
    expect(s.card).toMatchObject({ kind: "paired", text: "Paired with charge" });
  });

  const reaches = (at: number, lastSeen = 1): [number, AppEvent] => [
    at,
    { type: "laptopsChanged", laptops: [{ id: "hub1", connected: true, lastSeen }] },
  ];

  it("Pair waits for the laptop; paired once it reaches the phone", () => {
    let s = run(state(), [
      [0, seen],
      [500, { type: "pair" }],
    ]);
    expect(s.laptops).toEqual([{ ...charge, connected: false, lastSeen: null }]);
    expect(s.card).toMatchObject({ kind: "waiting", text: "Waiting for charge…", laptop: charge });
    // The code still in view isn't offered again, and the card doesn't go by itself.
    s = run(s, [
      [1000, seen],
      [500 + T.motion.card.autoDismiss + 100, seen],
    ]);
    expect(s.card?.kind).toBe("waiting");
    s = run(s, [reaches(6000)]);
    expect(s.card).toMatchObject({ kind: "paired", text: "Paired with charge" });
    expect(overall(s)).toBe("ok");
  });

  it("a laptop that doesn't reach the phone: connect it to the hotspot; paired when it does", () => {
    const WITHIN = T.motion.pairing.confirmWithin;
    let s = run(state(), [
      [0, seen],
      [500, { type: "pair" }],
      [500 + WITHIN, { type: "tick" }],
    ]);
    expect(s.card).toMatchObject({
      kind: "hotspot",
      text: "Connect charge to this phone's hotspot",
      sticky: true,
    });
    expect(s.laptops).toHaveLength(1);
    s = run(s, [[600 + 3 * WITHIN, { type: "tick" }]]);
    expect(s.card?.kind).toBe("hotspot");
    s = run(s, [reaches(700 + 3 * WITHIN)]);
    expect(s.card?.kind).toBe("paired");
  });

  it("a connected laptop's code isn't offered again", () => {
    let s = run(state(), [[0, seen], [500, { type: "pair" }], reaches(600)]);
    s = run(s, [
      [600 + 2 * REOFFER, { type: "dismissCard" }],
      [700 + 3 * REOFFER, seen],
    ]);
    expect(s.card).toBeNull();
  });

  it("a paired laptop that isn't connected can be paired again (it shows a new code)", () => {
    const s = run(state({ laptops: [{ name: "charge" }] }), [
      [0, { type: "codeSeen", laptop: { id: "laptop0", name: "charge" } }],
      [500, { type: "pair" }],
    ]);
    expect(s.laptops).toHaveLength(1);
    // A new key: not seen with it yet.
    expect(s.laptops[0]?.lastSeen).toBeNull();
    expect(s.card?.kind).toBe("waiting");
  });

  const allowed = {
    type: "permissionsChanged",
    permissions: { localNetwork: "granted" },
  } as const;

  it("without network access, Pair keeps no key: the card asks for access", () => {
    // The system's dialog was refused: Pair goes on to the card.
    const s = run(state({ localNetwork: "denied" }), [
      [0, seen],
      [500, { type: "pair" }],
    ]);
    expect(s.laptops).toEqual([]);
    expect(s.card).toMatchObject({ kind: "localNetwork", laptop: charge });
    expect(s.pendingPair?.laptop).toEqual(charge);
    expect(s.card?.text).toBe("Network access off – needed to pair with charge");
    expect(overall(s)).toBe("ok");
  });

  it("access allowed after Pair: pairing goes on at once", () => {
    let s = run(state({ localNetwork: "denied" }), [
      [0, seen],
      [500, { type: "pair" }],
    ]);
    s = run(s, [[800, allowed]]);
    expect(s.laptops).toHaveLength(1);
    expect(s.card).toMatchObject({ kind: "waiting", laptop: charge });
  });

  it("where only the app's settings can allow access, the code's card says so at once", () => {
    let s = run(state({ localNetwork: "blocked" }), [[0, seen]]);
    expect(s.card).toMatchObject({ kind: "localNetwork", laptop: charge });
    expect(s.pendingPair).toBeNull();
    // It stays while the code is in view, like the card offering it.
    s = run(s, [[T.motion.card.autoDismiss + 500, seen]]);
    expect(s.card?.kind).toBe("localNetwork");
    // Open settings, allowed there, back in the app: paired without another tap.
    s = run(s, [
      [T.motion.card.autoDismiss + 600, { type: "allowLocalNetwork" }],
      [T.motion.card.autoDismiss + 700, allowed],
    ]);
    expect(s.card).toMatchObject({ kind: "waiting", laptop: charge });
    expect(s.laptops).toHaveLength(1);
  });

  it("back from the settings without access: the card still asks", () => {
    let s = run(state({ localNetwork: "blocked" }), [
      [0, seen],
      [500, { type: "allowLocalNetwork" }],
    ]);
    s = run(s, [[800, { type: "permissionsChanged", permissions: { localNetwork: "blocked" } }]]);
    expect(s.card).toMatchObject({ kind: "localNetwork" });
    expect(s.pendingPair?.laptop).toEqual(charge);
    expect(s.laptops).toEqual([]);
  });

  it("access allowed elsewhere while the code is offered: the card offers Pair again", () => {
    let s = run(state({ localNetwork: "blocked" }), [[0, seen]]);
    s = run(s, [[500, allowed]]);
    expect(s.card).toMatchObject({ kind: "pair", laptop: charge });
    expect(s.laptops).toEqual([]);
  });

  it("access lost for good while Pair is offered: the card asks for it instead", () => {
    let s = run(state(), [[0, seen]]);
    s = run(s, [[500, { type: "permissionsChanged", permissions: { localNetwork: "blocked" } }]]);
    expect(s.card).toMatchObject({ kind: "localNetwork", laptop: charge });
    expect(s.pendingPair).toBeNull();
  });

  it("access allowed after the card has gone still pairs, for a while", () => {
    const WITHIN = T.motion.pairing.allowWithin;
    // A slow answer: the card went meanwhile.
    let s = run(state({ localNetwork: "denied" }), [
      [0, seen],
      [500, { type: "pair" }],
      [500 + T.motion.card.autoDismiss + 100, { type: "tick" }],
    ]);
    expect(s.card).toBeNull();
    s = run(s, [[WITHIN, allowed]]);
    expect(s.card).toMatchObject({ kind: "waiting", laptop: charge });
    // Much later, it doesn't any more.
    s = run(state({ localNetwork: "denied" }), [
      [0, seen],
      [500, { type: "pair" }],
      [500 + WITHIN, { type: "tick" }],
      [600 + WITHIN, allowed],
    ]);
    expect(s.card).toBeNull();
    expect(s.laptops).toEqual([]);
  });

  it("back from the settings after too long: nothing is paired, even before time is counted", () => {
    // The app counts no time while away: the answer arrives before any tick.
    let s = run(state({ localNetwork: "blocked" }), [
      [0, seen],
      [500, { type: "allowLocalNetwork" }],
    ]);
    s = update(s, allowed, context(600 + T.motion.pairing.allowWithin));
    expect(s.pendingPair).toBeNull();
    expect(s.laptops).toEqual([]);
    expect(s.card?.kind).not.toBe("waiting");
  });

  it("another laptop's code offered: what was asked for before doesn't pair", () => {
    const other = { type: "codeSeen", laptop: { id: "hub2", name: "other" } } as const;
    let s = run(state({ localNetwork: "denied" }), [
      [0, seen],
      [500, { type: "pair" }],
      [500 + T.motion.card.autoDismiss + 100, { type: "tick" }],
      [500 + T.motion.card.autoDismiss + 200, other],
    ]);
    expect(s.pendingPair).toBeNull();
    s = run(s, [[500 + T.motion.card.autoDismiss + 300, allowed]]);
    expect(s.card).toMatchObject({ kind: "pair", laptop: { id: "hub2" } });
    expect(s.laptops).toEqual([]);
  });

  it("a recording a laptop fetched is marked; removing the laptop removes the mark", () => {
    let s = state({ laptops: [{ name: "charge" }] });
    const id = s.recordings[0]?.id ?? "";
    s = run(s, [
      [
        0,
        {
          type: "sendingChanged",
          sending: { recordingId: id, laptopId: "laptop0", fraction: 0.5 },
        },
      ],
    ]);
    expect(s.sending?.fraction).toBe(0.5);
    s = run(s, [[100, { type: "recordingFetched", recordingId: id, laptopId: "laptop0" }]]);
    expect(s.recordings[0]?.onLaptops).toEqual(["laptop0"]);
    expect(s.sending).toBeNull();
    s = run(s, [[200, { type: "removeLaptop", id: "laptop0" }]]);
    expect(s.laptops).toEqual([]);
    expect(s.recordings[0]?.onLaptops).toEqual([]);
  });

  it("recording pauses sending, and nothing is sent while it runs", () => {
    let s = state({
      laptops: [{ name: "charge" }],
      sending: { recording: 0, laptop: 0, fraction: 0.3 },
    });
    s = run(s, [[0, { type: "tapShutter" }]]);
    expect(s.sending).toBeNull();
    const id = s.recordings[0]?.id ?? "";
    s = run(s, [
      [
        100,
        {
          type: "sendingChanged",
          sending: { recordingId: id, laptopId: "laptop0", fraction: 0.4 },
        },
      ],
    ]);
    expect(s.sending).toBeNull();
  });
});
