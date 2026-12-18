import { describe, expect, it } from "vitest";
import {
  capabilities,
  feedMessage,
  formatDuration,
  formatMinutes,
  formatSize,
  formatTimer,
  formatWhen,
  issues,
  overall,
  recordingsSummary,
  rows,
  unsupportedMessage,
} from "./content.ts";
import type { AppState } from "./state.ts";
import { scenarios, state } from "./test-support.ts";

describe("status rows", () => {
  it("show healthy sensors with their measured numbers", () => {
    expect(rows(state()).map((r) => [r.name, r.word, r.detail])).toEqual([
      ["Camera", "Healthy", "Ultra-wide · 720p · 60 fps"],
      ["IMU", "Healthy", "200 Hz · synced with camera"],
      ["GPS", "Healthy", "±4 m · once a second"],
      ["Magnetometer", "Healthy", "100 Hz · synced with camera"],
      ["Barometer", "Healthy", "25 Hz · synced with camera"],
      ["Storage", "≈ 14 min left", "23.0 GB free"],
    ]);
  });

  it("show the magnetometer and barometer only where the device has them", () => {
    const ids = (s: AppState) => rows(s).map((r) => r.id);
    expect(ids(state({ profile: "no-barometer" }))).not.toContain("barometer");
    expect(ids(state({ profile: "no-barometer" }))).toContain("magnetometer");
    expect(rows(state({ magnetometer: false })).find((r) => r.id === "magnetometer")).toMatchObject(
      { state: "off", word: "Off" },
    );
  });

  it("don't record the magnetometer and barometer off the camera's clock either", () => {
    const s = state();
    const unsynced = {
      ...s,
      measurements: { ...s.measurements, imu: { ...s.measurements.imu, onCameraClock: false } },
    };
    expect(rows(unsynced).find((r) => r.id === "barometer")).toMatchObject({
      state: "info",
      word: "Can't sync",
      detail: "Not recorded",
    });
  });

  it("grey out sensors that are off, even without permission", () => {
    const r = rows(state({ gps: false, location: "denied" }));
    expect(r[2]).toMatchObject({ state: "off", word: "Off" });
    expect(issues(state({ gps: false, location: "denied" }))).toEqual([]);
  });

  it("are amber without permission, red for the camera", () => {
    const r = rows(state({ camera: "denied", motion: "denied" }));
    expect(r[0]?.state).toBe("error");
    expect(r[1]?.state).toBe("warning");
  });

  it("record camera only when the IMU's clock can't be matched to the camera's", () => {
    const s = state();
    const unsynced = {
      ...s,
      measurements: {
        ...s.measurements,
        imu: { ...s.measurements.imu, onCameraClock: false },
      },
    };
    // Nothing the user can do: a limitation, said in the row, not a warning.
    expect(rows(unsynced)[1]).toMatchObject({
      state: "info",
      word: "Can't sync",
      detail: "Camera only",
    });
    expect(issues(unsynced)).toEqual([]);
    expect(capabilities(unsynced).imu).toEqual([]);
  });
});

describe("platform limits", () => {
  const measured = (m: Partial<AppState["measurements"]>): AppState => {
    const s = state();
    return { ...s, measurements: { ...s.measurements, ...m } };
  };

  it("show a lens that keeps its stabilisation on as a limitation, not a warning", () => {
    const s = measured({ camera: { ...state().measurements.camera, stabilisation: "on" } });
    expect(rows(s)[0]).toMatchObject({ state: "healthy", word: "Healthy" });
    expect(issues(s)).toEqual([]);
    expect(capabilities(s).camera.find((c) => c.id === "stabilisation")).toMatchObject({
      has: "no",
      value: "Always on",
    });
  });

  it("show a camera that keeps its distortion correction on as a limitation, not a warning", () => {
    const s = measured({
      camera: { ...state().measurements.camera, distortionCorrection: "on" },
    });
    expect(rows(s)[0]).toMatchObject({ state: "healthy", word: "Healthy" });
    expect(issues(s)).toEqual([]);
    expect(capabilities(s).camera.find((c) => c.id === "distortion-correction")).toMatchObject({
      has: "no",
      value: "Always on",
    });
  });

  it("show a camera that keeps its edge enhancement on as a limitation, not a warning", () => {
    const s = measured({
      camera: { ...state().measurements.camera, edgeEnhancement: "on" },
    });
    expect(rows(s)[0]).toMatchObject({ state: "healthy", word: "Healthy" });
    expect(issues(s)).toEqual([]);
    expect(capabilities(s).camera.find((c) => c.id === "edge-enhancement")).toMatchObject({
      has: "no",
      value: "Always on",
    });
  });

  it("show a camera whose white balance can't be locked as a limitation, not a warning", () => {
    const s = measured({
      camera: { ...state().measurements.camera, whiteBalance: "automatic" },
    });
    expect(rows(s)[0]).toMatchObject({ state: "healthy", word: "Healthy" });
    expect(issues(s)).toEqual([]);
    expect(capabilities(s).camera.find((c) => c.id === "white-balance")).toMatchObject({
      has: "no",
      value: "Automatic",
    });
  });

  it("record camera only on a device without motion sensors, without a warning", () => {
    const s = measured({ imu: { ...state().measurements.imu, available: false } });
    expect(rows(s)[1]).toMatchObject({ state: "info", word: "None", detail: "Camera only" });
    expect(issues(s)).toEqual([]);
  });

  it("tell location turned off apart from no permission", () => {
    const s = state({ location: "off" });
    expect(rows(s)[2]).toMatchObject({ state: "warning", word: "Location off" });
    expect(issues(s)[0]).toMatchObject({ id: "gps", action: "Turn on" });
  });

  it("show GPS as searching until the first fix", () => {
    const s = measured({ gps: { accuracyM: null, intervalS: 1 } });
    expect(rows(s)[2]).toMatchObject({ state: "info", word: "Searching", detail: "No fix yet" });
    expect(issues(s)).toEqual([]);
  });
});

