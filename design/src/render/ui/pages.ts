/**
 * The menu pages, built from the state. They sit on the frosted feed in large type,
 * without boxes; only pinned problems are solid cards.
 */

import {
  CALIBRATION_KINDS,
  calibrationDetail,
  calibrationInUse,
  calibrationCameras,
  calibrationName,
  boardSquareText,
  calibrationSteps,
  calibrationValues,
  cameraLabel,
  cameraChoice,
  canShareOwnValues,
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
  newCalibrationIntro,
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
  type CalibrationCamera,
  type Capability,
  type Fact,
  type Has,
  type IconName,
  type Issue,
  type Note,
  type Row,
  type Step,
} from "../../core/content.ts";
import { FRAME_RATES, unavailableChoice } from "../../core/frame-rate.ts";
import { EXPOSURE_CHOICES, choiceInUse, unavailableExposure } from "../../core/exposure.ts";
import { usable } from "../../core/cameras.ts";
import { GRIDS } from "../../core/grid.ts";
import {
  cameraCapabilities,
  chosenCalibration,
  exposureFits,
  factoryId,
  factoryValues,
  frameRate,
  grid,
  imuUsable,
  possibleRates,
  savedCalibrations,
  toggleOn,
  RESULT,
  type AppState,
  type CalibrationResult,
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
    // A calibration's result has its verdict for a title.
    id === "newCalibration" && s.calibrationResult
      ? resultSummary(s.calibrationResult).verdict
      : TEXT.pageTitle[id],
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
          ? calibrations(s, ctx)
          : id === "newCalibration"
            ? newCalibration(s, ctx)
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
  // Calibration on top, easy to find; then the camera: the frame rates depend on it.
  return h(
    "div",
    {},
    h(
      "div",
      { class: "rows" },
      calibrationRow(s),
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

/** A glass pill with an icon, as the actions of an open recording. */
const pill = (action: string, name: IconName | null, label: string, extra = "") =>
  h(
    "button",
    {
      type: "button",
      class: `secondary pressable${extra}`,
      "data-action": action,
      "data-key": action,
    },
    name && icon(name, T.size.icon.action, T.size.icon.dropStroke),
    label,
  );

/** The white pill of a page's main action. */
const primary = (action: string, label: string) =>
  h(
    "button",
    {
      type: "button",
      class: "action wide pressable",
      "data-action": action,
      "data-key": action,
    },
    label,
  );

const pills = (...children: (HTMLElement | null)[]) =>
  h("div", { class: "recording-actions page-actions" }, ...children);

/** At the top of the settings: what recordings carry, and the way to the calibration page. */
function calibrationRow(s: AppState): HTMLElement {
  const inUse = calibrationInUse(s);
  return h(
    "button",
    {
      type: "button",
      class: "row row-link",
      "data-action": "open:calibration",
      "data-key": "open-calibration",
    },
    h(
      "span",
      { class: "row-text" },
      h("b", {}, TEXT.calibration),
      h("small", { class: inUse.level === "warning" ? "setting-note-warning" : "" }, inUse.text),
    ),
    h("span", { class: "chevron" }, icon("chevron", T.size.icon.action, T.size.icon.dropStroke)),
  );
}

/**
 * A calibration's values: names on the left, values on the right; beside them the factory
 * calibration's, if there is any to compare with.
 */
function factTable(facts: readonly Fact[]): HTMLElement {
  const compared = facts.some((f) => f.factory !== null);
  const cell = (lines: readonly string[] | null, name: string) =>
    h("td", { class: name }, ...(lines ?? []).map((line) => h("div", {}, line)));
  return h(
    "table",
    { class: "facts" },
    compared &&
      h(
        "thead",
        {},
        h(
          "tr",
          {},
          h("td", {}),
          h("th", { scope: "col" }, TEXT.measured),
          h("th", { scope: "col" }, TEXT.factory),
        ),
      ),
    h(
      "tbody",
      {},
      ...facts.map((f) =>
        h(
          "tr",
          {},
          h("th", { scope: "row" }, f.label),
          cell(f.value, "fact-value"),
          compared && cell(f.factory, "fact-factory"),
        ),
      ),
    ),
  );
}

/** The chevron of what opens below it, turned while it is open. */
const expandChevron = (open: boolean) =>
  h(
    "span",
    { class: `chevron chevron-down${open ? " chevron-up" : ""}` },
    icon("chevron", T.size.icon.action, T.size.icon.dropStroke),
  );

/** The chevron that shows the details below it, or hides them. */
const detailsButton = (id: string, open: boolean, label: string, ...content: HTMLElement[]) =>
  h(
    "button",
    {
      type: "button",
      class: content.length ? "row row-link" : "details-button",
      "aria-expanded": String(open),
      "aria-label": label,
      "data-action": `details:${id}`,
      "data-key": `details-${id}`,
    },
    ...content,
    expandChevron(open),
  );

/**
 * The calibration page: the camera in use with its calibrations; below, smaller, the other
 * cameras with what each goes by, one of them opened like the first.
 */
function calibrations(s: AppState, ctx: PageContext): HTMLElement {
  const { inUse, others } = calibrationCameras(s);
  if (!inUse) return h("p", { class: "setting-note" }, TEXT.camerasLater);
  const note = calibrationInUse(s);
  return h(
    "div",
    {},
    h(
      "section",
      { class: "camera-in-use", "aria-label": inUse.name },
      h(
        "div",
        { class: "camera-head" },
        h("h3", { class: "camera-name" }, inUse.name),
        others.length > 0 && h("span", { class: "camera-note" }, TEXT.inUse),
      ),
      note.level === "warning" && h("small", { class: "setting-note-warning" }, note.text),
      ...cameraCalibrations(s, inUse, ctx),
    ),
    others.length > 0 &&
      h(
        "section",
        { class: "other-cameras", "aria-label": TEXT.otherCameras },
        h("h3", { class: "camera-note" }, TEXT.otherCameras),
        h(
          "div",
          { class: "rows" },
          ...others.map((c) => {
            const open = s.page?.camera === c.camera.id;
            return h(
              "div",
              { class: open ? "other-camera other-camera-open" : "other-camera" },
              h(
                "button",
                {
                  type: "button",
                  class: "row row-link",
                  "aria-expanded": String(open),
                  "data-action": `calibration-camera:${c.camera.id}`,
                  "data-key": `calibration-camera-${c.camera.id}`,
                },
                h(
                  "span",
                  { class: "row-text" },
                  h("b", {}, c.name),
                  !open && h("small", {}, c.detail),
                ),
                expandChevron(open),
              ),
              ...(open ? cameraCalibrations(s, c, ctx) : []),
            );
          }),
        ),
      ),
  );
}

/**
 * A camera's ways to more calibrations, on top so that they stay in place however many there are;
 * then its saved ones and the factory calibration, one of them chosen, each with its details.
 */
function cameraCalibrations(
  s: AppState,
  { camera, name }: CalibrationCamera,
  ctx: PageContext,
): HTMLElement[] {
  const chosen = chosenCalibration(s, camera)?.id ?? null;
  const own = factoryValues(s, camera);
  const ownFacts = ownValues(own);
  const ownId = factoryId(camera.id);
  const shown = (id: string) => s.page?.selected === id;
  const choice = (
    id: string,
    o: { action: string; name: string; detail: string; on: boolean; dimmed?: boolean },
    details: boolean,
  ) =>
    h(
      "div",
      { class: "choice" },
      h(
        "button",
        {
          type: "button",
          class: "choice-button",
          role: "radio",
          "aria-checked": String(o.on),
          "data-action": o.action,
          "data-key": `choose-${id}`,
        },
        h(
          "span",
          { class: "row-icon" },
          // Chosen but not reported, the factory calibration stands for none.
          h("i", { class: `radio${o.on && !o.dimmed ? " radio-on" : ""}` }),
        ),
        h(
          "span",
          { class: `row-text${o.dimmed ? " dimmed" : ""}` },
          h("b", {}, o.name),
          h("small", {}, o.detail),
        ),
      ),
      details && detailsButton(id, shown(id), `${TEXT.detailsOf} ${o.name}`),
    );
  const inUse = s.page?.camera !== camera.id;
  return [
    pills(
      // A camera that can't record can't be calibrated either.
      !usable(camera)
        ? null
        : inUse
          ? primary(`new-calibration:${camera.id}`, TEXT.newCalibration)
          : pill(`new-calibration:${camera.id}`, null, TEXT.newCalibration),
      pill(`import:${camera.id}`, "folder", TEXT.import),
    ),
    h(
      "div",
      { class: "rows", role: "radiogroup", "aria-label": `${TEXT.calibration}, ${name}` },
      ...savedCalibrations(s, camera).map((c) =>
        h(
          "div",
          {},
          choice(
            c.id,
            {
              action: `choose:${c.id}`,
              name: c.name,
              detail: calibrationDetail(c, ctx.wall()),
              on: chosen === c.id,
            },
            true,
          ),
          shown(c.id) && factTable(calibrationValues(c.values, own, c)),
          shown(c.id) &&
            (s.page?.confirming
              ? h(
                  "div",
                  {},
                  h("p", { class: "question" }, TEXT.deleteCalibrationQuestion),
                  pills(
                    pill(`delete-calibration:${c.id}`, "delete", TEXT.delete, " danger"),
                    pill(`ask-delete:${c.id}`, "close", TEXT.keep),
                  ),
                )
              : pills(
                  pill(`share-calibration:${c.id}`, "share", TEXT.share),
                  pill(`ask-delete:${c.id}`, "delete", TEXT.delete, " danger"),
                )),
        ),
      ),
      h(
        "div",
        {},
        choice(
          ownId,
          {
            action: `choose-factory:${camera.id}`,
            name: TEXT.ownValues,
            detail: ownValuesDetail(own),
            on: chosen === null,
            dimmed: !own.intrinsics,
          },
          ownFacts.length > 0,
        ),
        shown(ownId) && ownFacts.length > 0 && factTable(ownFacts),
        shown(ownId) &&
          canShareOwnValues(own) &&
          pills(pill(`share-calibration:${ownId}`, "share", TEXT.share)),
      ),
    ),
  ];
}

/**
 * The new calibration page: before, what to calibrate and what to do for it; after, how it came
 * out, to name and save.
 */
function newCalibration(s: AppState, ctx: PageContext): HTMLElement {
  return s.calibrationResult ? calibrationResult(s, s.calibrationResult, ctx) : calibrationStart(s);
}

function calibrationStart(s: AppState): HTMLElement {
  // The IMU needs to be usable: otherwise there is nothing to choose.
  const choice = imuUsable(s);
  const withImu = choice && s.settings.calibrationWithImu;
  const kind = CALIBRATION_KINDS.findIndex((k) => k.withImu === withImu);
  const extra = (id: Step["id"]): HTMLElement | null =>
    id === "square"
      ? h(
          "label",
          { class: "square-field" },
          h("input", {
            type: "number",
            min: "0.1",
            step: "any",
            required: true,
            inputmode: "decimal",
            value: boardSquareText(s.settings),
            "aria-label": TEXT.boardSquare,
            "data-key": "board-square",
          }),
          h("span", { "aria-hidden": "true" }, TEXT.mm),
        )
      : null;
  const intro = newCalibrationIntro(s);
  return h(
    "div",
    {},
    intro && h("p", { class: "page-intro" }, intro),
    choice &&
      h(
        "div",
        {
          class: "frame-rates kinds",
          style: `--count: ${CALIBRATION_KINDS.length}`,
          role: "radiogroup",
          "aria-label": TEXT.calibrationKind,
          "data-segmented": "calibrationKind",
          "data-thumb": String(kind),
        },
        h("i", { class: "frame-rates-thumb", "aria-hidden": "true" }),
        ...CALIBRATION_KINDS.map((k, n) =>
          h(
            "button",
            {
              type: "button",
              class: ["frame-rate", n === kind ? "option-in-use" : ""].filter(Boolean).join(" "),
              role: "radio",
              "aria-checked": String(n === kind),
              "data-action": `kind:${k.withImu ? "imu" : "camera"}`,
              "data-key": `kind-${k.withImu ? "imu" : "camera"}`,
            },
            k.text,
          ),
        ),
      ),
    h(
      "div",
      { class: "finds" },
      ...(CALIBRATION_KINDS[kind]?.finds ?? []).map((line) =>
        h("p", { class: "setting-note" }, line),
      ),
    ),
    h(
      "ol",
      { class: "rows steps" },
      ...calibrationSteps(withImu, s.settings.boardSquareFrom).map((step, i) =>
        h(
          "li",
          { class: "row step" },
          h("span", { class: "row-icon step-number" }, String(i + 1)),
          h(
            "div",
            { class: "row-text" },
            h("b", {}, step.name),
            h("small", {}, step.detail),
            step.id === "board" &&
              h(
                "button",
                { type: "button", class: "link", "data-action": "print", "data-key": "print" },
                icon("share", T.size.icon.link, T.size.icon.dropStroke),
                TEXT.printBoard,
              ),
          ),
          extra(step.id),
        ),
      ),
    ),
    pills(primary(`start-calibration:${withImu ? "imu" : "camera"}`, TEXT.start)),
  );
}

function calibrationResult(s: AppState, result: CalibrationResult, ctx: PageContext): HTMLElement {
  const summary = resultSummary(result, factoryValues(s));
  const open = s.page?.selected === RESULT;
  // Only the moving about again, for what it didn't tell about the IMU the first time.
  const moveAgain =
    result.moved && imuUsable(s) ? pills(pill("move-again", "imu", TEXT.moveAgain)) : null;
  return h(
    "div",
    {},
    h(
      "div",
      { class: `result-error result-level-${summary.level}` },
      h("i", { "aria-hidden": "true" }),
      summary.error,
    ),
    ...summary.lines.map((line) => h("p", { class: "result-line" }, line)),
    summary.missing &&
      h(
        "div",
        { class: "result-missing" },
        h("b", {}, summary.missing.title),
        h("small", {}, summary.missing.detail),
        moveAgain,
      ),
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
    h(
      "div",
      { class: "result-details" },
      detailsButton(
        RESULT,
        open,
        TEXT.details,
        h("span", { class: "row-text" }, h("b", {}, TEXT.details)),
      ),
      open && factTable(summary.facts),
      open && !summary.missing && moveAgain,
    ),
    // After a poor one the better way is to try again.
    summary.level === "error"
      ? pills(primary("try-again", TEXT.tryAgain), pill("save-calibration", "check", TEXT.save))
      : pills(
          primary("save-calibration", TEXT.save),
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
