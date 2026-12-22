/**
 * What the pages and messages say, derived from the state. All user-facing text lives here and
 * matches behaviour.md, "Text".
 */

import {
  cameraNames,
  chosenCamera,
  kind,
  orderCameras,
  phrase,
  unavailableCamera,
  usable,
} from "./cameras.ts";
import { FRAME_RATES, unavailableChoice } from "./frame-rate.ts";
import {
  EXPOSURE_PERIODS,
  exposureMs,
  fitsFrame,
  formatMs,
  unavailableExposure,
  type ExposureChoice,
  type ExposurePeriods,
} from "./exposure.ts";
import type { MainsHz } from "./grid.ts";
import {
  camera,
  cameraCapabilities,
  cameraRates,
  exposureFits,
  frameRate,
  grid,
  possibleRates,
  type AppState,
  type Laptop,
  type Level,
  type Measurements,
  type PageId,
  type Recording,
  type Sensor,
} from "./state.ts";

export type IconName =
  | "alert"
  | "camera"
  | "camera-off"
  | "check"
  | "globe"
  | "help"
  | "close"
  | "delete"
  | "download"
  | "folder"
  | "barometer"
  | "gps"
  | "imu"
  | "magnetometer"
  | "laptop"
  | "recordings"
  | "settings"
  | "share"
  | "status"
  | "storage";

/** A problem that is still active. Pinned on top of the status page until it's solved. */
export interface Issue {
  /** "persistence": on the web, storage the browser may clear. */
  readonly id: Sensor | "storage" | "persistence";
  readonly level: Level;
  readonly title: string;
  readonly detail: string;
  /** The one fix, if there is one. */
  readonly action: string | null;
  /** The fix opens this page instead of asking the system for something. */
  readonly opens?: PageId;
  /** Text of the card that announces it on the main screen. Null if it never gets a card. */
  readonly card: string | null;
}

export type RowState = "healthy" | "warning" | "error" | "off" | "info";

export interface Row {
  readonly id: Sensor | "magnetometer" | "barometer" | "storage";
  readonly icon: IconName;
  readonly name: string;
  readonly state: RowState;
  readonly word: string;
  readonly detail: string;
}

export interface FeedMessage {
  readonly title: string;
  readonly body: string;
  /** The one fix; null where there is none (no camera at all). */
  readonly action: string | null;
}

