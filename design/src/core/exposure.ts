/**
 * The exposure (behaviour.md, "Exposure"). Pure.
 *
 * Either the phone's own auto-exposure decides (Automatic exposure, and At start, which fixes what
 * it picked when recording starts), or the app holds an exposure time and picks the ISO, fixed
 * when recording starts. Who decides also decides which frame rates are possible (cameras.ts).
 */

export const EXPOSURE_TIMES = [5, 10, 20] as const;
export type ExposureTime = (typeof EXPOSURE_TIMES)[number];
/** The segments of the control: At start, then the times in ms. */
export const EXPOSURE_CHOICES = ["start", ...EXPOSURE_TIMES] as const;
export type ExposureChoice = (typeof EXPOSURE_CHOICES)[number];

export interface ExposureSetting {
  /** The phone's auto-exposure, adjusting throughout. */
  readonly auto: boolean;
  /** Used while `auto` is off; kept while it's on, so it comes back with it. */
  readonly choice: ExposureChoice;
}

export const DEFAULT_EXPOSURE: ExposureSetting = { auto: false, choice: 10 };

/** The choice that applies: a time needs manual exposure; without it, At start. */
export const choiceInUse = (setting: ExposureSetting, manual: boolean): ExposureChoice =>
  manual ? setting.choice : "start";

/** The phone's auto-exposure runs the camera (and so decides the frame rates possible). */
export const phoneExposes = (setting: ExposureSetting, manual: boolean): boolean =>
  setting.auto || choiceInUse(setting, manual) === "start";

/** A time chosen that the camera can't do (no manual exposure), else null. */
export const unavailableExposure = (
  setting: ExposureSetting,
  manual: boolean,
): ExposureTime | null => (setting.choice !== "start" && !manual ? setting.choice : null);

/** The longest exposure that fits in a frame at `fps`, with room for the sensor to read out. */
export const maxExposureMs = (fps: number): number => 900 / fps;

/** "start", "5", "10" or "20" (a tap target's argument); null for anything else. */
export const parseExposureChoice = (v: string): ExposureChoice | null =>
  EXPOSURE_CHOICES.find((c) => String(c) === v) ?? null;
