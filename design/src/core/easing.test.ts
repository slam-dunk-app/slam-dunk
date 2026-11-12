import { describe, expect, it } from "vitest";
import { Animated, approach, cubicBezier } from "./easing.ts";

describe("cubicBezier", () => {
  it("is linear for the linear curve", () => {
    const f = cubicBezier([0, 0, 1, 1]);
    for (const t of [0, 0.1, 0.5, 0.9, 1]) expect(f(t)).toBeCloseTo(t, 6);
  });

  it("matches CSS ease at known points", () => {
    // Reference values of cubic-bezier(0.25, 0.1, 0.25, 1), solved by bisection.
    const ease = cubicBezier([0.25, 0.1, 0.25, 1]);
    expect(ease(0.25)).toBeCloseTo(0.40851, 4);
    expect(ease(0.5)).toBeCloseTo(0.8024, 4);
  });

  it("overshoots for a springy curve", () => {
    const f = cubicBezier([0.2, 0.8, 0.3, 1.2]);
    const peak = Math.max(...Array.from({ length: 101 }, (_, i) => f(i / 100)));
    expect(peak).toBeGreaterThan(1);
    expect(f(1)).toBe(1);
  });
});

describe("Animated", () => {
  const t = { duration: 200, delay: 100, timingFunction: [0, 0, 1, 1] as const };

  it("waits for the delay, then moves over the duration", () => {
    const a = new Animated(0);
    a.set(1, 1000, t);
    expect(a.value(1050)).toBe(0);
    expect(a.value(1200)).toBeCloseTo(0.5);
    expect(a.value(1300)).toBe(1);
    expect(a.done(1299)).toBe(false);
    expect(a.done(1300)).toBe(true);
  });

  it("retargets from where it is", () => {
    const a = new Animated(0);
    a.set(1, 0, t);
    a.set(0, 200, t);
    expect(a.value(250)).toBeCloseTo(0.5);
  });

  it("jumps without a transition", () => {
    const a = new Animated(0);
    a.set(1, 0, null);
    expect(a.value(0)).toBe(1);
  });
});

describe("approach", () => {
  it("decays by e after one time constant and composes over steps", () => {
    expect(approach(1, 0, 100, 100)).toBeCloseTo(Math.exp(-1));
    expect(approach(approach(1, 0, 50, 100), 0, 50, 100)).toBeCloseTo(Math.exp(-1));
  });
});