export function issues(s: AppState): Issue[] {
  const list: Issue[] = [];
  const { permissions: p, settings: on, measurements: m } = s;
  const used = camera(s);
  const rates = cameraRates(s);
  if (p.camera === "denied") {
    list.push({
      id: "camera",
      level: "error",
      title: "Camera access needed",
      detail: "Needed to record.",
      action: "Grant access",
      card: null,
    });
  } else if (p.camera === "busy") {
    list.push({
      id: "camera",
      level: "error",
      title: "Camera in use",
      detail: "Another app is using it.",
      action: "Retry",
      card: null,
    });
  } else if (!used) {
    list.push({
      id: "camera",
      level: "error",
      title: "No camera",
      detail: "This device has none the app can use.",
      action: null,
      card: null,
    });
  } else if (rates.length === 0) {
    list.push({
      id: "camera",
      level: "error",
      title: "Camera not supported",
      detail: "It can't record at any of the frame rates.",
      action: null,
      card: "Camera not supported – can't record",
    });
  }
  const missing = unavailableCamera(on.camera, m.cameras);
  if (missing && used && usable(used)) {
    const instead = phrase(cameraName(s) ?? "");
    list.push({
      id: "camera",
      level: "warning",
      title: `${missing.name} not available`,
      detail: `Recording with ${instead}.`,
      action: "Change",
      opens: "settings",
      card: `${missing.name} not available – recording with ${instead}`,
    });
  }
  const chosen = unavailableChoice(on.frameRate, possibleRates(s));
  const rate = frameRate(s);
  if (chosen !== null && rate !== null) {
    list.push({
      id: "camera",
      level: "warning",
      title: `${chosen} fps not available`,
      detail: `This camera records at ${rate} fps.`,
      action: "Change",
      opens: "settings",
      card: `${chosen} fps not available – recording at ${rate} fps`,
    });
  }
  // Missing motion sensors and an IMU clock that can't be matched are limitations, not problems:
  // nothing the user can do (behaviour.md, "Problems"). The IMU row says "Camera only".
  if (on.imu && m.imu.available && p.motion === "denied") {
    list.push({
      id: "imu",
      level: "warning",
      title: "Motion sensors not allowed",
      detail: "Recording camera only.",
      action: "Allow",
      card: "Motion sensors not allowed – recording camera only",
    });
  }
  if (on.gps && p.location === "off") {
    list.push({
      id: "gps",
      level: "warning",
      title: "Location is off",
      detail: "Recording without GPS.",
      action: "Turn on",
      card: "Location is off – recording without GPS",
    });
  } else if (on.gps && p.location === "denied") {
    list.push({
      id: "gps",
      level: "warning",
      title: "Location not allowed",
      detail: "Recording without GPS.",
      action: "Allow",
      card: "Location not allowed – recording without GPS",
    });
  }
  if (storageFull(m)) {
    list.push({
      id: "storage",
      level: "error",
      title: "Storage full",
      detail: "Free up space to record.",
      action: null,
      card: "Storage full – free up space to record",
    });
  } else if (m.freeBytes / m.dataRate < LOW_STORAGE_SECONDS) {
    const left = formatMinutes(m.freeBytes / m.dataRate);
    list.push({
      id: "storage",
      level: "warning",
      title: "Storage almost full",
      detail: `About ${left} of recording left.`,
      action: null,
      card: `${left} of storage left`,
    });
  }
  const fix = s.web?.keepFix;
  if (s.web && !m.storageKept && fix) {
    list.push({
      id: "persistence",
      level: "warning",
      title: "Recordings may be cleared",
      detail: "The browser may delete them before they're downloaded.",
      action: fix === "allow" ? "Allow" : "Install",
      card: "The browser may clear recordings – keep them",
    });
  }
  return list;
}

/** Storage is full when not even a second of recording fits. */
export const storageFull = (m: Measurements): boolean => m.freeBytes < m.dataRate;

/** Below this much recording time left, storage becomes a warning. */
export const LOW_STORAGE_SECONDS = 120;

/** The status drop's state: fine, will record worse, or can't record. */
export function overall(s: AppState): "ok" | Level {
  const list = issues(s);
  if (list.some((i) => i.level === "error")) return "error";
  return list.length ? "warning" : "ok";
}

