/**
 * The app's state and everything that changes it.
 *
 * `update` is a pure function from (state, event, context) to the next state. It holds every rule
 * of behaviour.md that isn't about looks: when a page may open, what the record button does,
 * when a card appears and goes. The platforms implement the same transitions; the scenario tests
 * in state.test.ts are the ones they should port.
 */

import { issues, storageFull, TEXT } from "./content.ts";
import {
  cameraInUse,
  cameraName,
  usable,
  type Camera,
  type CameraCapabilities,
  type CameraSetting,
} from "./cameras.ts";
import { rateInUse, type FrameRate, type FrameRateSetting, type MainsHz } from "./frame-rate.ts";

/** "calibration" opens from the settings page, not from a drop of its own. */
export type PageId = "status" | "recordings" | "settings" | "calibration";
export type DropId = "status" | "recordings" | "settings" | "shutter";
export type CameraAccess = "granted" | "denied" | "busy";
export type Access = "granted" | "denied";
/** Location also has a system-wide switch, separate from the app's permission. */
export type LocationAccess = Access | "off";
export type Sensor = "camera" | "imu" | "gps";
export type Level = "warning" | "error";

export interface Permissions {
  readonly camera: CameraAccess;
  /** Motion sensors (IMU). */
  readonly motion: Access;
  readonly location: LocationAccess;
}

/**
 * What the user turned on and chose. The camera is always recorded. `calibration` is the saved
 * calibration recordings carry, or null for the phone's own values. `boardSquareMm` is the board's
 * square as measured on the print, for calibrating the camera and the IMU.
 */
export interface Settings {
  /** What the user asked for; the camera in use may differ (see cameras.ts). */
  readonly camera: CameraSetting;
  readonly imu: boolean;
  readonly gps: boolean;
  /** What the user asked for; the rate in use may differ (see frame-rate.ts). */
  readonly frameRate: FrameRateSetting;
  readonly calibration: string | null;
  readonly boardSquareMm: number;
}

/** The settings that are switches. */
export type Toggle = "autoCamera" | "autoFrameRate" | "imu" | "gps";

export const toggleOn = (on: Settings, t: Toggle): boolean =>
  t === "autoCamera"
    ? on.camera === "auto"
    : t === "autoFrameRate"
      ? on.frameRate === "auto"
      : on[t];

/** A frame of a recording, used as its thumbnail: a crop of a feed image. */
export interface Thumbnail {
  readonly feed: string;
  /** Centre of the crop, 0–1 across the image. */
  readonly x: number;
  readonly y: number;
  /** How far the crop is zoomed in, 1 = whole image. */
  readonly zoom: number;
}

export interface Recording {
  readonly id: string;
  /** On the web: the zip has been downloaded at least once. Undefined in the native apps. */
  readonly downloaded?: boolean;
  /** Wall-clock start, ms since the epoch. */
  readonly startedAt: number;
  readonly durationMs: number;
  readonly sizeBytes: number;
  readonly thumbnail: Thumbnail;
}

/** What the sensors deliver, as measured. The status page shows these. */
export interface Measurements {
  /** Every camera of the device, as reported and checked (see cameras.ts). */
  readonly cameras: readonly Camera[];
  /**
   * The camera in use, as measured; its capabilities are those of every camera unless a camera
   * says otherwise (see `cameraCapabilities`).
   */
  readonly camera: CameraCapabilities & {
    readonly height: number;
    /** Frames per second as measured. */
    readonly fps: number;
    /** What the phone itself reports about this lens. */
    readonly own: OwnValues;
  };
  /**
   * `onCameraClock`: the IMU's timestamps are on the camera's clock, or the recorder can convert
   * them onto it. If not, the dataset format allows no IMU data, so the recording is camera only.
   */
  readonly imu: {
    /** The phone has a gyroscope and an accelerometer. */
    readonly available: boolean;
    readonly rateHz: number;
    readonly onCameraClock: boolean;
    /** Uncalibrated (raw) sensors, not the platform's bias-corrected ones. */
    readonly raw: boolean;
    /** The values come rounded (browsers round them to 0.1). */
    readonly rounded: boolean;
    /** Each sample carries its own timestamp, or only when it arrived. */
    readonly sampleTiming: "sample" | "arrival";
  };
  /** `accuracyM` is null until the first fix. */
  readonly gps: { readonly accuracyM: number | null; readonly intervalS: number };
  readonly freeBytes: number;
  /**
   * The browser keeps the stored recordings until they're deleted (persistent storage). Always
   * true in the native apps.
   */
  readonly storageKept: boolean;
  /** Bytes written per second of recording, at the rate in use. */
  readonly dataRate: number;
  /** The local power grid, guessed from the country. Never shown. */
  readonly mainsHz: MainsHz;
}

