/**
 * Damped springs with unit mass, solved exactly.
 *
 * Every drop moves and resizes on springs. Stepping the closed-form solution instead of
 * integrating numerically makes the motion independent of the frame rate, so a 30 Hz, 60 Hz or
 * 120 Hz display and a frame-by-frame video capture all show the same curve. It is also the model
 * behind Compose's spring() and SwiftUI's .spring, so the platforms reproduce it natively.
 */

export interface SpringParams {
  /** Stiffness k in 1/s² (force per unit displacement, unit mass). */
  readonly stiffness: number;
  /** Damping ratio ζ: below 1 overshoots, 1 is critical, above 1 creeps. */
  readonly dampingRatio: number;
}

export interface SpringState {
  value: number;
  velocity: number;
  target: number;
}

export const spring = (value: number): SpringState => ({ value, velocity: 0, target: value });

/** Advances a spring by dt seconds towards its target, in place. */
export function stepSpring(s: SpringState, p: SpringParams, dt: number): void {
  if (dt <= 0) return;
  const w0 = Math.sqrt(p.stiffness);
  const zeta = p.dampingRatio;
  const y0 = s.value - s.target;
  const v0 = s.velocity;
  let y: number;
  let v: number;

  if (zeta < 1) {
    const wd = w0 * Math.sqrt(1 - zeta * zeta);
    const decay = Math.exp(-zeta * w0 * dt);
    const cos = Math.cos(wd * dt);
    const sin = Math.sin(wd * dt);
    const b = (v0 + zeta * w0 * y0) / wd;
    y = decay * (y0 * cos + b * sin);
    v = decay * (v0 * cos - (wd * y0 + zeta * w0 * b) * sin);
  } else if (zeta === 1) {
    const decay = Math.exp(-w0 * dt);
    const b = v0 + w0 * y0;
    y = decay * (y0 + b * dt);
    v = decay * (v0 - w0 * b * dt);
  } else {
    const root = w0 * Math.sqrt(zeta * zeta - 1);
    const r1 = -zeta * w0 + root;
    const r2 = -zeta * w0 - root;
    const a = (v0 - r2 * y0) / (r1 - r2);
    const b = y0 - a;
    const e1 = Math.exp(r1 * dt);
    const e2 = Math.exp(r2 * dt);
    y = a * e1 + b * e2;
    v = a * r1 * e1 + b * r2 * e2;
  }

  s.value = s.target + y;
  s.velocity = v;
}

/** Jumps to the target. Used when the user asks for reduced motion. */
export function snapSpring(s: SpringState): void {
  s.value = s.target;
  s.velocity = 0;
}

/** True once the spring is visually at rest. */
export const springSettled = (s: SpringState, tolerance = 0.01): boolean =>
  Math.abs(s.value - s.target) < tolerance && Math.abs(s.velocity) < tolerance * 10;
