/**
 * The frame rate rules (behaviour.md, "Frame rate"). Each platform should port these tests.
 */

import { describe, expect, it } from "vitest";
import { fallbackOrder, migrateFrameRate, rateInUse, unavailableChoice } from "./frame-rate.ts";

describe("fallback order", () => {
  it.each([
    [60, [60, 30, 15, 10]],
    [30, [30, 15, 10, 60]],
    [15, [15, 10, 30, 60]],
    [10, [10, 15, 30, 60]],
  ] as const)("from %i: itself, the lower rates down, then the higher up", (wanted, order) => {
    expect(fallbackOrder(wanted)).toEqual(order);
  });
});

describe("automatic", () => {
  it("takes the fastest rate possible", () => {
    expect(rateInUse("auto", [10, 15, 30, 60])).toBe(60);
    expect(rateInUse("auto", [10, 15, 30])).toBe(30);
    expect(rateInUse("auto", [10])).toBe(10);
    expect(rateInUse("auto", [])).toBeNull();
  });
});

describe("a manual choice", () => {
  it("is used where it's possible", () => {
    expect(rateInUse(15, [10, 15, 30, 60])).toBe(15);
    expect(unavailableChoice(15, [10, 15, 30, 60])).toBeNull();
  });

  it("falls back to the next lower rate where it isn't, else the next higher, and stays the choice", () => {
    expect(rateInUse(60, [10, 15, 30])).toBe(30);
    expect(rateInUse(15, [10, 30, 60])).toBe(10);
    expect(rateInUse(10, [30, 60])).toBe(30);
    expect(unavailableChoice(60, [10, 15, 30])).toBe(60);
  });

  it("is never unavailable while automatic", () => {
    expect(unavailableChoice("auto", [10])).toBeNull();
  });
});

it("migrates rates stored by earlier versions: 25 and 50 fps become 30 and 60", () => {
  expect([10, 25, 30, 50, 60].map(migrateFrameRate)).toEqual([10, 30, 30, 60, 60]);
  expect(migrateFrameRate(15)).toBe(15);
  expect(migrateFrameRate(24)).toBeNull();
});
