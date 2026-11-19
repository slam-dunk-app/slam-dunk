/**
 * Which frame rate the camera records at (behaviour.md, "Frame rate"). Pure.
 *
 * The setting is what the user asked for: automatic, or one rate. It never changes on its own.
 * What is used follows from it, the rates the camera can do and the local power grid: the first
 * rate the camera can do in the wanted rate's fallback order.
 */

export const FRAME_RATES = [10, 25, 30, 50, 60] as const;
export type FrameRate = (typeof FRAME_RATES)[number];
export type FrameRateSetting = FrameRate | "auto";
/** Mains frequency of the local power grid; lights flicker at twice this. */
export type MainsHz = 50 | 60;

/** High (50, 60), middle (25, 30), low (10). */
const tier = (r: FrameRate): number => (r >= 50 ? 2 : r >= 25 ? 1 : 0);

/** The grid a rate divides the flicker of evenly; 10 divides both and belongs to neither. */
const family = (r: FrameRate): MainsHz | null => (r === 10 ? null : r % 25 === 0 ? 50 : 60);

/** The rate automatic wants: the high rate of the local grid. */
export const autoRate = (mains: MainsHz): FrameRate => (mains === 50 ? 50 : 60);

/** The rate the setting asks for. */
export const wantedRate = (setting: FrameRateSetting, mains: MainsHz): FrameRate =>
  setting === "auto" ? autoRate(mains) : setting;

/**
 * Every rate, in the order they're tried when `wanted` isn't available: by tier distance, the
 * higher tier first where two are equally far, then the wanted rate's grid family (the local
 * grid's for 10). `wanted` itself comes first.
 */
export function fallbackOrder(wanted: FrameRate, mains: MainsHz): FrameRate[] {
  const grid = family(wanted) ?? mains;
  const key = (r: FrameRate): number[] => [
    r === wanted ? 0 : 1,
    Math.abs(tier(r) - tier(wanted)),
    tier(r) > tier(wanted) ? 0 : 1,
    family(r) === grid ? 0 : 1,
  ];
  const before = (a: number[], b: number[]): number => {
    for (let i = 0; i < a.length; i++) {
      const d = (a[i] ?? 0) - (b[i] ?? 0);
      if (d) return d;
    }
    return 0;
  };
  return [...FRAME_RATES].sort((a, b) => before(key(a), key(b)));
}

/** The rate recorded at: the first in the fallback order the camera can do. Null if none. */
export function rateInUse(
  setting: FrameRateSetting,
  available: readonly FrameRate[],
  mains: MainsHz,
): FrameRate | null {
  return (
    fallbackOrder(wantedRate(setting, mains), mains).find((r) => available.includes(r)) ?? null
  );
}

/** A manual choice the camera can't do: the chosen rate, else null. */
export function unavailableChoice(
  setting: FrameRateSetting,
  available: readonly FrameRate[],
): FrameRate | null {
  return setting !== "auto" && !available.includes(setting) ? setting : null;
}

export const isFrameRate = (n: number): n is FrameRate =>
  (FRAME_RATES as readonly number[]).includes(n);
