/**
 * The menu pages, built from the state. They sit on the frosted feed in large type,
 * without boxes; only pinned problems are solid cards.
 */

import {
  calibrationDetail,
  calibrationSteps,
  calibrationValues,
  issues,
  ownValues,
  ownValuesDetail,
  resultSummary,
  rows,
  SETTINGS,
  TEXT,
  type IconName,
  type Issue,
  type Row,
} from "../../core/content.ts";
import {
  chosenCalibration,
  imuUsable,
  type AppState,
  type PageId,
  type Setting,
  type Thumbnail,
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
  /** The name a new calibration gets unless the user gives another: the phone's model. */
  readonly calibrationName?: string;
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
    id === "status"
      ? status(s)
      : id === "settings"
        ? settings(s, ctx)
        : id === "calibration"
          ? calibration(s, ctx)
          : view?.element;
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

function settings(s: AppState, ctx: PageContext): HTMLElement {
  const on = s.settings;
  const toggle = (key: Setting) =>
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
    ...calibrationChoice(s, ctx),
  );
}

/** Lines of small print: what a calibration found. */
const facts = (lines: readonly string[]) =>
  h("div", { class: "facts" }, ...lines.map((line) => h("small", {}, line)));

/** A glass pill with an icon, as the actions of an open recording. */
const pill = (action: string, name: IconName, label: string, extra = "") =>
  h(
    "button",
    {
      type: "button",
      class: `secondary pressable${extra}`,
      "data-action": action,
      "data-key": action,
    },
    icon(name, T.size.icon.action, T.size.icon.dropStroke),
    label,
  );

const pills = (...children: HTMLElement[]) =>
  h("div", { class: "recording-actions page-actions" }, ...children);

/**
 * On the settings page: which calibration recordings carry, the phone's own values or a saved
 * one, and the ways to more of them.
 */
function calibrationChoice(s: AppState, ctx: PageContext): HTMLElement[] {
  const chosen = chosenCalibration(s)?.id ?? null;
  // A null id stands for the phone's own values.
  const choice = (id: string | null, name: string, detail: string, dimmed = false) =>
    h(
      "div",
      { class: "choice" },
      h(
        "button",
        {
          type: "button",
          class: "choice-button",
          role: "radio",
          "aria-checked": String(chosen === id),
          "data-action": `choose:${id ?? ""}`,
          "data-key": `choose-${id ?? "own"}`,
        },
        h(
          "span",
          { class: `row-text${dimmed ? " dimmed" : ""}` },
          h("b", {}, name),
          h("small", {}, detail),
        ),
        chosen === id &&
          h("span", { class: "mark" }, icon("check", T.size.icon.check, T.size.icon.checkStroke)),
      ),
      id !== null &&
        h(
          "button",
          {
            type: "button",
            class: "choice-trash",
            "aria-label": TEXT.deleteCalibration,
            "data-action": `ask-delete:${id}`,
            "data-key": `ask-delete-${id}`,
          },
          icon("delete", T.size.icon.action, T.size.icon.dropStroke),
        ),
    );
  const own = s.measurements.camera.own;
  return [
    h("h3", { class: "section" }, TEXT.calibration),
    h(
      "div",
      { class: "rows", role: "radiogroup", "aria-label": TEXT.calibration },
      h(
        "div",
        {},
        choice(null, TEXT.ownValues, ownValuesDetail(own), !own.intrinsics),
        // Chosen, they show what the phone reports, and what it doesn't.
        chosen === null && ownValues(own).length > 0 && facts(ownValues(own)),
      ),
      ...s.calibrations.map((c) =>
        h(
          "div",
          {},
          choice(c.id, c.name, calibrationDetail(c, ctx.wall())),
          // The chosen calibration shows what it found.
          c.id === chosen && facts(calibrationValues(c.values, s.measurements.camera.own)),
          s.page?.selected === c.id &&
            h(
              "div",
              {},
              h("p", { class: "question" }, TEXT.deleteCalibrationQuestion),
              pills(
                pill(`delete-calibration:${c.id}`, "delete", TEXT.delete, " danger"),
                pill(`ask-delete:${c.id}`, "close", TEXT.keep),
              ),
            ),
        ),
      ),
    ),
    pills(
      pill("new-calibration", "camera", TEXT.newCalibration),
      pill("import", "folder", TEXT.import),
    ),
  ];
}

/**
 * The calibration page: before, what to do, with the board to print; after, how the calibration
 * came out, to name and save.
 */
function calibration(s: AppState, ctx: PageContext): HTMLElement {
  const result = s.calibrationResult;
  if (!result) {
    return h(
      "div",
      {},
      h(
        "ol",
        { class: "rows steps" },
        ...calibrationSteps().map((step, i) =>
          h(
            "li",
            { class: "step" },
            h("b", { class: "row-icon" }, String(i + 1)),
            h("b", {}, step),
          ),
        ),
      ),
      // The square size matters only to the IMU, and the IMU option needs a usable IMU.
      imuUsable(s) &&
        h(
          "label",
          { class: "name" },
          h("small", {}, TEXT.boardSquare),
          h("input", {
            type: "number",
            min: "0.1",
            step: "any",
            required: true,
            inputmode: "decimal",
            value: String(s.settings.boardSquareMm),
            "data-key": "board-square",
          }),
        ),
      // Three pills don't fit a row: the board to print gets one of its own.
      ...(imuUsable(s)
        ? [
            pills(pill("print", "share", TEXT.printBoard)),
            pills(
              pill("start-calibration:camera", "camera", TEXT.startCamera),
              pill("start-calibration:imu", "imu", TEXT.startCameraAndImu),
            ),
          ]
        : [
            pills(
              pill("print", "share", TEXT.printBoard),
              pill("start-calibration:camera", "camera", TEXT.startCamera),
            ),
          ]),
    );
  }
  const summary = resultSummary(result, s.measurements.camera.own);
  return h(
    "div",
    {},
    h("div", { class: "row-text" }, h("b", {}, summary.verdict)),
    facts(summary.facts),
    h(
      "label",
      { class: "name" },
      h("small", {}, TEXT.calibrationName),
      h("input", {
        type: "text",
        value: ctx.calibrationName ?? "",
        "data-key": "calibration-name",
      }),
    ),
    // Only the moving about again, for what it didn't tell about the IMU the first time.
    result.moved && imuUsable(s) && pills(pill("move-again", "imu", TEXT.moveAgain)),
    pills(
      pill("save-calibration", "check", TEXT.save),
      pill("discard", "close", TEXT.discard, " danger"),
    ),
  );
}