describe("issues", () => {
  it("put the camera first and offer one fix each", () => {
    const list = issues(state({ camera: "busy", motion: "denied", location: "denied" }));
    expect(list.map((i) => [i.id, i.level, i.action])).toEqual([
      ["camera", "error", "Retry"],
      ["imu", "warning", "Allow"],
      ["gps", "warning", "Allow"],
    ]);
  });
});

describe("feed message", () => {
  it("only appears when recording is impossible", () => {
    expect(feedMessage(state())).toBeNull();
    expect(feedMessage(state({ camera: "denied" }))?.action).toBe("Grant access");
    expect(feedMessage(state({ camera: "busy" }))?.action).toBe("Retry");
  });
});

describe("formatting", () => {
  it.each([
    [0, "00:00"],
    [84_900, "01:24"],
    [3_600_000, "60:00"],
  ])("timer %d ms → %s", (ms, text) => {
    expect(formatTimer(ms)).toBe(text);
  });

  it.each([
    [102_000, "1:42"],
    [12_000, "0:12"],
    [3_723_000, "1:02:03"],
  ])("duration %d ms → %s", (ms, text) => {
    expect(formatDuration(ms)).toBe(text);
  });

  it.each([
    [850e6, "850 MB"],
    [2.82e9, "2.8 GB"],
    [23e9, "23.0 GB"],
  ])("size %d → %s", (bytes, text) => {
    expect(formatSize(bytes)).toBe(text);
  });

  it.each([
    [831, "14 min"],
    [7500, "2 h 5 min"],
    [7200, "2 h"],
  ])("minutes %d s → %s", (s, text) => {
    expect(formatMinutes(s)).toBe(text);
  });

  it("dates recordings relative to today, in local time", () => {
    const now = Date.parse(scenarios.now);
    expect(formatWhen(now - 28 * 60_000, now)).toMatch(/^Today, \d\d:\d\d$/);
    expect(formatWhen(now - 86_400_000, now)).toMatch(/^Yesterday, /);
    expect(formatWhen(now - 3 * 86_400_000, now)).toMatch(/^9 Nov, /);
    expect(formatWhen(now - 400 * 86_400_000, now)).toMatch(/^\d+ \w{3} 2025, /);
  });

  it("sums up the recordings", () => {
    expect(recordingsSummary(state().recordings)).toBe("5 recordings · 13.1 GB");
    expect(recordingsSummary([])).toBe("");
  });
});