/** What the phone itself reports about the lens that records; each part null if it reports none. */
export interface OwnValues {
  /** fx, fy, cx, cy, in pixels. Without them a recording needs a calibration. */
  readonly intrinsics: readonly number[] | null;
  /** In the radtan model. */
  readonly distortion: readonly number[] | null;
  /** T_imu_camera, 4 × 4 by rows. */
  readonly transform: readonly (readonly number[])[] | null;
}

/** How the camera sits to the IMU, as a calibration found it. */
export interface ImuValues {
  /** T_imu_camera, 4 × 4 by rows: p_imu = T · p_camera. Its translation is zero unless `distanceMeasured`. */
  readonly transform: readonly (readonly number[])[];
  /** The offset between the camera's clock and the IMU's, in ms. */
  readonly timeOffsetMs: number;
  /** False if the motion told the rotation but not the distance. */
  readonly distanceMeasured: boolean;
  /** The size of the board's squares as measured on the print, in metres. */
  readonly squareM: number | null;
  /**
   * How far the rotation is from the one the phone itself reports, in degrees; null if it reports
   * none. Both are of the same phone, so more than a degree or two means one of them is wrong.
   */
  readonly phoneDiffDeg: number | null;
}

/** What a calibration found, to show. */
export interface CalibrationValues {
  /** The lens model: "radtan" or "equidistant". */
  readonly model: string;
  /** fx, fy, cx, cy, in pixels. */
  readonly intrinsics: readonly number[];
  readonly distortion: readonly number[];
  /** The number of views taken for it. */
  readonly views: number;
  /** Of those, the views kept out of the fit, on which its error is measured; 0 if none were. */
  readonly testViews: number;
  /** Its reprojection error on the views it was fitted to, in pixels. */
  readonly fitErrorPx: number | null;
  /** Null if it wasn't looked for (no usable IMU), or wasn't found. */
  readonly imu: ImuValues | null;
}

/** A saved calibration of the camera that records. */
export interface Calibration {
  readonly id: string;
  readonly name: string;
  /** Wall-clock time it was made, ms since the epoch. */
  readonly createdAt: number;
  /** Its reprojection error, in pixels: on the views kept out of the fit, if any were. */
  readonly errorPx: number;
  readonly values: CalibrationValues;
}

/** What the camera sees of the calibration board. */
export type BoardSight = "none" | "moving" | "seen";

/**
 * A calibration in progress, in three stages: still views of the board are collected; then, if
 * it is `withImu` and the IMU can be used, the phone is moved about for a while, from
 * `movingSince`, held `still` at first; then, once `computing`, the values are worked out.
 */
export interface Calibrating {
  readonly startedAt: number;
  /** Chosen at Start: the camera and the IMU, not the camera alone. */
  readonly withImu: boolean;
  readonly views: number;
  readonly sight: BoardSight;
  readonly movingSince: number | null;
  /** The first CALIBRATION_STILL_MS of moving about: the phone is held still, for the IMU's bias and gravity. */
  readonly still: boolean;
  readonly computing: boolean;
  /** Only the moving about is done again: this is the result so far, which comes back if it is given up. */
  readonly redoOf: CalibrationResult | null;
}

/** Why moving the phone about didn't tell how the camera sits to the IMU. */
export type ImuProblem = "fewFrames" | "littleTurning" | "noMatch";

/** A calibration worked out and waiting to be named and saved. */
export interface CalibrationResult {
  readonly errorPx: number;
  /** The error of the phone's own values on the same views, if it reports any. */
  readonly ownErrorPx: number | null;
  readonly values: CalibrationValues;
  /** The phone was moved about to find how the camera sits to the IMU. */
  readonly moved: boolean;
  /** If that told nothing of the IMU, why. */
  readonly imuProblem: ImuProblem | null;
  /**
   * While camera–IMU methods are tried out: lines setting what was found against the phone's own
   * values and against the other methods, shown after the rest.
   */
  readonly comparison?: readonly string[];
}

export interface Card {
  readonly id: number;
  readonly level: Level;
  readonly text: string;
  readonly shownAt: number;
  /** Errors stay until dismissed; warnings go after a while. */
  readonly sticky: boolean;
  /**
   * A card with a button in place of the cross: "intro" is the web's first-time card (Got it),
   * "download" offers the recording that just stopped (Download).
   */
  readonly kind?: "intro" | "download";
  /** The recording a "download" card offers. */
  readonly recordingId?: string;
}

