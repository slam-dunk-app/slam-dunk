/**
 * Draws a feed that is white at the top and black at the bottom, then reads back the sharp
 * feed, the frosted glass and the blurred backdrop. All three must keep white on top.
 * Loaded by tools/smoke.ts from the dev server; not part of the mock.
 */

import { GlassRenderer } from "../../src/render/gl/glass.ts";

const W = 200;
const H = 400;

const feed = document.createElement("canvas");
feed.width = W;
feed.height = H;
const ctx = feed.getContext("2d");
if (!ctx) throw new Error("No 2D canvas");
ctx.fillStyle = "#000";
ctx.fillRect(0, 0, W, H);
ctx.fillStyle = "#fff";
ctx.fillRect(0, 0, W, H / 2);

const canvas = document.getElementById("c") as HTMLCanvasElement;
const glass = GlassRenderer.create(canvas);
if (!glass) throw new Error("No WebGL 2");
glass.resize(W, H, 1);

// The renderer's own context: asking again returns the same one.
const context = canvas.getContext("webgl2");
if (!context) throw new Error("No WebGL 2");
const gl: WebGL2RenderingContext = context;

/** Brightness at (x, y) in top-down px, 0–255. */
function brightness(x: number, y: number): number {
  const out = new Uint8Array(4);
  gl.readPixels(x, H - 1 - y, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, out);
  return out[0] ?? 0;
}

const draw = (drops: { x: number; y: number; w: number; h: number }[], blur: number) => {
  glass.draw({
    feed,
    feedChanged: true,
    feedRect: { x: 0, y: 0, width: W, height: H },
    drops,
    backdrop: { blur, dim: 0 },
  });
};

const results: Record<string, [number, number]> = {};
draw([], 0);
results.sharp = [brightness(100, 40), brightness(100, 360)];
draw([], 1);
results.backdrop = [brightness(100, 40), brightness(100, 360)];
// A big drop over everything: deep inside, the glass shows the frosted feed.
draw([{ x: 100, y: 200, w: 400, h: 800 }], 0);
results.glass = [brightness(100, 40), brightness(100, 360)];

(window as unknown as { glassCheck: typeof results }).glassCheck = results;
document.documentElement.dataset.done = "";
