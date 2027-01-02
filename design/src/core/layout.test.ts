import { describe, expect, it } from "vitest";
import { T } from "../tokens/index.ts";
import {
  backPosition,
  closePosition,
  layout,
  restingLayout,
  type LayoutTokens,
  type Viewport,
} from "./layout.ts";
import { state } from "./test-support.ts";

const t: LayoutTokens = {
  drop: T.size.drop,
  recordingPill: T.size.recordingPill,
  edge: T.space.edge,
};
const phone: Viewport = {
  width: 390,
  height: 844,
  safe: { top: 47, right: 0, bottom: 34, left: 0 },
};

describe("layout", () => {
  it("keeps the drops inside the safe area with the edge spacing", () => {
    const rest = restingLayout(phone, t);
    expect(rest.status.y - rest.status.h / 2).toBe(47 + T.space.edge.top);
    expect(rest.status.x - rest.status.w / 2).toBe(T.space.edge.side);
    expect(rest.shutter.y + rest.shutter.h / 2).toBe(844 - 34 - T.space.edge.bottom);
    expect(rest.shutter.x).toBe(195);
    expect(rest.recordings.y).toBe(rest.shutter.y);
    expect(390 - (rest.settings.x + rest.settings.w / 2)).toBe(T.space.edge.bottomSide);
  });

  it("mirrors the close button to the status drop", () => {
    const rest = restingLayout(phone, t);
    const close = closePosition(phone, t);
    expect(close.y).toBe(rest.status.y);
    expect(390 - close.x).toBe(rest.status.x);
  });

  it("sends the drop that opened a page to the close position and hides the rest", () => {
    for (const page of ["status", "recordings", "settings"] as const) {
      const boxes = layout(state({ page }), phone, t);
      expect(boxes[page]).toEqual(closePosition(phone, t));
      for (const [id, box] of Object.entries(boxes)) {
        if (id !== page) expect(box.w).toBe(T.size.drop.hidden);
      }
    }
  });

  it("sends it to the top left on a submenu, as its back button", () => {
    const rest = restingLayout(phone, t);
    for (const page of ["calibration", "newCalibration"] as const) {
      const box = layout(state({ page }), phone, t).settings;
      expect(box).toEqual(backPosition(phone, t));
      expect([box.x, box.y]).toEqual([rest.status.x, rest.status.y]);
    }
  });

  it("merges the side drops into the recording pill", () => {
    const boxes = layout(state({ recordingFor: 3 }), phone, t);
    expect(boxes.shutter).toMatchObject({
      w: T.size.recordingPill.width,
      h: T.size.recordingPill.height,
    });
    expect(boxes.recordings.x).toBe(boxes.shutter.x);
    expect(boxes.settings.x).toBe(boxes.shutter.x);
    expect(boxes.status.w).toBe(T.size.drop.hidden);
  });

  it("follows the safe area in landscape-like insets too", () => {
    const wide = { ...phone, safe: { top: 0, right: 44, bottom: 21, left: 44 } };
    const rest = restingLayout(wide, t);
    expect(rest.status.x - rest.status.w / 2).toBe(44 + T.space.edge.side);
    expect(rest.shutter.x).toBe(195);
  });
});