/** What only the web version has. Null in the native apps. */
export interface Web {
  /** The first-time card was dismissed with Got it, in this browser. Remembered. */
  readonly introDismissed: boolean;
  /**
   * What the user can do to get persistent storage: allow it when the browser asks (Firefox),
   * install the page as an app (Chrome), or nothing.
   */
  readonly keepFix: "allow" | "install" | null;
  /** Safari on a computer, or any browser on iPhone and iPad (all WebKit): not supported yet. */
  readonly unsupported: "safari" | "webkit" | null;
}

export interface Page {
  readonly id: PageId;
  /** "closing" lasts motion.page.closeDuration; the drops already fly back meanwhile. */
  readonly phase: "open" | "closing";
  readonly since: number;
  /**
   * On the recordings page, the recording whose actions are shown; on the settings page, the
   * calibration whose deletion is asked about.
   */
  readonly selected: string | null;
}

export interface ActiveRecording {
  readonly startedAt: number;
  /** Wall-clock start, ms since the epoch. */
  readonly startedWall: number;
  /** Free storage when the recording started. It can never grow past this. */
  readonly startFree: number;
  /** The camera it records with, kept until it stops whatever the settings or cameras do. */
  readonly cameraId: string | null;
}

/** A recording deleted a moment ago, which can still be brought back. */
export interface Deleted {
  readonly recording: Recording;
  readonly at: number;
}

export interface AppState {
  readonly permissions: Permissions;
  readonly settings: Settings;
  readonly measurements: Measurements;
  readonly recordings: readonly Recording[];
  readonly recording: ActiveRecording | null;
  /** Saved calibrations that fit the camera, newest first. */
  readonly calibrations: readonly Calibration[];
  readonly calibrating: Calibrating | null;
  readonly calibrationResult: CalibrationResult | null;
  readonly page: Page | null;
  readonly card: Card | null;
  /**
   * Deleting hides a recording first; its files go once this is cleared without an undo (on
   * the next delete, after motion.recordings.undoWindow, or when the page closes).
   */
  readonly deleted: Deleted | null;
  readonly nextId: number;
  readonly web: Web | null;
}

export type AppEvent =
  /** Tap on a drop on the main screen, or on the close button it became. */
  | { readonly type: "tapDrop"; readonly drop: PageId }
  | { readonly type: "tapShutter" }
  /** A fix that leads to another page: the open page gives way to it. */
  | { readonly type: "openPage"; readonly page: PageId }
  /** The platform's back: Android back gesture or button, browser back, Escape. */
  | { readonly type: "back" }
  /** The fix on a pinned problem or on the camera message: Allow, Grant access, Retry. */
  | { readonly type: "requestAccess"; readonly sensor: Sensor }
  /** The fix for storage the browser may clear: Allow (its prompt) or Install. */
  | { readonly type: "keepStorage" }
  /** Download on a recording, or on the card after a recording stops (web). */
  | { readonly type: "downloadRecording"; readonly id: string }
  | { readonly type: "toggleSetting"; readonly setting: Toggle }
  /** Tap on a camera of the camera list: a manual choice. */
  | { readonly type: "pickCamera"; readonly id: string }
  /** Tap on a rate of the frame rate control: a manual choice. */
  | { readonly type: "pickFrameRate"; readonly rate: FrameRate }
  | { readonly type: "selectRecording"; readonly id: string }
  | { readonly type: "deleteRecording"; readonly id: string }
  /** Bring back the recording deleted last, while its undo card is up. */
  | { readonly type: "undoDelete" }
  /** Use this saved calibration for recordings, or with null the phone's own values. */
  | { readonly type: "chooseCalibration"; readonly id: string | null }
  /** The trash on a calibration: asks before deleting; again, takes the question back. */
  | { readonly type: "askDeleteCalibration"; readonly id: string }
  | { readonly type: "deleteCalibration"; readonly id: string }
  /** "Calibrate" on the settings page: opens the calibration page. */
  | { readonly type: "newCalibration" }
  /** "Camera" or "Camera and IMU" on the calibration page: the page closes and views are collected. */
  | { readonly type: "startCalibration"; readonly withImu: boolean }
  /** The square size field on the calibration page holds a size, in mm. */
  | { readonly type: "setBoardSquare"; readonly mm: number }
  /** "Move again" on a result: only the moving about is done again, with the views as they are. */
  | { readonly type: "moveAgain" }
  /** The camera's latest frame: how many views are taken, and what it shows of the board. */
  | { readonly type: "calibrationProgress"; readonly views: number; readonly sight: BoardSight }
  /** The values are worked out; null if the views didn't allow it. */
  | { readonly type: "calibrationComputed"; readonly result: CalibrationResult | null }
  /** A calibration was saved or imported: it is listed and chosen. */
  | { readonly type: "calibrationSaved"; readonly calibration: Calibration }
  /** The file picked to import isn't a calibration of this camera. */
  | { readonly type: "importFailed" }
  | { readonly type: "dismissCard" }
  /** Something outside the app changed: permissions in system settings, the camera got busy. */
  | { readonly type: "permissionsChanged"; readonly permissions: Partial<Permissions> }
  /** The camera's rates changed: a rate failed its check, the settings came from a backup. */
  | { readonly type: "frameRatesChanged"; readonly frameRates: readonly FrameRate[] }
  /** The device's cameras changed: the settings came from a backup made on another phone. */
  | { readonly type: "camerasChanged"; readonly cameras: readonly Camera[] }
  /** The app started in a country on another power grid. */
  | { readonly type: "mainsChanged"; readonly mainsHz: MainsHz }
  | { readonly type: "storageFull" }
  /** The user left the app (home, another app, screen off): a recording stops. */
  | { readonly type: "appClosed" }
  /** Writing the recording failed for another reason than a full storage. */
  | { readonly type: "writeFailed" }
  /** Time passed. */
  | { readonly type: "tick" };

