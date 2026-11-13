/**
 * The three menu pages, built from the state. They sit on the frosted feed in large type,
 * without boxes; only pinned problems are solid cards.
 */

import {
  formatDuration,
  formatWhen,
  issues,
  recordingsSummary,
  rows,
  SETTINGS,
  TEXT,
  type Issue,
  type Row,
} from "../../core/content.ts";
import type { AppState, PageId, Recording, Settings, Thumbnail } from "../../core/state.ts";
import { formatSize } from "../../core/content.ts";
import { T } from "../../tokens/index.ts";
import { h, icon } from "./dom.ts";

export interface PageContext {
  /** Wall-clock now, for "Today" and "Yesterday". */
  readonly wall: () => number;
  readonly thumbnail: (t: Thumbnail) => HTMLElement;
}

export const PAGE_TITLE_ID = "page-title";

export function pageContent(s: AppState, id: PageId, ctx: PageContext): HTMLElement {
  const title = h(
    "h2",
    { id: PAGE_TITLE_ID, class: "page-title", tabindex: -1 },
    TEXT.pageTitle[id],
  );
  const body =
    id === "status" ? status(s) : id === "settings" ? settings(s.settings) : recordings(s, ctx);
  return h("div", { class: "page-content" }, title, body);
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

function recordings(s: AppState, ctx: PageContext): HTMLElement {
  const list = s.recordings;
  const selected = s.page?.selected ?? null;
  const header = h(
    "div",
    { class: "list-header" },
    h("small", {}, recordingsSummary(list)),
    h(
      "button",
      { type: "button", class: "link", "data-action": "folder", "data-key": "folder" },
      icon("folder", T.size.icon.link, T.size.icon.dropStroke),
      TEXT.showFolder,
    ),
  );
  if (!list.length) return h("div", {}, header, h("p", { class: "empty" }, TEXT.noRecordings));
  return h(
    "div",
    {},
    header,
    h("div", { class: "rows" }, ...list.map((r) => recording(r, r.id === selected, ctx))),
  );
}

function recording(r: Recording, selected: boolean, ctx: PageContext): HTMLElement {
  return h(
    "div",
    { class: `recording${selected ? " recording-open" : ""}` },
    h(
      "button",
      {
        type: "button",
        class: "recording-button",
        "aria-expanded": String(selected),
        "data-action": `select:${r.id}`,
        "data-key": `select-${r.id}`,
      },
      ctx.thumbnail(r.thumbnail),
      h(
        "span",
        { class: "row-text" },
        h("b", {}, formatWhen(r.startedAt, ctx.wall())),
        h("small", {}, `${formatDuration(r.durationMs)} · ${formatSize(r.sizeBytes)}`),
      ),
    ),
    selected &&
      h(
        "div",
        { class: "recording-actions" },
        h(
          "button",
          {
            type: "button",
            class: "secondary",
            "data-action": `share:${r.id}`,
            "data-key": "share",
          },
          icon("share", T.size.icon.action, T.size.icon.dropStroke),
          TEXT.share,
        ),
        h(
          "button",
          {
            type: "button",
            class: "secondary",
            "data-action": `folder:${r.id}`,
            "data-key": "folder-recording",
          },
          icon("folder", T.size.icon.action, T.size.icon.dropStroke),
          TEXT.folder,
        ),
        h(
          "button",
          {
            type: "button",
            class: "secondary danger",
            "data-action": `delete:${r.id}`,
            "data-key": "delete",
          },
          icon("delete", T.size.icon.action, T.size.icon.dropStroke),
          TEXT.delete,
        ),
      ),
  );
}