export function rows(s: AppState): Row[] {
  const { permissions: p, settings: on, measurements: m } = s;
  const used = camera(s);
  const cameraRow: Row =
    p.camera === "granted" && !used
      ? {
          id: "camera",
          icon: "camera",
          name: "Camera",
          state: "error",
          word: "Missing",
          detail: "None on this device",
        }
      : p.camera === "granted" && used && !usable(used)
        ? {
            id: "camera",
            icon: "camera",
            name: "Camera",
            state: "error",
            word: "Unsupported",
            detail: "None of the frame rates",
          }
        : p.camera === "granted"
          ? {
              id: "camera",
              icon: "camera",
              name: "Camera",
              state: "healthy",
              word: "Healthy",
              detail: `${cameraName(s) ?? ""} · ${m.camera.height}p · ${m.camera.fps} fps`,
            }
          : {
              id: "camera",
              icon: "camera",
              name: "Camera",
              state: "error",
              word: p.camera === "busy" ? "In use" : "No access",
              detail: "Can't record without it",
            };

  const imu: Row = !on.imu
    ? off("imu", "imu", "IMU")
    : !m.imu.available
      ? {
          id: "imu",
          icon: "imu",
          name: "IMU",
          state: "info",
          word: "None",
          detail: "Camera only",
        }
      : p.motion === "denied"
        ? {
            id: "imu",
            icon: "imu",
            name: "IMU",
            state: "warning",
            word: "No access",
            detail: "Camera only",
          }
        : m.imu.onCameraClock
          ? {
              id: "imu",
              icon: "imu",
              name: "IMU",
              state: "healthy",
              word: "Healthy",
              detail: `${m.imu.rateHz} Hz · synced with camera`,
            }
          : {
              id: "imu",
              icon: "imu",
              name: "IMU",
              state: "info",
              word: "Can't sync",
              detail: "Camera only",
            };

  const gps: Row = !on.gps
    ? off("gps", "gps", "GPS")
    : p.location === "off"
      ? {
          id: "gps",
          icon: "gps",
          name: "GPS",
          state: "warning",
          word: "Location off",
          detail: "No position",
        }
      : p.location === "denied"
        ? {
            id: "gps",
            icon: "gps",
            name: "GPS",
            state: "warning",
            word: "No access",
            detail: "No position",
          }
        : m.gps.accuracyM === null
          ? {
              id: "gps",
              icon: "gps",
              name: "GPS",
              state: "info",
              word: "Searching",
              detail: "No fix yet",
            }
          : {
              id: "gps",
              icon: "gps",
              name: "GPS",
              state: "healthy",
              word: "Healthy",
              detail: `±${Math.round(m.gps.accuracyM)} m · ${every(m.gps.intervalS)}`,
            };

  const secondsLeft = m.freeBytes / m.dataRate;
  const storage: Row = {
    id: "storage",
    icon: "storage",
    name: "Storage",
    state: storageFull(m) ? "error" : secondsLeft < LOW_STORAGE_SECONDS ? "warning" : "info",
    word: storageFull(m) ? "Full" : `≈ ${formatMinutes(secondsLeft)} left`,
    detail: `${formatSize(m.freeBytes)} free`,
  };

  // Only where the device has them, like their switches.
  const extra = (id: "magnetometer" | "barometer", name: string): Row | null => {
    const sensor = m[id];
    if (sensor === null) return null;
    if (!on[id]) return off(id, id, name);
    // Like the IMU, recorded only on the camera's clock.
    return m.imu.onCameraClock
      ? {
          id,
          icon: id,
          name,
          state: "healthy",
          word: "Healthy",
          detail: `${sensor.rateHz} Hz · synced with camera`,
        }
      : { id, icon: id, name, state: "info", word: "Can't sync", detail: "Not recorded" };
  };

  return [
    cameraRow,
    imu,
    gps,
    extra("magnetometer", "Magnetometer"),
    extra("barometer", "Barometer"),
    storage,
  ].filter((r) => r !== null);
}

/** Has it, hasn't, or the platform can't say. */
export type Has = "yes" | "no" | "unknown";

/** One capability line under a status row (behaviour.md, "Capabilities"). */
export interface Capability {
  readonly id: string;
  readonly name: string;
  readonly has: Has;
  readonly value: string;
}

/**
 * The capability lines under each status row. Only for what is recorded: none under a camera that
 * can't record or an IMU that isn't recorded. Storage has one only on the web.
 */
