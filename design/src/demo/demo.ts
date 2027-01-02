/**
 * The interactive demo: the app in a phone frame, with controls for what the app can't do on
 * its own in a browser (deny permissions, fill the storage, switch scenes and phone sizes).
 * On a phone, the app fills the screen and the controls follow below it.
 */

import type { Insets, Viewport } from "../core/layout.ts";
import type { Camera } from "../core/cameras.ts";
import type { Access, AppState, CameraAccess, LocationAccess } from "../core/state.ts";
import { isFrameRate, type FrameRate } from "../core/frame-rate.ts";
import { camera, cameraRates } from "../core/state.ts";
import { cameraSet, initialState, type StateSpec } from "../scenarios/index.ts";
import { App } from "../render/app.ts";
import { DisplayClock } from "../render/clock.ts";
import { loadFeeds } from "../render/feed.ts";
import { h } from "../render/ui/dom.ts";
import { FEEDS, type FeedId } from "./feeds.ts";
import { scenarios } from "./shared.ts";
import "./demo.css";

interface Device {
  readonly label: string;
  readonly width: number;
  readonly height: number;
  readonly safe: Insets;
}

/** The phone the stills and videos use. */
const SCENARIO_DEVICE: Device = {
  label: `${scenarios.device.width} × ${scenarios.device.height}`,
  width: scenarios.device.width,
  height: scenarios.device.height,
  safe: scenarios.device.safeArea,
};

const DEVICES: readonly Device[] = [
  SCENARIO_DEVICE,
  { label: "360 × 780", width: 360, height: 780, safe: { top: 32, right: 0, bottom: 24, left: 0 } },
  { label: "430 × 932", width: 430, height: 932, safe: { top: 59, right: 0, bottom: 34, left: 0 } },
];

/** The cameras a version can be shown with: [id, label, the set]. */
type CameraChoices = readonly (readonly [string, string, readonly Camera[]])[];

/** A version of the app, and the cameras it can be shown with. */
interface Version {
  readonly id: string;
  readonly label: string;
  readonly spec: StateSpec;
  readonly cameras: CameraChoices;
}

const ANDROID: Version = {
  id: "android",
  label: "Android",
  spec: {},
  cameras: [
    ["two", "Two back", scenarios.fixtures.measurements.cameras],
    ["four", "Four back", cameraSet(scenarios, "flagship")],
    ["one", "One back", cameraSet(scenarios, "single")],
  ],
};

/**
 * The versions the demo can start as: the native app, and the web on a few devices. Each offers
 * the cameras its device could have, the first by default. A browser only tells back from front,
 * so the web on a phone sees one of each, and a laptop its webcam.
 */
const VERSIONS: readonly Version[] = [
  ANDROID,
  {
    id: "chrome",
    label: "Chrome",
    spec: { web: { firstStart: true }, profile: "chrome-android" },
    cameras: [["web-phone", "Back and front", cameraSet(scenarios, "web-phone")]],
  },
  {
    id: "firefox",
    label: "Firefox",
    spec: { web: { keepFix: "allow" }, profile: "firefox-android" },
    cameras: [["web-phone", "Back and front", cameraSet(scenarios, "web-phone")]],
  },
  {
    id: "laptop",
    label: "Laptop",
    spec: { web: {}, profile: "laptop" },
    cameras: [["webcam", "Webcam", cameraSet(scenarios, "webcam")]],
  },
  { id: "safari", label: "Safari", spec: { web: { unsupported: "safari" } }, cameras: [] },
];

let version = ANDROID;
/** The cameras last picked; the rates control changes the cameras without changing this. */
let shownSet = version.cameras[0]?.[0] ?? "";

const clock = new DisplayClock();
const fullscreen = matchMedia("(max-width: 520px)");
const systemReducedMotion = matchMedia("(prefers-reduced-motion: reduce)");
let device = SCENARIO_DEVICE;
let reduceMotion = systemReducedMotion.matches;

const feeds = await loadFeeds(FEEDS);
const wallOffset = Date.now() - clock.now();

// The safe area of the real screen, when the demo runs full screen on a phone.
const probe = h("div", { class: "safe-probe", "aria-hidden": "true" });
document.body.append(probe);
const realSafeArea = (): Insets => {
  const s = getComputedStyle(probe);
  return {
    top: parseFloat(s.paddingTop),
    right: parseFloat(s.paddingRight),
    bottom: parseFloat(s.paddingBottom),
    left: parseFloat(s.paddingLeft),
  };
};

