/**
 * The interactive demo: the app in a phone frame, with controls for what the app can't do on
 * its own in a browser (deny permissions, fill the storage, switch scenes and phone sizes).
 * On a phone, the app fills the screen and the controls follow below it.
 */

import type { Insets, Viewport } from "../core/layout.ts";
import type { Access, AppState, CameraAccess, LocationAccess } from "../core/state.ts";
import { isFrameRate } from "../core/frame-rate.ts";
import { cameraRates } from "../core/state.ts";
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

/** The versions the demo can start as: the native app, and the web on a few devices. */
const VERSIONS: readonly (readonly [string, string, StateSpec])[] = [
  ["android", "Android", {}],
  ["chrome", "Chrome", { web: { firstStart: true }, profile: "chrome-android" }],
  ["firefox", "Firefox", { web: { keepFix: "allow" }, profile: "firefox-android" }],
  ["laptop", "Laptop", { web: {}, profile: "laptop" }],
  ["safari", "Safari", { web: { unsupported: "safari" } }],
];

/** The phones' cameras the demo offers: the fixture's, then the other sets. */
const CAMERA_SETS = {
  phone: scenarios.fixtures.measurements.cameras,
  flagship: cameraSet(scenarios, "flagship"),
  single: cameraSet(scenarios, "single"),
};

/** The set last picked; the rates control changes the cameras without changing the set. */
let shownSet: keyof typeof CAMERA_SETS = "phone";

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
  press("rates", cameraRates(s).join(","));
  press("cameras", shownSet);
  storage.disabled = !s.recording;
};

const storage = h(
  "button",
  { type: "button", class: "button", disabled: true },
  "Run out of storage",
);
storage.addEventListener("click", () => {
  app.dispatch({ type: "storageFull" });
});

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
      VERSIONS.map(([id, label]) => [id, label] as const),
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
      "Power grid",
      [
        ["50", "50 Hz"],
        ["60", "60 Hz"],
      ],
      (v) => {
        app.dispatch({ type: "mainsChanged", mainsHz: v === "60" ? 60 : 50 });
      },
    ),
    segmented(
      "cameras",
      "Cameras",
      [
        ["phone", "Phone"],
        ["flagship", "Flagship"],
        ["single", "One back"],
      ],
      (v) => {
        shownSet = v as keyof typeof CAMERA_SETS;
        app.dispatch({ type: "camerasChanged", cameras: CAMERA_SETS[shownSet] });
      },
    ),
    segmented(
      "rates",
      "Camera rates",
      [
        ["10,25,30,50,60", "All"],
        ["10,25,30,50", "No 60"],
        ["10,30", "Only 30"],
      ],
      (v) => {
        app.dispatch({
          type: "frameRatesChanged",
          frameRates: v.split(",").map(Number).filter(isFrameRate),
        });
      },
    ),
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
    h("div", { class: "control" }, h("span", { class: "control-label" }, "Storage"), storage),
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
    onSystemAction: (action) => {
      say(SYSTEM_ACTION[action]);
    },
  });

const SYSTEM_ACTION = {
  share: "Share hands the recording's files to the system share sheet.",
  folder: "Show folder opens the recordings folder in the system's file manager.",
  download: "Download saves the recording's zip in the browser's downloads.",
  copyLink: "Copy link puts the page's address on the clipboard.",
} as const;

let app = createApp({});

/** Starts the app over as another version: the native app, or the web in a browser. */
function start(version: string): void {
  const spec = VERSIONS.find(([id]) => id === version)?.[2] ?? {};
  app.destroy();
  app = createApp(spec);
  press("version", version);
  sync(app.state);
}
sync(app.state);
press("version", "android");
press("scene", "bright");
press("device", device.label);