export interface Context {
  /** Monotonic time in ms. */
  readonly now: number;
  /** Wall-clock time, ms since the epoch. */
  readonly wall: number;
  /** Thumbnail for a recording that stops now. */
  readonly thumbnail: Thumbnail;
  readonly timing: Timing;
}

export interface Timing {
  readonly closeDuration: number;
  readonly cardAutoDismiss: number;
  readonly undoWindow: number;
}

export const pageOpen = (s: AppState): boolean => s.page?.phase === "open";

export const canRecord = (s: AppState): boolean =>
  !s.web?.unsupported &&
  s.permissions.camera === "granted" &&
  (s.recording !== null || (!storageFull(s.measurements) && cameraUsable(s)));

/** The camera can do at least one of the frame rates. */
export const cameraUsable = (s: AppState): boolean => {
  const c = camera(s);
  return c !== null && usable(c);
};

/**
 * The camera that records now (see cameras.ts): during a recording the one it started with, else
 * the one the setting and the cameras give. Null on a device without one.
 */
export function camera(s: AppState): Camera | null {
  const id = s.recording?.cameraId;
  const kept = id === undefined ? undefined : s.measurements.cameras.find((c) => c.id === id);
  return kept ?? cameraInUse(s.settings.camera, s.measurements.cameras);
}

/** The capabilities of the camera in use: what all cameras have, with its own differences. */
export const cameraCapabilities = (s: AppState): CameraCapabilities => ({
  ...s.measurements.camera,
  ...camera(s)?.capabilities,
});

/** The rates the camera in use can do. */
export const cameraRates = (s: AppState): readonly FrameRate[] => camera(s)?.frameRates ?? [];

/** The record button does something: it records, or ends a calibration. */
export const shutterEnabled = (s: AppState): boolean => s.calibrating !== null || canRecord(s);

/** Whether the platform's back does something here; if not, it leaves the app as usual. */
export const handlesBack = (s: AppState): boolean => pageOpen(s) || s.calibrating !== null;

/** The saved calibration recordings carry, or null for the phone's own values. */
export const chosenCalibration = (s: AppState): Calibration | null =>
  s.calibrations.find((c) => c.id === s.settings.calibration) ?? null;

/** Views a calibration is worked out from: it ends by itself at this many. */
export const CALIBRATION_VIEWS = 30;

/** Ended by hand, a calibration is worked out from at least this many views; with fewer it is dropped. */
export const CALIBRATION_MIN_VIEWS = 15;

/** How long the phone is moved about for the camera–IMU calibration, in ms. */
export const CALIBRATION_MOTION_MS = 60_000;

/** Of that, how long it is held still at first, in ms. */
export const CALIBRATION_STILL_MS = 3_000;

/** The board's squares as printed on A4 at their size, in mm, until measured. */
export const BOARD_SQUARE_MM = 35;

/** The IMU's samples can be set against the camera's frames: it is on, there, allowed, and on the camera's clock. */
export const imuUsable = (s: AppState): boolean =>
  s.settings.imu &&
  s.measurements.imu.available &&
  s.permissions.motion === "granted" &&
  s.measurements.imu.onCameraClock;

/** The drop a page belongs to: it becomes the page's close button. */
export const pageDrop = (id: PageId): Exclude<DropId, "shutter"> =>
  id === "calibration" ? "settings" : id;

