/**
 * The app's state and everything that changes it.
 *
 * `update` is a pure function from (state, event, context) to the next state. It holds every rule
 * of behaviour.md that isn't about looks: when a page may open, what the record button does,
 * when a card appears and goes. The platforms implement the same transitions; the scenario tests
 * in state.test.ts are the ones they should port.
 */

import {
  hotspotText,
  issues,
  pairedText,
  localNetworkText,
  pairText,
  storageFull,
  TEXT,
  waitingText,
} from "./content.ts";
import {
  cameraInUse,
  cameraName,
  usable,
  type Camera,
  type CameraCapabilities,
  type CameraSetting,
} from "./cameras.ts";
import { rateInUse, type FrameRate, type FrameRateSetting } from "./frame-rate.ts";
import {
  exposureMs,
  fitsFrame,
  heldExposureMs,
  phoneExposes,
  ratesFitting,
  type ExposureChoice,
  type ExposureSetting,
} from "./exposure.ts";
import { gridInUse, type GridSetting, type MainsHz } from "./grid.ts";

/**
 * "calibration" opens from the settings page and "newCalibration" from that one, not from drops of
 * their own: see `parentPage`.
 */
export type PageId = "status" | "recordings" | "settings" | "calibration" | "newCalibration";
export type DropId = "status" | "recordings" | "settings" | "shutter";
export type CameraAccess = "granted" | "denied" | "busy";
export type Access = "granted" | "denied";
/**
 * Network access, which laptops need to fetch recordings and to pair: "denied" while the system
 * can still ask (its dialog), "blocked" once only the app's settings can allow it.
 */
export type NetworkAccess = Access | "blocked";
/** Location also has a system-wide switch, separate from the app's permission. */
export type LocationAccess = Access | "off";
export type Sensor = "camera" | "imu" | "gps";
export type Level = "warning" | "error";

export interface Permissions {
  /**
   * Network access, which laptops need to fetch recordings: the local network permission
   * (Android 17 and later), and network access at all, which the user can turn off too. Granted
   * where the platform doesn't ask for it.
   */
  readonly localNetwork: NetworkAccess;
  readonly camera: CameraAccess;
  /** Motion sensors (IMU). */
  readonly motion: Access;
  readonly location: LocationAccess;
}

/**
 * What the user turned on and chose. The camera is always recorded. `calibrations` is the saved
 * calibration chosen for each camera, by the camera's id, so that switching cameras and back keeps
 * it; a camera without one goes by its factory calibration. `boardSquareMm` is the board's
 * square, for calibrating the camera and the IMU.
 */
export interface Settings {
  /** What the user asked for; the camera in use may differ (see cameras.ts). */
  readonly camera: CameraSetting;
  readonly imu: boolean;
  readonly gps: boolean;
  readonly magnetometer: boolean;
  readonly barometer: boolean;
  /** What the user asked for; the rate in use may differ (see frame-rate.ts). */
  readonly frameRate: FrameRateSetting;
  /** Who decides the exposure, and how (see exposure.ts). */
  readonly exposure: ExposureSetting;
  /** The power grid the exposure times are whole flicker periods of (see grid.ts). */
  readonly grid: GridSetting;
  /** Images as the camera delivered them, rather than as JPEG (about 6 times smaller). */
  readonly losslessImages: boolean;
  readonly calibrations: Readonly<Record<string, string>>;
  readonly boardSquareMm: number;
  readonly boardSquareFrom: BoardSquareFrom;
  /** What a new calibration measures: the camera and the IMU, or the camera alone. Kept for the next one. */
  readonly calibrationWithImu: boolean;
}

/** The settings that are switches. */
export type Toggle =
  "autoCamera" | "autoFrameRate" | "autoGrid" | "imu" | "gps" | "magnetometer" | "barometer";

export const toggleOn = (on: Settings, t: Toggle): boolean =>
  t === "autoCamera"
    ? on.camera === "auto"
    : t === "autoFrameRate"
      ? on.frameRate === "auto"
      : t === "autoGrid"
        ? on.grid === "auto"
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
  /** The paired laptops (their ids) that have fetched and checked it. Native apps only. */
  readonly onLaptops?: readonly string[];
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
  /** The magnetometer's rate as measured; null if the device has none the app can record. */
  readonly magnetometer: { readonly rateHz: number } | null;
  /** The barometer's rate as measured; null if the device has none (many phones don't). */
  readonly barometer: { readonly rateHz: number } | null;
  readonly freeBytes: number;
  /**
   * The browser keeps the stored recordings until they're deleted (persistent storage). Always
   * true in the native apps.
   */
  readonly storageKept: boolean;
  /** Bytes written per second of recording, at the rate in use. */
  readonly dataRate: number;
  /**
   * The local power grid guessed (see guessGrid in grid.ts). Shown only as the grid in use while
   * the grid setting is automatic; where the guess comes from never is.
   */
  readonly mainsHz: MainsHz;
}

