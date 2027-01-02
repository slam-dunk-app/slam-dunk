/**
 * The scenarios in scenarios.json: named states (stills) and scripted sequences (videos).
 *
 * Typed and validated here, and turned into an AppState. Shared by the mock, its capture mode and
 * the tools, so it depends on neither the browser nor Node.
 */

import {
  DEFAULT_EXPOSURE,
  EXPOSURE_CHOICES,
  heldExposureMs,
  phoneExposes,
  ratesFitting,
  type ExposureChoice,
  type ExposureSetting,
} from "../core/exposure.ts";
import type {
  Access,
  NetworkAccess,
  AppState,
  BoardSight,
  Calibrating,
  CalibrationResult,
  CalibrationValues,
  ImuProblem,
  CameraAccess,
  LocationAccess,
  Measurements,
  PageId,
  Permissions,
  Recording,
  Thumbnail,
  Toggle,
} from "../core/state.ts";
import { BOARD_SQUARE_MM, CALIBRATION_STILL_MS, factoryId, RESULT } from "../core/state.ts";
import type { Viewport } from "../core/layout.ts";
import { cameraInUse, type Camera, type CameraSetting } from "../core/cameras.ts";
import { started } from "../core/state.ts";
import {
  isFrameRate,
  rateInUse,
  type FrameRate,
  type FrameRateSetting,
} from "../core/frame-rate.ts";
import { gridInUse, isMainsHz, type GridSetting, type MainsHz } from "../core/grid.ts";

export interface StateSpec {
  readonly feed?: string;
  readonly camera?: CameraAccess;
  readonly motion?: Access;
  readonly location?: LocationAccess;
  readonly imu?: boolean;
  readonly gps?: boolean;
  readonly magnetometer?: boolean;
  readonly barometer?: boolean;
  readonly losslessImages?: boolean;
  /** False for an IMU whose timestamps can't be put on the camera's clock. Default true. */
  readonly imuOnCameraClock?: boolean;
  /** Seconds the recording has been running, or absent for not recording. */
  readonly recordingFor?: number;
  readonly page?: PageId;
  /** Index of the selected recording on the recordings page. */
  readonly selected?: number;
  /** Index of the chosen calibration, or one for each of several cameras; absent for the factory's. */
  readonly calibration?: number | readonly number[];
  /** "none" for no saved calibrations. */
  readonly calibrations?: "fixtures" | "none";
  /** On the calibration pages, what shows its details: a saved calibration (by index), or ("own") the factory's. */
  readonly details?: number | "own" | "result";
  /** The camera being calibrated, by default the one in use; on the calibration page, one shown in full. */
  readonly calibrationCamera?: string;
  /** What a new calibration measures. Default true: the camera and the IMU. */
  readonly calibrationWithImu?: boolean;
  /** The square size a laptop worked out from its screen, in mm. Default: none did. */
  readonly screenSquareMm?: number;
  /** A calibration in progress; nothing moves it on. */
  readonly calibrating?: CalibratingSpec;
  /** A calibration worked out, on the page "newCalibration": the first fixture's values. */
  readonly result?: ResultSpec;
  readonly recordings?: "fixtures" | "none";
  /** "auto" (the default) or a manual choice. */
  readonly frameRate?: FrameRateSetting;
  /** Default: one flicker period (10 ms on a 50 Hz grid), fixed. */
  readonly exposure?: ExposureSetting;
  /** "auto" (the default: the grid guessed, `mainsHz`) or a grid set. */
  readonly grid?: GridSetting;
  /** The device's cameras: a set of `fixtures.cameraSets`. Default: the profile's, else the fixture's. */
  readonly cameraSet?: string;
  /** "auto" (the default) or a manual choice. */
  readonly cameraChoice?: CameraSetting;
  /** The rates the camera in use can do. Default: the fixture's. */
  readonly frameRates?: readonly FrameRate[];
  /** The rates the camera in use can do with the phone's auto-exposure; null for `frameRates`. */
  readonly autoFrameRates?: readonly FrameRate[];
  /** The grid guessed from the country. Default: the fixture's. */
  readonly mainsHz?: MainsHz;
  /** A device from `fixtures.profiles`: what its camera and IMU can do. */
  readonly profile?: string;
  /** The web version (absent: a native app). */
  readonly web?: WebSpec;
  /** Paired laptops (native apps), oldest pairing first. */
  readonly laptops?: readonly LaptopSpec[];
  /** Network access (default granted). */
  readonly localNetwork?: NetworkAccess;
  /** A fixture recording (by index) being sent to a laptop (by index). */
  readonly sending?: {
    readonly recording: number;
    readonly laptop: number;
    readonly fraction: number;
  };
  /** For each fixture recording (by index), the laptops (by index) that have it. */
  readonly onLaptops?: readonly (readonly number[])[];
}

