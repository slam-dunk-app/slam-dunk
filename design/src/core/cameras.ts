/**
 * Which camera records (behaviour.md, "Camera"). Pure.
 *
 * The phone reports its cameras; the setting is what the user asked for: automatic, or one camera.
 * It never changes on its own. What is used follows from it and from the cameras: the chosen one
 * where it can record, else the automatic one. Names are made here from what the platforms report,
 * so all of them name a camera the same way.
 */

import type { FrameRate } from "./frame-rate.ts";

export type Facing = "back" | "front";

/** A camera of the phone, as reported and checked. */
export interface Camera {
  /** The platform's id for it, stable on one phone (Android: "0", or "0/3" for a physical lens). */
  readonly id: string;
  readonly facing: Facing;
  /** Horizontal field of view of the recorded image, in degrees. */
  readonly fovDeg: number;
  /** The camera its facing's 1× is: the one the system camera app opens with. */
  readonly main: boolean;
  /** The rates of FRAME_RATES it can do (behaviour.md, "Frame rate"). */
  readonly frameRates: readonly FrameRate[];
  /** False if the phone can't turn its optical stabilisation off. */
  readonly stabilisationOff: boolean;
}

/**
 * A manual choice keeps the name the camera had when it was chosen, to name it when it's gone
 * (a backup restored on another phone).
 */
export interface ChosenCamera {
  readonly id: string;
  readonly name: string;
}

export type CameraSetting = "auto" | ChosenCamera;

export type Kind = "ultra-wide" | "main" | "telephoto";

/** Wider than this times the main camera's view is an ultra-wide. */
const ULTRA_WIDE = 1.2;
/** From this zoom on, a camera is a telephoto. */
const TELEPHOTO = 1.5;

const tanHalf = (deg: number): number => Math.tan((deg * Math.PI) / 360);

/** The main camera of a facing: the one marked as such, else the one closest to a normal view. */
function mainOf(facing: Facing, all: readonly Camera[]): Camera | undefined {
  const same = all.filter((c) => c.facing === facing);
  return (
    same.find((c) => c.main) ??
    [...same].sort((a, b) => Math.abs(a.fovDeg - 70) - Math.abs(b.fovDeg - 70))[0]
  );
}

/** How much the camera magnifies, relative to the main camera of its facing (0.5×, 1×, 3×). */
export function zoom(c: Camera, all: readonly Camera[]): number {
  const main = mainOf(c.facing, all) ?? c;
  return tanHalf(main.fovDeg) / tanHalf(c.fovDeg);
}

/**
 * How much larger the camera shows things than the widest camera of its facing: what the mock's
 * feed, a photo taken with the widest, zooms by.
 */
export function viewZoom(c: Camera, all: readonly Camera[]): number {
  const widest = Math.max(...all.filter((o) => o.facing === c.facing).map((o) => o.fovDeg));
  return tanHalf(widest) / tanHalf(c.fovDeg);
}

export function kind(c: Camera, all: readonly Camera[]): Kind {
  const main = mainOf(c.facing, all) ?? c;
  if (c.fovDeg > main.fovDeg * ULTRA_WIDE) return "ultra-wide";
  return zoom(c, all) >= TELEPHOTO ? "telephoto" : "main";
}

const KIND_NAME: Record<Kind, string> = {
  "ultra-wide": "Ultra-wide",
  main: "Main",
  telephoto: "Telephoto",
};

/** "0.5×", "1×", "2.5×", "5×". */
export const formatZoom = (z: number): string => `${Number(z.toFixed(1))}×`;

/**
 * Every camera's name, by id: "Ultra-wide", "Main", "Telephoto" for the back cameras; "Front"
 * for a phone's only front camera, else "Front ultra-wide", "Front main". Two of a kind get their
 * zoom: "Telephoto 3×", "Telephoto 5×".
 */
export function cameraNames(all: readonly Camera[]): Map<string, string> {
  const fronts = all.filter((c) => c.facing === "front").length;
  const base = (c: Camera): string => {
    const k = KIND_NAME[kind(c, all)];
    if (c.facing === "back") return k;
    return fronts === 1 ? "Front" : `Front ${k.toLowerCase()}`;
  };
  const bases = all.map(base);
  const withZoom = all.map((c, i) =>
    bases.filter((b) => b === bases[i]).length > 1
      ? `${bases[i]} ${formatZoom(zoom(c, all))}`
      : (bases[i] ?? ""),
  );
  // Two of a kind with the same zoom too: number them, in the settings' order.
  const ordered = orderCameras(all);
  return new Map(
    all.map((c, i) => {
      const name = withZoom[i] ?? "";
      const same = ordered.filter((o) => withZoom[all.indexOf(o)] === name);
      return [c.id, same.length > 1 ? `${name} ${same.indexOf(c) + 1}` : name];
    }),
  );
}

export const cameraName = (c: Camera, all: readonly Camera[]): string =>
  cameraNames(all).get(c.id) ?? c.id;

/** The order the settings list them in: back before front, each from wide to narrow. */
export const orderCameras = (all: readonly Camera[]): Camera[] =>
  [...all].sort((a, b) =>
    a.facing === b.facing ? b.fovDeg - a.fovDeg : a.facing === "back" ? -1 : 1,
  );

/** It can record at one of the frame rates at least. */
export const usable = (c: Camera): boolean => c.frameRates.length > 0;

/**
 * The camera Automatic picks: the widest back camera that can record (a wide view gives odometry
 * the most to track), else the widest front one (a laptop has only that). With none that can
 * record, the widest at all, which then says it can't. Null on a device without a camera.
 */
export function autoCamera(all: readonly Camera[]): Camera | null {
  const ordered = orderCameras(all);
  return ordered.find(usable) ?? ordered[0] ?? null;
}

/** The camera that records: the chosen one if it's there and can record, else the automatic one. */
export function cameraInUse(setting: CameraSetting, all: readonly Camera[]): Camera | null {
  if (setting !== "auto") {
    const chosen = all.find((c) => c.id === setting.id);
    if (chosen && usable(chosen)) return chosen;
  }
  return autoCamera(all);
}

/** A manual choice that can't record (gone, or none of the rates): the choice, else null. */
export function unavailableCamera(
  setting: CameraSetting,
  all: readonly Camera[],
): ChosenCamera | null {
  if (setting === "auto") return null;
  const chosen = all.find((c) => c.id === setting.id);
  return chosen && usable(chosen) ? null : setting;
}

/** A camera's name inside a sentence: "the ultra-wide", "the main camera", "the front camera". */
export function phrase(name: string): string {
  const lower = name.replace(/^[A-Z]/, (ch) => ch.toLowerCase());
  if (lower === "front") return "the front camera";
  return `the ${lower.replace(/\bmain\b/, "main camera")}`;
}
