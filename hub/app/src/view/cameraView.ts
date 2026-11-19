// The camera image with the backend's tracked features and their recent
// tracks. Pixel (0, 0) is the centre of the top-left pixel, as in the
// dataset format. Hovering a feature reports its id, so the 3D view can
// show the same landmark.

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
  // Where the image is drawn, in CSS pixels.
  private rect = { x: 0, y: 0, scale: 1 };

  constructor(private run: Run) {
    this.el.className = "camera";
    this.el.appendChild(this.canvas);
    new ResizeObserver(() => this.draw()).observe(this.el);
    this.canvas.addEventListener("pointermove", (e) => this.hover(e));
    this.canvas.addEventListener("pointerleave", () => this.setHover(undefined));
  }

  setFrame(frame: number, image?: ImageBitmap): void {
    if (frame === this.frame && image === this.image) return;
    this.frame = frame;
    if (image) this.image = image;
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
    const { x, y, scale } = this.rect;
    return [x + (u + 0.5) * scale, y + (v + 0.5) * scale];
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

    const cam = this.run.info?.cam;
    const iw = this.image?.width ?? cam?.width ?? 4;
    const ih = this.image?.height ?? cam?.height ?? 3;
    const scale = Math.min(w / iw, h / ih);
    this.rect = { x: (w - iw * scale) / 2, y: (h - ih * scale) / 2, scale };
    if (this.image) g.drawImage(this.image, this.rect.x, this.rect.y, iw * scale, ih * scale);
    if (this.frame < 0) return;

    const run = this.run;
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