export function update(s: AppState, e: AppEvent, ctx: Context): AppState {
  const next = apply(s, e, ctx);
  return next === s ? s : announce(s, retime(next), ctx);
}

/** The rate the camera records at now. */
export const frameRate = (s: AppState): FrameRate | null =>
  rateInUse(s.settings.frameRate, cameraRates(s), s.measurements.mainsHz);

/**
 * A new rate in use: the camera restarts with it and delivers that many frames, and the data
 * written per second scales with them. Never during a recording, which keeps the rate it started
 * with; a change found meanwhile takes effect when it stops.
 */
function retime(s: AppState): AppState {
  const to = frameRate(s);
  const m = s.measurements;
  if (s.recording || to === null || to === m.camera.fps) return s;
  return {
    ...s,
    measurements: {
      ...m,
      camera: { ...m.camera, fps: to },
      dataRate: Math.round((m.dataRate * to) / m.camera.fps),
    },
  };
}

/**
 * A new problem shows once as a warning card. Not while a page is open (the status page lists
 * every problem), and never over an error card that waits to be dismissed.
 */
function announce(before: AppState, after: AppState, ctx: Context): AppState {
  if (after.page || after.card?.sticky) return after;
  // A problem that got worse (storage: low, then full) counts as new, and so does another
  // problem of the same sensor (the camera: a manual rate, then a chosen camera that's gone).
  const key = (i: { id: string; level: Level; title: string }) => `${i.id}:${i.level}:${i.title}`;
  const known = new Set(issues(before).map(key));
  const fresh = issues(after).find((i) => !known.has(key(i)) && i.card);
  // Errors stay until dismissed; warnings go on their own.
  return fresh?.card
    ? withCard(after, fresh.level, fresh.card, ctx.now, fresh.level === "error")
    : after;
}

