/**
 * What the pages and messages say, derived from the state. All user-facing text lives here and
 * matches behaviour.md, "Text".
 */

import {
  CALIBRATION_MOTION_MS,
  CALIBRATION_STILL_MS,
  CALIBRATION_VIEWS,
  chosenCalibration,
  type AppState,
  type Calibrating,
  type Calibration,
  type CalibrationResult,
  type CalibrationValues,
  type Level,
  type Measurements,
  type OwnValues,
  type Recording,
  type Sensor,
} from "./state.ts";

export type IconName =
  | "alert"
  | "camera"
  | "camera-off"
  | "check"
  | "close"
  | "delete"
  | "folder"
  | "gps"
  | "imu"
  | "recordings"
  | "settings"
  | "share"
  | "status"
  | "storage";

/** A problem that is still active. Pinned on top of the status page until it's solved. */
export interface Issue {
  readonly id: Sensor | "storage";
  readonly level: Level;
  readonly title: string;
  readonly detail: string;
  /** The one fix, if there is one. */
  readonly action: string | null;
  /** Text of the card that announces it on the main screen. Null if it never gets a card. */
  readonly card: string | null;
}

export type RowState = "healthy" | "warning" | "error" | "off" | "info";

export interface Row {
  readonly id: Sensor | "storage";
  readonly icon: IconName;
  readonly name: string;
  readonly state: RowState;
  readonly word: string;
  readonly detail: string;
}

export interface FeedMessage {
  readonly title: string;
  readonly body: string;
  readonly action: string;
}