export function capabilities(s: AppState): Record<Row["id"], Capability[]> {
  const { permissions: p, settings: on, measurements: m } = s;
  const c = cameraCapabilities(s);
  const used = camera(s);
  const cameraLines: Capability[] =
    p.camera === "granted" && used && usable(used)
      ? [
          line(
            "exposure",
            "Manual exposure",
            c.manualExposure,
            "Exposure time and ISO",
            "Auto-exposure only",
          ),
          {
            id: "focus",
            name: "Focus locked",
            ...{
              locked: {
                has: "yes" as const,
                value: c.focusM === null ? "At infinity" : `At ${c.focusM.toFixed(1)} m`,
              },
              fixed: { has: "yes" as const, value: "Fixed-focus lens" },
              automatic: { has: "no" as const, value: "Automatic" },
              unknown: { has: "unknown" as const, value: "Can't be controlled" },
            }[c.focus],
          },
          {
            id: "stabilisation",
            name: "Stabilisation off",
            ...{
              off: { has: "yes" as const, value: "Off" },
              on: { has: "no" as const, value: "Always on" },
              unknown: { has: "unknown" as const, value: "May be on" },
            }[c.stabilisation],
          },
          {
            id: "distortion-correction",
            name: "Distortion correction off",
            ...{
              off: { has: "yes" as const, value: "Off" },
              on: { has: "no" as const, value: "Always on" },
              unknown: { has: "unknown" as const, value: "May be on" },
            }[c.distortionCorrection],
          },
          {
            id: "edge-enhancement",
            name: "Edge enhancement off",
            ...{
              off: { has: "yes" as const, value: "Off" },
              on: { has: "no" as const, value: "Always on" },
              unknown: { has: "unknown" as const, value: "May be on" },
            }[c.edgeEnhancement],
          },
          {
            id: "white-balance",
            name: "White balance locked",
            ...{
              locked: { has: "yes" as const, value: "At start" },
              automatic: { has: "no" as const, value: "Automatic" },
              unknown: { has: "unknown" as const, value: "May change" },
            }[c.whiteBalance],
          },
          line(
            "frame-timing",
            "Frame timing",
            c.frameTiming === "exposure",
            "Start of exposure",
            "Arrival time",
          ),
          line(
            "readout",
            "Rolling-shutter readout",
            c.readoutMs !== null,
            `${(c.readoutMs ?? 0).toFixed(1)} ms`,
            "Not reported",
          ),
        ]
      : [];
  const recordsImu = on.imu && m.imu.available && p.motion === "granted" && m.imu.onCameraClock;
  const imu: Capability[] = recordsImu
    ? [
        line(
          "raw",
          "Raw sensors",
          m.imu.raw,
          "Uncalibrated",
          m.imu.rounded ? "Bias-corrected, rounded" : "Bias-corrected",
        ),
        line(
          "sample-timing",
          "Sample timing",
          m.imu.sampleTiming === "sample",
          "Per sample",
          "Arrival time",
        ),
      ]
    : [];
  const storage: Capability[] = s.web
    ? [
        line(
          "kept",
          "Kept until downloaded",
          m.storageKept,
          "Kept by the browser",
          "Browser may clear it",
        ),
      ]
    : [];
  return { camera: cameraLines, imu, gps: [], magnetometer: [], barometer: [], storage };
}

const line = (id: string, name: string, has: boolean, yes: string, no: string): Capability => ({
  id,
  name,
  has: has ? "yes" : "no",
  value: has ? yes : no,
});

const off = (id: Row["id"], icon: IconName, name: string): Row => ({
  id,
  icon,
  name,
  state: "off",
  word: "Off",
  detail: "Turned off in settings",
});

const every = (seconds: number): string => (seconds === 1 ? "once a second" : `every ${seconds} s`);

/** The message in place of the feed when recording is impossible. */
export function feedMessage(s: AppState): FeedMessage | null {
  switch (s.permissions.camera) {
    case "granted":
      return camera(s)
        ? null
        : { title: "No camera", body: "This device has none the app can use.", action: null };
    case "denied":
      return {
        title: "Camera access needed",
        body: "Allow camera access to record.",
        action: "Grant access",
      };
    case "busy":
      return { title: "Camera in use", body: "Another app is using the camera.", action: "Retry" };
  }
}

/** Safari's message, which takes the whole screen: the app doesn't run there (yet). */
export function unsupportedMessage(
  s: AppState,
): { title: string; body: string; action: string | null } | null {
  switch (s.web?.unsupported) {
    case "safari":
      return {
        title: "Safari isn't supported yet",
        body: "This version of the app runs in Chrome, Edge and Firefox.",
        action: "Copy link",
      };
    case "webkit":
      return {
        title: "This browser isn't supported yet",
        body: "This version of the app doesn't run on iPhone and iPad yet.",
        action: null,
      };
    default:
      return null;
  }
}