function apply(s: AppState, e: AppEvent, ctx: Context): AppState {
  switch (e.type) {
    case "tapDrop":
      if (s.recording || s.calibrating) return s;
      if (s.page?.phase === "open") return close(s, ctx);
      return {
        ...s,
        card: null,
        page: { id: e.drop, phase: "open", since: ctx.now, selected: null },
      };

    case "back":
      return pageOpen(s) ? close(s, ctx) : stopCalibrating(s, ctx);

    case "openPage":
      // From one page straight to another: no stack, so closing it leads to the main screen.
      if (s.recording || s.calibrating || s.page?.id === e.page) return s;
      return {
        ...forget(s),
        calibrationResult: null,
        card: null,
        page: { id: e.page, phase: "open", since: ctx.now, selected: null },
      };

    case "tapShutter":
      if (pageOpen(s)) return s;
      if (s.calibrating) return nextStage(s, s.calibrating, ctx);
      if (!canRecord(s)) return s;
      return s.recording
        ? stopRecording(s, ctx, null)
        : {
            ...s,
            card: null,
            recording: {
              startedAt: ctx.now,
              startedWall: ctx.wall,
              startFree: s.measurements.freeBytes,
              cameraId: camera(s)?.id ?? null,
            },
          };

    case "keepStorage":
      // The mock is granted at once. The browser may say no, and then nothing changes.
      return s.measurements.storageKept
        ? s
        : { ...s, measurements: { ...s.measurements, storageKept: true } };

    case "downloadRecording": {
      if (!s.recordings.some((r) => r.id === e.id)) return s;
      return {
        ...s,
        recordings: s.recordings.map((r) => (r.id === e.id ? { ...r, downloaded: true } : r)),
        card: s.card?.kind === "download" && s.card.recordingId === e.id ? null : s.card,
      };
    }

    case "requestAccess": {
      // The mock grants at once. The apps ask the system and report back with permissionsChanged.
      const key = e.sensor === "imu" ? "motion" : e.sensor === "gps" ? "location" : "camera";
      return { ...s, permissions: { ...s.permissions, [key]: "granted" } };
    }

    case "toggleSetting": {
      if (e.setting === "autoCamera") {
        // Off keeps the camera in use, now as a manual choice, like the frame rate.
        const used = camera(s);
        const choice: CameraSetting =
          s.settings.camera === "auto" && used
            ? { id: used.id, name: cameraName(used, s.measurements.cameras) }
            : "auto";
        return { ...s, settings: { ...s.settings, camera: choice } };
      }
      if (e.setting !== "autoFrameRate") {
        return { ...s, settings: { ...s.settings, [e.setting]: !s.settings[e.setting] } };
      }
      // Off keeps the rate in use, now as a manual choice, so nothing changes until one is picked.
      const choice: FrameRateSetting =
        s.settings.frameRate === "auto" ? (frameRate(s) ?? "auto") : "auto";
      return { ...s, settings: { ...s.settings, frameRate: choice } };
    }

    case "pickCamera": {
      // Only cameras that can record take taps, and only while automatic is off.
      const all = s.measurements.cameras;
      const picked = all.find((c) => c.id === e.id);
      if (s.settings.camera === "auto" || !picked || !usable(picked)) return s;
      const choice = { id: picked.id, name: cameraName(picked, all) };
      if (s.settings.camera.id === choice.id && s.settings.camera.name === choice.name) return s;
      return { ...s, settings: { ...s.settings, camera: choice } };
    }

    case "pickFrameRate":
      // Only rates the camera can do take taps, and only while automatic is off.
      if (s.settings.frameRate === "auto" || !cameraRates(s).includes(e.rate)) {
        return s;
      }
      return s.settings.frameRate === e.rate
        ? s
        : { ...s, settings: { ...s.settings, frameRate: e.rate } };

    case "frameRatesChanged": {
      const used = camera(s);
      if (!used) return s;
      const cameras = s.measurements.cameras.map((c) =>
        c.id === used.id ? { ...c, frameRates: e.frameRates } : c,
      );
      return { ...s, measurements: { ...s.measurements, cameras } };
    }

    case "camerasChanged":
      return { ...s, measurements: { ...s.measurements, cameras: e.cameras } };

    case "mainsChanged":
      return { ...s, measurements: { ...s.measurements, mainsHz: e.mainsHz } };

    case "selectRecording": {
      if (s.page?.id !== "recordings") return s;
      const selected = s.page.selected === e.id ? null : e.id;
      return { ...s, page: { ...s.page, selected } };
    }

    case "deleteRecording": {
      const gone = s.recordings.find((r) => r.id === e.id);
      if (!gone) return s;
      return {
        ...forget(s),
        recordings: s.recordings.filter((r) => r.id !== e.id),
        page: s.page && { ...s.page, selected: null },
        deleted: { recording: gone, at: ctx.now },
      };
    }

    case "undoDelete": {
      if (!s.deleted) return s;
      const back = s.deleted.recording;
      // Newest first, as always: it goes back where it was.
      const recordings = [...s.recordings, back].sort((a, b) => b.startedAt - a.startedAt);
      return { ...s, recordings, deleted: null };
    }

    case "chooseCalibration":
      return e.id !== null && !s.calibrations.some((c) => c.id === e.id)
        ? s
        : { ...s, settings: { ...s.settings, calibration: e.id } };

    case "askDeleteCalibration": {
      if (s.page?.id !== "settings") return s;
      const selected = s.page.selected === e.id ? null : e.id;
      return { ...s, page: { ...s.page, selected } };
    }

    case "deleteCalibration":
      return withCalibrations(
        s,
        s.calibrations.filter((c) => c.id !== e.id),
      );

    case "newCalibration":
      return pageOpen(s) && s.page?.id === "settings"
        ? { ...s, page: { id: "calibration", phase: "open", since: ctx.now, selected: null } }
        : s;

    case "startCalibration":
      return pageOpen(s) &&
        s.page?.id === "calibration" &&
        !s.calibrationResult &&
        s.permissions.camera === "granted"
        ? {
            ...close(s, ctx),
            calibrating: {
              startedAt: ctx.now,
              withImu: e.withImu,
              views: 0,
              sight: "none",
              movingSince: null,
              still: false,
              computing: false,
              redoOf: null,
            },
          }
        : s;

    case "setBoardSquare":
      return e.mm > 0 && Number.isFinite(e.mm)
        ? { ...s, settings: { ...s.settings, boardSquareMm: e.mm } }
        : s;

    case "moveAgain": {
      const result = s.calibrationResult;
      if (!pageOpen(s) || s.page?.id !== "calibration" || !result?.moved || !imuUsable(s)) return s;
      return {
        ...close(s, ctx),
        calibrating: {
          startedAt: ctx.now,
          withImu: true,
          views: result.values.views,
          sight: "none",
          movingSince: ctx.now,
          still: true,
          computing: false,
          redoOf: result,
        },
      };
    }

    case "calibrationProgress": {
      if (!s.calibrating || s.calibrating.computing) return s;
      // While the phone is moved about no views are taken any more.
      if (s.calibrating.movingSince !== null) {
        return { ...s, calibrating: { ...s.calibrating, sight: e.sight } };
      }
      const next: Calibrating = { ...s.calibrating, views: e.views, sight: e.sight };
      return e.views >= CALIBRATION_VIEWS ? nextStage(s, next, ctx) : { ...s, calibrating: next };
    }

    case "calibrationComputed":
      if (!s.calibrating?.computing) return s;
      if (!e.result) {
        return withCard(
          { ...s, calibrating: null },
          "warning",
          TEXT.calibrationFailed,
          ctx.now,
          false,
        );
      }
      return {
        ...s,
        calibrating: null,
        calibrationResult: e.result,
        card: null,
        page: { id: "calibration", phase: "open", since: ctx.now, selected: null },
      };

    case "calibrationSaved": {
      const calibrations = [
        ...s.calibrations.filter((c) => c.id !== e.calibration.id),
        e.calibration,
      ];
      calibrations.sort((a, b) => b.createdAt - a.createdAt);
      return {
        ...s,
        calibrations,
        settings: { ...s.settings, calibration: e.calibration.id },
        calibrationResult: null,
        page: pageOpen(s)
          ? { id: "settings", phase: "open", since: ctx.now, selected: null }
          : s.page,
      };
    }

    case "importFailed":
      // A card is only seen on the main screen, so the page gives way to it.
      return withCard(close(s, ctx), "warning", TEXT.importFailed, ctx.now, false);

    case "dismissCard":
      if (!s.card) return s;
      // Got it on the first-time card is remembered; opening a page only puts it away for now.
      return s.card.kind === "intro" && s.web
        ? { ...s, card: null, web: { ...s.web, introDismissed: true } }
        : { ...s, card: null };

    case "permissionsChanged": {
      const next: AppState = { ...s, permissions: { ...s.permissions, ...e.permissions } };
      if (next.recording && !canRecord(next)) {
        return stopRecording(next, ctx, "Recording stopped: camera lost.");
      }
      return next.permissions.camera === "granted" ? next : stopCalibrating(next, ctx);
    }

    case "storageFull": {
      // Something else filled the storage: what was written so far stays, nothing more fits.
      if (!s.recording) return { ...s, measurements: { ...s.measurements, freeBytes: 0 } };
      return stopRecording(s, ctx, "Recording stopped: storage full.", true);
    }

    case "appClosed":
      return stopCalibrating(stopRecording(s, ctx, "Recording stopped: app closed."), ctx);

    case "writeFailed":
      return stopRecording(s, ctx, "Recording stopped: can't write to storage.");

    case "tick": {
      let next = s.recording ? recordingTick(s, ctx) : s;
      if (s.page?.phase === "closing" && ctx.now - s.page.since >= ctx.timing.closeDuration) {
        next = { ...next, page: null };
      }
      if (s.card && !s.card.sticky && ctx.now - s.card.shownAt >= ctx.timing.cardAutoDismiss) {
        next = { ...next, card: null };
      }
      if (s.deleted && ctx.now - s.deleted.at >= ctx.timing.undoWindow) next = forget(next);
      const c = next.calibrating;
      const moving = c?.movingSince ?? null;
      if (c && moving !== null && ctx.now - moving >= CALIBRATION_MOTION_MS) {
        next = nextStage(next, c, ctx);
      } else if (c?.still && moving !== null && ctx.now - moving >= CALIBRATION_STILL_MS) {
        next = { ...next, calibrating: { ...c, still: false } };
      }
      return next;
    }
  }
}