export function issues(s: AppState): Issue[] {
  const list: Issue[] = [];
  const { permissions: p, settings: on, measurements: m } = s;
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
  }
  if (p.camera === "granted" && !m.camera.own.intrinsics && !chosenCalibration(s)) {
    list.push({
      id: "camera",
      level: "warning",
      title: "Camera not calibrated",
      detail: "SLAM needs a calibration. Make one in Settings.",
      action: null,
      card: "Camera not calibrated – see Settings",
    });
  }
  if (!m.camera.stabilisationOff) {
    list.push({
      id: "camera",
      level: "warning",
      title: "Stabilisation stays on",
      detail: "This lens can't turn it off; images may wobble.",
      action: null,
      card: "Stabilisation stays on – images may wobble",
    });
  }
  if (on.imu && !m.imu.available) {
    list.push({
      id: "imu",
      level: "warning",
      title: "No motion sensors",
      detail: "Recording camera only.",
      action: null,
      card: "No motion sensors – recording camera only",
    });
  } else if (on.imu && p.motion === "denied") {
    list.push({
      id: "imu",
      level: "warning",
      title: "Motion sensors not allowed",
      detail: "Recording camera only.",
      action: "Allow",
      card: "Motion sensors not allowed – recording camera only",
    });
  } else if (on.imu && !m.imu.onCameraClock) {
    list.push({
      id: "imu",
      level: "warning",
      title: "IMU clock doesn't match camera",
      detail: "Recording camera only.",
      action: null,
      card: "IMU clock doesn't match camera – recording camera only",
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
  const camera: Row =
    p.camera === "granted"
      ? {
          id: "camera",
          icon: "camera",
          name: "Camera",
          ...(m.camera.stabilisationOff
            ? { state: "healthy" as const, word: "Healthy" }
            : { state: "warning" as const, word: "Stabilised" }),
          // Focus is locked by design; only a free focus is worth a word.
          detail: `${m.camera.lens} · ${m.camera.height}p · ${m.camera.fps} fps${m.camera.focusLocked ? "" : " · focus free"}`,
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
          state: "warning",
          word: "Missing",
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
              state: "warning",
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

  return [camera, imu, gps, storage];
}

const off = (id: Sensor, icon: IconName, name: string): Row => ({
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
      return null;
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

/** "Today, 14:32 · 0.31 px · with IMU": a saved calibration, on the settings page. */
export const calibrationDetail = (c: Calibration, now: number): string =>
  `${formatWhen(c.createdAt, now)} · ${formatError(c.errorPx)}${c.values.imu ? " · with IMU" : ""}`;

/** What a phone that reports nothing of its own gives. */
const NOTHING_OWN: OwnValues = { intrinsics: null, distortion: null, transform: null };

function lensLines(intrinsics: readonly number[]): string[] {
  const [fx = 0, fy = 0, cx = 0, cy = 0] = intrinsics;
  return [
    `Focal length: ${fx.toFixed(1)} × ${fy.toFixed(1)} px`,
    `Optical centre: ${cx.toFixed(1)}, ${cy.toFixed(1)} px`,
  ];
}

const distortionLine = (values: readonly number[]): string =>
  `Distortion: ${values.map((d) => d.toFixed(4)).join(", ")}`;

/**
 * The camera's axes, named by the IMU's they lie along, with how far they are off them: camera
 * and IMU are both mounted square to the phone, so a calibration that isn't nearly square is wrong.
 */
function axesLine(transform: readonly (readonly number[])[]): string {
  const at = (row: number, column: number) => transform[row]?.[column] ?? 0;
  const xyz = ["x", "y", "z"] as const;
  // Column c of the rotation is the camera's axis c in the IMU's frame.
  const along = xyz.map((_, c) =>
    [0, 1, 2].reduce((best, r) => (Math.abs(at(r, c)) > Math.abs(at(best, c)) ? r : best), 0),
  );
  const axes = xyz.map((name, c) => {
    const r = along[c] ?? 0;
    return `${name} = ${at(r, c) < 0 ? "-" : ""}${xyz[r] ?? ""}`;
  });
  const square = along.reduce((sum, r, c) => sum + Math.abs(at(r, c)), 0);
  const off = (Math.acos(Math.min(1, Math.max(-1, (square - 1) / 2))) * 180) / Math.PI;
  return `Camera axes along the IMU's: ${axes.join(", ")} (${off.toFixed(1)}° off)`;
}

/** What a calibration found, a line each: the lens, then how the camera sits to the IMU. */
export function calibrationValues(v: CalibrationValues, own: OwnValues = NOTHING_OWN): string[] {
  // Beside each value, what the phone reports for it: a rough check that the calibration isn't far off.
  const reports = !reportsNothing(own);
  const phone = (value: string | null) => (reports ? ` (phone: ${value ?? "not reported"})` : "");
  const [fx = 0, fy = 0, cx = 0, cy = 0] = v.intrinsics;
  const k = own.intrinsics;
  const lines = [
    `Lens model: ${v.model === "equidistant" ? "fisheye (equidistant)" : "standard (radtan)"}`,
    `Focal length: ${fx.toFixed(1)} × ${fy.toFixed(1)} px` +
      phone(k ? `${(k[0] ?? 0).toFixed(1)} × ${(k[1] ?? 0).toFixed(1)}` : null),
    `Optical centre: ${cx.toFixed(1)}, ${cy.toFixed(1)} px` +
      phone(
        k
          ? `${(k[2] ?? 0).toFixed(1)}, ${(k[3] ?? 0).toFixed(1)}, ${Math.hypot(cx - (k[2] ?? 0), cy - (k[3] ?? 0)).toFixed(1)} px apart`
          : null,
      ),
    distortionLine(v.distortion) +
      phone(own.distortion ? own.distortion.map((d) => d.toFixed(4)).join(", ") : null),
    v.testViews > 0
      ? `Views: ${v.views - v.testViews} to calibrate, ${v.testViews} to test`
      : `Views: ${v.views}`,
  ];
  if (v.testViews > 0 && v.fitErrorPx !== null) {
    lines.push(`Fit to the views calibrated with: ${formatError(v.fitErrorPx)}`);
  }
  const imu = v.imu;
  if (!imu) return lines;
  lines.push(axesLine(imu.transform));
  if (imu.phoneDiffDeg !== null) {
    lines.push(`Against the phone's rotation: ${imu.phoneDiffDeg.toFixed(1)}° apart`);
  } else if (reports && !own.transform) {
    lines.push("Against the phone's rotation: not reported");
  }
  const ownCm = own.transform ? placeCm(own.transform) : null;
  const ownPlace = ownCm?.some((v) => v !== 0)
    ? `${ownCm.map((v) => v.toFixed(1)).join(", ")} cm`
    : null;
  lines.push(
    (imu.distanceMeasured
      ? placeLine(imu.transform)
      : "Camera from IMU: distance not found – shift the phone further, to and fro") +
      phone(ownPlace),
    `Time offset: ${imu.timeOffsetMs.toFixed(1)} ms` + phone(null),
  );
  if (imu.squareM !== null) lines.push(`Board squares: ${(imu.squareM * 1000).toFixed(1)} mm`);
  return lines;
}

/** The camera's place from the IMU, in cm. */
const placeCm = (transform: readonly (readonly number[])[]): number[] =>
  [0, 1, 2].map((r) => (transform[r]?.[3] ?? 0) * 100);

const placeLine = (transform: readonly (readonly number[])[]): string =>
  `Camera from IMU: ${placeCm(transform)
    .map((v) => v.toFixed(1))
    .join(", ")} cm`;

/** The camera's place from the IMU as the phone reports it; zero if it doesn't (or not from the IMU). */
const distanceLine = (transform: readonly (readonly number[])[]): string =>
  placeCm(transform).every((v) => v === 0) ? "Camera from IMU: not reported" : placeLine(transform);

const reportsNothing = (o: OwnValues): boolean => !o.intrinsics && !o.distortion && !o.transform;

/** What the phone itself reports, a line each; what it doesn't report is named too. Nothing if it reports nothing. */
export function ownValues(o: OwnValues): string[] {
  if (reportsNothing(o)) return [];
  return [
    ...(o.intrinsics ? lensLines(o.intrinsics) : ["Intrinsics: not reported"]),
    o.distortion ? distortionLine(o.distortion) : "Distortion: not reported",
    ...(o.transform
      ? [axesLine(o.transform), distanceLine(o.transform)]
      : ["Camera to IMU: not reported"]),
  ];
}

/** Below "Phone's own values" on the settings page: whether recordings can do with them. */
export function ownValuesDetail(o: OwnValues): string {
  if (o.intrinsics) return TEXT.ownValuesDetail;
  return reportsNothing(o) ? TEXT.noOwnValues : TEXT.noOwnIntrinsics;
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
 * one or the phone's own values, or none if the phone reports no lens values either.
 */
export function recordingCalibration(s: AppState): string {
  const chosen = chosenCalibration(s);
  if (chosen) return `Calibration: ${chosen.name}`;
  return `Calibration: ${s.measurements.camera.own.intrinsics ? "phone's own values" : "none"}`;
}

/** Below this error a calibration is good; up to USABLE_ERROR_PX it will do. */
export const GOOD_ERROR_PX = 0.5;
export const USABLE_ERROR_PX = 1;

/** A calibration that was worked out, in a headline and what is known about it. */
export function resultSummary(
  r: CalibrationResult,
  own: OwnValues = NOTHING_OWN,
): { verdict: string; facts: string[] } {
  const verdict =
    r.errorPx < GOOD_ERROR_PX
      ? "Good calibration"
      : r.errorPx < USABLE_ERROR_PX
        ? "Usable calibration"
        : "Poor calibration – better try again";
  const on = r.values.testViews > 0 ? " on the test views" : "";
  const facts = [`Accuracy: ${formatError(r.errorPx)}${on} (below ${GOOD_ERROR_PX} is good)`];
  if (r.ownErrorPx !== null)
    facts.push(`With the phone's own values: ${formatError(r.ownErrorPx)}`);
  facts.push(...calibrationValues(r.values, own));
  if (r.imuProblem) facts.push(TEXT.imuProblem[r.imuProblem]);
  facts.push(...(r.comparison ?? []));
  return { verdict, facts };
}

/**
 * What to do, on the calibration page. A function, not part of TEXT, because it names numbers
 * from state.ts, which itself needs this module first.
 */
export const calibrationSteps = (): string[] => [
  "Print the board. Tape it flat to a table or a wall.",
  "Tap Camera, or Camera and IMU. Hold the phone about 30 cm from the board.",
  "Hold still until the count goes up. Then move to a new spot.",
  `Repeat ${CALIBRATION_VIEWS} times: near, far, tilted, and with the board at the picture's edges.`,
  `Camera and IMU only: before you start, measure a square and enter its size. When the ${CALIBRATION_MOTION_MS / 1000}-second countdown starts, hold still for ${CALIBRATION_STILL_MS / 1000} seconds, then keep moving with the board in view: turn the phone about each axis and shift it to and fro, briskly but smoothly. If the dots go, slow down.`,
  "Name the calibration and tap Save.",
];

export const SETTINGS = {
  imu: { name: "IMU", detail: "Gyroscope and accelerometer" },
  gps: { name: "GPS", detail: "Position, about once a second" },
} as const;

export const TEXT = {
  pageTitle: {
    status: "Status",
    settings: "Settings",
    recordings: "Recordings",
    calibration: "New calibration",
  },
  settingsFootnote: "The camera is always recorded.",
  showFolder: "Show folder",
  share: "Share",
  folder: "Folder",
  delete: "Delete",
  recordingDeleted: "Recording deleted",
  undo: "Undo",
  noRecordings: "No recordings yet.",
  dismiss: "Dismiss",
  close: "Close",
  startRecording: "Start recording",
  stopRecording: "Stop recording",
  calibration: "Camera calibration",
  ownValues: "Phone's own values",
  ownValuesDetail: "As the phone reports them",
  noOwnValues: "This phone reports none",
  noOwnIntrinsics: "This phone reports no intrinsics",
  newCalibration: "Calibrate",
  import: "Import",
  deleteCalibration: "Delete calibration",
  deleteCalibrationQuestion: "Delete this calibration? Recordings made with it keep their values.",
  keep: "Keep",
  printBoard: "Print board",
  startCamera: "Camera",
  startCameraAndImu: "Camera and IMU",
  boardSquare: "Square size (mm)",
  finishCalibration: "Finish calibration",
  boardSight: {
    none: "Point the camera at the board",
    moving: "Hold still",
    seen: "Now another place or angle",
  },
  holdStill: "Hold still",
  keepMoving: "Keep moving: turn and shift the phone",
  keepInView: "Board lost: slow down, keep it in view",
  moveAgain: "Move again",
  imuProblem: {
    fewFrames:
      "Camera to IMU: not found. The board was seen in too few frames: move slower and keep it in view.",
    littleTurning:
      "Camera to IMU: not found. Turn the phone more, each way: tilt it, swing it and twist it.",
    noMatch:
      "Camera to IMU: not found. The camera and the motion sensors didn't agree: move more smoothly.",
  },
  computing: "Working it out…",
  calibrationName: "Name",
  save: "Save",
  discard: "Discard",
  calibrationFailed: "Calibration failed – try again with more varied views",
  importFailed: "That file isn't a calibration of this camera",
  status: {
    ok: "Status: all fine",
    warning: "Status: recording degraded",
    error: "Status: cannot record",
  },
} as const;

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
