/**
 * The mock's camera: a still photo that drifts slightly, like a phone held in the hand.
 * The real apps show the live camera feed here instead.
 */

import type { Viewport } from "../core/layout.ts";
import type { Thumbnail } from "../core/state.ts";
import { T } from "../tokens/index.ts";
import type { Rect } from "./gl/glass.ts";

export interface Feed {
  readonly id: string;
  readonly url: string;
  readonly image: HTMLImageElement;
}

/** The photo is drawn this much larger than the screen, so the drift never shows an edge. */
const OVERSCAN = 1.08;
/** Hand tremor: amplitudes in px and a few slow, incommensurate frequencies in rad/s. */
const DRIFT = { x: 10, y: 8 } as const;

export async function loadFeeds(
  urls: Readonly<Record<string, string>>,
): Promise<Map<string, Feed>> {
  const entries = await Promise.all(
    Object.entries(urls).map(async ([id, url]) => {
      const image = new Image();
      image.decoding = "async";
      image.src = url;
      await image.decode();
      return [id, { id, url, image }] as const;
    }),
  );
  return new Map(entries);
}

/**
 * Where the photo lies on screen at time `now` (ms): covering it, plus the hand's drift. The photo
 * is what the widest camera sees; a narrower one sees its centre, `zoom` times larger. With
 * `whole` (while calibrating) the whole photo, as large as fits, whatever the zoom.
 */
export function feedRect(
  feed: Feed,
  v: Viewport,
  now: number,
  still: boolean,
  zoom = 1,
  whole = false,
): Rect {
  const { naturalWidth: iw, naturalHeight: ih } = feed.image;
  const scale = whole
    ? Math.min(v.width / iw, v.height / ih)
    : Math.max(v.width / iw, v.height / ih) * OVERSCAN * zoom;
  const width = iw * scale;
  const height = ih * scale;
  const t = now / 1000;
  const dx = still ? 0 : Math.sin(t * 0.5) * 0.6 + Math.sin(t * 1.6 + 1) * 0.2;
  const dy = still ? 0 : Math.sin(t * 0.37 + 2) * 0.5 + Math.sin(t * 1.25) * 0.18;
  return {
    x: (v.width - width) / 2 + dx * DRIFT.x,
    y: (v.height - height) / 2 + dy * DRIFT.y,
    width,
    height,
  };
}

/** A recording's thumbnail: a square crop of its frame, in grayscale like the recording. */
export function thumbnailElement(feed: Feed | undefined, t: Thumbnail): HTMLElement {
  const el = document.createElement("span");
  el.className = "thumbnail";
  el.setAttribute("aria-hidden", "true");
  if (!feed) return el;
  const size = T.size.thumbnail;
  const { naturalWidth: iw, naturalHeight: ih } = feed.image;
  // zoom 1 covers the square with the whole image; more zooms in around (x, y).
  const scale = Math.max(size / iw, size / ih) * t.zoom;
  const w = iw * scale;
  const h = ih * scale;
  const clamp = (v: number, lo: number) => Math.min(0, Math.max(lo, v));
  const x = clamp(size / 2 - t.x * w, size - w);
  const y = clamp(size / 2 - t.y * h, size - h);
  el.style.backgroundImage = `url("${feed.url}")`;
  el.style.backgroundSize = `${w}px ${h}px`;
  el.style.backgroundPosition = `${x}px ${y}px`;
  return el;
}
