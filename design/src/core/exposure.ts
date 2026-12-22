/**
 * The exposure (behaviour.md, "Exposure"). Pure.
 *
 * Either the phone's own auto-exposure decides (Adaptive, and Locked, which fixes what it picked
 * when recording starts), or the app holds an exposure time and picks the ISO, fixed when
 * recording starts. The times are whole periods of the lights' flicker on the grid in use
 * (grid.ts), so they show no banding. Who decides also decides which frame rates are possible
 * (cameras.ts), and a time decides which fit (`fitsFrame`).
 */

import { flickerPeriodMs, type MainsHz } from "./grid.ts";

/** The times offered, in flicker periods: 10 and 20 ms on a 50 Hz grid, 8.3 and 16.7 on 60 Hz. */
export const EXPOSURE_PERIODS = [1, 2] as const;
export type ExposurePeriods = (typeof EXPOSURE_PERIODS)[number];
/**
 * The segments of the control: Adaptive (the phone's auto-exposure, adjusting throughout), Locked
 * (the same, fixed when recording starts; stored as "start"), then the times.
 */
export const EXPOSURE_CHOICES = ["adaptive", "start", ...EXPOSURE_PERIODS] as const;
export type ExposureChoice = (typeof EXPOSURE_CHOICES)[number];
/** The setting is the choice: one of the control's segments. */
export type ExposureSetting = ExposureChoice;

export const DEFAULT_EXPOSURE: ExposureSetting = 1;

const isTime = (c: ExposureChoice): c is ExposurePeriods => typeof c === "number";

/** The choice that applies: a time needs manual exposure; without it, Locked. */
export const choiceInUse = (setting: ExposureSetting, manual: boolean): ExposureChoice =>
  isTime(setting) && !manual ? "start" : setting;

/** The phone's auto-exposure runs the camera (and so decides the frame rates possible). */
export const phoneExposes = (setting: ExposureSetting, manual: boolean): boolean =>
  !isTime(choiceInUse(setting, manual));

/** A time chosen that the camera can't do (no manual exposure), else null. */
export const unavailableExposure = (
  setting: ExposureSetting,
  manual: boolean,
): ExposurePeriods | null => (isTime(setting) && !manual ? setting : null);

/** A time in ms: whole flicker periods of the grid. */
export const exposureMs = (periods: ExposurePeriods, mains: MainsHz): number =>
  periods * flickerPeriodMs(mains);

/** The exposure time the app holds, in ms; null where the phone's auto-exposure decides. */
export function heldExposureMs(
  setting: ExposureSetting,
  manual: boolean,
  mains: MainsHz,
): number | null {
  const c = choiceInUse(setting, manual);
  return isTime(c) ? exposureMs(c, mains) : null;
}

/** The longest exposure that fits in a frame at `fps`, with room for the sensor to read out. */
export const maxExposureMs = (fps: number): number => 900 / fps;

/** An exposure of `ms` fits a frame at `fps` (null, no time held, fits any). */
export const fitsFrame = (ms: number | null, fps: number): boolean =>
  ms === null || ms <= maxExposureMs(fps) + 1e-9;

/**
 * The rates of `rates` an exposure of `ms` fits. Where it fits none, all of them: the camera then
 * shortens the time to fit, rather than not record.
 */
export function ratesFitting<R extends number>(rates: readonly R[], ms: number | null): R[] {
  const fitting = rates.filter((r) => fitsFrame(ms, r));
  return fitting.length > 0 ? fitting : [...rates];
}

/** A time as the app writes it, to a tenth of a ms: "10", "8.3", "16.7". */
export const formatMs = (ms: number): string => String(Number(ms.toFixed(1)));

/** "adaptive", "start", "1" or "2" (a tap target's argument, a stored setting); null for anything else. */
export const parseExposureChoice = (v: string): ExposureChoice | null =>
  EXPOSURE_CHOICES.find((c) => String(c) === v) ?? null;

/**
 * A choice as stored by this or an earlier version, which stored times in ms: 5 and 10 ms become
 * one period, 20 ms two. Null for anything else.
 */
export function migrateExposureChoice(stored: string): ExposureChoice | null {
  const legacy: Readonly<Record<string, ExposurePeriods>> = { "5": 1, "10": 1, "20": 2 };
  return parseExposureChoice(stored) ?? legacy[stored] ?? null;
}
