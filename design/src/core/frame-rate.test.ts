/**
 * The frame rate rules (behaviour.md, "Frame rate"). Each platform should port these tests.
 */

import { describe, expect, it } from "vitest";
import { fallbackOrder, rateInUse, unavailableChoice, wantedRate } from "./frame-rate.ts";

describe("fallback order", () => {
  it.each([
    [60, 50, [60, 50, 30, 25, 10]],
    [50, 50, [50, 60, 25, 30, 10]],
    [30, 50, [30, 25, 60, 50, 10]],
    [25, 60, [25, 30, 50, 60, 10]],
    [10, 50, [10, 25, 30, 50, 60]],
    [10, 60, [10, 30, 25, 60, 50]],
  ] as const)("from %i on a %i Hz grid", (wanted, mains, order) => {
    expect(fallbackOrder(wanted, mains)).toEqual(order);
  });

  it("follows the chosen rate's grid, not the local one, for a manual choice", () => {
    expect(fallbackOrder(30, 50)).toEqual(fallbackOrder(30, 60));
    expect(fallbackOrder(25, 60)).toEqual(fallbackOrder(25, 50));
  });
});

describe("automatic", () => {
  it("wants the high rate of the local grid", () => {
    expect(wantedRate("auto", 50)).toBe(50);
    expect(wantedRate("auto", 60)).toBe(60);
  });

  it("prefers the other high rate to a middle one", () => {
    expect(rateInUse("auto", [10, 25, 30, 60], 50)).toBe(60);
    expect(rateInUse("auto", [10, 25, 30, 50], 60)).toBe(50);
  });

  it("picks 10 only when nothing else works", () => {
    expect(rateInUse("auto", [10, 30], 50)).toBe(30);
    expect(rateInUse("auto", [10], 50)).toBe(10);
    expect(rateInUse("auto", [], 50)).toBeNull();
  });
});

describe("a manual choice", () => {
  it("is used where the camera can do it", () => {
    expect(rateInUse(25, [10, 25, 30, 50, 60], 60)).toBe(25);
    expect(unavailableChoice(25, [10, 25, 30, 50, 60])).toBeNull();
  });

  it("falls back to the nearest rate where it can't, and stays the choice", () => {
    expect(rateInUse(25, [10, 30, 50, 60], 50)).toBe(30);
    expect(rateInUse(25, [10, 50, 60], 50)).toBe(50);
    expect(unavailableChoice(25, [10, 30, 50, 60])).toBe(25);
  });

  it("is never unavailable while automatic", () => {
    expect(unavailableChoice("auto", [10])).toBeNull();
  });
});
