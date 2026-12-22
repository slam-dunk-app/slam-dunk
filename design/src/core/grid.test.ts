import { describe, expect, it } from "vitest";
import {
  FLICKER_FRAMES,
  flickerReported,
  guessGrid,
  NO_FLICKER,
  nextFlickerRun,
  type FlickerRun,
  type MainsHz,
} from "./grid.ts";

describe("the grid guessed", () => {
  it("goes by the camera's report, then the country, then 50 Hz", () => {
    expect(guessGrid(50, 60)).toEqual({ mainsHz: 50, source: "camera" });
    expect(guessGrid(null, 60)).toEqual({ mainsHz: 60, source: "country" });
    expect(guessGrid(null, null)).toEqual({ mainsHz: 50, source: "default" });
  });
});

describe("the camera's flicker report", () => {
  const feed = (seen: readonly (MainsHz | null)[], from: FlickerRun = NO_FLICKER) =>
    seen.reduce(nextFlickerRun, from);
  const frames = (n: number, mains: MainsHz | null) => Array<MainsHz | null>(n).fill(mains);

  it("counts once enough frames in a row agree", () => {
    expect(flickerReported(feed(frames(FLICKER_FRAMES - 1, 60)))).toBeNull();
    expect(flickerReported(feed(frames(FLICKER_FRAMES, 60)))).toBe(60);
  });

  it("starts over after a frame without flicker or with the other grid's", () => {
    const almost = frames(FLICKER_FRAMES - 1, 50);
    expect(flickerReported(feed([...almost, null, 50]))).toBeNull();
    expect(flickerReported(feed([...almost, 60, 50]))).toBeNull();
    expect(feed([...almost, 60])).toEqual({ mainsHz: 60, frames: 1 });
  });
});
