/**
 * The three menu pages, built from the state. They sit on the frosted feed in large type,
 * without boxes; only pinned problems are solid cards.
 */

import { issues, rows, SETTINGS, TEXT, type Issue, type Row } from "../../core/content.ts";
import type { AppState, PageId, Settings, Thumbnail } from "../../core/state.ts";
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
  const body =
    id === "status" ? status(s) : id === "settings" ? settings(s.settings) : view?.element;
  return { element: h("div", { class: "page-content" }, title, body), recordings: view };
}

function status(s: AppState): HTMLElement {
  const pinned = issues(s);
  return h(
    "div",
    {},
    pinned.length ? h("div", { class: "pins" }, ...pinned.map(pin)) : null,
    h("div", { class: "rows" }, ...rows(s).map(row)),
  );
}

export function badge(level: "warning" | "error"): HTMLElement {
  return h(
    "span",
    { class: `badge badge-${level}` },
    icon("alert", T.size.icon.badge, T.size.icon.badgeStroke),
  );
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
          "data-action": `fix:${i.id}`,
          "data-key": `fix-${i.id}`,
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

function settings(on: Settings): HTMLElement {
  const toggle = (key: keyof Settings) =>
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
          "aria-checked": String(on[key]),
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
    {},
    h("div", { class: "rows" }, toggle("imu"), toggle("gps")),
    h("p", { class: "footnote" }, TEXT.settingsFootnote),
  );
}
