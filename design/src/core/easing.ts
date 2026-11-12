/** Timed transitions with cubic Bézier easing, as CSS, Compose and SwiftUI define them. */

import type { CubicBezier, Transition } from "../tokens/dtcg.ts";

/** Returns the easing function of a cubic Bézier curve from (0,0) to (1,1). */
export function cubicBezier([x1, y1, x2, y2]: CubicBezier): (t: number) => number {
  const cx = 3 * x1;
  const bx = 3 * (x2 - x1) - cx;
  const ax = 1 - cx - bx;
  const cy = 3 * y1;
  const by = 3 * (y2 - y1) - cy;
  const ay = 1 - cy - by;
  const sampleX = (u: number) => ((ax * u + bx) * u + cx) * u;
  const sampleY = (u: number) => ((ay * u + by) * u + cy) * u;
  const slopeX = (u: number) => (3 * ax * u + 2 * bx) * u + cx;

  // Find u with sampleX(u) = x: Newton's method, then bisection if it doesn't converge.
  const solve = (x: number): number => {
    let u = x;
    for (let i = 0; i < 8; i++) {
      const error = sampleX(u) - x;
      if (Math.abs(error) < 1e-7) return u;
      const slope = slopeX(u);
      if (Math.abs(slope) < 1e-6) break;
      u -= error / slope;
    }
    let lo = 0;
    let hi = 1;
    u = x;
    for (let i = 0; i < 40 && hi - lo > 1e-7; i++) {
      if (sampleX(u) < x) lo = u;
      else hi = u;
      u = (lo + hi) / 2;
    }
    return u;
  };

  return (t) => (t <= 0 ? 0 : t >= 1 ? 1 : sampleY(solve(t)));
}

/**
 * A number that moves to a new target over a transition. Retargeting mid-way starts the new
 * transition from the current value, as CSS transitions do.
 */
export class Animated {
  #from: number;
  #to: number;
  #start = 0;
  #transition: Transition | null = null;
  #ease: (t: number) => number = (t) => t;

  constructor(value: number) {
    this.#from = value;
    this.#to = value;
  }

  get target(): number {
    return this.#to;
  }

  /** Starts moving to `to`. With no transition (or reduced motion) it jumps. */
  set(to: number, now: number, transition: Transition | null): void {
    if (to === this.#to) return;
    this.#from = this.value(now);
    this.#to = to;
    this.#start = now;
    this.#transition = transition;
    this.#ease = transition ? cubicBezier(transition.timingFunction) : (t) => t;
  }

  /** Jumps to `to` without a transition. */
  jump(to: number): void {
    this.#from = to;
    this.#to = to;
    this.#transition = null;
  }

  value(now: number): number {
    const t = this.#transition;
    if (!t) return this.#to;
    const elapsed = now - this.#start - t.delay;
    if (elapsed <= 0) return this.#from;
    if (t.duration <= 0 || elapsed >= t.duration) return this.#to;
    return this.#from + (this.#to - this.#from) * this.#ease(elapsed / t.duration);
  }

  done(now: number): boolean {
    const t = this.#transition;
    return !t || now - this.#start >= t.delay + t.duration;
  }
}

/** Moves `value` towards `target` exponentially with time constant `tau` (both in ms). */
export const approach = (value: number, target: number, dt: number, tau: number): number =>
  tau <= 0 ? target : target + (value - target) * Math.exp(-dt / tau);
