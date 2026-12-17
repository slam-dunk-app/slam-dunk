/**
 * The local power grid (behaviour.md, "Power grid"). Pure.
 *
 * Lights on the grid flicker at twice its frequency: 100 Hz on a 50 Hz grid, 120 Hz on a 60 Hz
 * one. An exposure of whole flicker periods catches the same amount of light in every row, so no
 * bands show (see exposure.ts). The setting is what the user asked for: automatic (the grid
 * guessed from the country), or one grid.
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
