// Aligning one run's trajectory to another's, to show and compare them in one
// world. Each backend chooses its own world frame (docs/backend-interface.md):
//
// - Two runs that used the IMU share "up" and metres; only the heading and the
//   origin differ, so the alignment is a turn about z and a shift (4 degrees
//   of freedom).
// - If either didn't, orientation and scale are arbitrary too: the alignment
//   is a similarity transform (Sim(3): rotation, shift and scale).
//
// The rotation is Horn's closed form ("Closed-form solution of absolute
// orientation using unit quaternions", 1987), with the scale as in Umeyama
// (1991), the same as scripts/compare_runs.py. Poses are paired by timestamp.

import type { Pose, Quat, Vec3 } from "./run";

export type AlignKind = "yaw" | "sim3";

/** x ↦ s·R·x + t, with R as a unit quaternion (x, y, z, w). */
export interface Similarity {
  s: number;
  q: Quat;
  t: Vec3;
}

export interface Alignment {
  kind: AlignKind;
  transform: Similarity;
  /** Pose pairs it was computed from. */
  matched: number;
  /** Root mean square distance between the paired positions after aligning (absolute trajectory error). */
  rmse: number;
}

export const IDENTITY: Similarity = { s: 1, q: [0, 0, 0, 1], t: [0, 0, 0] };

/** Poses closer in time than this are paired. */
const MAX_DT = 0.05;
/** Fewer pairs than this aren't enough to say how the runs relate. */
const MIN_PAIRS = 10;

/** For each pose of `a`, the pose of `b` nearest in time, if within MAX_DT. Both sorted by time. */
export function pairPoses(a: Pose[], b: Pose[]): [number, number][] {
  const pairs: [number, number][] = [];
  let j = 0;
  for (let i = 0; i < a.length; i++) {
    const t = a[i].t;
    while (j + 1 < b.length && Math.abs(b[j + 1].t - t) <= Math.abs(b[j].t - t)) j++;
    if (b.length && Math.abs(b[j].t - t) <= MAX_DT) pairs.push([i, j]);
  }
  return pairs;
}

/** The transform that best maps `src`'s trajectory onto `dst`'s, or undefined if they hardly overlap. */
export function align(dst: Pose[], src: Pose[], kind: AlignKind): Alignment | undefined {
  const pairs = pairPoses(dst, src);
  if (pairs.length < MIN_PAIRS) return undefined;
  const Y = pairs.map(([i]) => dst[i].p);
  const X = pairs.map(([, j]) => src[j].p);
  const n = pairs.length;
  const mean = (P: Vec3[]): Vec3 => {
    const m: Vec3 = [0, 0, 0];
    for (const p of P) for (let k = 0; k < 3; k++) m[k] += p[k] / n;
    return m;
  };
  const mx = mean(X);
  const my = mean(Y);
  const x = X.map((p) => sub(p, mx));
  const y = Y.map((p) => sub(p, my));

  let q: Quat;
  let s = 1;
  if (kind === "yaw") {
    let sin = 0;
    let cos = 0;
    for (let k = 0; k < n; k++) {
      sin += x[k][0] * y[k][1] - x[k][1] * y[k][0];
      cos += x[k][0] * y[k][0] + x[k][1] * y[k][1];
    }
    const half = Math.atan2(sin, cos) / 2;
    q = [0, 0, Math.sin(half), Math.cos(half)];
  } else {
    // S[a][b] = Σ x_a y_b.
    const S = [0, 1, 2].map((a) => [0, 1, 2].map((b) => x.reduce((acc, xi, k) => acc + xi[a] * y[k][b], 0)));
    const [[xx, xy, xz], [yx, yy, yz], [zx, zy, zz]] = S;
    const N = [
      [xx + yy + zz, yz - zy, zx - xz, xy - yx],
      [yz - zy, xx - yy - zz, xy + yx, zx + xz],
      [zx - xz, xy + yx, -xx + yy - zz, yz + zy],
      [xy - yx, zx + xz, yz + zy, -xx - yy + zz],
    ];
    const [w, qx, qy, qz] = largestEigenvector(N);
    q = normalize([qx, qy, qz, w]);
    let num = 0;
    let den = 0;
    for (let k = 0; k < n; k++) {
      num += dot(y[k], rotate(q, x[k]));
      den += dot(x[k], x[k]);
    }
    s = den > 1e-12 ? num / den : 1;
    if (!(s > 0)) s = 1;
  }
  const rm = rotate(q, mx);
  const t: Vec3 = [my[0] - s * rm[0], my[1] - s * rm[1], my[2] - s * rm[2]];
  const transform = { s, q, t };

  let sq = 0;
  for (let k = 0; k < n; k++) {
    const d = sub(apply(transform, X[k]), Y[k]);
    sq += dot(d, d);
  }
  return { kind, transform, matched: n, rmse: Math.sqrt(sq / n) };
}