/** The factory calibration, as the phone reports it for a camera; each part null if it reports none. */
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
  /** The offset between the camera's clock and the IMU's, in ms; null in an imported factory calibration. */
  readonly timeOffsetMs: number | null;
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
  /** The number of views taken for it; 0 for an imported factory calibration. */
  readonly views: number;
  /** Of those, the views kept out of the fit, on which its error is measured; 0 if none were. */
  readonly testViews: number;
  /** Its reprojection error on the views it was fitted to, in pixels. */
  readonly fitErrorPx: number | null;
  /** Null if it wasn't looked for (no usable IMU), or wasn't found. */
  readonly imu: ImuValues | null;
}

/** A saved calibration. It holds for one camera only. */
export interface Calibration {
  readonly id: string;
  /** The id of its camera. */
  readonly camera: string;
  readonly name: string;
  /** Wall-clock time it was made, ms since the epoch. */
  readonly createdAt: number;
  /**
   * Its reprojection error, in pixels: on the views kept out of the fit, if any were;
   * null for an imported factory calibration, which was measured on no views.
   */
  readonly errorPx: number | null;
  /** The error of the factory calibration on the same views, if the phone reports one. */
  readonly ownErrorPx: number | null;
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
  /** The error of the factory calibration on the same views, if the phone reports one. */
  readonly ownErrorPx: number | null;
  readonly values: CalibrationValues;
  /** The phone was moved about to find how the camera sits to the IMU. */
  readonly moved: boolean;
  /** If that told nothing of the IMU, why. */
  readonly imuProblem: ImuProblem | null;
}

/** A laptop running the hub, paired by its code (behaviour.md, "Laptops"). Native apps only. */
export interface Laptop {
  /** The hub's id, from its pairing code. */
  readonly id: string;
  readonly name: string;
  /** Talking to the app now: it fetched something in the last few seconds. */
  readonly connected: boolean;
  /** Wall-clock time of the last contact, ms since the epoch; null if there was none yet. */
  readonly lastSeen: number | null;
}

/** A recording a laptop is fetching now. */
export interface Sending {
  readonly recordingId: string;
  readonly laptopId: string;
  /** 0–1. */
  readonly fraction: number;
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
   * "download" offers the recording that just stopped (Download), "pair" a laptop's code (Pair),
   * "localNetwork" asks for network access to pair (Allow, or Open settings once only the app's
   * settings can allow it). The pairing cards with a cross:
   * "waiting" for the laptop to reach the phone, "hotspot" when it hasn't, "paired" once it has.
   */
  readonly kind?: "intro" | "download" | "pair" | "waiting" | "hotspot" | "paired" | "localNetwork";
  /** The recording a "download" card offers. */
  readonly recordingId?: string;
  /** The laptop a pairing card is about. */
  readonly laptop?: { readonly id: string; readonly name: string };
  /**
   * The code came from a link opened in another app, not from the feed: the card offering it
   * stays for motion.pairing.openedOfferFor, as no code in view keeps it.
   */
  readonly opened?: boolean;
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
   * On the recordings page, the recording whose actions are shown; on the calibration pages, what
   * shows its details: a saved calibration, a camera's factory calibration (`factoryId`) or RESULT.
   */
  readonly selected: string | null;
  /** On the calibration page, the camera shown in full besides the one in use. */
  readonly camera: string | null;
  /** The selected calibration's deletion is asked about. */
  readonly confirming: boolean;
}

/** `Page.selected` for a camera's factory calibration, and for a result that isn't saved yet. */
export const factoryId = (cameraId: string): string => `own:${cameraId}`;
export const RESULT = "result";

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

/** The pairing code seen last in the feed, so it isn't offered on every frame. */
export interface CodeSeen {
  readonly laptopId: string;
  readonly at: number;
}

export interface AppState {
  readonly permissions: Permissions;
  readonly settings: Settings;
  readonly measurements: Measurements;
  readonly recordings: readonly Recording[];
  readonly recording: ActiveRecording | null;
  /** Saved calibrations of all the phone's cameras, newest first; see `savedCalibrations`. */
  readonly calibrations: readonly Calibration[];
  /**
   * The camera being calibrated, from the new calibration page until its result is saved or
   * dropped. Meanwhile it stands in for the one the settings give (see `camera`).
   */
  readonly calibrationCamera: string | null;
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
  /** Paired laptops, oldest pairing first. Always empty on the web. */
  readonly laptops: readonly Laptop[];
  readonly sending: Sending | null;
  readonly codeSeen: CodeSeen | null;
  /**
   * Pair, Allow or Open settings tapped without network access: allowing it pairs with this
   * laptop, within motion.pairing.allowWithin, even once the card has gone.
   */
  readonly pendingPair: PendingPair | null;
}