describe("capabilities", () => {
  const lines = (s: AppState) =>
    Object.fromEntries(
      Object.entries(capabilities(s)).map(([k, v]) => [k, v.map((c) => [c.name, c.has, c.value])]),
    );

  it("are all there on a good phone, with no storage line outside the web", () => {
    expect(lines(state())).toEqual({
      camera: [
        ["Manual exposure", "yes", "Exposure time and ISO"],
        ["Focus locked", "yes", "At infinity"],
        ["Stabilisation off", "yes", "Off"],
        ["Distortion correction off", "yes", "Off"],
        ["Edge enhancement off", "yes", "Off"],
        ["White balance locked", "yes", "At start"],
        ["Frame timing", "yes", "Start of exposure"],
        ["Rolling-shutter readout", "yes", "12.4 ms"],
      ],
      imu: [
        ["Raw sensors", "yes", "Uncalibrated"],
        ["Sample timing", "yes", "Per sample"],
      ],
      gps: [],
      magnetometer: [],
      barometer: [],
      storage: [],
    });
  });

  it("say what a browser can't do, with a question mark where it can't tell", () => {
    expect(lines(state({ web: {}, profile: "firefox-android" }))).toEqual({
      camera: [
        ["Manual exposure", "no", "Auto-exposure only"],
        ["Focus locked", "unknown", "Can't be controlled"],
        ["Stabilisation off", "unknown", "May be on"],
        ["Distortion correction off", "unknown", "May be on"],
        ["Edge enhancement off", "unknown", "May be on"],
        ["White balance locked", "unknown", "May change"],
        ["Frame timing", "no", "Arrival time"],
        ["Rolling-shutter readout", "no", "Not reported"],
      ],
      imu: [
        ["Raw sensors", "no", "Bias-corrected"],
        ["Sample timing", "no", "Arrival time"],
      ],
      gps: [],
      magnetometer: [],
      barometer: [],
      storage: [["Kept until downloaded", "no", "Browser may clear it"]],
    });
  });

  it("say where a locked focus is when it isn't at infinity", () => {
    const s = state();
    const main = {
      ...s,
      measurements: { ...s.measurements, camera: { ...s.measurements.camera, focusM: 1.46 } },
    };
    expect(capabilities(main).camera[1]).toMatchObject({ has: "yes", value: "At 1.5 m" });
  });

  it("say when the browser rounds the IMU's values", () => {
    const imu = capabilities(state({ web: {}, profile: "chrome-android" })).imu;
    expect(imu[0]?.value).toBe("Bias-corrected, rounded");
  });

  it("are only there for what is recorded", () => {
    expect(capabilities(state({ camera: "denied" })).camera).toEqual([]);
    expect(capabilities(state({ imu: false })).imu).toEqual([]);
    expect(capabilities(state({ motion: "denied" })).imu).toEqual([]);
  });

  it("never make the status amber on their own", () => {
    for (const profile of [
      "chrome-android",
      "laptop",
      "stabilised-lens",
      "distortion-corrected",
      "edge-enhanced",
      "white-balance-automatic",
    ]) {
      expect(overall(state({ web: {}, profile }))).toBe("ok");
    }
  });
});

describe("storage the browser may clear", () => {
  it("is a warning only where the user can do something about it", () => {
    const fixable = state({ web: { keepFix: "allow" }, profile: "firefox-android" });
    expect(issues(fixable)).toMatchObject([
      { id: "persistence", level: "warning", action: "Allow" },
    ]);
    const install = state({ web: { keepFix: "install" }, profile: "firefox-android" });
    expect(issues(install)[0]?.action).toBe("Install");
    expect(issues(state({ web: {}, profile: "firefox-android" }))).toEqual([]);
  });
});

describe("unsupported browsers", () => {
  it("name Safari's alternatives on a computer, but not on iPhone and iPad", () => {
    expect(unsupportedMessage(state({ web: { unsupported: "safari" } }))).toMatchObject({
      title: "Safari isn't supported yet",
      action: "Copy link",
    });
    expect(unsupportedMessage(state({ web: { unsupported: "webkit" } }))).toMatchObject({
      title: "This browser isn't supported yet",
      action: null,
    });
    expect(unsupportedMessage(state())).toBeNull();
  });
});

describe("cameras", () => {
  it("say so in place of the feed on a device without one", () => {
    const s0 = state();
    const s = { ...s0, measurements: { ...s0.measurements, cameras: [] } };
    expect(feedMessage(s)).toEqual({
      title: "No camera",
      body: "This device has none the app can use.",
      action: null,
    });
    expect(rows(s)[0]).toMatchObject({ state: "error", word: "Missing" });
  });

  it("give the capability lines of the camera in use", () => {
    const main = state({ cameraChoice: { id: "0", name: "Main" } });
    expect(capabilities(main).camera.find((c) => c.id === "focus")?.value).toBe("At 1.5 m");
    const tele = state({
      cameraSet: "flagship",
      cameraChoice: { id: "0/5", name: "Telephoto 3×" },
    });
    expect(capabilities(tele).camera.find((c) => c.id === "stabilisation")?.value).toBe(
      "Always on",
    );
  });

  it("name a browser's cameras by facing", () => {
    expect(rows(state({ web: {}, profile: "chrome-android" }))[0]?.detail).toMatch(
      /^Back camera · /,
    );
  });
});
