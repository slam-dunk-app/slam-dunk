// Decodes camera frames (JPEG) on demand and keeps the recent ones.

import type { Recording } from "../data/recording";

const KEEP = 90;

export class Images {
  private cache = new Map<number, Promise<ImageBitmap>>();

  constructor(private recording: Recording) {}

  get(frame: number): Promise<ImageBitmap> {
    let p = this.cache.get(frame);
    if (p) {
      // Refresh its place in the LRU order.
      this.cache.delete(frame);
      this.cache.set(frame, p);
      return p;
    }
    const jpeg = this.recording.frames[frame].jpeg;
    p = createImageBitmap(new Blob([jpeg as BlobPart], { type: "image/jpeg" }));
    this.cache.set(frame, p);
    while (this.cache.size > KEEP) {
      const oldest = this.cache.keys().next().value!;
      this.cache.get(oldest)!.then((b) => b.close());
      this.cache.delete(oldest);
    }
    return p;
  }

  /** Starts decoding the next few of the shown frames so playback doesn't stall. */
  prefetch(shown: Int32Array, frame: number, ahead = 6): void {
    const t = this.recording.frames[frame].t;
    for (let n = 1; n <= ahead; n++) {
      const i = this.recording.stepFrom(shown, t, n);
      if (i === frame) break; // the end
      if (!this.cache.has(i)) this.get(i);
    }
  }
}
