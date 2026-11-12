/** What capture mode exposes to tools/capture.ts, as `window.designMock`. */

export interface DesignMock {
  /** The scenarios, with the time each still is taken and each video's length (ms). */
  readonly stills: readonly { readonly name: string; readonly at: number }[];
  readonly videos: readonly { readonly name: string; readonly duration: number }[];
  /** Sets up a scenario at time 0. */
  start(kind: "still" | "video", name: string): void;
  /**
   * Advances to `ms` after the start, frame by frame, running the scenario's actions on time.
   * With `drawEveryFrame` false only the last frame is drawn, which is all a still needs.
   */
  advanceTo(ms: number, drawEveryFrame: boolean): void;
}

declare global {
  interface Window {
    designMock?: DesignMock;
  }
}
