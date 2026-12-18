/**
 * The exposure rules (behaviour.md, "Exposure"). Each platform should port these tests.
 */

import { describe, expect, it } from "vitest";
import {
  choiceInUse,
  exposureMs,
  fitsFrame,
  formatMs,
  heldExposureMs,
  maxExposureMs,
  migrateExposureChoice,
  parseExposureChoice,
  phoneExposes,
  ratesFitting,
  unavailableExposure,
} from "./exposure.ts";
import { flickerPeriodMs, gridInUse } from "./grid.ts";

it("leaves room in a frame for the sensor to read out", () => {
  expect(maxExposureMs(60)).toBe(15);
  expect(maxExposureMs(30)).toBe(30);
});

describe("times", () => {
  it("are whole flicker periods of the grid in use", () => {
    expect(flickerPeriodMs(50)).toBe(10);
    expect(exposureMs(1, 50)).toBe(10);
    expect(exposureMs(2, 50)).toBe(20);
    expect(exposureMs(1, 60)).toBeCloseTo(1000 / 120, 12);
    expect(exposureMs(2, 60)).toBeCloseTo(1000 / 60, 12);
  });

  it("read to a tenth of a ms", () => {
    expect([exposureMs(1, 50), exposureMs(2, 50)].map(formatMs)).toEqual(["10", "20"]);
    expect([exposureMs(1, 60), exposureMs(2, 60)].map(formatMs)).toEqual(["8.3", "16.7"]);
  });

  it("are held by the app only with a time and manual exposure", () => {
    expect(heldExposureMs({ auto: false, choice: 2 }, true, 50)).toBe(20);
    expect(heldExposureMs({ auto: true, choice: 2 }, true, 50)).toBeNull();
    expect(heldExposureMs({ auto: false, choice: "start" }, true, 50)).toBeNull();
    expect(heldExposureMs({ auto: false, choice: 2 }, false, 50)).toBeNull();
  });

  it("of two periods don't fit a frame at 60 fps, on either grid", () => {
    expect(fitsFrame(exposureMs(1, 50), 60)).toBe(true);
    expect(fitsFrame(exposureMs(1, 60), 60)).toBe(true);
    expect(fitsFrame(exposureMs(2, 50), 60)).toBe(false);
    expect(fitsFrame(exposureMs(2, 60), 60)).toBe(false);
    expect(fitsFrame(exposureMs(2, 50), 30)).toBe(true);
    expect(fitsFrame(null, 60)).toBe(true);
    expect(ratesFitting([10, 15, 30, 60], 20)).toEqual([10, 15, 30]);
    expect(ratesFitting([60], 20)).toEqual([60]);
  });
});

describe("the grid", () => {
  it("is the one guessed while automatic, else the one set", () => {
    expect(gridInUse("auto", 60)).toBe(60);
    expect(gridInUse(50, 60)).toBe(50);
  });
});

describe("without manual exposure", () => {
  it("fixes it at the start, keeping the time chosen", () => {
    const setting = { auto: false, choice: 1 } as const;
    expect(choiceInUse(setting, false)).toBe("start");
    expect(unavailableExposure(setting, false)).toBe(1);
    expect(choiceInUse(setting, true)).toBe(1);
    expect(unavailableExposure(setting, true)).toBeNull();
    expect(unavailableExposure({ auto: false, choice: "start" }, false)).toBeNull();
  });
});

describe("who exposes", () => {
  it("is the phone for Automatic exposure and At start, the app for a time", () => {
    expect(phoneExposes({ auto: true, choice: 1 }, true)).toBe(true);
    expect(phoneExposes({ auto: false, choice: "start" }, true)).toBe(true);
    expect(phoneExposes({ auto: false, choice: 1 }, true)).toBe(false);
    expect(phoneExposes({ auto: false, choice: 1 }, false)).toBe(true);
  });
});

it("parses tap targets", () => {
  expect(parseExposureChoice("start")).toBe("start");
  expect(parseExposureChoice("1")).toBe(1);
  expect(parseExposureChoice("2")).toBe(2);
  expect(parseExposureChoice("10")).toBeNull();
});

it("migrates choices stored by earlier versions: 5 and 10 ms become one period, 20 ms two", () => {
  expect(["start", "5", "10", "20", "1", "2"].map(migrateExposureChoice)).toEqual([
    "start",
    1,
    1,
    2,
    1,
    2,
  ]);
  expect(migrateExposureChoice("15")).toBeNull();
});
