// A run: the recording's camera images plus what the backend published, as
// defined in docs/backend-interface.md. Built from decoded messages, indexed
// per camera frame so that any moment can be shown at once (scrubbing).

import YAML from "yaml";
import type { Decoded } from "./mcap";

export type Vec3 = [number, number, number];
export type Quat = [number, number, number, number]; // x, y, z, w

export interface Camera {
  width: number;
  height: number;
  fx: number;
  fy: number;
  cx: number;
  cy: number;
}

export interface Info {
  device: string;
  camera: string;
  imuRate?: number;
  cam: Camera;
  // The whole recording.yaml.
  raw: Record<string, unknown>;
}

export interface Frame {
  t: number; // seconds since the first image
  stamp: bigint;
  jpeg: Uint8Array;
}

export interface Pose {
  t: number;
  p: Vec3;
  q: Quat;
}

export interface FeatureFrame {
  t: number;
  ids: ArrayLike<number>;
  u: ArrayLike<number>;
  v: ArrayLike<number>;
}

export interface LandmarkFrame {
  t: number;
  ids: Uint32Array;
  xyz: Float32Array;
}

/**
 * What the viewer tells the user about the backend at a moment. The interface
 * doesn't define a status topic yet, so it's inferred: no pose yet means the
 * backend is initializing, a gap in poses means it's lost.
 */
export type Status = "initializing" | "tracking" | "weak" | "lost";

const LOST_AFTER_S = 0.3;
const WEAK_BELOW_FEATURES = 15;

function stampNs(header: { stamp: { sec: number; nanosec: number } }): bigint {
  return BigInt(header.stamp.sec) * 1_000_000_000n + BigInt(header.stamp.nanosec);
}

function parseInfo(text: string): Info {
  const raw = YAML.parse(text) as Record<string, any>;
  const dev = raw.camera?.device ?? {};
  const [fx, fy, cx, cy] = dev.intrinsics ?? [0, 0, 0, 0];
  const size = raw.extra?.recorder?.camera_size ?? [0, 0];
  return {
    device: raw.device?.model ?? "Unknown device",
    camera: raw.camera?.id ?? "camera",
    imuRate: raw.imu?.rate_hz,
    cam: { width: size[0], height: size[1], fx, fy, cx, cy },
    raw,
  };
}

/** How much of "up" has to lie in the image plane for a pose to say which way the image is turned. */
const UPRIGHT_MIN = 0.4;

/**
 * The quarter turns clockwise that bring a direction in the image (x right, y down) closest to
 * the top. A clockwise turn takes (x, y) to (-y, x).
 */
export function turnsUp(x: number, y: number): number {
  const after = [y, x, -y, -x]; // the direction's y after 0, 1, 2, 3 turns
  return after.indexOf(Math.min(...after));
}

export class Run {
  info?: Info;
  frames: Frame[] = [];
  poses: Pose[] = [];
  features: FeatureFrame[] = [];
  landmarks: LandmarkFrame[] = [];
  duration = 0;

  /** Per frame: index of the latest pose at or before it, or -1. */
  framePose!: Int32Array;
  /** Per frame: index of the features / landmarks of exactly that image, or -1. */
  frameFeatures!: Int32Array;
  frameLandmarks!: Int32Array;
  frameStatus!: Status[];
  /**
   * The frames the viewer shows, in order. A backend may skip images
   * (OpenVINS processes at most 20 a second by default, of a 30 fps camera).
   * A skipped image has no features, so showing it would make the features
   * and the status flicker. So while the backend is processing images, only
   * the ones it processed are shown; before it starts and in gaps, all are.
   */
  shown!: Int32Array;
  /** Per pose: distance travelled up to it, in metres. */
  poseDistance!: Float64Array;
  /** Per feature frame: id → index into that frame's arrays. */
  private featureIndex: Map<number, number>[] = [];
  /** All landmark ids ever published. */
  landmarkCount = 0;

