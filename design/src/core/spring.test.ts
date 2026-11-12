import { describe, expect, it } from "vitest";
import { snapSpring, spring, springSettled, stepSpring, type SpringParams } from "./spring.ts";

const run = (p: SpringParams, steps: number, dt: number) => {
  const s = spring(0);
  s.target = 1;
  for (let i = 0; i < steps; i++) stepSpring(s, p, dt);
  return s;
};

describe("stepSpring", () => {
  it.each([0.678, 1, 1.4])("is independent of the frame rate (ζ = %s)", (dampingRatio) => {
    const p = { stiffness: 240, dampingRatio };
    const at30 = run(p, 9, 1 / 30);
    const at120 = run(p, 36, 1 / 120);
    expect(at120.value).toBeCloseTo(at30.value, 10);
    expect(at120.velocity).toBeCloseTo(at30.velocity, 9);
  });

  it("overshoots when underdamped and settles on the target", () => {
    const p = { stiffness: 240, dampingRatio: 0.678 };
    const s = spring(0);
    s.target = 1;
    let peak = 0;
    for (let i = 0; i < 120; i++) {
      stepSpring(s, p, 1 / 60);
      peak = Math.max(peak, s.value);
    }
    // Overshoot of a damped oscillator: exp(-ζπ/√(1-ζ²)).
    expect(peak - 1).toBeCloseTo(Math.exp((-0.678 * Math.PI) / Math.sqrt(1 - 0.678 ** 2)), 3);
    expect(springSettled(s)).toBe(true);
  });

  it("never overshoots when critically damped", () => {
    const s = spring(0);
    s.target = 1;
    for (let i = 0; i < 240; i++) {
      stepSpring(s, { stiffness: 240, dampingRatio: 1 }, 1 / 60);
      expect(s.value).toBeLessThanOrEqual(1 + 1e-12);
    }
  });

  it("follows a target that moves mid-flight without a jump", () => {
    const p = { stiffness: 240, dampingRatio: 0.678 };
    const s = spring(0);
    s.target = 1;
    stepSpring(s, p, 0.05);
    const before = s.value;
    s.target = -1;
    stepSpring(s, p, 1e-4);
    expect(Math.abs(s.value - before)).toBeLessThan(1e-3);
  });

  it("snaps for reduced motion", () => {
    const s = spring(3);
    s.target = 7;
    s.velocity = 12;
    snapSpring(s);
    expect(s).toEqual({ value: 7, velocity: 0, target: 7 });
  });
});