export interface PendingPair {
  readonly laptop: LaptopCode;
  readonly at: number;
}

export type AppEvent =
  /** Tap on a drop on the main screen, or on the close button it became. */
  | { readonly type: "tapDrop"; readonly drop: Exclude<DropId, "shutter"> }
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
  /** Tap on a segment of the exposure control. */
  | { readonly type: "pickExposure"; readonly choice: ExposureChoice }
  /** Tap on a segment of the power grid control. */
  | { readonly type: "pickGrid"; readonly mains: MainsHz }
  /** Tap on a segment of the compression control: JPEG or lossless. */
  | { readonly type: "pickImages"; readonly lossless: boolean }
  | { readonly type: "selectRecording"; readonly id: string }
  | { readonly type: "deleteRecording"; readonly id: string }
  /** Bring back the recording deleted last, while its undo card is up. */
  | { readonly type: "undoDelete" }
  /** Use this saved calibration for recordings with its camera. */
  | { readonly type: "chooseCalibration"; readonly id: string }
  /** Use the factory calibration for recordings with this camera. */
  | { readonly type: "chooseFactoryCalibration"; readonly camera: string }
  /** Tap on a camera that isn't in use: shows its calibrations, or hides them again. */
  | { readonly type: "toggleCalibrationCamera"; readonly camera: string }
  /** The chevron of a calibration (or `factoryId`, RESULT): shows its details, or hides them again. */
  | { readonly type: "toggleDetails"; readonly id: string }
  /** Delete in a calibration's details: asks before deleting; again (Keep), takes the question back. */
  | { readonly type: "askDeleteCalibration"; readonly id: string }
  | { readonly type: "deleteCalibration"; readonly id: string }
  /** "Calibrate" below a camera on the calibration page: opens the page that starts one. */
  | { readonly type: "newCalibration"; readonly camera: string }
  /** Tap on a segment of the control on the new calibration page: what to calibrate. */
  | { readonly type: "pickCalibrationKind"; readonly withImu: boolean }
  /** "Start" on the new calibration page: the page closes and views are collected. */
  | { readonly type: "startCalibration"; readonly withImu: boolean }
  /** "Try again" on a poor result: it is dropped, and the page is as before the start. */
  | { readonly type: "tryAgain" }
  /** The square size field on the new calibration page holds a size, in mm. */
  | {
      readonly type: "setBoardSquare";
      readonly mm: number;
      /** Default "user". */
      readonly from?: BoardSquareFrom;
    }
  /** "Move again" on a result: only the moving about is done again, with the views as they are. */
  | { readonly type: "moveAgain" }
  /** The camera's latest frame: how many views are taken, and what it shows of the board. */
  | { readonly type: "calibrationProgress"; readonly views: number; readonly sight: BoardSight }
  /** The values are worked out; null if the views didn't allow it. */
  | { readonly type: "calibrationComputed"; readonly result: CalibrationResult | null }
  /** A calibration was saved or imported: it is listed and chosen. */
  | { readonly type: "calibrationSaved"; readonly calibration: Calibration }
  /** The file picked to import isn't a calibration of a camera of this phone. */
  | { readonly type: "importFailed" }
  | { readonly type: "dismissCard" }
  /** Something outside the app changed: permissions in system settings, the camera got busy. */
  | { readonly type: "permissionsChanged"; readonly permissions: Partial<Permissions> }
  /** The camera's rates changed: a rate failed its check, the settings came from a backup. */
  | { readonly type: "frameRatesChanged"; readonly frameRates: readonly FrameRate[] }
  /** The device's cameras changed: the settings came from a backup made on another phone. */
  | { readonly type: "camerasChanged"; readonly cameras: readonly Camera[] }
  /** A new guess of the power grid: the camera reported another, or the app started. */
  | { readonly type: "mainsChanged"; readonly mainsHz: MainsHz }
  | { readonly type: "storageFull" }
  /** The user left the app (home, another app, screen off): a recording stops. */
  | { readonly type: "appClosed" }
  /** Writing the recording failed for another reason than a full storage. */
  | { readonly type: "writeFailed" }
  /**
   * A recording with a fixed exposure got no frame taken with it in time (behaviour.md,
   * "Exposure"): it has no images, so it stops and is discarded.
   */
  | { readonly type: "exposureNotFixed" }
  /** The feed shows a laptop's pairing code (the apps look a few times a second). */
  | { readonly type: "codeSeen"; readonly laptop: { readonly id: string; readonly name: string } }
  /** A pairing link opened the app: the hub's code, scanned with the phone's camera app. */
  | { readonly type: "codeOpened"; readonly laptop: { readonly id: string; readonly name: string } }
  /** Pair on the pairing card. The apps ask for local network access first. */
  | { readonly type: "pair" }
  /** Allow on the local network card or pinned card. */
  | { readonly type: "allowLocalNetwork" }
  /** Remove on a laptop in settings. */
  | { readonly type: "removeLaptop"; readonly id: string }
  /** The apps' report: which laptops are connected, when each was last seen. */
  | {
      readonly type: "laptopsChanged";
      readonly laptops: readonly Pick<Laptop, "id" | "connected" | "lastSeen">[];
    }
  /** The apps' report: what is being sent now, or nothing. */
  | { readonly type: "sendingChanged"; readonly sending: Sending | null }
  /** A laptop has fetched and checked a recording. */
  | { readonly type: "recordingFetched"; readonly recordingId: string; readonly laptopId: string }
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
  /** A pairing code is offered again after this long out of view. */
  readonly reofferAfter: number;
  /** After Pair, the laptop is waited for this long before the hotspot card. */
  readonly confirmWithin: number;
  /** After asking for network access to pair, allowing it this long after still pairs. */
  readonly allowWithin: number;
  /** A code from an opened link is offered this long. */
  readonly openedOfferFor: number;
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
 * the one being calibrated, else the one the setting and the cameras give. Null on a device
 * without one.
 */
