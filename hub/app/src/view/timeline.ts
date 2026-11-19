// The timeline: the backend's status over the run as a coloured band, the
// number of tracked features above it, and the playhead. Click or drag to
// seek.

import type { Run } from "../data/run";
import { statusColor } from "./palette";

export class Timeline {
  readonly el = document.createElement("div");
  onSeek?: (t: number) => void;

  private canvas = document.createElement("canvas");
  private g = this.canvas.getContext("2d")!;
  private t = 0;
  private hoverT?: number;
  private maxFeatures: number;

  constructor(private run: Run) {
    this.el.className = "timeline-track";
    this.el.appendChild(this.canvas);
    this.maxFeatures = Math.max(1, ...run.frames.map((_, i) => run.featureCount(i)));
    new ResizeObserver(() => this.draw()).observe(this.el);

    let dragging = false;
    const seek = (e: PointerEvent) => this.onSeek?.(this.timeAt(e));
    this.canvas.addEventListener("pointerdown", (e) => {
      dragging = true;
      this.canvas.setPointerCapture(e.pointerId);
      seek(e);
    });
    this.canvas.addEventListener("pointermove", (e) => {
      this.hoverT = this.timeAt(e);
      if (dragging) seek(e);
      this.draw();
    });
    this.canvas.addEventListener("pointerup", () => (dragging = false));
    this.canvas.addEventListener("pointerleave", () => {
      this.hoverT = undefined;
      this.draw();
    });
  }

  private timeAt(e: PointerEvent): number {
    const b = this.canvas.getBoundingClientRect();
    return Math.min(1, Math.max(0, (e.clientX - b.left) / b.width)) * this.run.duration;
  }

  setTime(t: number): void {
    if (t === this.t) return;
    this.t = t;
    this.draw();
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
    const run = this.run;
    const x = (t: number) => (t / run.duration) * w;
    const band = 6;
    const chartH = h - band - 4;

    // Feature count.
    g.beginPath();
    g.moveTo(0, chartH);
    run.frames.forEach((f, i) => g.lineTo(x(f.t), chartH - (run.featureCount(i) / this.maxFeatures) * (chartH - 2)));
    g.lineTo(w, chartH);
    g.closePath();
    g.fillStyle = "rgba(100, 210, 255, 0.16)";
    g.fill();
    g.strokeStyle = "rgba(100, 210, 255, 0.5)";
    g.lineWidth = 1;
    g.stroke();

    // Status band.
    const fs = run.frames;
    let start = 0;
    for (let i = 1; i <= fs.length; i++) {
      if (i === fs.length || run.frameStatus[i] !== run.frameStatus[start]) {
        const t1 = i === fs.length ? run.duration : fs[i].t;
        g.fillStyle = statusColor[run.frameStatus[start]];
        g.fillRect(x(fs[start].t), h - band, Math.max(1, x(t1) - x(fs[start].t)), band);
        start = i;
      }
    }

    // Played part, dimmed after the playhead.
    g.fillStyle = "rgba(11, 11, 13, 0.45)";
    g.fillRect(x(this.t), 0, w - x(this.t), h);

    if (this.hoverT !== undefined) {
      g.fillStyle = "rgba(255,255,255,0.35)";
      g.fillRect(x(this.hoverT) - 0.5, 0, 1, h);
    }
    g.fillStyle = "#fff";
    g.fillRect(x(this.t) - 1, 0, 2, h);
    g.beginPath();
    g.arc(x(this.t), 4, 4, 0, Math.PI * 2);
    g.fill();
  }
}