export interface CalibratingSpec {
  readonly views: number;
  readonly sight: BoardSight;
  /** Seconds the phone has been moved about for; absent while views are taken. */
  readonly movingFor?: number;
  readonly computing?: boolean;
}

export interface ResultSpec {
  readonly errorPx: number;
  readonly ownErrorPx?: number;
  /** What moving about told of the IMU, or why nothing; absent for the camera alone. */
  readonly imu?: "found" | "noDistance" | ImuProblem;
}

export interface LaptopSpec {
  readonly name: string;
  readonly connected?: boolean;
  /** When it was last seen, in minutes before the scenarios' `now`; omitted: never. */
  readonly lastSeenMinutesAgo?: number;
}

export interface WebSpec {
  /** The first start in this browser: the first-time card shows. Default false. */
  readonly firstStart?: boolean;
  /** What the user can do to get persistent storage. Default none. */
  readonly keepFix?: "allow" | "install";
  readonly unsupported?: "safari" | "webkit";
  /** How many of the newest sample recordings aren't downloaded yet. Default 0. */
  readonly notDownloaded?: number;
}

/** A device's differences from the fixture's measurements. */
export interface Profile {
  /** Its cameras: a set of `fixtures.cameraSets`. `camera` applies to each of them. */
  readonly cameraSet?: string;
  readonly camera?: Partial<Measurements["camera"]>;
  readonly imu?: Partial<Measurements["imu"]>;
  readonly gps?: Measurements["gps"];
  readonly magnetometer?: Measurements["magnetometer"];
  readonly barometer?: Measurements["barometer"];
  readonly freeBytes?: number;
  readonly storageKept?: boolean;
}

/** Tap targets: the drops, the close button, and controls on the pages. */
export type TapTarget =
  | PageId
  | "shutter"
  | "close"
  | "dismiss"
  | "share"
  | "download"
  | "delete"
  | "folder"
  | "undo"
  | `fix:${"camera" | "imu" | "gps" | "persistence"}`
  | `open:${PageId}`
  | `toggle:${Toggle}`
  | `camera:${string}`
  | `fps:${FrameRate}`
  | `exposure:${ExposureChoice}`
  | `compression:${"jpeg" | "lossless"}`
  | `grid:${MainsHz}`
  | `select:${number}`
  | `new-calibration:${string}`
  | `calibration-camera:${string}`
  | `kind:${"camera" | "imu"}`
  | `details:${string}`
  | `ask-delete:${string}`
  | "pair"
  | "allowLocalNetwork"
  | `remove:${number}`;

export type Action =
  | { readonly at: number; readonly event: "tap"; readonly target: TapTarget }
  | { readonly at: number; readonly event: "back" }
  | { readonly at: number; readonly event: "permissions"; readonly set: Partial<Permissions> }
  | { readonly at: number; readonly event: "storageFull" }
  /** The views allowed no calibration; the file picked to import isn't one. */
  | { readonly at: number; readonly event: "calibrationFailed" | "importFailed" }
  | { readonly at: number; readonly event: "frameRates"; readonly set: readonly FrameRate[] }
  /** The device's cameras become a set of `fixtures.cameraSets` (a backup from another phone). */
  | { readonly at: number; readonly event: "cameras"; readonly set: string }
  /** The feed shows a laptop's pairing code. */
  | { readonly at: number; readonly event: "code"; readonly laptop: string }
  /** A laptop (by name) reaches the phone: it is connected. */
  | { readonly at: number; readonly event: "connect"; readonly laptop: string };