const viewport = (): Viewport =>
  fullscreen.matches
    ? { width: innerWidth, height: innerHeight, safe: realSafeArea() }
    : { width: device.width, height: device.height, safe: device.safe };

const note = h("p", { class: "note", role: "status" });
const say = (text: string) => {
  note.textContent = text;
};

const container = h("div", { class: "app" });
const frame = h("div", { class: "device" }, container);
const controls: Record<string, HTMLElement> = {};

const segmented = (
  name: string,
  label: string,
  options: readonly (readonly [string, string])[],
  pick: (value: string) => void,
) => {
  const group = h(
    "div",
    { class: "segmented", role: "group", "aria-label": label },
    ...options.map(([value, text]) =>
      h("button", { type: "button", "data-value": value, "aria-pressed": "false" }, text),
    ),
  );
  group.addEventListener("click", (e) => {
    const button = (e.target as Element).closest<HTMLElement>("button");
    if (button?.dataset.value) pick(button.dataset.value);
  });
  controls[name] = group;
  return h("div", { class: "control" }, h("span", { class: "control-label" }, label), group);
};

const press = (name: string, value: string) => {
  for (const b of controls[name]?.querySelectorAll<HTMLElement>("button") ?? []) {
    b.setAttribute("aria-pressed", String(b.dataset.value === value));
  }
};

const sync = (s: AppState) => {
  press("camera", s.permissions.camera);
  press("motion", s.permissions.motion);
  press("location", s.permissions.location);
  press("mains", String(s.measurements.mainsHz));
  fillRates(s);
  press("rates", cameraRates(s).join(","));
  press("cameras", shownSet);
  storage.disabled = !s.recording;
};

/**
 * The cameras control, filled for the version shown: a choice where the device could have
 * different cameras, else what it has, not to be changed. Gone where the app doesn't run.
 */
const camerasControl = segmented("cameras", "Cameras", [], (v) => {
  const set = version.cameras.find(([id]) => id === v);
  if (!set || version.cameras.length < 2) return;
  shownSet = v;
  app.dispatch({ type: "camerasChanged", cameras: set[2] });
});
const fillCameras = () => {
  const fixed = version.cameras.length < 2;
  controls.cameras?.replaceChildren(
    ...version.cameras.map(([id, label]) =>
      h(
        "button",
        { type: "button", "data-value": id, "aria-pressed": "false", disabled: fixed },
        label,
      ),
    ),
  );
};

/** Controls of the running app: gone where the version only says it isn't supported. */
const APP_CONTROLS = ["camera", "motion", "location", "mains", "cameras", "rates"];

/** Fits the controls to the version shown. */
const fitControls = () => {
  fillCameras();
  const runs = version.cameras.length > 0;
  for (const name of APP_CONTROLS) {
    const wrapper = controls[name]?.parentElement;
    if (wrapper) wrapper.hidden = !runs;
  }
  storageControl.hidden = !runs;
};

/** Fewer rates than the camera reports, to see what the app does without them. */
const RATE_PRESETS: readonly (readonly [string, readonly FrameRate[] | null])[] = [
  ["All", null],
  ["No 60", [10, 15, 30]],
  ["Only 30", [30]],
];

/** The rates the camera in use reports, in the cameras shown. */
const ownRates = (s: AppState): readonly FrameRate[] => {
  const id = camera(s)?.id;
  const set = version.cameras.find(([setId]) => setId === shownSet)?.[2] ?? [];
  return set.find((c) => c.id === id)?.frameRates ?? cameraRates(s);
};

/** The rates control's options, made from the camera in use's rates; ones it can't tell apart go. */
let shownRates = "";
const fillRates = (s: AppState) => {
  const own = ownRates(s);
  const options = new Map<string, string>();
  for (const [label, preset] of RATE_PRESETS) {
    const value = (preset ? own.filter((r) => preset.includes(r)) : own).join(",");
    if (value && !options.has(value)) options.set(value, label);
  }
  const key = [...options].join(";");
  if (key === shownRates) return;
  shownRates = key;
  controls.rates?.replaceChildren(
    ...[...options].map(([value, label]) =>
      h("button", { type: "button", "data-value": value, "aria-pressed": "false" }, label),
    ),
  );
};

const storage = h(
  "button",
  { type: "button", class: "button", disabled: true },
  "Run out of storage",
);
storage.addEventListener("click", () => {
  app.dispatch({ type: "storageFull" });
});
const storageControl = h(
  "div",
  { class: "control" },
  h("span", { class: "control-label" }, "Storage"),
  storage,
);

