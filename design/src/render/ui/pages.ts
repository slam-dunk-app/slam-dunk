/**
 * The menu pages, built from the state. They sit on the frosted feed in large type,
 * without boxes; only pinned problems are solid cards.
 */

import {
  calibrationDetail,
  calibrationName,
  calibrationSteps,
  calibrationValues,
  cameraLabel,
  cameraChoice,
  cameraNote,
  cameraOptions,
  capabilities,
  exposureLabel,
  exposureNote,
  exposureSegment,
  frameRateLabel,
  frameRateNote,
  gridLabel,
  gridSegment,
  issues,
  laptopDetail,
  ownValues,
  ownValuesDetail,
  resultSummary,
  rows,
  AUTO,
  COMPRESSION,
  exposureLine,
  SETTINGS,
  TEXT,
  type Capability,
  type Has,
  type IconName,
  type Issue,
  type Note,
  type Row,
} from "../../core/content.ts";
import { FRAME_RATES, unavailableChoice } from "../../core/frame-rate.ts";
import { EXPOSURE_CHOICES, choiceInUse, unavailableExposure } from "../../core/exposure.ts";
import { GRIDS } from "../../core/grid.ts";
import {
  cameraCapabilities,
  chosenCalibration,
  exposureFits,
  frameRate,
  grid,
  imuUsable,
  possibleRates,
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

/** A card's badge: amber or red for problems, the laptop or a check for pairing. */
export function badge(kind: "warning" | "error" | "laptop" | "healthy"): HTMLElement {
  const name = kind === "laptop" ? "laptop" : kind === "healthy" ? "check" : "alert";
  return h(
    "span",
    { class: `badge badge-${kind}` },
    icon(name, T.size.icon.badge, T.size.icon.badgeStroke),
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

function settings(s: AppState, ctx: PageContext): HTMLElement {
  // The head of a setting with a control below it: the name, an "Auto" switch beside it if it has
  // one, and the detail under both. The same space above the name in every block, whatever follows.
  const head = (name: string, detail: string | null, auto: HTMLElement | null) =>
    h(
      "div",
      { class: "setting-head row-text" },
      h("div", { class: "setting-name" }, h("b", {}, name), auto),
      detail === null ? null : h("small", {}, detail),
    );
  const title = (key: "exposure" | "compression") => head(SETTINGS[key].name, null, null);
  const knob = () => h("i", { class: "switch-knob" });
  const toggle = (key: Toggle) => {
    const t = SETTINGS[key];
    const on = toggleOn(s.settings, key);
    if (!("label" in t)) {
      return h(
        "div",
        { class: "row row-switch" },
        h(
          "span",
          { class: "row-text", id: `setting-${key}` },
          h("b", {}, t.name),
          "detail" in t ? h("small", {}, t.detail) : null,
        ),
        h(
          "button",
          {
            type: "button",
            class: "switch",
            role: "switch",
            "aria-checked": String(on),
            "aria-labelledby": `setting-${key}`,
            "data-action": `toggle:${key}`,
            "data-key": `toggle-${key}`,
            "data-switch": key,
          },
          knob(),
        ),
      );
    }
    // A setting with an Automatic switch: its name and what it is, then "Auto" and the switch,
    // which take the tap together.
    return head(
      t.name,
      "detail" in t ? t.detail : null,
      h(
        "button",
        {
          type: "button",
          class: "auto-switch",
          role: "switch",
          "aria-checked": String(on),
          "aria-label": t.label,
          "data-action": `toggle:${key}`,
          "data-key": `toggle-${key}`,
        },
        h("span", { "aria-hidden": "true" }, AUTO),
        h("i", { class: "switch", "data-switch": key }, knob()),
      ),
    );
  };
  // The camera first: the frame rates depend on it.
  return h(
    "div",
    {},
    h(
      "div",
      { class: "rows" },
      cameraGroup(s, toggle),
      h("div", { class: "setting-group" }, toggle("autoFrameRate"), ...frameRates(s)),
      h("div", { class: "setting-group" }, title("exposure"), ...exposure(s)),
      h("div", { class: "setting-group" }, toggle("autoGrid"), ...grids(s)),
      h("div", { class: "setting-group" }, title("compression"), ...compression(s)),
      toggle("imu"),
      toggle("gps"),
      // Only where the device has them.
      s.measurements.magnetometer !== null ? toggle("magnetometer") : null,
      s.measurements.barometer !== null ? toggle("barometer") : null,
      s.web ? null : laptops(s, ctx),
    ),
    ...calibrationChoice(s, ctx),
  );
}

/** The paired laptops (behaviour.md, "Settings", "Laptops"). Not on the web. */
function laptops(s: AppState, ctx: PageContext): HTMLElement {
  // Only paired laptops need it; a code in view says so on its own card.
  const denied =
    s.permissions.localNetwork !== "granted" &&
    s.laptops.length > 0 &&
    h(
      "div",
      { class: "pin", "data-key": "pin-local-network" },
      badge("warning"),
      h(
        "span",
        { class: "pin-text" },
        h("b", {}, TEXT.localNetworkPin.title),
        h("small", {}, TEXT.localNetworkPin.detail),
      ),
      h(
        "button",
        { type: "button", class: "action", "data-action": "allowLocalNetwork" },
        s.permissions.localNetwork === "blocked" ? TEXT.openSettings : TEXT.allow,
      ),
    );
  const rows = s.laptops.length
    ? s.laptops.map((l) =>
        h(
          "div",
          { class: "row", "data-key": `laptop-${l.id}` },
          h(
            "span",
            { class: "row-icon" },
            icon("laptop", T.size.icon.drop, T.size.icon.dropStroke),
          ),
          h(
            "span",
            { class: "row-text" },
            h("b", {}, l.name),
            h("small", {}, laptopDetail(s, l, ctx.wall())),
          ),
          h(
            "button",
            {
              type: "button",
              class: "remove danger",
              "data-action": `remove:${l.id}`,
              "aria-label": `${TEXT.remove} ${l.name}`,
            },
            TEXT.remove,
          ),
        ),
      )
    : [
        h(
          "div",
          { class: "row", "data-key": "laptop-none" },
          h(
            "span",
            { class: "row-icon" },
            icon("laptop", T.size.icon.drop, T.size.icon.dropStroke),
          ),
          h(
            "span",
            { class: "row-text" },
            h("b", {}, TEXT.noLaptop.name),
            h("small", {}, TEXT.noLaptop.detail),
          ),
        ),
      ];
  return h(
    "div",
    { class: "setting-group", role: "group", "aria-label": TEXT.laptopsGroup },
    denied || null,
    ...rows,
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
        value: calibrationName(result, ctx.wall()),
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

/**
 * The camera setting: the Automatic switch and the list; a plain row where there's only one
 * camera; the switch and a note in place of the list without camera access.
 */
function cameraGroup(s: AppState, toggle: (key: Toggle) => HTMLElement): HTMLElement {
  const choice = cameraChoice(s);
  if (choice.kind === "only") {
    return h(
      "div",
      { class: "row" },
      h(
        "span",
        { class: "row-text" },
        h("b", {}, SETTINGS.camera.name),
        h("small", {}, choice.detail),
      ),
    );
  }
  return h(
    "div",
    { class: "setting-group" },
    toggle("autoCamera"),
    ...(choice.kind === "list" ? cameras(s) : [h("p", { class: "setting-note" }, choice.note)]),
  );
}

/**
 * The camera list below the Automatic switch, and the note under it: a segmented control on its
 * side, one camera per row. The thumb sits on the camera in use; screen.ts slides it there.
 */
function cameras(s: AppState): (HTMLElement | null)[] {
  const auto = s.settings.camera === "auto";
  const options = cameraOptions(s);
  const note = cameraNote(s);
  const group = h(
    "div",
    {
      class: "cameras",
      role: "radiogroup",
      "aria-label": TEXT.cameraGroup,
      "aria-disabled": String(auto),
      "data-segmented": "camera",
      "data-thumb": String(options.findIndex((o) => o.inUse)),
    },
    h("i", { class: "cameras-thumb", "aria-hidden": "true" }),
    ...options.map((o) => {
      const classes = [
        "camera-option",
        o.available ? "" : "option-unavailable",
        o.inUse ? "option-in-use" : "",
        o.chosenButUnavailable ? "option-chosen" : "",
      ];
      return h(
        "button",
        {
          type: "button",
          class: classes.filter(Boolean).join(" "),
          role: "radio",
          "aria-checked": String(o.inUse),
          "aria-label": cameraLabel(o),
          disabled: auto || !o.available,
          "data-action": `camera:${o.id}`,
          "data-key": `camera-${o.id}`,
        },
        h("b", {}, o.name),
        h("small", {}, o.detail),
      );
    }),
  );
  return [group, noteLine(note)];
}

/** A note under a control, in the colour of its level. */
const noteLine = (note: Note | null): HTMLElement | null =>
  note ? h("p", { class: `setting-note setting-note-${note.level}` }, note.text) : null;

/**
 * The frame rate control below the Automatic switch, and the note under it. The thumb sits on the
 * rate in use; screen.ts slides it there.
 */
function frameRates(s: AppState): (HTMLElement | null)[] {
  const auto = s.settings.frameRate === "auto";
  const available = possibleRates(s);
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
      "data-thumb": String(used === null ? -1 : FRAME_RATES.indexOf(used)),
    },
    h("i", { class: "frame-rates-thumb", "aria-hidden": "true" }),
    ...FRAME_RATES.map((rate) => {
      const can = available.includes(rate);
      const classes = [
        "frame-rate",
        can ? "" : "option-unavailable",
        rate === used ? "option-in-use" : "",
        rate === chosen ? "option-chosen" : "",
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
  return [group, noteLine(note)];
}

/**
 * The exposure control, the line saying what the choice in use does, and the note under them. The
 * thumb sits on the choice that applies.
 */
function exposure(s: AppState): (HTMLElement | null)[] {
  const on = s.settings.exposure;
  const manual = cameraCapabilities(s).manualExposure;
  const used = choiceInUse(on, manual);
  const chosen = unavailableExposure(on, manual);
  const mains = grid(s);
  const note = exposureNote(s);
  const group = h(
    "div",
    {
      class: "frame-rates",
      style: `--count: ${EXPOSURE_CHOICES.length}`,
      role: "radiogroup",
      "aria-label": TEXT.exposureGroup,
      "data-segmented": "exposure",
      "data-thumb": String(EXPOSURE_CHOICES.indexOf(used)),
    },
    h("i", { class: "frame-rates-thumb", "aria-hidden": "true" }),
    ...EXPOSURE_CHOICES.map((c) => {
      const can = typeof c !== "number" || (manual && exposureFits(s, c));
      const classes = [
        "frame-rate",
        can ? "" : "option-unavailable",
        c === used ? "option-in-use" : "",
        c === chosen ? "option-chosen" : "",
      ];
      return h(
        "button",
        {
          type: "button",
          class: classes.filter(Boolean).join(" "),
          role: "radio",
          "aria-checked": String(c === used),
          "aria-label": exposureLabel(c, mains, c === chosen),
          disabled: !can,
          "data-action": `exposure:${c}`,
          "data-key": `exposure-${c}`,
        },
        exposureSegment(c, mains),
      );
    }),
  );
  return [group, h("p", { class: "setting-note" }, exposureLine(used, mains)), noteLine(note)];
}

/** The compression control, JPEG or lossless, and the line saying what the one in use does. */
function compression(s: AppState): HTMLElement[] {
  const used = COMPRESSION.findIndex((i) => i.lossless === s.settings.losslessImages);
  const group = h(
    "div",
    {
      class: "frame-rates",
      style: `--count: ${COMPRESSION.length}`,
      role: "radiogroup",
      "aria-label": TEXT.compressionGroup,
      "data-segmented": "compression",
      "data-thumb": String(used),
    },
    h("i", { class: "frame-rates-thumb", "aria-hidden": "true" }),
    ...COMPRESSION.map((i, n) =>
      h(
        "button",
        {
          type: "button",
          class: ["frame-rate", n === used ? "option-in-use" : ""].filter(Boolean).join(" "),
          role: "radio",
          "aria-checked": String(n === used),
          "aria-label": i.text,
          "data-action": `compression:${i.lossless ? "lossless" : "jpeg"}`,
          "data-key": `compression-${i.lossless ? "lossless" : "jpeg"}`,
        },
        i.text,
      ),
    ),
  );
  return [group, h("p", { class: "setting-note" }, COMPRESSION[used]?.line ?? "")];
}

/**
 * The power grid control below its Automatic switch: greyed out while automatic, then showing the
 * grid guessed.
 */
function grids(s: AppState): HTMLElement[] {
  const auto = s.settings.grid === "auto";
  const used = grid(s);
  return [
    h(
      "div",
      {
        class: "frame-rates",
        style: `--count: ${GRIDS.length}`,
        role: "radiogroup",
        "aria-label": TEXT.gridGroup,
        "aria-disabled": String(auto),
        "data-segmented": "grid",
        "data-thumb": String(GRIDS.indexOf(used)),
      },
      h("i", { class: "frame-rates-thumb", "aria-hidden": "true" }),
      ...GRIDS.map((m) =>
        h(
          "button",
          {
            type: "button",
            class: ["frame-rate", m === used ? "option-in-use" : ""].filter(Boolean).join(" "),
            role: "radio",
            "aria-checked": String(m === used),
            "aria-label": gridLabel(m),
            disabled: auto,
            "data-action": `grid:${m}`,
            "data-key": `grid-${m}`,
          },
          gridSegment(m),
        ),
      ),
    ),
  ];
}