/**
 * The settings, by name, with a detail under the name where it helps to say what the setting is
 * (what a choice does goes under its control, see `exposureLine`). Those with an Automatic switch are named for what they set; the switch is the "Auto" on
 * the right, and `label` is what screen readers call it.
 */
export const SETTINGS = {
  autoCamera: { name: "Camera", label: "Automatic camera" },
  camera: { name: "Camera" },
  imu: { name: "IMU", detail: "Rotation and acceleration" },
  gps: { name: "GPS", detail: "Position" },
  magnetometer: { name: "Magnetometer", detail: "Magnetic field" },
  barometer: { name: "Barometer", detail: "Air pressure" },
  autoFrameRate: {
    name: "Frame rate",
    detail: "Images recorded per second.",
    label: "Automatic frame rate",
  },
  autoGrid: {
    name: "Power grid",
    detail:
      "Lights flicker with the local electricity grid. Exposure times match it to avoid brightness bands.",
    label: "Automatic power grid",
  },
  exposure: { name: "Exposure" },
  compression: { name: "Compression" },
} as const;

/** The word beside an Automatic switch. */
export const AUTO = "Auto";

/** The name of the camera in use: "Ultra-wide", "Front". Null without one. */
export function cameraName(s: AppState): string | null {
  const used = camera(s);
  return used ? (cameraNames(s.measurements.cameras).get(used.id) ?? null) : null;
}

/** A row of the camera list. */
export interface CameraOption {
  readonly id: string;
  readonly name: string;
  /** "108° · up to 60 fps", or why it can't be used. */
  readonly detail: string;
  /** It records now. */
  readonly inUse: boolean;
  /** It can record, so it takes taps (while Automatic is off). */
  readonly available: boolean;
  /** Chosen by hand, but it can't record: outlined. */
  readonly chosenButUnavailable: boolean;
}

/**
 * The camera list: every camera of the device, back before front, wide to narrow; then a chosen
 * camera that isn't on this device, so the choice stays visible.
 */
export function cameraOptions(s: AppState): CameraOption[] {
  const all = s.measurements.cameras;
  const names = cameraNames(all);
  const used = camera(s);
  const missing = unavailableCamera(s.settings.camera, all);
  const options: CameraOption[] = orderCameras(all).map((c) => {
    const view = c.fovDeg === null ? "" : `${Math.round(c.fovDeg)}° · `;
    const detail = !usable(c)
      ? "None of the frame rates"
      : kind(c, all) === "telephoto"
        ? `${view}narrow view`
        : `${view}up to ${Math.max(...c.frameRates)} fps`;
    const name = names.get(c.id) ?? c.id;
    return {
      id: c.id,
      name,
      detail,
      inUse: c.id === used?.id,
      available: usable(c),
      chosenButUnavailable: missing?.id === c.id && missing.name === name,
    };
  });
  if (missing && !options.some((o) => o.chosenButUnavailable)) {
    options.push({
      id: missing.id,
      name: missing.name,
      detail: "Not on this device",
      inUse: false,
      available: false,
      chosenButUnavailable: true,
    });
  }
  return options;
}

/** The note under the camera list, else null: why the choice isn't used, or a caveat. */
export function cameraNote(s: AppState): { text: string; level: "warning" | "info" } | null {
  const all = s.measurements.cameras;
  const used = camera(s);
  const missing = unavailableCamera(s.settings.camera, all);
  if (missing && used && usable(used)) {
    const why = chosenCamera(missing, all)
      ? "can't record at any of the frame rates"
      : "isn't on this device";
    const name = phrase(missing.name).replace(/^the/, "The");
    return {
      text: `${name} ${why}. Recording with ${phrase(cameraName(s) ?? "")}.`,
      level: "warning",
    };
  }
  if (used && kind(used, all) === "telephoto") {
    return { text: "A narrow view gives tracking little to hold on to.", level: "info" };
  }
  return null;
}

