import { describe, expect, it } from "vitest";
import {
  feedMessage,
  formatDuration,
  formatMinutes,
  formatSize,
  formatTimer,
  formatWhen,
  issues,
  recordingsSummary,
  rows,
} from "./content.ts";
import type { AppState } from "./state.ts";
import { scenarios, state } from "./test-support.ts";

describe("status rows", () => {
  it("show healthy sensors with their measured numbers", () => {
    expect(rows(state()).map((r) => [r.name, r.word, r.detail])).toEqual([
      ["Camera", "Healthy", "Ultra-wide · 720p · 50 fps"],
      ["IMU", "Healthy", "200 Hz · synced with camera"],
      ["GPS", "Healthy", "±4 m · once a second"],
      ["Storage", "≈ 16 min left", "23.0 GB free"],
    ]);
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
        imu: { available: true, rateHz: 200, onCameraClock: false },
      },
    };
    expect(rows(unsynced)[1]).toMatchObject({
      state: "warning",
      word: "Can't sync",
      detail: "Camera only",
    });
    expect(issues(unsynced)[0]).toMatchObject({
      id: "imu",
      level: "warning",
      detail: "Recording camera only.",
      action: null,
    });
  });
});

describe("platform limits", () => {
  const measured = (m: Partial<AppState["measurements"]>): AppState => {
    const s = state();
    return { ...s, measurements: { ...s.measurements, ...m } };
  };

  it("warn when the lens keeps its stabilisation on", () => {
    const s = measured({
      cameras: state().measurements.cameras.map((c) => ({ ...c, stabilisationOff: false })),
    });
    expect(rows(s)[0]).toMatchObject({ state: "warning", word: "Stabilised" });
    expect(issues(s)[0]).toMatchObject({ id: "camera", level: "warning", action: null });
  });

  it("record camera only on a phone without motion sensors", () => {
    const s = measured({ imu: { available: false, rateHz: 0, onCameraClock: false } });
    expect(rows(s)[1]).toMatchObject({ state: "warning", word: "Missing", detail: "Camera only" });
    expect(issues(s).map((i) => i.title)).toEqual(["No motion sensors"]);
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
    expect(recordingsSummary(state().recordings)).toBe("5 recordings · 10.9 GB");
    expect(recordingsSummary([])).toBe("");
  });
});