export interface Still {
  readonly name: string;
  readonly description: string;
  readonly state: StateSpec;
  readonly actions?: readonly Action[];
  /** When to take the picture, in ms after the state is set up. */
  readonly at?: number;
}

export interface Video {
  readonly name: string;
  readonly description: string;
  readonly state: StateSpec;
  readonly actions: readonly Action[];
  /** Length in ms. */
  readonly duration: number;
}

export interface RecordingFixture {
  readonly startedAt: string;
  readonly durationS: number;
  readonly thumbnail: Thumbnail;
}

export interface Scenarios {
  readonly device: {
    readonly width: number;
    readonly height: number;
    readonly safeArea: Viewport["safe"];
  };
  readonly timeZone: string;
  readonly now: string;
  readonly fixtures: {
    readonly measurements: Measurements;
    readonly profiles: Readonly<Record<string, Profile>>;
    /** Other devices' cameras, by name, for `cameraSet` and the "cameras" action. */
    readonly cameraSets: Readonly<Record<string, readonly Camera[]>>;
    readonly recordings: readonly RecordingFixture[];
    /** Saved calibrations. None is chosen: the factory calibration is. */
    readonly calibrations: readonly {
      /** The id of its camera. */
      readonly camera: string;
      readonly name: string;
      /** ISO 8601 with offset. */
      readonly createdAt: string;
      readonly errorPx: number;
      /** The factory calibration's error on the same views. */
      readonly ownErrorPx?: number;
      readonly values: CalibrationValues;
    }[];
  };
  readonly stills: readonly Still[];
  readonly videos: readonly Video[];
}

/** How long a still waits for everything to settle by default, in ms. */
export const SETTLE = 2000;

export const deviceViewport = (s: Scenarios): Viewport => ({
  width: s.device.width,
  height: s.device.height,
  safe: s.device.safeArea,
});

/** The default feed when a state names none. */
export const DEFAULT_FEED = "bright";

/**
 * Builds the app state a scenario starts in. `now` is the monotonic clock at that moment;
 * the wall clock is the scenarios' fixed `now`.
 */