/**
 * How the settings offer the cameras: the list; one row where there's nothing to choose (one
 * camera, or none); or, without camera access, a note in place of the list, since a browser
 * names its cameras only once it may use them.
 */
export type CameraChoice =
  | { readonly kind: "list" }
  | { readonly kind: "only"; readonly detail: string }
  | { readonly kind: "noAccess"; readonly note: string };

export function cameraChoice(s: AppState): CameraChoice {
  if (s.permissions.camera === "denied") {
    return { kind: "noAccess", note: "The cameras show here once the app may use the camera." };
  }
  const options = cameraOptions(s);
  if (options.length > 1) return { kind: "list" };
  const only = options[0];
  if (!only) return { kind: "only", detail: "None on this device" };
  return { kind: "only", detail: `${only.name} · the only one` };
}

/** What a screen reader says for a camera of the camera list. */
export const cameraLabel = (o: CameraOption): string =>
  `${o.name}, ${o.detail}${o.chosenButUnavailable ? ", chosen, not available" : ""}`;

/** A note under a control: why a choice isn't used (a warning), or why one can't be picked. */
export interface Note {
  readonly text: string;
  readonly level: "warning" | "info";
}

/** "10 ms", "8.3 ms": an exposure time as the controls and notes show it. */
const ms = (c: ExposurePeriods, mains: MainsHz): string => `${formatMs(exposureMs(c, mains))} ms`;

/** The longest time of the exposure control that fits a frame at `fps`, as text; null if none. */
function longestFitting(fps: number, mains: MainsHz): string | null {
  const fits = EXPOSURE_PERIODS.filter((p) => fitsFrame(exposureMs(p, mains), fps));
  const longest = fits[fits.length - 1];
  return longest === undefined ? null : ms(longest, mains);
}

/**
 * The note under the frame rate control, else null: why a manual choice isn't used (a warning),
 * or which rate the exposure time rules out (info).
 */
export function frameRateNote(s: AppState): Note | null {
  const possible = possibleRates(s);
  const chosen = unavailableChoice(s.settings.frameRate, possible);
  const used = frameRate(s);
  const mains = grid(s);
  if (chosen !== null && used !== null) {
    const instead = `Recording at ${used} fps.`;
    // The camera can do it, but not with the exposure time.
    const exposure = longestFitting(chosen, mains);
    if (cameraRates(s).includes(chosen) && exposure) {
      return {
        text: `${chosen} fps needs an exposure of ${exposure}. ${instead}`,
        level: "warning",
      };
    }
    // Possible with an exposure time, but not while the phone's auto-exposure runs the camera.
    if (camera(s)?.frameRates.includes(chosen)) {
      return { text: `${chosen} fps needs an exposure time set. ${instead}`, level: "warning" };
    }
    return {
      text: `${chosen} fps isn't available on this camera. ${instead}`,
      level: "warning",
    };
  }
  const ruledOut = cameraRates(s).find((r) => !possible.includes(r));
  const exposure = ruledOut === undefined ? null : longestFitting(ruledOut, mains);
  if (ruledOut === undefined || exposure === null) return null;
  return { text: `${ruledOut} fps needs an exposure of ${exposure}.`, level: "info" };
}

/** What a screen reader says for a rate of the frame rate control. */
export function frameRateLabel(rate: number, chosenButUnavailable: boolean): string {
  return `${rate} frames per second${chosenButUnavailable ? ", chosen, not available on this camera" : ""}`;
}

/**
 * The note under the exposure control, else null: a time chosen that the camera can't do (a
 * warning), or a time the manual frame rate rules out (info).
 */
