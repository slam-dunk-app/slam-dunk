// A recording as the viewer shows it: its camera images and details, shared by
// every run made from it. Times are seconds since its first image; runs use
// the same clock (docs/backend-interface.md: output is stamped on the
// recording's clock).

import YAML from "yaml";
import type { Decoded } from "./mcap";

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

export function stampNs(header: { stamp: { sec: number; nanosec: number } }): bigint {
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

/**
 * The quarter turns clockwise that bring a direction in the image (x right, y down) closest to
 * the top. A clockwise turn takes (x, y) to (-y, x).
 */
export function turnsUp(x: number, y: number): number {
  const after = [y, x, -y, -x]; // the direction's y after 0, 1, 2, 3 turns
  return after.indexOf(Math.min(...after));
}

export class Recording {
  info?: Info;
  frames: Frame[] = [];
  duration = 0;
  /** Every frame, in order: what is shown when no run says otherwise. */
  all: Int32Array;
  /** The first image's stamp: time 0. */
  readonly t0: bigint;
  /** The mean acceleration of the first IMU samples, at rest: up, in the IMU's frame. */
  private up?: [number, number, number];

  constructor(messages: Decoded[]) {
    let t0: bigint | undefined;
    for (const m of messages) {
      if (m.topic === "/camera/image_raw/compressed") {
        const s = stampNs(m.msg.header);
        if (t0 === undefined || s < t0) t0 = s;
      }
    }
    if (t0 === undefined) throw new Error("This recording has no camera images.");
    this.t0 = t0;

    const acc: [number, number, number] = [0, 0, 0];
    let samples = 0;
    for (const m of messages) {
      switch (m.topic) {
        case "/recording/info":
          this.info = parseInfo(m.msg.data);
          break;
        case "/camera/image_raw/compressed": {
          const s = stampNs(m.msg.header);
          this.frames.push({ t: this.sec(s), stamp: s, jpeg: m.msg.data });
          break;
        }
        case "/imu/data_raw": {
          const a = m.msg.linear_acceleration;
          acc[0] += a.x;
          acc[1] += a.y;
          acc[2] += a.z;
          samples++;
          break;
        }
      }
    }
    if (samples) this.up = [acc[0] / samples, acc[1] / samples, acc[2] / samples];
    this.frames.sort((a, b) => a.t - b.t);
    this.duration = this.frames[this.frames.length - 1].t;
    this.all = Int32Array.from(this.frames, (_, i) => i);
  }

  /** A stamp in seconds since the first image. */
  sec(stamp: bigint): number {
    return Number(stamp - this.t0) / 1e9;
  }

  /**
   * Quarter turns clockwise that show the camera image upright, as the phone was held at the
   * start: the accelerometer at rest points up, and the recording says how the camera sits
   * relative to the IMU. Undefined if the recording doesn't say.
   */
  uprightTurns(): number | undefined {
    const cam = (this.info?.raw.camera ?? {}) as Record<string, any>;
    const t: number[][] | undefined = cam.calibration?.T_imu_camera ?? cam.device?.T_imu_camera;
    if (!this.up || !Array.isArray(t) || t.length < 3) return undefined;
    // Up in the camera's frame: R_imu_camera transposed, applied to up in the IMU's frame.
    const [a, b, c] = this.up;
    const ux = t[0][0] * a + t[1][0] * b + t[2][0] * c;
    const uy = t[0][1] * a + t[1][1] * b + t[2][1] * c;
    if (!Number.isFinite(ux) || !Number.isFinite(uy)) return undefined;
    return turnsUp(ux, uy);
  }

  /** The frame shown at time t: the latest of `shown` at or before it. */
  frameAt(shown: Int32Array, t: number): number {
    return shown[this.shownIndexAt(shown, t)];
  }

  /** The frame n frames of `shown` after (or before, if negative) the one at time t. */
  stepFrom(shown: Int32Array, t: number, n: number): number {
    const k = Math.min(shown.length - 1, Math.max(0, this.shownIndexAt(shown, t) + n));
    return shown[k];
  }

  private shownIndexAt(shown: Int32Array, t: number): number {
    let lo = 0;
    let hi = shown.length - 1;
    while (lo < hi) {
      const mid = (lo + hi + 1) >> 1;
      if (this.frames[shown[mid]].t <= t) lo = mid;
      else hi = mid - 1;
    }
    return lo;
  }
}
