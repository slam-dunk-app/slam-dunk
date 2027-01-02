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
  type Camera,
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
  CALIBRATION_MOTION_MS,
  CALIBRATION_VIEWS,
  camera,
  cameraCapabilities,
  cameraRates,
  chosenCalibration,
  exposureFits,
  factoryValues,
  frameRate,
  grid,
  possibleRates,
  type AppState,
  type BoardSquareFrom,
  type Calibrating,
  type Calibration,
  type CalibrationResult,
  type CalibrationValues,
  type Laptop,
  type Level,
  type Measurements,
  type OwnValues,
  type PageId,
  type Recording,
  type Sensor,
  type Settings,
} from "./state.ts";

export type IconName =
  | "alert"
  | "back"
  | "camera"
  | "camera-off"
  | "check"
  | "chevron"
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
  if (p.camera === "granted" && !factoryValues(s).intrinsics && !chosenCalibration(s)) {
    list.push({
      id: "camera",
      level: "warning",
      title: "Camera not calibrated",
      detail: "SLAM needs a calibration.",
      action: "Calibrate",
      opens: "calibration",
      card: "Camera not calibrated – see Settings",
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

/** "0.31 px": a reprojection error. */
export const formatError = (px: number): string => `${px.toFixed(2)} px`;

/** "Today, 14:32 · 0.31 px · with IMU": a saved calibration, on the calibration page. */
export const calibrationDetail = (c: Calibration, now: number): string =>
  [
    formatWhen(c.createdAt, now),
    ...(c.errorPx === null ? [] : [formatError(c.errorPx)]),
    ...(c.values.imu ? ["with IMU"] : []),
  ].join(" · ");

/** What a phone that reports nothing of its own gives. */
const NOTHING_OWN: OwnValues = { intrinsics: null, distortion: null, transform: null };

/**
 * A row of a calibration's details: its value and, beside it, the factory calibration's. Each is
 * a list of lines; null where there is nothing to compare with.
 */
export interface Fact {
  readonly label: string;
  readonly value: readonly string[];
  readonly factory: readonly string[] | null;
}

const fact = (
  label: string,
  value: string | readonly string[],
  factory: string | readonly string[] | null = null,
): Fact => ({
  label,
  value: typeof value === "string" ? [value] : value,
  factory: typeof factory === "string" ? [factory] : factory,
});

const focalLength = (k: readonly number[]): string =>
  `${(k[0] ?? 0).toFixed(1)} × ${(k[1] ?? 0).toFixed(1)}`;
const opticalCentre = (k: readonly number[]): string =>
  `${(k[2] ?? 0).toFixed(1)}, ${(k[3] ?? 0).toFixed(1)}`;
/** A coefficient per line, named: the models' third and fourth mean different things. */
const distortion = (model: string, values: readonly number[]): string[] => {
  const names = model === "radtan" ? ["k1", "k2", "p1", "p2", "k3"] : ["k1", "k2", "k3", "k4"];
  return values.map((d, i) => `${names[i] ?? ""} ${d.toFixed(4)}`);
};

/** What phones report distortion in. */
const FACTORY_MODEL = "radtan";

/**
 * The camera's axes, named by the IMU's they lie along, and how far they are off them: camera
 * and IMU are both mounted square to the phone, so a calibration that isn't nearly square is wrong.
 */
function axes(transform: readonly (readonly number[])[]): { along: string[]; off: string } {
  const at = (row: number, column: number) => transform[row]?.[column] ?? 0;
  const xyz = ["x", "y", "z"] as const;
  // Column c of the rotation is the camera's axis c in the IMU's frame.
  const nearest = xyz.map((_, c) =>
    [0, 1, 2].reduce((best, r) => (Math.abs(at(r, c)) > Math.abs(at(best, c)) ? r : best), 0),
  );
  const along = xyz.map((name, c) => {
    const r = nearest[c] ?? 0;
    return `${name} = ${at(r, c) < 0 ? "-" : ""}${xyz[r] ?? ""}`;
  });
  const square = nearest.reduce((sum, r, c) => sum + Math.abs(at(r, c)), 0);
  const off = (Math.acos(Math.min(1, Math.max(-1, (square - 1) / 2))) * 180) / Math.PI;
  return { along, off: `${off.toFixed(1)}°` };
}

/** The camera's place from the IMU, in cm; null if it is zero, which stands for not known. */
function place(transform: readonly (readonly number[])[]): string | null {
  const cm = [0, 1, 2].map((r) => (transform[r]?.[3] ?? 0) * 100);
  return cm.every((v) => v === 0) ? null : cm.map((v) => v.toFixed(1)).join(", ");
}

/**
 * What a calibration found: the lens, then how the camera sits to the IMU, then how it was made.
 * Beside a value is the factory calibration's, if the phone reports one: a check that the
 * calibration isn't far off. `errors` are both calibrations' errors on the same views.
 */
export function calibrationValues(
  v: CalibrationValues,
  own: OwnValues = NOTHING_OWN,
  errors: { readonly errorPx: number | null; readonly ownErrorPx: number | null } | null = null,
): Fact[] {
  const k = own.intrinsics;
  const facts: Fact[] = [];
  if (errors?.errorPx != null && errors.ownErrorPx !== null) {
    facts.push(fact("Error", formatError(errors.errorPx), formatError(errors.ownErrorPx)));
  }
  facts.push(
    fact("Focal length (px)", focalLength(v.intrinsics), k && focalLength(k)),
    fact("Optical centre (px)", opticalCentre(v.intrinsics), k && opticalCentre(k)),
    fact("Lens model", v.model, own.distortion && FACTORY_MODEL),
    fact(
      "Distortion",
      distortion(v.model, v.distortion),
      own.distortion && distortion(FACTORY_MODEL, own.distortion),
    ),
  );
  const imu = v.imu;
  if (imu) {
    const found = axes(imu.transform);
    const factory = own.transform && axes(own.transform);
    facts.push(
      fact("Camera axes in IMU's", found.along, factory?.along ?? null),
      fact("Off square", found.off, factory?.off ?? null),
    );
    if (imu.phoneDiffDeg !== null) {
      facts.push(fact("Rotation from factory's", `${imu.phoneDiffDeg.toFixed(1)}°`));
    }
    facts.push(
      fact(
        "Camera from IMU (cm)",
        imu.distanceMeasured ? (place(imu.transform) ?? "0") : "not found",
        own.transform && place(own.transform),
      ),
    );
    if (imu.timeOffsetMs !== null) {
      facts.push(fact("Time offset", `${imu.timeOffsetMs.toFixed(1)} ms`));
    }
  }
  if (v.views > 0) {
    facts.push(
      fact(
        "Views",
        v.testViews > 0 ? `${v.views - v.testViews} + ${v.testViews} to test` : `${v.views}`,
      ),
    );
  }
  if (v.testViews > 0 && v.fitErrorPx !== null) {
    facts.push(fact("Error on the other views", formatError(v.fitErrorPx)));
  }
  if (imu && imu.squareM !== null) {
    facts.push(fact("Board squares", `${(imu.squareM * 1000).toFixed(1)} mm`));
  }
  return facts;
}

const reportsNothing = (o: OwnValues): boolean => !o.intrinsics && !o.distortion && !o.transform;

/** The factory calibration; what the phone doesn't report is named too. Empty if it reports nothing. */
export function ownValues(o: OwnValues): Fact[] {
  if (reportsNothing(o)) return [];
  const missing = "not reported";
  const turned = o.transform && axes(o.transform);
  return [
    fact("Focal length (px)", o.intrinsics ? focalLength(o.intrinsics) : missing),
    fact("Optical centre (px)", o.intrinsics ? opticalCentre(o.intrinsics) : missing),
    ...(o.distortion ? [fact("Lens model", FACTORY_MODEL)] : []),
    fact("Distortion", o.distortion ? distortion(FACTORY_MODEL, o.distortion) : missing),
    ...(turned ? [fact("Camera axes in IMU's", turned.along), fact("Off square", turned.off)] : []),
    fact("Camera from IMU (cm)", (o.transform && place(o.transform)) ?? missing),
  ];
}

/** The factory calibration can be passed on: a calibration file holds a whole lens, or it isn't one. */
export const canShareOwnValues = (o: OwnValues): boolean =>
  o.intrinsics !== null && o.distortion !== null;

/** Below "Factory calibration" on the calibration page: whether recordings can do with them. */
export function ownValuesDetail(o: OwnValues): string {
  if (o.intrinsics) return TEXT.ownValuesDetail;
  return reportsNothing(o) ? TEXT.noOwnValues : TEXT.noOwnIntrinsics;
}

/** What recordings with a camera carry: "Desk · 0.31 px", "Factory calibration"; null for nothing. */
function calibrationOf(s: AppState, of: Camera | null): string | null {
  const chosen = chosenCalibration(s, of);
  if (chosen) {
    return chosen.errorPx === null
      ? chosen.name
      : `${chosen.name} · ${formatError(chosen.errorPx)}`;
  }
  return factoryValues(s, of).intrinsics ? TEXT.ownValues : null;
}

/** Below "Calibration" at the top of the settings: what recordings carry; a warning if nothing. */
export function calibrationInUse(s: AppState): Note {
  const text = calibrationOf(s, camera(s));
  if (text !== null) return { text, level: "info" };
  return {
    text: TEXT.notCalibrated,
    level: s.permissions.camera === "granted" ? "warning" : "info",
  };
}

/** A camera on the calibration page. */
export interface CalibrationCamera {
  readonly camera: Camera;
  readonly name: string;
  /** Below the name while its calibrations aren't shown: what recordings with it carry. */
  readonly detail: string;
}

/**
 * The calibration page's cameras: the one in use, and the others that can record, in the order of
 * the settings.
 */
export function calibrationCameras(s: AppState): {
  readonly inUse: CalibrationCamera | null;
  readonly others: readonly CalibrationCamera[];
} {
  const all = s.measurements.cameras;
  const names = cameraNames(all);
  const used = camera(s);
  const shown = (c: Camera): CalibrationCamera => ({
    camera: c,
    name: names.get(c.id) ?? c.id,
    detail: calibrationOf(s, c) ?? TEXT.noneYet,
  });
  return {
    inUse: used && shown(used),
    others: orderCameras(all)
      .filter((c) => c.id !== used?.id && usable(c))
      .map(shown),
  };
}

/** Under the new calibration page's title: which camera it is for. */
export function newCalibrationIntro(s: AppState): string | null {
  const name = cameraName(s);
  return name && `For ${phrase(name)}.`;
}

/** In place of the timer: "12 / 30", the views taken; then "00:14", how long to keep moving. */
export const calibrationCount = (c: Calibrating, now: number): string =>
  c.movingSince === null
    ? `${c.views} / ${CALIBRATION_VIEWS}`
    : formatTimer(CALIBRATION_MOTION_MS - (now - c.movingSince) + 999);

/** What to do next while calibrating. */
export function calibrationHint(c: Calibrating): string {
  if (c.computing) return TEXT.computing;
  if (c.movingSince === null) return TEXT.boardSight[c.sight];
  if (c.still) return TEXT.holdStill;
  return c.sight === "none" ? TEXT.keepInView : TEXT.keepMoving;
}

/** The square size as the new calibration page shows it: an exact one always with a decimal, "28.0". */
export const boardSquareText = (s: Settings): string =>
  s.boardSquareFrom === "screen" ? s.boardSquareMm.toFixed(1) : String(s.boardSquareMm);

/** The square size typed on the calibration page, in mm, with a point or a comma; null if it isn't one. */
export function boardSquareMm(text: string): number | null {
  const trimmed = text.trim();
  if (!/^(\d+([.,]\d*)?|[.,]\d+)$/.test(trimmed)) return null;
  const mm = Number(trimmed.replace(",", "."));
  return mm > 0 ? mm : null;
}

/**
 * The name a calibration that was just worked out gets unless the user gives another: what it
 * calibrated and when, "Camera and IMU, 17 Nov 16:11", so that saved ones tell apart.
 */
export function calibrationName(r: CalibrationResult, now: number): string {
  const d = new Date(now);
  const time = `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
  return `${r.moved ? "Camera and IMU" : "Camera"}, ${d.getDate()} ${MONTHS[d.getMonth()] ?? ""} ${time}`;
}

/**
 * Above the record button while recording: which calibration the recording carries, the chosen
 * one or the factory calibration, or none if the phone reports no lens values either.
 */
export function recordingCalibration(s: AppState): string {
  const chosen = chosenCalibration(s);
  if (chosen) return `Calibration: ${chosen.name}`;
  return `Calibration: ${factoryValues(s).intrinsics ? "factory" : "none"}`;
}

/** Below this error a calibration is good; up to USABLE_ERROR_PX it will do. */
export const GOOD_ERROR_PX = 0.5;
export const USABLE_ERROR_PX = 1;

/** How a calibration that was worked out came out, for the page that offers to save it. */
export interface ResultSummary {
  readonly level: "ok" | Level;
  /** The page's title. */
  readonly verdict: string;
  /** "0.31 px", in large type. */
  readonly error: string;
  /** What that number is, and how to read it. */
  readonly lines: readonly string[];
  /** What is missing of the IMU and what to do about it, if the phone was moved about for it. */
  readonly missing: { readonly title: string; readonly detail: string } | null;
  readonly facts: readonly Fact[];
}

export function resultSummary(r: CalibrationResult, own: OwnValues = NOTHING_OWN): ResultSummary {
  const level =
    r.errorPx < GOOD_ERROR_PX ? "ok" : r.errorPx < USABLE_ERROR_PX ? "warning" : "error";
  const lines = [
    `Error on ${r.values.testViews > 0 ? "views kept for testing" : "the views"}. Below ${GOOD_ERROR_PX} px is good.`,
  ];
  if (r.ownErrorPx !== null) lines.push(`${TEXT.ownValues}: ${formatError(r.ownErrorPx)}.`);
  if (level === "error") lines.push(TEXT.poorAdvice);
  const missing = r.imuProblem
    ? { title: TEXT.imuNotFound, detail: TEXT.imuProblem[r.imuProblem] }
    : r.values.imu && !r.values.imu.distanceMeasured
      ? { title: TEXT.distanceNotFound, detail: TEXT.distanceAdvice }
      : null;
  return {
    level,
    verdict: TEXT.verdict[level],
    error: formatError(r.errorPx),
    lines,
    missing,
    facts: calibrationValues(r.values, own, r),
  };
}

/** A step on the new calibration page. "square" has the field for the board's squares. */
export interface Step {
  readonly id: "board" | "square" | "point" | "views" | "move";
  readonly name: string;
  readonly detail: string;
}

/**
 * What to do, on the new calibration page: only what the kind of calibration chosen needs. What
 * to do when is said again while calibrating (calibrationHint). A square size that a laptop worked
 * out from its screen needs no ruler. A function, not part of TEXT,
 * because it names numbers from state.ts, which itself needs this module first.
 */
export function calibrationSteps(withImu: boolean, squareFrom: BoardSquareFrom): Step[] {
  const steps: Step[] = [
    {
      id: "board",
      name: "Show the board on a laptop",
      detail: "In the hub, click Calibration board.",
    },
    {
      id: "square",
      ...(squareFrom === "screen"
        ? {
            name: "Check square size",
            detail: "Worked out from the laptop's screen. Measure it if it looks wrong.",
          }
        : {
            name: "Measure square size",
            detail: "With a ruler: one side of a large black square.",
          }),
    },
    {
      id: "point",
      name: "Point the camera at the board",
      detail: "From about 30 cm. Green dots show it's detected.",
    },
    {
      id: "views",
      name: `Take ${CALIBRATION_VIEWS} different views`,
      detail:
        "Near, far, tilted, and with the board at the picture's edges. Hold still for each: it's taken by itself.",
    },
    {
      id: "move",
      name: `Move the phone for ${CALIBRATION_MOTION_MS / 1000} seconds`,
      detail: "Turn and shift the phone each way, smoothly, with the board in view.",
    },
  ];
  return withImu ? steps : steps.filter((s) => s.id !== "square" && s.id !== "move");
}

const LENS_FOUND = "Lens: focal length, optical centre, distortion";

/** What the new calibration page offers to calibrate, with what that finds, a line each. */
export const CALIBRATION_KINDS = [
  { withImu: false, text: "Camera", finds: [LENS_FOUND] },
  {
    withImu: true,
    text: "Camera and IMU",
    finds: [LENS_FOUND, "Camera to IMU: rotation, distance, time offset"],
  },
] as const;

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
    return { kind: "noAccess", note: TEXT.camerasLater };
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
  pageTitle: {
    status: "Status",
    settings: "Settings",
    recordings: "Recordings",
    calibration: "Calibration",
    newCalibration: "New calibration",
  },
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
  back: "Back",
  startRecording: "Start recording",
  stopRecording: "Stop recording",
  calibration: "Calibration",
  inUse: "In use",
  otherCameras: "Other cameras",
  camerasLater: "The cameras show here once the app may use the camera.",
  noneYet: "None yet",
  measured: "Measured",
  factory: "Factory",
  notCalibrated: "None yet – SLAM needs one",
  ownValues: "Factory calibration",
  ownValuesDetail: "Reported by the phone",
  noOwnValues: "This phone reports none",
  noOwnIntrinsics: "This phone reports no lens values",
  newCalibration: "Calibrate",
  import: "Import",
  deleteCalibrationQuestion: "Delete this calibration? Recordings made with it keep their values.",
  keep: "Keep",
  details: "Details",
  detailsOf: "Details of",
  calibrationKind: "What to calibrate",
  printBoard: "Print it instead",
  start: "Start",
  boardSquare: "Side of a large black square in mm",
  mm: "mm",
  finishCalibration: "Finish calibration",
  boardSight: {
    none: "Point the camera at the board",
    moving: "Hold still",
    seen: "Now another place or angle",
  },
  holdStill: "Hold still",
  keepMoving: "Keep turning and shifting",
  keepInView: "Board lost – slow down",
  moveAgain: "Move again",
  verdict: { ok: "Good calibration", warning: "Usable calibration", error: "Poor calibration" },
  poorAdvice: "Better try again, with more varied views.",
  tryAgain: "Try again",
  imuNotFound: "Position to the IMU not found",
  distanceNotFound: "Distance to the IMU not found",
  distanceAdvice: "Shift the phone further, to and fro.",
  imuProblem: {
    fewFrames: "The board was seen in too few frames. Move slower and keep it in view.",
    littleTurning: "Turn the phone more, each way: tilt it, swing it and twist it.",
    noMatch: "The camera and the motion sensors didn't agree. Move more smoothly.",
  },
  computing: "Working it out…",
  calibrationName: "Name",
  save: "Save",
  discard: "Discard",
  calibrationFailed: "Calibration failed – try again with more varied views",
  importFailed: "That file isn't a calibration for this phone",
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