export function exposureNote(s: AppState): Note | null {
  const mains = grid(s);
  const chosen = unavailableExposure(s.settings.exposure, cameraCapabilities(s).manualExposure);
  if (chosen !== null) {
    return {
      text: `${ms(chosen, mains)} needs manual exposure, which this camera doesn't have. Using Locked instead.`,
      level: "warning",
    };
  }
  if (!cameraCapabilities(s).manualExposure) return null;
  const ruledOut = EXPOSURE_PERIODS.find((p) => !exposureFits(s, p));
  if (ruledOut === undefined) return null;
  const time = exposureMs(ruledOut, mains);
  const fastest = [...FRAME_RATES].reverse().find((r) => fitsFrame(time, r));
  if (fastest === undefined) return null;
  return { text: `${ms(ruledOut, mains)} needs ${fastest} fps or less.`, level: "info" };
}

/** The text of a segment of the exposure control: "Adaptive", "Locked", "10 ms", "8.3 ms". */
export const exposureSegment = (c: ExposureChoice, mains: MainsHz): string =>
  c === "adaptive" ? "Adaptive" : c === "start" ? "Locked" : ms(c, mains);

/** The line under the exposure control: what the choice in use does. */
export const exposureLine = (c: ExposureChoice, mains: MainsHz): string =>
  c === "adaptive"
    ? "Adjusts exposure automatically during recording."
    : c === "start"
      ? "Selects a fixed exposure automatically at the start of a recording."
      : `Fixed exposure time of ${ms(c, mains)}.`;

/** The segments of the compression control, with the line under it for each. */
export const COMPRESSION = [
  { lossless: false, text: "JPEG", line: "Much smaller files, with a slight loss of detail." },
  { lossless: true, text: "Lossless", line: "Exact pixels, in much larger files." },
] as const;

/** What a screen reader says for a segment of the exposure control. */
export function exposureLabel(
  c: ExposureChoice,
  mains: MainsHz,
  chosenButUnavailable: boolean,
): string {
  const name =
    c === "adaptive"
      ? "Adaptive, set by the phone throughout"
      : c === "start"
        ? "Locked, set by the phone at the start"
        : `${formatMs(exposureMs(c, mains))} milliseconds`;
  return `${name}${chosenButUnavailable ? ", chosen, not available on this camera" : ""}`;
}

/** The text of a segment of the power grid control: "50 Hz". */
export const gridSegment = (mains: MainsHz): string => `${mains} Hz`;

/** What a screen reader says for a segment of the power grid control. */
export const gridLabel = (mains: MainsHz): string => `${mains} hertz`;

export const TEXT = {
  pageTitle: { status: "Status", settings: "Settings", recordings: "Recordings" },
  frameRateGroup: "Frame rate",
  exposureGroup: "Exposure",
  gridGroup: "Power grid",
  compressionGroup: "Compression",
  exposureNotFixed:
    "Recording stopped: couldn't fix the exposure. Nothing saved. Try Adaptive exposure.",
  cameraGroup: "Camera",
  showFolder: "Show folder",
  share: "Share",
  folder: "Folder",
  delete: "Delete",
  recordingDeleted: "Recording deleted",
  undo: "Undo",
  noRecordings: "No recordings yet.",
  dismiss: "Dismiss",
  gotIt: "Got it",
  download: "Download",
  notDownloaded: "Not downloaded",
  introCard: "Browser version: recordings are lower quality than with the Android app.",
  downloadCard: "Recording saved – download it to keep it",
  pair: "Pair",
  allow: "Allow",
  openSettings: "Open settings",
  remove: "Remove",
  laptopsGroup: "Laptops",
  localNetworkPin: {
    title: "Network access off",
    detail: "Laptops can't fetch recordings.",
  },
  noLaptop: { name: "No laptop yet", detail: "Point the camera at the code on the hub's page." },
  close: "Close",
  startRecording: "Start recording",
  stopRecording: "Stop recording",
  status: {
    ok: "Status: all fine",
    warning: "Status: recording degraded",
    error: "Status: cannot record",
  },
} as const;