export function initialState(s: Scenarios, spec: StateSpec, now: number): AppState {
  const wall = Date.parse(s.now);
  const fixture = withProfile(s.fixtures.measurements, s, spec.profile);
  const frameRate = spec.frameRate ?? "auto";
  const cameraChoice = spec.cameraChoice ?? "auto";
  const given = spec.cameraSet === undefined ? fixture.cameras : cameraSet(s, spec.cameraSet);
  // `frameRates` are those of the camera in use.
  const inUse = cameraInUse(cameraChoice, given);
  const cameras = given.map((c) =>
    c.id === inUse?.id
      ? {
          ...c,
          ...(spec.frameRates ? { frameRates: spec.frameRates } : {}),
          ...(spec.autoFrameRates ? { autoFrameRates: spec.autoFrameRates } : {}),
        }
      : c,
  );
  const exposure = spec.exposure ?? DEFAULT_EXPOSURE;
  const grid = spec.grid ?? "auto";
  const mainsHz = spec.mainsHz ?? fixture.mainsHz;
  const used = cameraInUse(cameraChoice, cameras);
  const manual = { ...fixture.camera, ...used?.capabilities }.manualExposure;
  const frameRates =
    (phoneExposes(exposure, manual) ? used?.autoFrameRates : undefined) ?? used?.frameRates ?? [];
  const held = heldExposureMs(exposure, manual, gridInUse(grid, mainsHz));
  // The fixture's data rate is for its own frame rate; the camera records at the rate in use.
  const fps = rateInUse(frameRate, ratesFitting(frameRates, held)) ?? fixture.camera.fps;
  const m: Measurements = {
    ...fixture,
    cameras,
    camera: { ...fixture.camera, fps },
    imu: { ...fixture.imu, onCameraClock: spec.imuOnCameraClock ?? fixture.imu.onCameraClock },
    dataRate: Math.round((fixture.dataRate * fps) / fixture.camera.fps),
    mainsHz,
  };
  const web = spec.web;
  const recordings: Recording[] =
    spec.recordings === "none"
      ? []
      : s.fixtures.recordings.map((r, i) => ({
          id: `f${i}`,
          startedAt: Date.parse(r.startedAt),
          durationMs: r.durationS * 1000,
          sizeBytes: Math.round(r.durationS * m.dataRate),
          thumbnail: r.thumbnail,
          ...(web ? { downloaded: i >= (web.notDownloaded ?? 0) } : {}),
          ...(spec.onLaptops?.[i] ? { onLaptops: spec.onLaptops[i].map(laptopId) } : {}),
        }));
  const laptops = (spec.laptops ?? []).map((l, i) => ({
    id: laptopId(i),
    name: l.name,
    connected: l.connected ?? false,
    lastSeen: l.lastSeenMinutesAgo === undefined ? null : wall - l.lastSeenMinutesAgo * 60_000,
  }));
  const sendingRecording = spec.sending ? recordings[spec.sending.recording] : undefined;
  const selected = spec.selected === undefined ? null : (recordings[spec.selected]?.id ?? null);
  return started(
    {
      permissions: {
        camera: spec.camera ?? "granted",
        motion: spec.motion ?? "granted",
        location: spec.location ?? "granted",
        localNetwork: spec.localNetwork ?? "granted",
      },
      settings: {
        camera: cameraChoice,
        imu: spec.imu ?? true,
        gps: spec.gps ?? true,
        magnetometer: spec.magnetometer ?? true,
        barometer: spec.barometer ?? true,
        frameRate,
        exposure,
        grid,
        losslessImages: spec.losslessImages ?? false,
        calibrations: chosenCalibrations(s, spec.calibration),
        boardSquareMm: spec.screenSquareMm ?? BOARD_SQUARE_MM,
        boardSquareFrom: spec.screenSquareMm === undefined ? "guess" : "screen",
        calibrationWithImu: spec.calibrationWithImu ?? true,
      },
      measurements: m,
      recordings,
      calibrations: (spec.calibrations === "none" ? [] : s.fixtures.calibrations).map((c, i) => ({
        id: `c${i}`,
        camera: c.camera,
        name: c.name,
        createdAt: Date.parse(c.createdAt),
        errorPx: c.errorPx,
        ownErrorPx: c.ownErrorPx ?? null,
        values: c.values,
      })),
      calibrationCamera:
        spec.page === "newCalibration" || spec.calibrating
          ? (spec.calibrationCamera ?? used?.id ?? null)
          : null,
      calibrating: spec.calibrating ? calibrating(spec.calibrating, now) : null,
      calibrationResult: spec.result ? calibrationResult(s, spec.result) : null,
      recording:
        spec.recordingFor === undefined
          ? null
          : {
              startedAt: now - spec.recordingFor * 1000,
              startedWall: wall - spec.recordingFor * 1000,
              // The free storage given in the fixtures is what's left now.
              startFree: m.freeBytes + Math.round(spec.recordingFor * m.dataRate),
              cameraId: cameraInUse(cameraChoice, cameras)?.id ?? null,
            },
      page: spec.page
        ? {
            id: spec.page,
            phase: "open",
            since: now - SETTLE,
            selected: selected ?? detailsId(spec.details, spec.calibrationCamera ?? used?.id ?? ""),
            camera: spec.page === "calibration" ? (spec.calibrationCamera ?? null) : null,
            confirming: false,
          }
        : null,
      card: null,
      deleted: null,
      nextId: 1,
      web: web
        ? {
            introDismissed: !web.firstStart,
            keepFix: web.keepFix ?? null,
            unsupported: web.unsupported ?? null,
          }
        : null,
      laptops,
      sending:
        spec.sending && sendingRecording
          ? {
              recordingId: sendingRecording.id,
              laptopId: laptopId(spec.sending.laptop),
              fraction: spec.sending.fraction,
            }
          : null,
      codeSeen: null,
      pendingPair: null,
    },
    now,
  );
}

