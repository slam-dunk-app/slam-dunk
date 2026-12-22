// The timeline: each shown run's status over the recording as a coloured band,
// one row per run, marked on the left with its backend's colour (as in the
// legend, in the same order), the number of features the focused run tracked above
// them, and the playhead. Click or drag to seek. It grows with the rows.

import type { Recording } from "../data/recording";
import type { Run } from "../data/run";
import { statusColor } from "./palette";

export interface Lane {
  run: Run;
  name: string;
  color: string;
  focus: boolean;
}

/** Each row: its band, with its backend's colour beside it. */
const ROW = 11;
const BAND = 6;
const CHART = 22;
const MARK = 12;
const MARK_GAP = 6;
/** Room at both ends of the time axis, so the playhead's knob is whole at the start and the end. */
const PAD = 5;

export class Timeline {
  readonly el = document.createElement("div");
  onSeek?: (t: number) => void;

  private canvas = document.createElement("canvas");
  private g = this.canvas.getContext("2d")!;
  private t = 0;
  private hoverT?: number;
  private lanes: Lane[] = [];
  private maxFeatures = 1;
  /** Width of the colour marks on the left; the time axis starts after it. */
  private labelW = 0;

  constructor(private recording: Recording) {
    this.el.className = "timeline-track";
    this.el.appendChild(this.canvas);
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
      // Over a row: its backend's name.
      const b = this.canvas.getBoundingClientRect();
      const k = Math.floor((e.clientY - b.top - (b.height - this.lanes.length * ROW)) / ROW);
      this.canvas.title = this.lanes[k]?.name ?? "";
      if (dragging) seek(e);
      this.draw();
    });
    this.canvas.addEventListener("pointerup", () => (dragging = false));
    this.canvas.addEventListener("pointerleave", () => {
      this.hoverT = undefined;
      this.draw();
    });
  }

  /** The runs to show, top to bottom, in the legend's order. */
  setLanes(lanes: Lane[]): void {
    this.lanes = lanes;
    const focus = this.lanes.find((l) => l.focus)?.run;
    this.maxFeatures = focus ? Math.max(1, ...Array.from(focus.shown, (i) => focus.featureCount(i))) : 1;
    this.labelW = lanes.length ? MARK + MARK_GAP : 0;
    // The parent's height: the chart above the rows, a row each.
    this.el.parentElement?.style.setProperty("height", `${Math.max(40, CHART + lanes.length * ROW + 2)}px`);
    this.draw();
  }

  /**
   * Without a result there's nothing to draw along the recording, so the timeline is a plain
   * track from its start to its end, filled up to the playhead, with a tick every few seconds.
   */
  private drawRail(g: CanvasRenderingContext2D, w: number, h: number, duration: number): void {
    const mid = Math.round(h / 2) + 2;
    const a = PAD;
    const b = w - PAD;
    const x = (t: number) => a + (t / duration) * (b - a);
    g.fillStyle = "rgba(255, 255, 255, 0.14)";
    g.beginPath();
    g.roundRect(a - 3, mid - 3, b - a + 6, 6, 3);
    g.fill();
    if (this.t > 0) {
      g.fillStyle = "rgba(255, 255, 255, 0.6)";
      g.beginPath();
      g.roundRect(a - 3, mid - 3, x(this.t) - a + 3, 6, 3);
      g.fill();
    }
    // About ten ticks at most, on round times.
    const step = [1, 2, 5, 10, 15, 30, 60, 120, 300, 600].find((s) => duration / s <= 10) ?? 1200;
    g.fillStyle = "rgba(255, 255, 255, 0.28)";
    for (let t = step; t < duration - step / 4; t += step) g.fillRect(Math.round(x(t)) - 0.5, mid + 7, 1, 5);
  }

  private timeAt(e: PointerEvent): number {
    const b = this.canvas.getBoundingClientRect();
    const x = e.clientX - b.left - this.labelW - PAD;
    return Math.min(1, Math.max(0, x / Math.max(1, b.width - this.labelW - 2 * PAD))) * this.recording.duration;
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
    const duration = this.recording.duration || 1;
    const x0 = this.labelW + PAD;
    const x = (t: number) => x0 + (t / duration) * (w - PAD - x0);
    const frames = this.recording.frames;

    // A row per run, from the top of the rows down, marked on the left with its colour: a short
    // line, as in the legend.
    const rowsTop = h - this.lanes.length * ROW;
    this.lanes.forEach((lane, k) => {
      const mid = rowsTop + k * ROW + ROW / 2;
      const top = mid - BAND / 2;
      g.fillStyle = lane.color;
      g.beginPath();
      g.roundRect(0, mid - 1.5, MARK, 3, 1.5);
      g.fill();
      const { run } = lane;
      const sh = run.shown;
      let start = 0;
      for (let k2 = 1; k2 <= sh.length; k2++) {
        if (k2 === sh.length || run.frameStatus[sh[k2]] !== run.frameStatus[sh[start]]) {
          const t0 = frames[sh[start]].t;
          const t1 = k2 === sh.length ? duration : frames[sh[k2]].t;
          g.fillStyle = statusColor[run.frameStatus[sh[start]]];
          g.fillRect(x(t0), top, Math.max(1, x(t1) - x(t0)), BAND);
          start = k2;
        }
      }
    });

    // The focused run's feature count, above the rows.
    const focus = this.lanes.find((l) => l.focus)?.run;
    const chartH = rowsTop - 2;
    if (focus && chartH > 4) {
      g.beginPath();
      g.moveTo(x0, chartH);
      for (const i of focus.shown) g.lineTo(x(frames[i].t), chartH - (focus.featureCount(i) / this.maxFeatures) * (chartH - 2));
      g.lineTo(x(duration), chartH);
      g.closePath();
      g.fillStyle = "rgba(100, 210, 255, 0.16)";
      g.fill();
      g.strokeStyle = "rgba(100, 210, 255, 0.5)";
      g.lineWidth = 1;
      g.stroke();
    }

    if (this.lanes.length) {
      // Played part, dimmed after the playhead.
      g.fillStyle = "rgba(11, 11, 13, 0.45)";
      g.fillRect(x(this.t), 0, w - x(this.t), h);
    } else {
      this.drawRail(g, w, h, duration);
    }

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