export function apply(T: Similarity, p: Vec3): Vec3 {
  const r = rotate(T.q, p);
  return [T.s * r[0] + T.t[0], T.s * r[1] + T.t[1], T.s * r[2] + T.t[2]];
}

/** An orientation (world ← camera) in the aligned world. */
export function applyToOrientation(T: Similarity, q: Quat): Quat {
  return multiply(T.q, q);
}

// ---------------------------------------------------------------- small maths

function sub(a: Vec3, b: Vec3): Vec3 {
  return [a[0] - b[0], a[1] - b[1], a[2] - b[2]];
}

function dot(a: Vec3, b: Vec3): number {
  return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
}

function normalize(q: Quat): Quat {
  const n = Math.hypot(...q) || 1;
  return [q[0] / n, q[1] / n, q[2] / n, q[3] / n];
}

/** a·b for quaternions (x, y, z, w). */
function multiply(a: Quat, b: Quat): Quat {
  const [ax, ay, az, aw] = a;
  const [bx, by, bz, bw] = b;
  return [
    aw * bx + ax * bw + ay * bz - az * by,
    aw * by - ax * bz + ay * bw + az * bx,
    aw * bz + ax * by - ay * bx + az * bw,
    aw * bw - ax * bx - ay * by - az * bz,
  ];
}

export function rotate(q: Quat, v: Vec3): Vec3 {
  const [x, y, z, w] = q;
  // v + 2w(u × v) + 2u × (u × v), u = (x, y, z).
  const cx = y * v[2] - z * v[1];
  const cy = z * v[0] - x * v[2];
  const cz = x * v[1] - y * v[0];
  return [
    v[0] + 2 * (w * cx + y * cz - z * cy),
    v[1] + 2 * (w * cy + z * cx - x * cz),
    v[2] + 2 * (w * cz + x * cy - y * cx),
  ];
}

/** The eigenvector of a symmetric 4×4 matrix with the largest eigenvalue (Jacobi rotations). */
export function largestEigenvector(m: number[][]): [number, number, number, number] {
  const a = m.map((r) => [...r]);
  const v: number[][] = [0, 1, 2, 3].map((i) => [0, 1, 2, 3].map((j) => (i === j ? 1 : 0)));
  for (let sweep = 0; sweep < 50; sweep++) {
    let off = 0;
    for (let p = 0; p < 4; p++) for (let q = p + 1; q < 4; q++) off += a[p][q] * a[p][q];
    if (off < 1e-22) break;
    for (let p = 0; p < 4; p++) {
      for (let q = p + 1; q < 4; q++) {
        if (Math.abs(a[p][q]) < 1e-300) continue;
        const theta = (a[q][q] - a[p][p]) / (2 * a[p][q]);
        const t = Math.sign(theta || 1) / (Math.abs(theta) + Math.sqrt(theta * theta + 1));
        const c = 1 / Math.sqrt(t * t + 1);
        const s = t * c;
        for (let k = 0; k < 4; k++) {
          const akp = a[k][p];
          const akq = a[k][q];
          a[k][p] = c * akp - s * akq;
          a[k][q] = s * akp + c * akq;
        }
        for (let k = 0; k < 4; k++) {
          const apk = a[p][k];
          const aqk = a[q][k];
          a[p][k] = c * apk - s * aqk;
          a[q][k] = s * apk + c * aqk;
        }
        for (let k = 0; k < 4; k++) {
          const vkp = v[k][p];
          const vkq = v[k][q];
          v[k][p] = c * vkp - s * vkq;
          v[k][q] = s * vkp + c * vkq;
        }
      }
    }
  }
  let best = 0;
  for (let i = 1; i < 4; i++) if (a[i][i] > a[best][best]) best = i;
  return [v[0][best], v[1][best], v[2][best], v[3][best]];
}