/** Closing the calibration page drops a result that wasn't saved. */
function close(s: AppState, ctx: Context): AppState {
  return s.page
    ? {
        ...forget(s),
        page: { ...s.page, phase: "closing", since: ctx.now },
        calibrationResult: null,
      }
    : s;
}

/**
 * A calibration that is given up: its views are dropped. If only the moving about was done again,
 * the result so far comes back instead.
 */
function stopCalibrating(s: AppState, ctx: Context): AppState {
  if (!s.calibrating) return s;
  const result = s.calibrating.redoOf;
  if (!result) return { ...s, calibrating: null };
  return {
    ...s,
    calibrating: null,
    calibrationResult: result,
    card: null,
    page: { id: "calibration", phase: "open", since: ctx.now, selected: null },
  };
}

/**
 * A stage of the calibration ends, by itself or by the record button. After the views, with
 * enough of them, the phone is moved about if the camera and the IMU were chosen and the IMU can
 * be used; then the values are worked out. With too few views it was for nothing.
 */
function nextStage(s: AppState, c: Calibrating, ctx: Context): AppState {
  if (c.computing) return s;
  if (c.views < CALIBRATION_MIN_VIEWS) return { ...s, calibrating: null };
  return c.movingSince === null && c.withImu && imuUsable(s)
    ? { ...s, calibrating: { ...c, movingSince: ctx.now, still: true, sight: "none" } }
    : { ...s, calibrating: { ...c, computing: true, still: false } };
}

