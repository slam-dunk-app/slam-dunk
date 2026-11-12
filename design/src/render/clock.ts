/**
 * Time for the app. In the browser it follows the display; in capture mode it only moves when
 * told to, one fixed frame at a time, so stills and videos come out the same on every run.
 */

export interface Clock {
  /** Monotonic time in ms. */
  now(): number;
  /** Calls `callback` once per frame until the returned function is called. */
  onFrame(callback: (now: number) => void): () => void;
}

export class DisplayClock implements Clock {
  now(): number {
    return performance.now();
  }

  onFrame(callback: (now: number) => void): () => void {
    let id = requestAnimationFrame(function loop(now) {
      callback(now);
      id = requestAnimationFrame(loop);
    });
    return () => {
      cancelAnimationFrame(id);
    };
  }
}

export class ManualClock implements Clock {
  #now: number;
  readonly #callbacks = new Set<(now: number) => void>();

  constructor(start = 0) {
    this.#now = start;
  }

  now(): number {
    return this.#now;
  }

  onFrame(callback: (now: number) => void): () => void {
    this.#callbacks.add(callback);
    return () => this.#callbacks.delete(callback);
  }

  /** Moves time forward by `ms`, drawing a frame every `frameMs`. */
  advance(ms: number, frameMs = 1000 / 60): void {
    const end = this.#now + ms;
    while (this.#now < end - 1e-9) {
      this.#now = Math.min(end, this.#now + frameMs);
      for (const callback of this.#callbacks) callback(this.#now);
    }
  }
}
