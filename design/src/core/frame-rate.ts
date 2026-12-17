/**
 * Which frame rate the camera records at (behaviour.md, "Frame rate"). Pure.
 *
 * The setting is what the user asked for: automatic, or one rate. It never changes on its own.
 * What is used follows from it and the rates possible: those the camera can do that fit the
 * exposure time (see exposure.ts). Automatic takes the fastest of them; a manual choice is used
 * where possible, else the first possible rate in its fallback order.
 */

export const FRAME_RATES = [10, 15, 30, 60] as const;
export type FrameRate = (typeof FRAME_RATES)[number];
export type FrameRateSetting = FrameRate | "auto";

/** Every rate, in the order they're tried for `wanted`: itself, the lower ones down, then up. */
export function fallbackOrder(wanted: FrameRate): FrameRate[] {
  const lower = FRAME_RATES.filter((r) => r < wanted).reverse();
  const higher = FRAME_RATES.filter((r) => r > wanted);
  return [wanted, ...lower, ...higher];
}

/**
 * The rate recorded at, from the rates possible: the fastest for automatic, else the first in the
 * choice's fallback order. Null if none is possible.
 */
export function rateInUse(
  setting: FrameRateSetting,
  possible: readonly FrameRate[],
): FrameRate | null {
  if (setting === "auto") {
    return [...FRAME_RATES].reverse().find((r) => possible.includes(r)) ?? null;
  }
  return fallbackOrder(setting).find((r) => possible.includes(r)) ?? null;
}

/** A manual choice that isn't possible: the chosen rate, else null. */
export function unavailableChoice(
  setting: FrameRateSetting,
  possible: readonly FrameRate[],
): FrameRate | null {
  return setting !== "auto" && !possible.includes(setting) ? setting : null;
}

export const isFrameRate = (n: number): n is FrameRate =>
  (FRAME_RATES as readonly number[]).includes(n);

/**
 * A manual rate as stored by an earlier version, as it is now: 25 and 50 fps are gone, and
 * become 30 and 60. Null for anything that isn't a rate.
 */
export function migrateFrameRate(stored: number): FrameRate | null {
  const now = stored === 25 ? 30 : stored === 50 ? 60 : stored;
  return isFrameRate(now) ? now : null;
}
