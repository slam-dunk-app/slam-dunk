/**
 * The local power grid (behaviour.md, "Power grid"). Pure.
 *
 * Lights on the grid flicker at twice its frequency: 100 Hz on a 50 Hz grid, 120 Hz on a 60 Hz
 * one. An exposure of whole flicker periods catches the same amount of light in every row, so no
 * bands show (see exposure.ts). The setting is what the user asked for: automatic (the grid
 * guessed, see guessGrid), or one grid.
 */

/** Mains frequency of a power grid. */
export const GRIDS = [50, 60] as const;
export type MainsHz = (typeof GRIDS)[number];
export type GridSetting = MainsHz | "auto";

/** The grid the app goes by: the one set, else the one guessed. */
export const gridInUse = (setting: GridSetting, guessed: MainsHz): MainsHz =>
  setting === "auto" ? guessed : setting;

/** One period of the lights' flicker, in ms: 10 on a 50 Hz grid, 8.33… on a 60 Hz one. */
export const flickerPeriodMs = (mains: MainsHz): number => 1000 / (2 * mains);

export const isMainsHz = (n: number): n is MainsHz => (GRIDS as readonly number[]).includes(n);

/** Where the grid guessed comes from: the camera's report, the country, or neither. */
export type GridSource = "camera" | "country" | "default";

export interface GridGuess {
  readonly mainsHz: MainsHz;
  readonly source: GridSource;
}

/**
 * The grid guessed: the one the camera reports, else the country's grid, else 50 Hz, as in most of
 * the world (behaviour.md, "Power grid"). The camera's report is taken as it is: on some phones it
 * is no measurement (a Pixel 9a reports 50 Hz in the dark too). Once reported, it stays until the
 * camera reports the other.
 */
export const guessGrid = (camera: MainsHz | null, country: MainsHz | null): GridGuess =>
  camera !== null
    ? { mainsHz: camera, source: "camera" }
    : country !== null
      ? { mainsHz: country, source: "country" }
      : { mainsHz: 50, source: "default" };

/** Frames in a row that must report the same flicker before it counts: half a second at 30 fps. */
export const FLICKER_FRAMES = 15;

/** The frames in a row that reported one grid's flicker; none after a frame without. */
export interface FlickerRun {
  readonly mainsHz: MainsHz | null;
  readonly frames: number;
}

export const NO_FLICKER: FlickerRun = { mainsHz: null, frames: 0 };

/** The run after a frame that reported [seen]: the grid whose flicker it found, or null for none. */
export const nextFlickerRun = (run: FlickerRun, seen: MainsHz | null): FlickerRun =>
  seen === null ? NO_FLICKER : { mainsHz: seen, frames: seen === run.mainsHz ? run.frames + 1 : 1 };

/** The grid a run reported, once it is long enough; else null. */
export const flickerReported = (run: FlickerRun): MainsHz | null =>
  run.frames >= FLICKER_FRAMES ? run.mainsHz : null;