export function camera(s: AppState): Camera | null {
  const all = s.measurements.cameras;
  const id = s.recording?.cameraId;
  const kept = id === undefined ? undefined : all.find((c) => c.id === id);
  const calibrated = all.find((c) => c.id === s.calibrationCamera && usable(c));
  return kept ?? calibrated ?? cameraInUse(s.settings.camera, all);
}

/** The capabilities of the camera in use: what all cameras have, with its own differences. */
export const cameraCapabilities = (s: AppState): CameraCapabilities => ({
  ...s.measurements.camera,
  ...camera(s)?.capabilities,
});

/** The rates the camera in use can do, with the phone's auto-exposure where that runs it. */
export function cameraRates(s: AppState): readonly FrameRate[] {
  const c = camera(s);
  if (!c) return [];
  const phone = phoneExposes(s.settings.exposure, cameraCapabilities(s).manualExposure);
  return phone ? (c.autoFrameRates ?? c.frameRates) : c.frameRates;
}

/** The power grid the app goes by: the one set, else the one guessed. */
export const grid = (s: AppState): MainsHz => gridInUse(s.settings.grid, s.measurements.mainsHz);

/** The exposure time the app holds, in ms; null where the phone's auto-exposure decides. */
export const heldExposure = (s: AppState): number | null =>
  heldExposureMs(s.settings.exposure, cameraCapabilities(s).manualExposure, grid(s));

/** The rates possible: those the camera can do that fit the exposure time (see exposure.ts). */
export const possibleRates = (s: AppState): readonly FrameRate[] =>
  ratesFitting(cameraRates(s), heldExposure(s));

/**
 * A time of the exposure control fits the frame rate. Only a manual rate limits the time;
 * automatic picks a rate the time fits (behaviour.md, "Exposure").
 */
export function exposureFits(s: AppState, c: ExposureChoice): boolean {
  if (typeof c !== "number" || s.settings.frameRate === "auto") return true;
  const rate = frameRate(s);
  return rate === null || fitsFrame(exposureMs(c, grid(s)), rate);
}

/** The record button does something: it records, or ends a calibration. */
export const shutterEnabled = (s: AppState): boolean => s.calibrating !== null || canRecord(s);

/** Whether the platform's back does something here; if not, it leaves the app as usual. */
export const handlesBack = (s: AppState): boolean => pageOpen(s) || s.calibrating !== null;

/** The saved calibrations of a camera, by default the one in use, newest first. */
export const savedCalibrations = (s: AppState, of = camera(s)): readonly Calibration[] =>
  s.calibrations.filter((c) => c.camera === of?.id);

/** The saved calibration recordings carry, or null for the factory calibration. */
export const chosenCalibration = (s: AppState, of = camera(s)): Calibration | null => {
  const chosen = s.settings.calibrations[of?.id ?? ""];
  return savedCalibrations(s, of).find((c) => c.id === chosen) ?? null;
};

/** The factory calibration of a camera, by default the one in use. */
export const factoryValues = (s: AppState, of = camera(s)): OwnValues =>
  of?.own ?? s.measurements.camera.own;

/** With `id` chosen for a camera, or with null its factory calibration. */
function withChosen(s: AppState, cameraId: string, id: string | null): AppState {
  const others = Object.entries(s.settings.calibrations).filter(([c]) => c !== cameraId);
  const calibrations = Object.fromEntries(id === null ? others : [...others, [cameraId, id]]);
  return { ...s, settings: { ...s.settings, calibrations } };
}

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

/**
 * Where the square size comes from: a guess (the print's size, or a typical laptop's from one that
 * doesn't know its screen's size), the user, or a laptop that knows its screen's size.
 */
