/**
 * Where each drop wants to be. The springs in stage.ts carry the drops there.
 *
 * Positions follow from the screen size, the safe area and the tokens alone, so the same rules
 * hold on every phone. behaviour.md, "Main screen: layout", describes them in words.
 */

import { parentPage, pageDrop, pageOpen, type AppState, type DropId } from "./state.ts";

export interface Insets {
  readonly top: number;
  readonly right: number;
  readonly bottom: number;
  readonly left: number;
}

export interface Viewport {
  readonly width: number;
  readonly height: number;
  /** The area free of notches, rounded corners and system bars. */
  readonly safe: Insets;
}

/** A drop: centre, width and height, in px. */
export interface Box {
  readonly x: number;
  readonly y: number;
  readonly w: number;
  readonly h: number;
}

export interface LayoutTokens {
  readonly drop: {
    readonly status: number;
    readonly side: number;
    readonly shutter: number;
    readonly close: number;
    readonly merged: number;
    readonly hidden: number;
  };
  readonly recordingPill: { readonly width: number; readonly height: number };
  readonly edge: {
    readonly top: number;
    readonly side: number;
    readonly bottom: number;
    readonly bottomSide: number;
  };
}

export const DROPS: readonly DropId[] = ["status", "recordings", "shutter", "settings"];

const round = (d: number) => ({ w: d, h: d });

/** The drops at rest, with no page open and no recording. */
export function restingLayout(v: Viewport, t: LayoutTokens): Record<DropId, Box> {
  const left = v.safe.left;
  const right = v.width - v.safe.right;
  const top = v.safe.top + t.edge.top;
  const bottomY = v.height - v.safe.bottom - t.edge.bottom - t.drop.shutter / 2;
  return {
    status: {
      x: left + t.edge.side + t.drop.status / 2,
      y: top + t.drop.status / 2,
      ...round(t.drop.status),
    },
    recordings: {
      x: left + t.edge.bottomSide + t.drop.side / 2,
      y: bottomY,
      ...round(t.drop.side),
    },
    shutter: { x: (left + right) / 2, y: bottomY, ...round(t.drop.shutter) },
    settings: {
      x: right - t.edge.bottomSide - t.drop.side / 2,
      y: bottomY,
      ...round(t.drop.side),
    },
  };
}

/** Where the drop that opened a page goes to become its close button: top right. */
export function closePosition(v: Viewport, t: LayoutTokens): Box {
  return {
    x: v.width - v.safe.right - t.edge.side - t.drop.close / 2,
    y: v.safe.top + t.edge.top + t.drop.status / 2,
    ...round(t.drop.close),
  };
}

/** Where that drop goes on a submenu to become its back button: top left, over the status drop's place. */
export function backPosition(v: Viewport, t: LayoutTokens): Box {
  return { ...closePosition(v, t), x: restingLayout(v, t).status.x };
}

export function layout(s: AppState, v: Viewport, t: LayoutTokens): Record<DropId, Box> {
  const rest = restingLayout(v, t);
  const hide = (b: Box): Box => ({ ...b, ...round(t.drop.hidden) });

  if (s.recording || s.calibrating) {
    // The record button stretches into a pill and swallows the other drops.
    const merged = (b: Box): Box => ({ ...b, x: rest.shutter.x, ...round(t.drop.merged) });
    return {
      status: hide(rest.status),
      recordings: merged(rest.recordings),
      shutter: { ...rest.shutter, w: t.recordingPill.width, h: t.recordingPill.height },
      settings: merged(rest.settings),
    };
  }

  if (s.page && pageOpen(s)) {
    // Every drop melts away except the one that opened the page, which becomes its close button,
    // or on a submenu its back button.
    const origin = pageDrop(s.page.id);
    const top = parentPage(s.page.id) ? backPosition(v, t) : closePosition(v, t);
    return {
      status: origin === "status" ? top : hide(rest.status),
      recordings: origin === "recordings" ? top : hide(rest.recordings),
      shutter: hide(rest.shutter),
      settings: origin === "settings" ? top : hide(rest.settings),
    };
  }

  return rest;
}