  constructor(messages: Decoded[]) {
    const stamped = (m: Decoded) => stampNs(m.msg.header);
    let t0: bigint | undefined;
    for (const m of messages) {
      if (m.topic === "/camera/image_raw/compressed") {
        const s = stamped(m);
        if (t0 === undefined || s < t0) t0 = s;
      }
    }
    if (t0 === undefined) throw new Error("This run has no camera images (/camera/image_raw/compressed).");
    const sec = (s: bigint) => Number(s - t0!) / 1e9;

    const ids = new Set<number>();
    for (const m of messages) {
      switch (m.topic) {
        case "/recording/info":
          this.info = parseInfo(m.msg.data);
          break;
        case "/camera/image_raw/compressed": {
          const s = stamped(m);
          this.frames.push({ t: sec(s), stamp: s, jpeg: m.msg.data });
          break;
        }
        case "/slam/pose": {
          const { position: p, orientation: q } = m.msg.pose;
          this.poses.push({ t: sec(stamped(m)), p: [p.x, p.y, p.z], q: [q.x, q.y, q.z, q.w] });
          break;
        }
        case "/slam/features":
          this.features.push({ t: sec(stamped(m)), ids: m.msg.ids, u: m.msg.u, v: m.msg.v });
          break;
        case "/slam/landmarks": {
          const lf = readCloud(m.msg, sec(stamped(m)));
          lf.ids.forEach((id) => ids.add(id));
          this.landmarks.push(lf);
          break;
        }
      }
    }
    this.landmarkCount = ids.size;
    const byT = (a: { t: number }, b: { t: number }) => a.t - b.t;
    this.frames.sort(byT);
    this.poses.sort(byT);
    this.features.sort(byT);
    this.landmarks.sort(byT);
    this.duration = this.frames[this.frames.length - 1].t;

    this.featureIndex = this.features.map((f) => {
      const m = new Map<number, number>();
      for (let i = 0; i < f.ids.length; i++) m.set(f.ids[i], i);
      return m;
    });

    this.poseDistance = new Float64Array(this.poses.length);
    for (let i = 1; i < this.poses.length; i++) {
      const a = this.poses[i - 1].p;
      const b = this.poses[i].p;
      this.poseDistance[i] = this.poseDistance[i - 1] + Math.hypot(b[0] - a[0], b[1] - a[1], b[2] - a[2]);
    }

    const n = this.frames.length;
    this.framePose = new Int32Array(n).fill(-1);
    this.frameFeatures = new Int32Array(n).fill(-1);
    this.frameLandmarks = new Int32Array(n).fill(-1);
    const featByStamp = new Map(this.features.map((f, i) => [f.t, i]));
    const lmByStamp = new Map(this.landmarks.map((l, i) => [l.t, i]));
    let pi = -1;
    for (let i = 0; i < n; i++) {
      const t = this.frames[i].t;
      while (pi + 1 < this.poses.length && this.poses[pi + 1].t <= t + 1e-6) pi++;
      this.framePose[i] = pi;
      this.frameFeatures[i] = featByStamp.get(t) ?? -1;
      this.frameLandmarks[i] = lmByStamp.get(t) ?? -1;
    }
    this.frameStatus = Array.from({ length: n }, (_, i) => this.computeStatus(i));

    // A frame is shown if the backend processed it, or if it processed no
    // frame in the LOST_AFTER_S before it (not started yet, or a gap).
    const shown: number[] = [];
    let lastProcessed = -Infinity;
    for (let i = 0; i < n; i++) {
      const t = this.frames[i].t;
      if (this.frameFeatures[i] >= 0) {
        lastProcessed = t;
        shown.push(i);
      } else if (t - lastProcessed > LOST_AFTER_S) {
        shown.push(i);
      }
    }
    this.shown = Int32Array.from(shown);
  }

  private computeStatus(i: number): Status {
    const pi = this.framePose[i];
    if (pi < 0) return "initializing";
    if (this.frames[i].t - this.poses[pi].t > LOST_AFTER_S) return "lost";
    if (this.featureCount(i) < WEAK_BELOW_FEATURES) return "weak";
    return "tracking";
  }

  /** The frame shown at time t: the latest shown one at or before it. */
  frameAt(t: number): number {
    return this.shown[this.shownIndexAt(t)];
  }

  /** The shown frame n shown frames after (or before, if negative) the one at time t. */
  stepFrom(t: number, n: number): number {
    const k = Math.min(this.shown.length - 1, Math.max(0, this.shownIndexAt(t) + n));
    return this.shown[k];
  }