const motionBox = h("input", { type: "checkbox", id: "reduce-motion" });
motionBox.checked = reduceMotion;
motionBox.addEventListener("change", () => {
  reduceMotion = motionBox.checked;
});

const panel = h(
  "aside",
  { class: "panel" },
  h(
    "header",
    {},
    h("p", { class: "eyebrow" }, "Recording app · design reference"),
    h("h1", {}, "Liquid glass, frosted menus"),
    h(
      "p",
      { class: "lede" },
      "Tap the drops to open the status, settings and recordings pages; the drop you tap becomes the close button. Record, and the other drops flow into the record button. The browser's back and Escape close a page too.",
    ),
  ),
  h(
    "section",
    { class: "controls", "aria-label": "Simulate" },
    h("h2", {}, "Simulate"),
    segmented(
      "version",
      "Version",
      VERSIONS.map((v) => [v.id, v.label] as const),
      (v) => {
        start(v);
      },
    ),
    segmented(
      "camera",
      "Camera",
      [
        ["granted", "Allowed"],
        ["denied", "Denied"],
        ["busy", "In use"],
      ],
      (v) => {
        app.dispatch({ type: "permissionsChanged", permissions: { camera: v as CameraAccess } });
      },
    ),
    segmented(
      "motion",
      "Motion",
      [
        ["granted", "Allowed"],
        ["denied", "Denied"],
      ],
      (v) => {
        app.dispatch({ type: "permissionsChanged", permissions: { motion: v as Access } });
      },
    ),
    segmented(
      "location",
      "Location",
      [
        ["granted", "Allowed"],
        ["denied", "Denied"],
        ["off", "Off"],
      ],
      (v) => {
        app.dispatch({
          type: "permissionsChanged",
          permissions: { location: v as LocationAccess },
        });
      },
    ),
    segmented(
      "mains",
      "Local grid",
      [
        ["50", "50 Hz"],
        ["60", "60 Hz"],
      ],
      (v) => {
        app.dispatch({ type: "mainsChanged", mainsHz: v === "60" ? 60 : 50 });
      },
    ),
    camerasControl,
    segmented("rates", "Camera rates", [], (v) => {
      app.dispatch({
        type: "frameRatesChanged",
        frameRates: v.split(",").map(Number).filter(isFrameRate),
      });
    }),
    segmented(
      "scene",
      "Scene",
      [
        ["bright", "Bright room"],
        ["dark", "Dark corridor"],
      ],
      (v) => {
        feed = v as FeedId;
        app.setFeed(v);
        press("scene", v);
      },
    ),
    segmented(
      "device",
      "Phone",
      DEVICES.map((d) => [d.label, d.label] as const),
      (v) => {
        device = DEVICES.find((d) => d.label === v) ?? device;
        press("device", v);
      },
    ),
    storageControl,
    h(
      "div",
      { class: "control" },
      h("span", { class: "control-label" }, "Display"),
      h("label", { class: "check", for: "reduce-motion" }, motionBox, "Reduce motion"),
    ),
    note,
  ),
);

document.body.append(h("main", { class: "demo" }, frame, panel));

let feed: FeedId = "bright";

const createApp = (spec: StateSpec): App =>
  new App({
    container,
    clock,
    feeds,
    feed,
    state: initialState(scenarios, spec, clock.now()),
    viewport,
    reducedMotion: () => reduceMotion,
    wall: (now) => wallOffset + now,
    pixelRatio: () => Math.min(2, devicePixelRatio || 1),
    history: true,
    onChange: sync,
    laptopReachesAfter: 1500,
    simulateCalibration: true,
    onSystemAction: (action) => {
      say(SYSTEM_ACTION[action]);
    },
  });

const SYSTEM_ACTION = {
  share: "Share hands the recording's files to the system share sheet.",
  shareCalibration: "Share hands the calibration's file to the system share sheet.",
  folder: "Show folder opens the recordings folder in the system's file manager.",
  download: "Download saves the recording's zip in the browser's downloads.",
  copyLink: "Copy link puts the page's address on the clipboard.",
  print: "Print board hands the calibration board to the system's print dialog.",
  import: "Import opens the system's file picker for a calibration file.",
} as const;

let app = createApp({});

/** Starts the app over as another version: the native app, or the web in a browser. */
function start(id: string): void {
  version = VERSIONS.find((v) => v.id === id) ?? version;
  shownSet = version.cameras[0]?.[0] ?? "";
  fitControls();
  app.destroy();
  app = createApp(version.spec);
  press("version", version.id);
  sync(app.state);
}
fitControls();
sync(app.state);
press("version", version.id);
press("scene", "bright");
press("device", device.label);
