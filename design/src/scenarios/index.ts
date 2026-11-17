/**
 * The scenarios in scenarios.json: named states (stills) and scripted sequences (videos).
 *
 * Typed and validated here, and turned into an AppState. Shared by the mock, its capture mode and
 * the tools, so it depends on neither the browser nor Node.
 */

import type {
  Access,
  AppState,
  CalibrationValues,
  CameraAccess,
  LocationAccess,
  Measurements,
  PageId,
  Permissions,
  Recording,
  Thumbnail,
} from "../core/state.ts";
import { BOARD_SQUARE_MM } from "../core/state.ts";
import type { Viewport } from "../core/layout.ts";

export interface StateSpec {
  readonly feed?: string;
  readonly camera?: CameraAccess;
  readonly motion?: Access;
  readonly location?: LocationAccess;
  readonly imu?: boolean;
  readonly gps?: boolean;
  /** False for an IMU whose timestamps can't be put on the camera's clock. Default true. */
  readonly imuOnCameraClock?: boolean;
  /** Seconds the recording has been running, or absent for not recording. */
  readonly recordingFor?: number;
  readonly page?: PageId;
  /** Index of the selected recording on the recordings page. */
  readonly selected?: number;
  /** Index of the chosen calibration; absent for the phone's own values. */
  readonly calibration?: number;
  readonly recordings?: "fixtures" | "none";
}

/** Tap targets: the drops, the close button, and controls on the pages. */
export type TapTarget =
  | PageId
  | "shutter"
  | "close"
  | "dismiss"
  | "share"
  | "delete"
  | "folder"
  | "undo"
  | `fix:${"camera" | "imu" | "gps"}`
  | `toggle:${"imu" | "gps"}`
  | `select:${number}`;

export type Action =
  | { readonly at: number; readonly event: "tap"; readonly target: TapTarget }
  | { readonly at: number; readonly event: "back" }
  | { readonly at: number; readonly event: "permissions"; readonly set: Partial<Permissions> }
  | { readonly at: number; readonly event: "storageFull" };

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
    readonly recordings: readonly RecordingFixture[];
    /** Saved calibrations of the camera. None is chosen: the phone's own values are. */
    readonly calibrations: readonly {
      readonly name: string;
      /** ISO 8601 with offset. */
      readonly createdAt: string;
      readonly errorPx: number;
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
  const fixture = s.fixtures.measurements;
  const m =
    spec.imuOnCameraClock === undefined
      ? fixture
      : { ...fixture, imu: { ...fixture.imu, onCameraClock: spec.imuOnCameraClock } };
  const recordings: Recording[] =
    spec.recordings === "none"
      ? []
      : s.fixtures.recordings.map((r, i) => ({
          id: `f${i}`,
          startedAt: Date.parse(r.startedAt),
          durationMs: r.durationS * 1000,
          sizeBytes: Math.round(r.durationS * m.dataRate),
          thumbnail: r.thumbnail,
        }));
  const selected = spec.selected === undefined ? null : (recordings[spec.selected]?.id ?? null);
  return {
    permissions: {
      camera: spec.camera ?? "granted",
      motion: spec.motion ?? "granted",
      location: spec.location ?? "granted",
    },
    settings: {
      imu: spec.imu ?? true,
      gps: spec.gps ?? true,
      calibration: spec.calibration === undefined ? null : `c${spec.calibration}`,
      boardSquareMm: BOARD_SQUARE_MM,
    },
    measurements: m,
    recordings,
    calibrations: s.fixtures.calibrations.map((c, i) => ({
      id: `c${i}`,
      name: c.name,
      createdAt: Date.parse(c.createdAt),
      errorPx: c.errorPx,
      values: c.values,
    })),
    calibrating: null,
    calibrationResult: null,
    recording:
      spec.recordingFor === undefined
        ? null
        : {
            startedAt: now - spec.recordingFor * 1000,
            startedWall: wall - spec.recordingFor * 1000,
            // The free storage given in the fixtures is what's left now.
            startFree: m.freeBytes + Math.round(spec.recordingFor * m.dataRate),
          },
    page: spec.page ? { id: spec.page, phase: "open", since: now - SETTLE, selected } : null,
    card: null,
    deleted: null,
    nextId: 1,
  };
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
      last = a.at;
    }
  };
  if (Number.isNaN(Date.parse(s.now))) fail("now", "not a date");
  for (const still of s.stills) {
    unique("still", still.name);
    actions(`still ${still.name}`, still.actions ?? [], still.at ?? SETTLE);
  }
  for (const video of s.videos) {
    unique("video", video.name);
    actions(`video ${video.name}`, video.actions, video.duration);
  }
  return s;
}

const TARGET =
  /^(status|recordings|settings|shutter|close|dismiss|share|delete|folder|undo|fix:(camera|imu|gps)|toggle:(imu|gps)|select:\d+)$/;
