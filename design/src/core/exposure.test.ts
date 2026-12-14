/**
 * The exposure rules (behaviour.md, "Exposure"). Each platform should port these tests.
 */

import { describe, expect, it } from "vitest";
import {
  choiceInUse,
  maxExposureMs,
  parseExposureChoice,
  phoneExposes,
  unavailableExposure,
} from "./exposure.ts";

it("leaves room in a frame for the sensor to read out", () => {
  expect(maxExposureMs(50)).toBe(18);
  expect(maxExposureMs(25)).toBe(36);
});

describe("without manual exposure", () => {
  it("fixes it at the start, keeping the time chosen", () => {
    const setting = { auto: false, choice: 10 } as const;
    expect(choiceInUse(setting, false)).toBe("start");
    expect(unavailableExposure(setting, false)).toBe(10);
    expect(choiceInUse(setting, true)).toBe(10);
    expect(unavailableExposure(setting, true)).toBeNull();
    expect(unavailableExposure({ auto: false, choice: "start" }, false)).toBeNull();
  });
});

describe("who exposes", () => {
  it("is the phone for Automatic exposure and At start, the app for a time", () => {
    expect(phoneExposes({ auto: true, choice: 10 }, true)).toBe(true);
    expect(phoneExposes({ auto: false, choice: "start" }, true)).toBe(true);
    expect(phoneExposes({ auto: false, choice: 10 }, true)).toBe(false);
    expect(phoneExposes({ auto: false, choice: 10 }, false)).toBe(true);
  });
});

it("parses tap targets", () => {
  expect(parseExposureChoice("start")).toBe("start");
  expect(parseExposureChoice("10")).toBe(10);
  expect(parseExposureChoice("15")).toBeNull();
});
