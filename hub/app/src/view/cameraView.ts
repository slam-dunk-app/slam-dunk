// The camera image with the focused run's tracked features and their recent
// tracks; just the image if no run is in focus. Pixel (0, 0) is the centre of the top-left pixel, as in the
// dataset format. Hovering a feature reports its id, so the 3D view can
// show the same landmark.
//
// The image can be shown turned by quarter turns (upright, as the phone was
// held); the features turn with it.

import type { Recording } from "../data/recording";
import type { Run } from "../data/run";
import { palette } from "./palette";

const TAIL_FRAMES = 12;
const HOVER_PX = 14;

export class CameraView {
  readonly el = document.createElement("div");
  showTracks = true;
  onHover?: (id: number | undefined) => void;

  private canvas = document.createElement("canvas");
  private g = this.canvas.getContext("2d")!;
  private image?: ImageBitmap;
  private frame = -1;
  private hoverId?: number;
  /** Quarter turns clockwise. */
  private turns = 0;
  /** Image pixel (centre-based coordinates + 0.5) to CSS pixels: a 2D affine [a, b, c, d, e, f]. */
  private m = [1, 0, 0, 1, 0, 0];

  private run?: Run;

  constructor(private recording: Recording) {
    this.el.className = "camera";
    this.el.appendChild(this.canvas);
    new ResizeObserver(() => this.draw()).observe(this.el);
    this.canvas.addEventListener("pointermove", (e) => this.hover(e));
    this.canvas.addEventListener("pointerleave", () => this.setHover(undefined));
  }

  /** The run whose features are drawn, if any. */
  setRun(run: Run | undefined): void {
    this.run = run;
    this.setHover(undefined);
    this.draw();
  }

  setFrame(frame: number, image?: ImageBitmap): void {
    if (frame === this.frame && image === this.image) return;
    this.frame = frame;
    if (image) this.image = image;
    this.draw();
  }

  /** Show the image turned by this many quarter turns clockwise. */
  setTurns(turns: number): void {
    this.turns = ((turns % 4) + 4) % 4;
    this.draw();
  }

  setShowTracks(on: boolean): void {
    this.showTracks = on;
    this.draw();
  }

  private setHover(id: number | undefined): void {
    if (id === this.hoverId) return;
    this.hoverId = id;
    this.onHover?.(id);
    this.draw();
  }

  private hover(e: PointerEvent): void {
    if (!this.run || this.frame < 0) return this.setHover(undefined);
    const fi = this.run.frameFeatures[this.frame];
    if (fi < 0) return this.setHover(undefined);
    const b = this.canvas.getBoundingClientRect();
    const mx = e.clientX - b.left;
    const my = e.clientY - b.top;
    const f = this.run.features[fi];
    let best: number | undefined;
    let bestD = HOVER_PX;
    for (let k = 0; k < f.ids.length; k++) {
      const [x, y] = this.toScreen(f.u[k], f.v[k]);
      const d = Math.hypot(x - mx, y - my);
      if (d < bestD) {
        bestD = d;
        best = f.ids[k];
      }
    }
    this.setHover(best);
  }

  private toScreen(u: number, v: number): [number, number] {
    const [a, b, c, d, e, f] = this.m;
    const x = u + 0.5;
    const y = v + 0.5;
    return [a * x + c * y + e, b * x + d * y + f];
  }

  private draw(): void {
    const w = this.el.clientWidth;
    const h = this.el.clientHeight;
    if (!w || !h) return;
    const dpr = devicePixelRatio;
    if (this.canvas.width !== Math.round(w * dpr) || this.canvas.height !== Math.round(h * dpr)) {
      this.canvas.width = Math.round(w * dpr);
      this.canvas.height = Math.round(h * dpr);
      this.canvas.style.width = `${w}px`;
      this.canvas.style.height = `${h}px`;
    }
    const g = this.g;
    g.setTransform(dpr, 0, 0, dpr, 0, 0);
    g.clearRect(0, 0, w, h);

    const cam = this.recording.info?.cam;
    const iw = this.image?.width ?? cam?.width ?? 4;
    const ih = this.image?.height ?? cam?.height ?? 3;
    // The image as shown: turned, then fitted into the view and centred.
    const odd = this.turns % 2 === 1;
    const [sw, sh] = odd ? [ih, iw] : [iw, ih];
    const s = Math.min(w / sw, h / sh);
    const x0 = (w - sw * s) / 2;
    const y0 = (h - sh * s) / 2;
    // Clockwise: (x, y) -> (ih - y, x), (iw - x, ih - y), (y, iw - x) for 1, 2, 3 turns.
    this.m = [
      [s, 0, 0, s, x0, y0],
      [0, s, -s, 0, x0 + s * ih, y0],
      [-s, 0, 0, -s, x0 + s * iw, y0 + s * ih],
      [0, -s, s, 0, x0, y0 + s * iw],
    ][this.turns];
    if (this.image) {
      const [a, b, c, d, e, f] = this.m;
      g.setTransform(dpr * a, dpr * b, dpr * c, dpr * d, dpr * e, dpr * f);
      g.drawImage(this.image, 0, 0, iw, ih);
      g.setTransform(dpr, 0, 0, dpr, 0, 0);
    }
    const run = this.run;
    if (this.frame < 0 || !run) return;

    const fi = run.frameFeatures[this.frame];
    if (fi < 0) return;
    const f = run.features[fi];

    // Tracks: where each feature was in the previous frames, fading out.
    if (this.showTracks) {
      g.lineWidth = 1.5;
      g.strokeStyle = palette.tracked;
      for (let k = 0; k < f.ids.length; k++) {
        const id = f.ids[k];
        let [px, py] = this.toScreen(f.u[k], f.v[k]);
        for (let j = 1; j <= TAIL_FRAMES && fi - j >= 0; j++) {
          const uv = run.featureUV(fi - j, id);
          if (!uv) break;
          const [x, y] = this.toScreen(uv[0], uv[1]);
          g.globalAlpha = 0.9 * (1 - j / (TAIL_FRAMES + 1));
          g.beginPath();
          g.moveTo(px, py);
          g.lineTo(x, y);
          g.stroke();
          px = x;
          py = y;
        }
      }
      g.globalAlpha = 1;
    }

    // Features. New ones (tracked for less than 3 frames) are hollow.
    for (let k = 0; k < f.ids.length; k++) {
      const [x, y] = this.toScreen(f.u[k], f.v[k]);
      const isNew = !(fi >= 2 && run.featureUV(fi - 2, f.ids[k]));
      const hovered = f.ids[k] === this.hoverId;
      g.beginPath();
      g.arc(x, y, hovered ? 6 : 3.2, 0, Math.PI * 2);
      if (hovered) {
        g.fillStyle = palette.highlight;
        g.fill();
      } else if (isNew) {
        g.lineWidth = 1.5;
        g.strokeStyle = palette.tracked;
        g.stroke();
      } else {
        g.fillStyle = palette.tracked;
        g.fill();
      }
    }
  }
}