/** The saved calibrations changed: one that is gone can't stay chosen, nor be asked about. */
function withCalibrations(s: AppState, calibrations: readonly Calibration[]): AppState {
  const kept = (id: string | null) => (calibrations.some((c) => c.id === id) ? id : null);
  return {
    ...s,
    calibrations,
    settings: { ...s.settings, calibration: kept(s.settings.calibration) },
    page: s.page?.id === "settings" ? { ...s.page, selected: kept(s.page.selected) } : s.page,
  };
}

/** The deleted recording can't come back any more: its files go and its space is free. */
function forget(s: AppState): AppState {
  if (!s.deleted) return s;
  const freeBytes = s.measurements.freeBytes + s.deleted.recording.sizeBytes;
  return { ...s, deleted: null, measurements: { ...s.measurements, freeBytes } };
}

/**
 * The recording whose files go now: it was deleted, and has neither come back nor can any more.
 * The apps delete its files when this is not null.
 */
export function forgotten(before: AppState, after: AppState): string | null {
  const gone = before.deleted?.recording.id;
  if (gone === undefined || after.deleted?.recording.id === gone) return null;
  return after.recordings.some((r) => r.id === gone) ? null : gone;
}

/** The longest the recording can run before it fills the storage, in ms. */
const capacityMs = (r: ActiveRecording, m: Measurements): number =>
  (r.startFree / m.dataRate) * 1000;

/** Bytes written after `ms` of recording. */
const written = (ms: number, m: Measurements): number => Math.round((ms / 1000) * m.dataRate);

/**
 * While recording, free storage goes down with every second written, and the recording stops on
 * its own when the storage is full.
 */
function recordingTick(s: AppState, ctx: Context): AppState {
  const r = s.recording;
  if (!r) return s;
  const elapsed = ctx.now - r.startedAt;
  if (elapsed >= capacityMs(r, s.measurements)) {
    return stopRecording(s, ctx, "Recording stopped: storage full.");
  }
  // Whole seconds only, so the state changes once a second rather than every frame.
  const free = r.startFree - written(Math.floor(elapsed / 1000) * 1000, s.measurements);
  return free === s.measurements.freeBytes
    ? s
    : { ...s, measurements: { ...s.measurements, freeBytes: free } };
}

/**
 * Stops cleanly and keeps what was recorded. `reason` makes it an error card. `filledByOthers`
 * means the storage is full whatever this recording wrote.
 */
function stopRecording(
  s: AppState,
  ctx: Context,
  reason: string | null,
  filledByOthers = false,
): AppState {
  const r = s.recording;
  if (!r) return s;
  const m = s.measurements;
  const durationMs = Math.max(0, Math.min(ctx.now - r.startedAt, capacityMs(r, m)));
  const sizeBytes = Math.min(written(durationMs, m), r.startFree);
  const recording: Recording = {
    id: `r${s.nextId}`,
    startedAt: r.startedWall,
    durationMs,
    sizeBytes,
    thumbnail: ctx.thumbnail,
  };
  const next: AppState = {
    ...s,
    recording: null,
    recordings: [s.web ? { ...recording, downloaded: false } : recording, ...s.recordings],
    measurements: { ...m, freeBytes: filledByOthers ? 0 : r.startFree - sizeBytes },
    nextId: s.nextId + 1,
  };
  if (!reason) {
    // The browser may clear it: offer the download at once (behaviour.md, "On the web").
    return s.web && !m.storageKept
      ? withCard(next, "warning", TEXT.downloadCard, ctx.now, false, {
          kind: "download",
          recordingId: recording.id,
        })
      : next;
  }
  const saved = `${reason} ${Math.round(durationMs / 1000)} s saved.`;
  return withCard(next, "error", saved, ctx.now, true);
}

/**
 * The state the app starts in on the web: the first-time card until it was dismissed once. The
 * native apps start without a card.
 */
export function started(s: AppState, now: number): AppState {
  if (!s.web || s.web.introDismissed || s.web.unsupported) return s;
  return withCard(s, "warning", TEXT.introCard, now, true, { kind: "intro" });
}

function withCard(
  s: AppState,
  level: Level,
  text: string,
  now: number,
  sticky: boolean,
  extra: Pick<Card, "kind" | "recordingId"> = {},
): AppState {
  return {
    ...s,
    card: { id: s.nextId, level, text, shownAt: now, sticky, ...extra },
    nextId: s.nextId + 1,
  };
}