/** The pairing card's text. */
export const pairText = (laptop: string): string => `Pair with ${laptop}?`;
export const pairedText = (laptop: string): string => `Paired with ${laptop}`;
export const waitingText = (laptop: string): string => `Waiting for ${laptop}…`;
export const hotspotText = (laptop: string): string => `Connect ${laptop} to this phone's hotspot`;
export const localNetworkText = (laptop: string): string =>
  `Network access off – needed to pair with ${laptop}`;

/** A paired laptop's row in settings: "Connected", "Last seen 14:32", … */
export function laptopDetail(s: AppState, l: Laptop, now: number): string {
  if (s.sending?.laptopId === l.id) return "Sending";
  if (l.connected) return "Connected";
  if (l.lastSeen === null) return "Not connected yet";
  const d = new Date(l.lastSeen);
  const today = dayNumber(new Date(now)) === dayNumber(d);
  return today
    ? `Last seen ${pad(d.getHours())}:${pad(d.getMinutes())}`
    : `Last seen ${d.getDate()} ${MONTHS[d.getMonth()] ?? ""}`;
}

/**
 * Where a recording is, at the end of its detail: "Sending to charge · 45 %" while a laptop
 * fetches it, "On charge" or "On 2 laptops" once fetched; null otherwise and on the web.
 */
export function recordingPlace(s: AppState, r: Recording): string | null {
  const name = (id: string) => s.laptops.find((l) => l.id === id)?.name;
  if (s.sending?.recordingId === r.id) {
    const to = name(s.sending.laptopId);
    if (to) return `Sending to ${to} · ${Math.round(s.sending.fraction * 100)} %`;
  }
  const on = (r.onLaptops ?? []).map(name).filter((n): n is string => n !== undefined);
  if (on.length === 0) return null;
  return on.length === 1 ? `On ${on[0]}` : `On ${on.length} laptops`;
}

export function recordingsSummary(list: readonly Recording[]): string {
  if (!list.length) return "";
  const total = list.reduce((sum, r) => sum + r.sizeBytes, 0);
  return `${list.length} recording${list.length === 1 ? "" : "s"} · ${formatSize(total)}`;
}

/** "01:24": the timer while recording. */
export function formatTimer(ms: number): string {
  const s = Math.max(0, Math.floor(ms / 1000));
  return `${pad(Math.floor(s / 60))}:${pad(s % 60)}`;
}

/** "1:42", or "1:02:03" from an hour on: the length of a recording. */
export function formatDuration(ms: number): string {
  const s = Math.max(0, Math.round(ms / 1000));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  return h ? `${h}:${pad(m)}:${pad(s % 60)}` : `${m}:${pad(s % 60)}`;
}

/** "850 MB", "2.8 GB" (decimal units, as phones show storage). */
export function formatSize(bytes: number): string {
  const gb = bytes / 1e9;
  return gb < 1 ? `${Math.round(bytes / 1e6)} MB` : `${gb.toFixed(1)} GB`;
}

/** "14 min", "2 h 5 min". */
export function formatMinutes(seconds: number): string {
  const minutes = Math.max(0, Math.round(seconds / 60));
  if (minutes < 60) return `${minutes} min`;
  const rest = minutes % 60;
  return `${Math.floor(minutes / 60)} h${rest ? ` ${rest} min` : ""}`;
}

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/** "Today, 14:32", "Yesterday, 18:51", "10 Nov, 09:17", "10 Nov 2025, 09:17" (local time). */
export function formatWhen(when: number, now: number): string {
  const d = new Date(when);
  const time = `${pad(d.getHours())}:${pad(d.getMinutes())}`;
  const days = dayNumber(new Date(now)) - dayNumber(d);
  if (days === 0) return `Today, ${time}`;
  if (days === 1) return `Yesterday, ${time}`;
  const year = d.getFullYear() === new Date(now).getFullYear() ? "" : ` ${d.getFullYear()}`;
  return `${d.getDate()} ${MONTHS[d.getMonth()] ?? ""}${year}, ${time}`;
}

const dayNumber = (d: Date): number =>
  Math.round(Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / 86_400_000);

const pad = (n: number): string => String(n).padStart(2, "0");