  private shownIndexAt(t: number): number {
    const s = this.shown;
    let lo = 0;
    let hi = s.length - 1;
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1;
      if (this.frames[s[mid]].t <= t) lo = mid;
      else hi = mid - 1;
    }
    return lo;
  }

  /**
   * Quarter turns clockwise that show the camera image upright, as the phone was held for most of
   * the recording. The world's z points up (against gravity), so each pose says where up is in
   * the image; each pose votes for the turn that puts it at the top. Poses looking almost
   * straight up or down don't vote. 0 without poses.
   */
  uprightTurns(): number {
    const votes = [0, 0, 0, 0];
    for (const { q } of this.poses) {
      const [x, y, z, w] = q;
      // The rotation's third row (world <- camera): world z in the camera's frame, x right, y down.
      const ux = 2 * (x * z - w * y);
      const uy = 2 * (y * z + w * x);
      if (Math.hypot(ux, uy) < UPRIGHT_MIN) continue;
      votes[turnsUp(ux, uy)]++;
    }
    return votes.indexOf(Math.max(...votes));
  }

  featureCount(frame: number): number {
    const fi = this.frameFeatures[frame];
    return fi < 0 ? 0 : this.features[fi].ids.length;
  }

  /** Pixel position of feature `id` in feature frame `fi`, if tracked there. */
  featureUV(fi: number, id: number): [number, number] | undefined {
    const k = this.featureIndex[fi]?.get(id);
    if (k === undefined) return undefined;
    const f = this.features[fi];
    return [f.u[k], f.v[k]];
  }

  /** Speed in m/s over the half second before pose `pi`. */
  speedAt(pi: number): number {
    if (pi < 1) return 0;
    let j = pi;
    while (j > 0 && this.poses[pi].t - this.poses[j - 1].t <= 0.5) j--;
    const dt = this.poses[pi].t - this.poses[j].t;
    return dt > 0 ? (this.poseDistance[pi] - this.poseDistance[j]) / dt : 0;
  }
}

/** sensor_msgs/PointCloud2 with float32 x, y, z and an optional uint32 id. */
function readCloud(msg: any, t: number): LandmarkFrame {
  const n = msg.width * msg.height;
  const field = (name: string) => msg.fields.find((f: { name: string }) => f.name === name);
  const [fx, fy, fz, fid] = ["x", "y", "z", "id"].map(field);
  if (!fx || !fy || !fz) throw new Error("/slam/landmarks has no x, y, z fields.");
  const data: Uint8Array = msg.data;
  const view = new DataView(data.buffer, data.byteOffset, data.byteLength);
  const le = !msg.is_bigendian;
  const xyz = new Float32Array(n * 3);
  const ids = new Uint32Array(n);
  for (let i = 0; i < n; i++) {
    const o = i * msg.point_step;
    xyz[3 * i] = view.getFloat32(o + fx.offset, le);
    xyz[3 * i + 1] = view.getFloat32(o + fy.offset, le);
    xyz[3 * i + 2] = view.getFloat32(o + fz.offset, le);
    // Without ids, every point is new: give it a fresh id.
    ids[i] = fid ? view.getUint32(o + fid.offset, le) : 0x80000000 + i;
  }
  return { t, ids, xyz };
}

/**
 * The map at a frame: every landmark published so far, at its latest
 * position. Moving forward only applies the new landmark frames; moving back
 * rebuilds from the start (cheap: ~100k points for a minute).
 */
export class LandmarkMap {
  readonly positions: Float32Array;
  readonly lastSeen: Float32Array;
  count = 0;
  private slot = new Map<number, number>();
  private applied = -1; // index of the last landmark frame applied

  constructor(private run: Run) {
    this.positions = new Float32Array(run.landmarkCount * 3);
    this.lastSeen = new Float32Array(run.landmarkCount);
  }

  /** Brings the map to frame `frame`. Returns true if it changed. */
  update(frame: number): boolean {
    // The latest landmark frame at or before this frame.
    let target = -1;
    for (let i = frame; i >= 0; i--) {
      if (this.run.frameLandmarks[i] >= 0) {
        target = this.run.frameLandmarks[i];
        break;
      }
    }
    if (target === this.applied) return false;
    if (target < this.applied) {
      this.slot.clear();
      this.count = 0;
      this.applied = -1;
    }
    for (let li = this.applied + 1; li <= target; li++) {
      const lf = this.run.landmarks[li];
      for (let k = 0; k < lf.ids.length; k++) {
        let s = this.slot.get(lf.ids[k]);
        if (s === undefined) {
          s = this.count++;
          this.slot.set(lf.ids[k], s);
        }
        this.positions.set(lf.xyz.subarray(3 * k, 3 * k + 3), 3 * s);
        this.lastSeen[s] = lf.t;
      }
    }
    this.applied = target;
    return true;
  }

  slotOf(id: number): number | undefined {
    return this.slot.get(id);
  }
}
