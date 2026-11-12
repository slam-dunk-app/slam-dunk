/**
 * Everything on screen that moves continuously: the drops on their springs and the backdrop
 * that frosts behind an open page. Advanced once per frame by the elapsed time.
 */

import { approach } from "./easing.ts";
import type { Box } from "./layout.ts";
import { DROPS } from "./layout.ts";
import { snapSpring, spring, springSettled, stepSpring } from "./spring.ts";
import type { SpringParams, SpringState } from "./spring.ts";
import type { DropId } from "./state.ts";

interface DropSprings {
  readonly x: SpringState;
  readonly y: SpringState;
  readonly w: SpringState;
  readonly h: SpringState;
}

export interface Backdrop {
  /** 0 = sharp feed, 1 = fully frosted. */
  readonly blur: number;
  /** How much the feed is darkened, 0–1. */
  readonly dim: number;
}

export interface StageTokens {
  readonly spring: SpringParams;
  /** Time constant of the backdrop, in ms. */
  readonly backdropTimeConstant: number;
}

export class Stage {
  readonly #drops: Record<DropId, DropSprings>;
  #blur = 0;
  #dim = 0;

  /** Starts at rest: the drops in `initial`, the backdrop at `backdrop`. */
  constructor(initial: Record<DropId, Box>, backdrop: Backdrop = { blur: 0, dim: 0 }) {
    this.#blur = backdrop.blur;
    this.#dim = backdrop.dim;
    const springs = (b: Box): DropSprings => ({
      x: spring(b.x),
      y: spring(b.y),
      w: spring(b.w),
      h: spring(b.h),
    });
    this.#drops = {
      status: springs(initial.status),
      recordings: springs(initial.recordings),
      shutter: springs(initial.shutter),
      settings: springs(initial.settings),
    };
  }

  /**
   * Advances by `dt` ms towards the targets. With `reducedMotion` everything jumps to its target:
   * no springs, no overshoot.
   */
  step(
    dt: number,
    targets: Record<DropId, Box>,
    backdrop: Backdrop,
    t: StageTokens,
    reducedMotion: boolean,
  ): void {
    for (const id of DROPS) {
      const d = this.#drops[id];
      const target = targets[id];
      d.x.target = target.x;
      d.y.target = target.y;
      d.w.target = target.w;
      d.h.target = target.h;
      for (const s of [d.x, d.y, d.w, d.h]) {
        if (reducedMotion) snapSpring(s);
        else stepSpring(s, t.spring, dt / 1000);
      }
    }
    const tau = reducedMotion ? 0 : t.backdropTimeConstant;
    this.#blur = approach(this.#blur, backdrop.blur, dt, tau);
    this.#dim = approach(this.#dim, backdrop.dim, dt, tau);
  }

  drop(id: DropId): Box {
    const d = this.#drops[id];
    return { x: d.x.value, y: d.y.value, w: d.w.value, h: d.h.value };
  }

  get backdrop(): Backdrop {
    return { blur: this.#blur, dim: this.#dim };
  }

  /** True when nothing moves any more, so a renderer may stop drawing frames. */
  settled(backdrop: Backdrop): boolean {
    return (
      DROPS.every((id) => {
        const d = this.#drops[id];
        return [d.x, d.y, d.w, d.h].every((s) => springSettled(s));
      }) &&
      Math.abs(this.#blur - backdrop.blur) < 1e-3 &&
      Math.abs(this.#dim - backdrop.dim) < 1e-3
    );
  }
}

const clamp01 = (v: number) => Math.min(1, Math.max(0, v));

/**
 * Opacity of a drop's icon. Fully visible above `visible` of the drop's resting size, gone below
 * `hidden`, so icons vanish as their drop melts away and appear as it drips back.
 */
export const iconOpacity = (box: Box, restingSize: number, visible: number, hidden: number) =>
  clamp01((box.w / restingSize - hidden) / (visible - hidden));

export interface ShutterTokens {
  readonly shutter: number;
  readonly pillWidth: number;
  readonly discIdle: number;
  readonly discStop: number;
  readonly stopRadius: number;
  readonly stopInset: number;
}

export interface ShutterLook {
  /** 0 = round record button, 1 = recording pill. */
  readonly progress: number;
  /** The red disc or stop square, relative to the drop's left and top edges. */
  readonly disc: {
    readonly x: number;
    readonly y: number;
    readonly size: number;
    readonly radius: number;
  };
  readonly timerOpacity: number;
}

/**
 * The record button's inside follows its width: the red disc shrinks into a rounded stop square
 * that slides to the right end of the pill, and the timer fades in on the left.
 */
export function shutterLook(box: Box, t: ShutterTokens): ShutterLook {
  const k = clamp01((box.w - t.shutter) / (t.pillWidth - t.shutter));
  const size = t.discIdle + (t.discStop - t.discIdle) * k;
  return {
    progress: k,
    disc: {
      x: box.w / 2 + k * (box.w / 2 - t.stopInset),
      y: box.h / 2,
      size,
      radius: t.discIdle / 2 + (t.stopRadius - t.discIdle / 2) * k,
    },
    timerOpacity: clamp01(2 * k - 1),
  };
}