const detailsId = (details: StateSpec["details"], cameraId: string): string | null =>
  details === undefined
    ? null
    : details === "own"
      ? factoryId(cameraId)
      : details === "result"
        ? RESULT
        : `c${details}`;

function calibrating(c: CalibratingSpec, now: number): Calibrating {
  const movedMs = c.movingFor === undefined ? null : c.movingFor * 1000;
  return {
    startedAt: now,
    withImu: movedMs !== null,
    views: c.views,
    sight: c.sight,
    movingSince: movedMs === null ? null : now - movedMs,
    still: movedMs !== null && movedMs < CALIBRATION_STILL_MS,
    computing: c.computing ?? false,
    redoOf: null,
  };
}

/** The calibrations with these indices, each chosen for its camera. */
function chosenCalibrations(
  s: Scenarios,
  chosen: number | readonly number[] = [],
): Record<string, string> {
  return Object.fromEntries(
    (typeof chosen === "number" ? [chosen] : chosen).map((index) => {
      const c = s.fixtures.calibrations[index] ?? fail("calibration", `no calibration ${index}`);
      return [c.camera, `c${index}`];
    }),
  );
}

function calibrationResult(s: Scenarios, r: ResultSpec): CalibrationResult {
  const values =
    s.fixtures.calibrations[0]?.values ?? fail("fixtures.calibrations", "none for a result");
  const found = r.imu === "found" || r.imu === "noDistance";
  return {
    errorPx: r.errorPx,
    ownErrorPx: r.ownErrorPx ?? null,
    values: {
      ...values,
      imu: found && values.imu ? { ...values.imu, distanceMeasured: r.imu === "found" } : null,
    },
    moved: r.imu !== undefined,
    imuProblem: r.imu === undefined || r.imu === "found" || r.imu === "noDistance" ? null : r.imu,
  };
}

/** The id of a scenario's laptop: its pairing code's hub id would be random. */
export const laptopId = (index: number): string => `laptop${index}`;

/** The laptop a "code" action shows: a paired one by name keeps its id. */
export function codeLaptop(state: AppState, name: string): { id: string; name: string } {
  return state.laptops.find((l) => l.name === name) ?? { id: `code-${name}`, name };
}

function withProfile(base: Measurements, s: Scenarios, name: string | undefined): Measurements {
  if (name === undefined) return base;
  const p = s.fixtures.profiles[name] ?? fail(`profile ${name}`, "no such profile");
  const own = p.camera?.own;
  const cameras = p.cameraSet === undefined ? base.cameras : cameraSet(s, p.cameraSet);
  return {
    ...base,
    // A profile's factory calibration holds for all its cameras.
    cameras: own ? cameras.map((c) => ({ ...c, own })) : cameras,
    camera: { ...base.camera, ...p.camera },
    imu: { ...base.imu, ...p.imu },
    gps: p.gps ?? base.gps,
    magnetometer: p.magnetometer === undefined ? base.magnetometer : p.magnetometer,
    barometer: p.barometer === undefined ? base.barometer : p.barometer,
    freeBytes: p.freeBytes ?? base.freeBytes,
    storageKept: p.storageKept ?? base.storageKept,
  };
}

/** A set of `fixtures.cameraSets`, by name. */
export function cameraSet(s: Scenarios, name: string): readonly Camera[] {
  return s.fixtures.cameraSets[name] ?? fail(`camera set ${name}`, "no such set");
}

const fail = (path: string, message: string): never => {
  throw new Error(`scenarios.json: ${path}: ${message}`);
};