export type BoardSquareFrom = "guess" | "user" | "screen";

/** Whether a square size a laptop sends replaces the one there: a guess never what the user entered. */
export const takesBoardSquare = (there: BoardSquareFrom, sent: BoardSquareFrom): boolean =>
  sent === "screen" || there !== "user";

/** The IMU's samples can be set against the camera's frames: it is on, there, allowed, and on the camera's clock. */
export const imuUsable = (s: AppState): boolean =>
  s.settings.imu &&
  s.measurements.imu.available &&
  s.permissions.motion === "granted" &&
  s.measurements.imu.onCameraClock;

/** The drop a page belongs to: it becomes the page's close button. */
export const pageDrop = (id: PageId): Exclude<DropId, "shutter"> =>
  id === "calibration" || id === "newCalibration" ? "settings" : id;

/** The page a submenu belongs to, where its back button leads; null for a page a drop opens. */
export const parentPage = (id: PageId): PageId | null =>
  id === "newCalibration" ? "calibration" : id === "calibration" ? "settings" : null;

const openedPage = (id: PageId, since: number): Page => ({
  id,
  phase: "open",
  since,
  selected: null,
  camera: null,
  confirming: false,
});

export function update(s: AppState, e: AppEvent, ctx: Context): AppState {
  const next = apply(s, e, ctx);
  return next === s ? s : announce(s, retime(settleCalibration(next, ctx)), ctx);
}

/**
 * The camera being calibrated steps back once its calibration is over. If it has gone, or can't
 * record any more, what was done with it goes too, and the page that would start one.
 */
function settleCalibration(s: AppState, ctx: Context): AppState {
  if (s.calibrationCamera === null) return s;
  const calibrationCamera = null;
  // Not while the page closes: the record button works again, and records with the camera in use.
  const onPage = pageOpen(s) && s.page?.id === "newCalibration";
  if (!onPage && !s.calibrating) return { ...s, calibrationCamera };
  if (s.measurements.cameras.some((c) => c.id === s.calibrationCamera && usable(c))) return s;
  return {
    ...s,
    calibrationCamera,
    calibrating: null,
    calibrationResult: null,
    page: onPage ? openedPage("calibration", ctx.now) : s.page,
  };
}

/** The calibration page, with this camera's calibrations shown, in use or not. */
function calibrationPage(s: AppState, cameraId: string | null, now: number): Page {
  const inUse = camera({ ...s, calibrationCamera: null })?.id;
  return { ...openedPage("calibration", now), camera: cameraId === inUse ? null : cameraId };
}

