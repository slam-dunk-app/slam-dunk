/**
 * The three menu pages, built from the state. They sit on the frosted feed in large type,
 * without boxes; only pinned problems are solid cards.
 */

import {
  capabilities,
  frameRateLabel,
  frameRateNote,
  issues,
  perMinute,
  rows,
  SETTINGS,
  TEXT,
  type Capability,
  type Has,
  type IconName,
  type Issue,
  type Row,
} from "../../core/content.ts";
import { FRAME_RATES, unavailableChoice } from "../../core/frame-rate.ts";
import {
  frameRate,
  toggleOn,
  type AppState,
  type PageId,
  type Thumbnail,
  type Toggle,
} from "../../core/state.ts";
import { T } from "../../tokens/index.ts";
import { h, icon } from "./dom.ts";
import { RecordingsView } from "./recordings.ts";

export interface PageContext {
  /** Wall-clock now, for "Today" and "Yesterday". */
  readonly wall: () => number;
  readonly thumbnail: (t: Thumbnail) => HTMLElement;
  /** Runs a data-action, for what isn't a click (a swipe). */
  readonly act?: (action: string) => void;
}

export const PAGE_TITLE_ID = "page-title";

/**
 * A page's content. The recordings page keeps its rows to animate them, so it comes as a
 * [RecordingsView] to update; the others are built anew from each state.
 */
export function pageContent(
  s: AppState,
  id: PageId,
  ctx: PageContext,
): { element: HTMLElement; recordings: RecordingsView | null } {
  const title = h(
    "h2",
    { id: PAGE_TITLE_ID, class: "page-title", tabindex: -1 },
    TEXT.pageTitle[id],
  );
  const view =
    id === "recordings"
      ? new RecordingsView(s, s.page?.since ?? 0, ctx, ctx.act ?? (() => undefined))
      : null;
  const body = id === "status" ? status(s) : id === "settings" ? settings(s) : view?.element;
  return { element: h("div", { class: "page-content" }, title, body), recordings: view };
}

function status(s: AppState): HTMLElement {
  const pinned = issues(s);
  const lines = capabilities(s);
  return h(
    "div",
    {},
    pinned.length ? h("div", { class: "pins" }, ...pinned.map(pin)) : null,
    h(
      "div",
      { class: "rows" },
      ...rows(s).map((r) => {
        const caps = lines[r.id];
        return caps.length
          ? h(
              "div",
              { class: "row-group" },
              row(r),
              h("div", { class: "capabilities" }, ...caps.map(capability)),
            )
          : row(r);
      }),
    ),
  );
}

const SYMBOL: Record<Has, IconName> = { yes: "check", no: "close", unknown: "help" };

/** A capability line: check, cross or question mark, its name, and its value on the right. */
function capability(c: Capability): HTMLElement {
  return h(
    "div",
    { class: `capability capability-${c.has}`, "data-key": `capability-${c.id}` },
    h(
      "span",
      { class: "capability-symbol" },
      icon(SYMBOL[c.has], T.size.icon.capability, T.size.icon.capabilityStroke),
    ),
    h("span", { class: "capability-name" }, c.name),
    h("span", { class: "capability-value" }, c.value),
  );
}

export function badge(level: "warning" | "error"): HTMLElement {
  return h(
    "span",
    { class: `badge badge-${level}` },
    icon("alert", T.size.icon.badge, T.size.icon.badgeStroke),
  );
}

/** The fix a pinned problem's button runs. */
function fixAction(i: Issue): string {
  if (i.opens) return `open:${i.opens}`;
  return `fix:${i.id}`;
}

function pin(i: Issue): HTMLElement {
  return h(
    "div",
    { class: "pin", "data-key": `pin-${i.id}` },
    badge(i.level),
    h("span", { class: "pin-text" }, h("b", {}, i.title), h("small", {}, i.detail)),
    i.action &&
      i.id !== "storage" &&
      h(
        "button",
        {
          type: "button",
          class: "action",
          "data-action": fixAction(i),
          "data-key": fixAction(i).replace(":", "-"),
        },
        i.action,
      ),
  );
}

function row(r: Row): HTMLElement {
  return h(
    "div",
    { class: `row${r.state === "off" ? " row-off" : ""}`, "data-key": `row-${r.id}` },
    h("span", { class: "row-icon" }, icon(r.icon, T.size.icon.drop, T.size.icon.dropStroke)),
    h("span", { class: "row-text" }, h("b", {}, r.name), h("small", {}, r.detail)),
    mark(r),
  );
}

function mark(r: Row): HTMLElement {
  if (r.state === "healthy") {
    return h(
      "span",
      { class: "mark" },
      icon("check", T.size.icon.check, T.size.icon.checkStroke),
      r.word,
    );
  }
  if (r.state === "warning" || r.state === "error") {
    return h("span", { class: `mark mark-${r.state}` }, h("i", { "aria-hidden": "true" }), r.word);
  }
  return h("span", { class: "mark" }, r.word);
}

function settings(s: AppState): HTMLElement {
  const toggle = (key: Toggle) =>
    h(
      "div",
      { class: "row" },
      h(
        "span",
        { class: "row-text", id: `setting-${key}` },
        h("b", {}, SETTINGS[key].name),
        h("small", {}, SETTINGS[key].detail),
      ),
      h(
        "button",
        {
          type: "button",
          class: "switch",
          role: "switch",
          "aria-checked": String(toggleOn(s.settings, key)),
          "aria-labelledby": `setting-${key}`,
          "data-action": `toggle:${key}`,
          "data-key": `toggle-${key}`,
          "data-switch": key,
        },
        h("i", { class: "switch-knob" }),
      ),
    );
  return h(
    "div",
    { class: "rows" },
    toggle("imu"),
    toggle("gps"),
    h("div", { class: "setting-group" }, toggle("autoFrameRate"), ...frameRates(s)),
  );
}

/**
 * The frame rate control below the Automatic switch, and the lines under it. The thumb sits on the
 * rate in use; screen.ts slides it there.
 */
function frameRates(s: AppState): (HTMLElement | null)[] {
  const auto = s.settings.frameRate === "auto";
  const available = s.measurements.camera.frameRates;
  const used = frameRate(s);
  const chosen = unavailableChoice(s.settings.frameRate, available);
  const note = frameRateNote(s);
  const group = h(
    "div",
    {
      class: "frame-rates",
      role: "radiogroup",
      "aria-label": TEXT.frameRateGroup,
      "aria-disabled": String(auto),
      "data-segmented": "frameRate",
    },
    h("i", { class: "frame-rates-thumb", "aria-hidden": "true" }),
    ...FRAME_RATES.map((rate) => {
      const can = available.includes(rate);
      const classes = [
        "frame-rate",
        can ? "" : "frame-rate-unavailable",
        rate === used ? "frame-rate-in-use" : "",
        rate === chosen ? "frame-rate-chosen" : "",
      ];
      return h(
        "button",
        {
          type: "button",
          class: classes.filter(Boolean).join(" "),
          role: "radio",
          "aria-checked": String(rate === used),
          "aria-label": frameRateLabel(rate, rate === chosen),
          disabled: auto || !can,
          "data-action": `fps:${rate}`,
          "data-key": `fps-${rate}`,
        },
        String(rate),
      );
    }),
  );
  return [
    group,
    note ? h("p", { class: "frame-rate-note" }, note) : null,
    h("p", { class: "frame-rate-size" }, perMinute(s.measurements)),
  ];
}