/** Checks the parts of scenarios.json that the type system can't: names, times and targets. */
export function validateScenarios(s: Scenarios): Scenarios {
  const names = new Set<string>();
  const unique = (kind: string, name: string) => {
    if (!/^[a-z0-9-]+$/.test(name)) fail(`${kind} ${name}`, "names are lowercase-with-dashes");
    if (names.has(`${kind}/${name}`)) fail(`${kind} ${name}`, "duplicate name");
    names.add(`${kind}/${name}`);
  };
  const actions = (path: string, list: readonly Action[], end: number) => {
    let last = -1;
    for (const a of list) {
      if (a.at < last) fail(path, "actions must be in time order");
      if (a.at > end) fail(path, `action at ${a.at} ms is after the end (${end} ms)`);
      if (a.event === "tap" && !TARGET.test(a.target)) fail(path, `unknown target ${a.target}`);
      if (a.event === "cameras" && !(a.set in s.fixtures.cameraSets)) {
        fail(path, `no camera set ${a.set}`);
      }
      last = a.at;
    }
  };
  if (Number.isNaN(Date.parse(s.now))) fail("now", "not a date");
  const rates = (path: string, spec: StateSpec) => {
    // JSON isn't checked against the types: a 24 in scenarios.json would get this far.
    if (spec.cameraSet !== undefined && !(spec.cameraSet in s.fixtures.cameraSets)) {
      fail(path, `no camera set ${spec.cameraSet}`);
    }
    const given: unknown[] = [
      spec.frameRate,
      ...(spec.frameRates ?? []),
      ...(spec.autoFrameRates ?? []),
    ];
    for (const r of given) {
      if (r !== undefined && r !== "auto" && !(typeof r === "number" && isFrameRate(r))) {
        fail(path, `no frame rate ${JSON.stringify(r)}`);
      }
    }
    const grids: unknown[] = [spec.grid, spec.mainsHz];
    for (const g of grids) {
      if (g !== undefined && g !== "auto" && !(typeof g === "number" && isMainsHz(g))) {
        fail(path, `no power grid ${JSON.stringify(g)}`);
      }
    }
    const c: unknown = spec.exposure;
    if (c !== undefined && !EXPOSURE_CHOICES.some((e) => e === c)) {
      fail(path, `no exposure choice ${JSON.stringify(c)}`);
    }
  };
  const sets = [s.fixtures.measurements.cameras, ...Object.values(s.fixtures.cameraSets)];
  for (const c of sets.flat()) {
    rates(`fixtures camera ${c.id}`, {
      frameRates: c.frameRates,
      ...(c.autoFrameRates ? { autoFrameRates: c.autoFrameRates } : {}),
    });
  }
  for (const [name, p] of Object.entries(s.fixtures.profiles)) {
    if (p.cameraSet !== undefined && !(p.cameraSet in s.fixtures.cameraSets)) {
      fail(`profile ${name}`, `no camera set ${p.cameraSet}`);
    }
  }
  for (const still of s.stills) {
    unique("still", still.name);
    if (still.state.profile !== undefined && !(still.state.profile in s.fixtures.profiles)) {
      fail(`still ${still.name}`, `no profile ${still.state.profile}`);
    }
    rates(`still ${still.name}`, still.state);
    actions(`still ${still.name}`, still.actions ?? [], still.at ?? SETTLE);
  }
  for (const video of s.videos) {
    unique("video", video.name);
    rates(`video ${video.name}`, video.state);
    actions(`video ${video.name}`, video.actions, video.duration);
  }
  return s;
}

const TARGET =
  /^(status|recordings|settings|shutter|close|dismiss|share|download|delete|folder|undo|fix:(camera|imu|gps|persistence)|open:(settings|calibration)|(new-calibration|calibration-camera):[\w/.-]+|kind:(camera|imu)|details:(own:[\w/.-]+|result|c\d+)|ask-delete:c\d+|toggle:(autoCamera|autoFrameRate|autoGrid|imu|gps|magnetometer|barometer)|camera:[\w/.-]+|fps:(10|15|30|60)|exposure:(adaptive|start|1|2)|compression:(jpeg|lossless)|grid:(50|60)|select:\d+|pair|allowLocalNetwork|remove:\d+)$/;