/** The rate the camera records at now. */
export const frameRate = (s: AppState): FrameRate | null =>
  rateInUse(s.settings.frameRate, possibleRates(s));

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
  // Back from calibrating another camera, the problems of the one in use aren't new.
  const same = { ...before, calibrationCamera: after.calibrationCamera };
  const known = new Set(issues(same).map(key));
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
      if (s.page?.phase === "open") return goBack(s, ctx);
      return {
        ...s,
        card: null,
        page: openedPage(e.drop, ctx.now),
      };

    case "back":
      return pageOpen(s) ? goBack(s, ctx) : stopCalibrating(s, ctx);

    case "openPage":
      // From one page straight to another: no stack, so closing it leads to the main screen, and
      // from a submenu to the page it belongs to.
      if (s.recording || s.calibrating || s.page?.id === e.page) return s;
      return {
        ...forget(s),
        calibrationCamera: e.page === "newCalibration" ? (camera(s)?.id ?? null) : null,
        calibrationResult: null,
        card: null,
        page: openedPage(e.page, ctx.now),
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
            // Sending pauses while recording (behaviour.md, "Laptops").
            sending: null,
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
      if (e.setting === "autoGrid") {
        // Off keeps the grid in use, now set, like the frame rate.
        const choice: GridSetting = s.settings.grid === "auto" ? grid(s) : "auto";
        return { ...s, settings: { ...s.settings, grid: choice } };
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
      if (s.settings.frameRate === "auto" || !possibleRates(s).includes(e.rate)) {
        return s;
      }
      return s.settings.frameRate === e.rate
        ? s
        : { ...s, settings: { ...s.settings, frameRate: e.rate } };

    case "pickExposure": {
      // A time only with manual exposure and if it fits.
      const manual = cameraCapabilities(s).manualExposure;
      if (s.settings.exposure === e.choice) return s;
      if (typeof e.choice === "number" && (!manual || !exposureFits(s, e.choice))) return s;
      return { ...s, settings: { ...s.settings, exposure: e.choice } };
    }

    case "pickImages": {
      if (s.settings.losslessImages === e.lossless) return s;
      return { ...s, settings: { ...s.settings, losslessImages: e.lossless } };
    }

    case "pickGrid":
      // Only while automatic is off.
      if (s.settings.grid === "auto" || s.settings.grid === e.mains) return s;
      return { ...s, settings: { ...s.settings, grid: e.mains } };

    case "frameRatesChanged": {
      const used = camera(s);
      if (!used) return s;
      const cameras = s.measurements.cameras.map((c) =>
        c.id === used.id
          ? {
              ...c,
              frameRates: e.frameRates,
              // A rate that fails fails with either exposure.
              ...(c.autoFrameRates
                ? { autoFrameRates: c.autoFrameRates.filter((r) => e.frameRates.includes(r)) }
                : {}),
            }
          : c,
      );
      return { ...s, measurements: { ...s.measurements, cameras } };
    }

    case "camerasChanged":
      return { ...s, measurements: { ...s.measurements, cameras: e.cameras } };

    case "mainsChanged":
      // A recording keeps the grid it started with, like its exposure.
      if (s.recording) return s;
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

    case "chooseCalibration": {
      const chosen = s.calibrations.find((c) => c.id === e.id);
      return chosen ? withChosen(s, chosen.camera, chosen.id) : s;
    }

    case "chooseFactoryCalibration":
      return withChosen(s, e.camera, null);

    case "toggleCalibrationCamera": {
      if (s.page?.id !== "calibration") return s;
      const shown = s.page.camera === e.camera ? null : e.camera;
      return { ...s, page: { ...s.page, camera: shown, selected: null, confirming: false } };
    }

    case "toggleDetails": {
      if (s.page?.id !== (e.id === RESULT ? "newCalibration" : "calibration")) return s;
      const selected = s.page.selected === e.id ? null : e.id;
      return { ...s, page: { ...s.page, selected, confirming: false } };
    }

    case "askDeleteCalibration": {
      if (s.page?.id !== "calibration" || s.page.selected !== e.id) return s;
      return { ...s, page: { ...s.page, confirming: !s.page.confirming } };
    }

    case "deleteCalibration":
      return withCalibrations(
        s,
        s.calibrations.filter((c) => c.id !== e.id),
      );

    case "newCalibration":
      return pageOpen(s) && s.page?.id === "calibration"
        ? { ...s, calibrationCamera: e.camera, page: openedPage("newCalibration", ctx.now) }
        : s;

    case "pickCalibrationKind":
      return s.settings.calibrationWithImu === e.withImu
        ? s
        : { ...s, settings: { ...s.settings, calibrationWithImu: e.withImu } };

    case "tryAgain":
      return pageOpen(s) && s.calibrationResult
        ? { ...s, calibrationResult: null, page: openedPage("newCalibration", ctx.now) }
        : s;

    case "startCalibration":
      return pageOpen(s) &&
        s.page?.id === "newCalibration" &&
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
        ? {
            ...s,
            settings: { ...s.settings, boardSquareMm: e.mm, boardSquareFrom: e.from ?? "user" },
          }
        : s;

    case "moveAgain": {
      const result = s.calibrationResult;
      if (!pageOpen(s) || s.page?.id !== "newCalibration" || !result?.moved || !imuUsable(s))
        return s;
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
        page: openedPage("newCalibration", ctx.now),
      };

    case "calibrationSaved": {
      const calibrations = [
        ...s.calibrations.filter((c) => c.id !== e.calibration.id),
        e.calibration,
      ];
      calibrations.sort((a, b) => b.createdAt - a.createdAt);
      return {
        ...withChosen(s, e.calibration.camera, e.calibration.id),
        calibrations,
        calibrationResult: null,
        page: pageOpen(s) ? calibrationPage(s, e.calibration.camera, ctx.now) : s.page,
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
      const next: AppState = followAccess(
        { ...s, permissions: { ...s.permissions, ...e.permissions } },
        ctx,
      );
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

    case "exposureNotFixed": {
      const r = s.recording;
      if (!r) return s;
      const discarded: AppState = {
        ...s,
        recording: null,
        measurements: { ...s.measurements, freeBytes: r.startFree },
      };
      return withCard(discarded, "error", TEXT.exposureNotFixed, ctx.now, true);
    }

    case "codeSeen": {
      // A code in view the whole time is offered once; again only after it was gone a while.
      const again =
        s.codeSeen?.laptopId === e.laptop.id && ctx.now - s.codeSeen.at < ctx.timing.reofferAfter;
      const next: AppState = { ...s, codeSeen: { laptopId: e.laptop.id, at: ctx.now } };
      // The card offering this code stays while the code is in view.
      if (offerCard(s.card) && s.card?.laptop?.id === e.laptop.id) {
        return { ...next, card: { ...s.card, shownAt: ctx.now } };
      }
      // Pair was tapped: the code stays on the hub until the laptop has reached the phone.
      if (pairingCard(s.card) && s.card?.laptop?.id === e.laptop.id) return next;
      const paired = s.laptops.find((l) => l.id === e.laptop.id);
      if (again || s.web || s.recording || s.page || s.card?.sticky || paired?.connected) {
        return next;
      }
      return offer(next, e.laptop, ctx.now);
    }

    case "codeOpened": {
      // The user asked for this: it's offered at once, over a page or a card waiting to be
      // dismissed. Not while recording, and the web has no laptops.
      if (s.web || s.recording) return s;
      // The page closes, but a deleted recording can still come back until the undo window ends.
      // With it goes a calibration's result that wasn't saved, as when the page is closed.
      const shown = s.page ? { ...s, page: null, calibrationResult: null } : s;
      // Pair was tapped already: waiting for the laptop goes on.
      if (pairingCard(shown.card) && shown.card?.laptop?.id === e.laptop.id) return shown;
      if (shown.laptops.find((l) => l.id === e.laptop.id)?.connected) {
        return withCard(shown, "warning", pairedText(e.laptop.name), ctx.now, false, {
          kind: "paired",
          laptop: e.laptop,
        });
      }
      return offer(shown, e.laptop, ctx.now, true);
    }

    case "pair": {
      const laptop = s.card?.kind === "pair" ? s.card.laptop : undefined;
      if (!laptop) return s;
      // Without access, nothing is paired until it's allowed: the apps ask the system meanwhile.
      return s.permissions.localNetwork === "granted"
        ? startPairing(s, laptop, ctx.now)
        : askAccess(
            { ...s, pendingPair: { laptop, at: ctx.now } },
            laptop,
            ctx.now,
            s.card?.opened,
          );
    }

    case "allowLocalNetwork": {
      // The apps then ask the system, or open the app's settings, and report the answer with
      // permissionsChanged; the mock and the scenarios report it granted right away.
      const laptop = s.card?.kind === "localNetwork" ? s.card.laptop : undefined;
      return laptop ? { ...s, pendingPair: { laptop, at: ctx.now } } : s;
    }

    case "removeLaptop": {
      if (!s.laptops.some((l) => l.id === e.id)) return s;
      return {
        ...s,
        laptops: s.laptops.filter((l) => l.id !== e.id),
        recordings: s.recordings.map((r) =>
          r.onLaptops?.includes(e.id)
            ? { ...r, onLaptops: r.onLaptops.filter((id) => id !== e.id) }
            : r,
        ),
        sending: s.sending?.laptopId === e.id ? null : s.sending,
      };
    }

    case "laptopsChanged": {
      const report = new Map(e.laptops.map((l) => [l.id, l]));
      const laptops = s.laptops.map((l) => {
        const r = report.get(l.id);
        return r ? { ...l, connected: r.connected, lastSeen: r.lastSeen } : l;
      });
      const next = { ...s, laptops };
      // The laptop waited for has reached the phone: paired.
      const card = s.card;
      if (
        pairingCard(card) &&
        card?.laptop &&
        laptops.find((l) => l.id === card.laptop?.id)?.connected
      ) {
        return withCard(next, "warning", pairedText(card.laptop.name), ctx.now, false, {
          kind: "paired",
          laptop: card.laptop,
        });
      }
      return next;
    }

    case "sendingChanged":
      if (e.sending && (s.recording || !s.laptops.some((l) => l.id === e.sending?.laptopId))) {
        return s;
      }
      return { ...s, sending: e.sending };

    case "recordingFetched": {
      if (!s.laptops.some((l) => l.id === e.laptopId)) return s;
      const recordings = s.recordings.map((r) =>
        r.id === e.recordingId && !r.onLaptops?.includes(e.laptopId)
          ? { ...r, onLaptops: [...(r.onLaptops ?? []), e.laptopId] }
          : r,
      );
      const sending = s.sending?.recordingId === e.recordingId ? null : s.sending;
      return { ...s, recordings, sending };
    }

    case "tick": {
      let next = s.recording ? recordingTick(s, ctx) : s;
      if (s.page?.phase === "closing" && ctx.now - s.page.since >= ctx.timing.closeDuration) {
        next = { ...next, page: null };
      }
      if (s.pendingPair && ctx.now - s.pendingPair.at >= ctx.timing.allowWithin) {
        next = { ...next, pendingPair: null };
      }
      const card = s.card;
      if (card?.kind === "waiting") {
        // Still not there: it's probably not on the phone's hotspot.
        if (card.laptop && ctx.now - card.shownAt >= ctx.timing.confirmWithin) {
          next = withCard(next, "warning", hotspotText(card.laptop.name), ctx.now, true, {
            kind: "hotspot",
            laptop: card.laptop,
          });
        }
      } else if (
        card &&
        !card.sticky &&
        ctx.now - card.shownAt >=
          (card.opened ? ctx.timing.openedOfferFor : ctx.timing.cardAutoDismiss)
      ) {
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

/** The cards between Pair and the laptop reaching the phone. */
const pairingCard = (card: Card | null): boolean =>
  card?.kind === "waiting" || card?.kind === "hotspot";

/** The cards that offer a laptop's code: they stay while it's in view. */
const offerCard = (card: Card | null): boolean =>
  card?.kind === "pair" || card?.kind === "localNetwork";

interface LaptopCode {
  readonly id: string;
  readonly name: string;
}

/**
 * Offers a laptop's code: Pair, or, when only the app's settings can allow network access, the
 * card that says so (behaviour.md, "Laptops").
 */
function offer(s: AppState, laptop: LaptopCode, now: number, opened = false): AppState {
  // Another laptop's code: what was asked for before doesn't pair any more.
  const next = s.pendingPair?.laptop.id === laptop.id ? s : { ...s, pendingPair: null };
  const access = next.permissions.localNetwork;
  return access === "blocked" || (access === "denied" && next.pendingPair)
    ? askAccess(next, laptop, now, opened)
    : withCard(next, "warning", pairText(laptop.name), now, false, {
        kind: "pair",
        laptop,
        ...(opened ? { opened } : {}),
      });
}

/** Network access is off: the card asks for it, to pair with the laptop. */
function askAccess(s: AppState, laptop: LaptopCode, now: number, opened = false): AppState {
  return withCard(s, "warning", localNetworkText(laptop.name), now, false, {
    kind: "localNetwork",
    laptop,
    ...(opened ? { opened } : {}),
  });
}

/**
 * Pair tapped with network access: the app keeps a new key, and the two are paired once the
 * laptop has reached the phone with it. Meanwhile, waiting for the laptop.
 */
function startPairing(s: AppState, laptop: LaptopCode, now: number): AppState {
  const known = s.laptops.some((l) => l.id === laptop.id);
  const fresh = { ...laptop, connected: false, lastSeen: null };
  const laptops = known
    ? s.laptops.map((l) => (l.id === laptop.id ? fresh : l))
    : [...s.laptops, fresh];
  return withCard(
    { ...s, laptops, pendingPair: null },
    "warning",
    waitingText(laptop.name),
    now,
    false,
    {
      kind: "waiting",
      laptop,
    },
  );
}

/**
 * Network access changed. Allowed after the user asked to pair: pairing, even if the card has
 * gone meanwhile. Otherwise a card offering a code offers what the access allows now.
 */
function followAccess(s: AppState, ctx: Context): AppState {
  const access = s.permissions.localNetwork;
  // Checked here too: no time passes for the app while it's away in the system's settings.
  const pending =
    s.pendingPair && ctx.now - s.pendingPair.at < ctx.timing.allowWithin ? s.pendingPair : null;
  if (pending && access === "granted" && !s.recording) {
    return startPairing(s, pending.laptop, ctx.now);
  }
  if (s.pendingPair && !pending) s = { ...s, pendingPair: null };
  const card = s.card;
  const laptop = card?.laptop;
  if (!card || !laptop || !offerCard(card) || pending?.laptop.id === laptop.id) return s;
  const wanted = access === "blocked" ? "localNetwork" : "pair";
  return card.kind === wanted ? s : offer(s, laptop, ctx.now, card.opened);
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
    page: openedPage("newCalibration", ctx.now),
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

/**
 * The back button, the close button and the platform's back: from a submenu to the page it belongs
 * to, from any other page to the main screen. A calibration's result that wasn't saved is dropped.
 */
function goBack(s: AppState, ctx: Context): AppState {
  const parent = s.page && parentPage(s.page.id);
  if (!parent) return close(s, ctx);
  const page =
    parent === "calibration"
      ? calibrationPage(s, s.calibrationCamera, ctx.now)
      : openedPage(parent, ctx.now);
  return { ...s, calibrationResult: null, page };
}

/** The saved calibrations changed: one that is gone can't stay chosen, nor show details. */
function withCalibrations(s: AppState, calibrations: readonly Calibration[]): AppState {
  const has = (id: string | null) => calibrations.some((c) => c.id === id);
  const chosen = Object.entries(s.settings.calibrations).filter(([, id]) => has(id));
  return {
    ...s,
    calibrations,
    settings: { ...s.settings, calibrations: Object.fromEntries(chosen) },
    page:
      s.page?.id === "calibration" && !s.page.selected?.startsWith(factoryId(""))
        ? { ...s.page, selected: has(s.page.selected) ? s.page.selected : null, confirming: false }
        : s.page,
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
  extra: Pick<Card, "kind" | "recordingId" | "laptop" | "opened"> = {},
): AppState {
  return {
    ...s,
    card: { id: s.nextId, level, text, shownAt: now, sticky, ...extra },
    nextId: s.nextId + 1,
  };
}
