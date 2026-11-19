/**
 * The scenarios in scenarios.json: named states (stills) and scripted sequences (videos).
 *
 * Typed and validated here, and turned into an AppState. Shared by the mock, its capture mode and
 * the tools, so it depends on neither the browser nor Node.
 */

import type {
  Access,
  AppState,
  CameraAccess,
  LocationAccess,
  Measurements,
  PageId,
  Permissions,
  Recording,
  Thumbnail,
} from "../core/state.ts";
import type { Viewport } from "../core/layout.ts";
import { cameraInUse, type Camera, type CameraSetting } from "../core/cameras.ts";
import {
  isFrameRate,
  rateInUse,
  type FrameRate,
  type FrameRateSetting,
  type MainsHz,
} from "../core/frame-rate.ts";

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
  readonly recordings?: "fixtures" | "none";
  /** The phone's cameras: a set of `fixtures.cameraSets`. Default: the fixture's. */
  readonly cameraSet?: string;
  /** "auto" (the default) or a manual choice. */
  readonly cameraChoice?: CameraSetting;
  /** "auto" (the default) or a manual choice. */
  readonly frameRate?: FrameRateSetting;
  /** The rates the camera in use can do. Default: the fixture's. */
  readonly frameRates?: readonly FrameRate[];
  readonly mainsHz?: MainsHz;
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
  | `open:${PageId}`
  | `toggle:${"autoCamera" | "autoFrameRate" | "imu" | "gps"}`
  | `camera:${string}`
  | `fps:${FrameRate}`
  | `select:${number}`;

export type Action =
  | { readonly at: number; readonly event: "tap"; readonly target: TapTarget }
  | { readonly at: number; readonly event: "back" }
  | { readonly at: number; readonly event: "permissions"; readonly set: Partial<Permissions> }
  | { readonly at: number; readonly event: "storageFull" }
  | { readonly at: number; readonly event: "frameRates"; readonly set: readonly FrameRate[] }
  /** The phone's cameras become a set of `fixtures.cameraSets` (a backup from another phone). */
  | { readonly at: number; readonly event: "cameras"; readonly set: string };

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
    /** Other phones' cameras, by name, for `cameraSet` and the "cameras" action. */
    readonly cameraSets: Readonly<Record<string, readonly Camera[]>>;
    readonly recordings: readonly RecordingFixture[];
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
  const frameRate = spec.frameRate ?? "auto";
  const cameraChoice = spec.cameraChoice ?? "auto";
  const given = spec.cameraSet === undefined ? fixture.cameras : cameraSet(s, spec.cameraSet);
  // `frameRates` are those of the camera in use.
  const inUse = cameraInUse(cameraChoice, given);
  const cameras = given.map((c) =>
    c.id === inUse?.id && spec.frameRates ? { ...c, frameRates: spec.frameRates } : c,
  );
  const frameRates = cameraInUse(cameraChoice, cameras)?.frameRates ?? [];
  const mainsHz = spec.mainsHz ?? fixture.mainsHz;
  // The fixture's data rate is for its own frame rate; the camera records at the rate in use.
  const fps = rateInUse(frameRate, frameRates, mainsHz) ?? fixture.camera.fps;
  const m: Measurements = {
    ...fixture,
    cameras,
    camera: { ...fixture.camera, fps },
    imu: { ...fixture.imu, onCameraClock: spec.imuOnCameraClock ?? fixture.imu.onCameraClock },
    dataRate: Math.round((fixture.dataRate * fps) / fixture.camera.fps),
    mainsHz,
  };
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
    settings: { camera: cameraChoice, imu: spec.imu ?? true, gps: spec.gps ?? true, frameRate },
    measurements: m,
    recordings,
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

/** A set of `fixtures.cameraSets`, by name. */
export function cameraSet(s: Scenarios, name: string): readonly Camera[] {
  const set = s.fixtures.cameraSets[name];
  if (!set) throw new Error(`scenarios.json: no camera set ${name}`);
  return set;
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
    const given: unknown[] = [spec.frameRate, ...(spec.frameRates ?? [])];
    for (const r of given) {
      if (r !== undefined && r !== "auto" && !(typeof r === "number" && isFrameRate(r))) {
        fail(path, `no frame rate ${JSON.stringify(r)}`);
      }
    }
  };
  const sets = [s.fixtures.measurements.cameras, ...Object.values(s.fixtures.cameraSets)];
  for (const c of sets.flat()) rates(`fixtures camera ${c.id}`, { frameRates: c.frameRates });
  for (const still of s.stills) {
    unique("still", still.name);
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
  /^(status|recordings|settings|shutter|close|dismiss|share|delete|folder|undo|fix:(camera|imu|gps)|open:settings|toggle:(autoCamera|autoFrameRate|imu|gps)|camera:[\w/.-]+|fps:(10|25|30|50|60)|select:\d+)$/;
