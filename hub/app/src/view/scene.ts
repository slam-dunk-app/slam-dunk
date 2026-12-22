// The 3D view: world frame z up (gravity), grid of 1 m cells on z = 0, each
// shown run's trajectory in its backend's colour, and the camera. Follows
// ROS/RViz conventions: right-handed, x/y/z axes drawn red/green/blue, metres.
//
// One run is in focus: the world is its world, the camera is drawn as a
// frustum showing the current image, and its landmarks are shown. The other
// runs are aligned to it (data/align.ts), each with a small frustum of its own.

import * as THREE from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { Line2 } from "three/examples/jsm/lines/Line2.js";
import { LineGeometry } from "three/examples/jsm/lines/LineGeometry.js";
import { LineMaterial } from "three/examples/jsm/lines/LineMaterial.js";
import { apply, applyToOrientation, type Similarity } from "../data/align";
import type { Recording } from "../data/recording";
import { LandmarkMap, type Run, type Vec3 } from "../data/run";
import { palette } from "./palette";

const FRUSTUM_DEPTH = 0.3; // m
const CHASE_OFFSET = new THREE.Vector3(-1.6, -2.4, 1.8);
const FADE_AFTER_S = 15; // map points fade to this age

/** A run to show, in the focused run's world. */
export interface Track {
  key: string;
  run: Run;
  color: string;
  transform: Similarity;
}

/** A track as drawn. */
interface Drawn {
  track: Track;
  /** The trajectory's positions in the shown world. */
  positions: Vec3[];
  past: Line2;
  ahead: Line2;
  /** Its own small frustum (the focused run's camera is the big one). */
  rig?: THREE.Object3D;
}

function dot(size = 64): THREE.Texture {
  const c = document.createElement("canvas");
  c.width = c.height = size;
  const g = c.getContext("2d")!;
  g.fillStyle = "#fff";
  g.beginPath();
  g.arc(size / 2, size / 2, size / 2 - 2, 0, Math.PI * 2);
  g.fill();
  return new THREE.CanvasTexture(c);
}

export class SceneView {
  readonly el = document.createElement("div");
  follow = true;
  showAhead = true;
  showRays = false;

  private renderer = new THREE.WebGLRenderer({ antialias: true });
  private scene = new THREE.Scene();
  private camera = new THREE.PerspectiveCamera(50, 1, 0.02, 500);
  private controls: OrbitControls;
  private lineMaterials: LineMaterial[] = [];

  private drawn: Drawn[] = [];
  private focus?: Drawn;
  private map?: LandmarkMap;
  private grid = new THREE.Group();
  private rig = new THREE.Group();
  private imageCanvas = document.createElement("canvas");
  private imageTexture: THREE.CanvasTexture;
  private points: THREE.Points;
  private pointColors = new Float32Array(0);
  private rays: THREE.LineSegments;
  private highlight: THREE.Group;
  private highlightRay: THREE.Line;
  private dotTexture = dot();

  private frame = -1;
  private highlightId?: number;
  private lastTime = performance.now();

  constructor(private recording: Recording) {
    this.el.className = "scene";
    this.renderer.setPixelRatio(Math.min(devicePixelRatio, 2));
    this.el.appendChild(this.renderer.domElement);
    this.scene.background = new THREE.Color(palette.background);

    this.camera.up.set(0, 0, 1);
    this.controls = new OrbitControls(this.camera, this.renderer.domElement);
    this.controls.enableDamping = true;
    this.controls.dampingFactor = 0.12;
    this.controls.screenSpacePanning = true;

    this.scene.add(this.grid);
    this.buildGrid();
    this.scene.add(new THREE.AxesHelper(0.5)); // world origin: x red, y green, z blue

    // Landmarks of the focused run.
    this.points = new THREE.Points(
      new THREE.BufferGeometry(),
      new THREE.PointsMaterial({
        size: 5,
        sizeAttenuation: false,
        vertexColors: true,
        map: this.dotTexture,
        alphaTest: 0.5,
        transparent: false,
      }),
    );
    this.points.frustumCulled = false;
    this.scene.add(this.points);

    // Rays from the camera to the landmarks it tracks now.
    this.rays = new THREE.LineSegments(
      new THREE.BufferGeometry(),
      new THREE.LineBasicMaterial({ color: palette.tracked, transparent: true, opacity: 0.22 }),
    );
    this.rays.frustumCulled = false;
    this.scene.add(this.rays);

    // The focused run's camera: frustum plus its current image on the far plane.
    this.imageCanvas.width = 320;
    this.imageCanvas.height = 240;
    this.imageTexture = new THREE.CanvasTexture(this.imageCanvas);
    this.imageTexture.colorSpace = THREE.SRGBColorSpace;
    this.buildRig();
    this.scene.add(this.rig);

    // Highlighted landmark (hovered in the camera view).
    this.highlight = new THREE.Group();
    this.highlight.add(
      new THREE.Mesh(new THREE.SphereGeometry(0.035, 16, 12), new THREE.MeshBasicMaterial({ color: palette.highlight })),
    );
    this.highlight.visible = false;
    this.scene.add(this.highlight);
    this.highlightRay = new THREE.Line(
      new THREE.BufferGeometry().setFromPoints([new THREE.Vector3(), new THREE.Vector3()]),
      new THREE.LineBasicMaterial({ color: palette.highlight }),
    );
    this.highlightRay.frustumCulled = false;
    this.highlightRay.visible = false;
    this.scene.add(this.highlightRay);

    new ResizeObserver(() => this.resize()).observe(this.el);
    this.controls.target.set(0, 0, 0);
    this.camera.position.copy(CHASE_OFFSET);
  }

  /**
   * The runs to show, already aligned to the focused one (key `focus`, which is among them).
   * Without a focused run, nothing is shown but the grid.
   */
  setTracks(tracks: Track[], focus: string | undefined): void {
    for (const d of this.drawn) {
      this.scene.remove(d.past, d.ahead);
      if (d.rig) this.scene.remove(d.rig);
      for (const l of [d.past, d.ahead]) {
        l.geometry.dispose();
        (l.material as LineMaterial).dispose();
        this.lineMaterials = this.lineMaterials.filter((m) => m !== l.material);
      }
    }
    const focusChanged = this.focus?.track.run !== tracks.find((t) => t.key === focus)?.run;
    this.drawn = tracks.map((track) => {
      const positions = track.run.poses.map((p) => apply(track.transform, p.p));
      const flat = positions.flat();
      const isFocus = track.key === focus;
      // The rest of the path, faintly: in the run's colour once there are several.
      const ahead = this.line(flat, tracks.length > 1 ? track.color : palette.trajectoryAhead, 1.5, tracks.length > 1 ? 0.22 : 0.14);
      const past = this.line(flat, track.color, isFocus ? 3 : 2, 1);
      ahead.visible = this.showAhead;
      // The focused run's line on top.
      past.renderOrder = isFocus ? 2 : 1;
      this.scene.add(ahead, past);
      const d: Drawn = { track, positions, past, ahead };
      if (!isFocus) {
        d.rig = this.smallRig(track.color);
        this.scene.add(d.rig);
      }
      return d;
    });
    this.focus = this.drawn.find((d) => d.track.key === focus);

    if (focusChanged) {
      const run = this.focus?.track.run;
      this.map = run ? new LandmarkMap(run) : undefined;
      const g = this.points.geometry;
      const positions = this.map?.positions ?? new Float32Array(0);
      this.pointColors = new Float32Array(positions.length);
      g.setAttribute("position", new THREE.BufferAttribute(positions, 3));
      g.setAttribute("color", new THREE.BufferAttribute(this.pointColors, 3));
      g.setDrawRange(0, 0);
    }
    this.buildGrid();
    const f = this.frame;
    this.frame = -1;
    if (f >= 0) this.setFrame(f);
  }

  private line(positions: number[], color: string, width: number, opacity: number): Line2 {
    const g = new LineGeometry();
    g.setPositions(positions.length >= 6 ? positions : [0, 0, 0, 0, 0, 0]);
    const m = new LineMaterial({
      color: new THREE.Color(color).getHex(),
      linewidth: width,
      transparent: opacity < 1,
      opacity,
      depthWrite: opacity === 1,
    });
    const { clientWidth: w, clientHeight: h } = this.el;
    if (w && h) m.resolution.set(w, h);
    this.lineMaterials.push(m);
    const l = new Line2(g, m);
    l.frustumCulled = false;
    return l;
  }

  /** The grid covers every shown trajectory with a margin. */
  private buildGrid(): void {
    for (const c of [...this.grid.children]) {
      this.grid.remove(c);
      const l = c as THREE.LineSegments;
      l.geometry.dispose();
      (l.material as THREE.Material).dispose();
    }
    let [x0, y0, x1, y1] = [-3, -3, 3, 3];
    for (const d of this.drawn) {
      for (const p of d.positions) {
        if (!Number.isFinite(p[0]) || !Number.isFinite(p[1])) continue;
        x0 = Math.min(x0, p[0]);
        y0 = Math.min(y0, p[1]);
        x1 = Math.max(x1, p[0]);
        y1 = Math.max(y1, p[1]);
      }
    }
    // A diverged run mustn't make a grid of millions of lines.
    const LIMIT = 200;
    x0 = Math.max(-LIMIT, Math.floor(x0) - 3);
    y0 = Math.max(-LIMIT, Math.floor(y0) - 3);
    x1 = Math.min(LIMIT, Math.ceil(x1) + 3);
    y1 = Math.min(LIMIT, Math.ceil(y1) + 3);
    const minor: number[] = [];
    const major: number[] = [];
    for (let x = x0; x <= x1; x++) (x % 5 === 0 ? major : minor).push(x, y0, 0, x, y1, 0);
    for (let y = y0; y <= y1; y++) (y % 5 === 0 ? major : minor).push(x0, y, 0, x1, y, 0);
    for (const [pts, color] of [
      [minor, palette.grid],
      [major, palette.gridMajor],
    ] as const) {
      const g = new THREE.BufferGeometry();
      g.setAttribute("position", new THREE.Float32BufferAttribute(pts, 3));
      this.grid.add(new THREE.LineSegments(g, new THREE.LineBasicMaterial({ color })));
    }
  }

  /** Image corners at depth d, in the camera frame (x right, y down, z forward). */
  private corners(d: number): THREE.Vector3[] {
    const { cam } = this.recording.info ?? { cam: { width: 4, height: 3, fx: 3, fy: 3, cx: 2, cy: 1.5 } };
    const corner = (u: number, v: number) => new THREE.Vector3(((u - cam.cx) / cam.fx) * d, ((v - cam.cy) / cam.fy) * d, d);
    return [corner(0, 0), corner(cam.width, 0), corner(cam.width, cam.height), corner(0, cam.height)];
  }

  private frustum(d: number, color: string): THREE.LineSegments {
    const c = this.corners(d);
    const o = new THREE.Vector3();
    const pts = [o, c[0], o, c[1], o, c[2], o, c[3], c[0], c[1], c[1], c[2], c[2], c[3], c[3], c[0]];
    return new THREE.LineSegments(new THREE.BufferGeometry().setFromPoints(pts), new THREE.LineBasicMaterial({ color }));
  }

  private buildRig(): void {
    const d = FRUSTUM_DEPTH;
    const c = this.corners(d);
    this.rig.add(this.frustum(d, palette.camera));
    // "Up" marker on the top edge so the image orientation is unambiguous.
    const mid = c[0].clone().add(c[1]).multiplyScalar(0.5);
    const tip = mid.clone().add(new THREE.Vector3(0, -0.06, 0));
    const left = mid.clone().add(new THREE.Vector3(-0.05, 0, 0));
    const right = mid.clone().add(new THREE.Vector3(0.05, 0, 0));
    this.rig.add(
      new THREE.Mesh(
        new THREE.BufferGeometry().setFromPoints([left, right, tip]),
        new THREE.MeshBasicMaterial({ color: palette.camera, side: THREE.DoubleSide }),
      ),
    );
    // The image on the far plane. A plane's +y is the image's up, which is
    // the camera's -y, hence the half turn about x.
    const w = c[1].x - c[0].x;
    const h = c[3].y - c[0].y;
    const plane = new THREE.Mesh(
      new THREE.PlaneGeometry(w, h),
      new THREE.MeshBasicMaterial({
        map: this.imageTexture,
        side: THREE.DoubleSide,
        transparent: true,
        opacity: 0.85,
        depthWrite: false,
      }),
    );
    plane.position.set((c[0].x + c[1].x) / 2, (c[0].y + c[3].y) / 2, d);
    plane.rotation.x = Math.PI;
    this.rig.add(plane);
    this.rig.visible = false;
  }

  /** Another run's camera: a smaller frustum in its colour, and a dot at its centre. */
  private smallRig(color: string): THREE.Object3D {
    const g = new THREE.Group();
    g.add(this.frustum(FRUSTUM_DEPTH * 0.6, color));
    const centre = new THREE.Points(
      new THREE.BufferGeometry().setFromPoints([new THREE.Vector3()]),
      new THREE.PointsMaterial({ color, size: 9, sizeAttenuation: false, map: this.dotTexture, alphaTest: 0.5 }),
    );
    g.add(centre);
    g.visible = false;
    return g;
  }

  /** Shows the moment of camera frame `frame`. */
  setFrame(frame: number, image?: ImageBitmap): void {
    if (image) {
      const g = this.imageCanvas.getContext("2d")!;
      g.drawImage(image, 0, 0, this.imageCanvas.width, this.imageCanvas.height);
      this.imageTexture.needsUpdate = true;
    }
    if (frame === this.frame) return;
    this.frame = frame;

    for (const d of this.drawn) {
      const run = d.track.run;
      const pi = run.framePose[frame];
      d.past.geometry.instanceCount = Math.max(0, pi);
      d.past.visible = pi > 0;
      const rig = d === this.focus ? this.rig : d.rig!;
      rig.visible = pi >= 0;
      if (pi >= 0) {
        rig.position.set(...d.positions[pi]);
        rig.quaternion.set(...applyToOrientation(d.track.transform, run.poses[pi].q));
      }
    }
    if (!this.focus) this.rig.visible = false;
    this.updateLandmarks(frame);
    this.updateHighlight();
  }

  /** The focused run's landmarks: tracked now in the tracked colour, older ones fading out. */
  private updateLandmarks(frame: number): void {
    const pg = this.points.geometry;
    const run = this.focus?.track.run;
    const map = this.map;
    if (!run || !map) {
      pg.setDrawRange(0, 0);
      this.rays.geometry.setAttribute("position", new THREE.Float32BufferAttribute([], 3));
      return;
    }
    map.update(frame);
    const t = this.recording.frames[frame].t;
    const mapC = new THREE.Color(palette.map);
    const bg = new THREE.Color(palette.background);
    const tmp = new THREE.Color();
    for (let s = 0; s < map.count; s++) {
      const age = Math.max(0, t - map.lastSeen[s]);
      tmp.copy(mapC).lerp(bg, Math.min(age / FADE_AFTER_S, 1) * 0.65);
      this.pointColors.set([tmp.r, tmp.g, tmp.b], 3 * s);
    }
    const tracked = new THREE.Color(palette.tracked);
    const pi = run.framePose[frame];
    const li = run.frameLandmarks[frame];
    const rayPts: number[] = [];
    if (li >= 0 && pi >= 0) {
      const lf = run.landmarks[li];
      const o = run.poses[pi].p;
      for (let k = 0; k < lf.ids.length; k++) {
        const s = map.slotOf(lf.ids[k]);
        if (s === undefined) continue;
        this.pointColors.set([tracked.r, tracked.g, tracked.b], 3 * s);
        rayPts.push(...o, lf.xyz[3 * k], lf.xyz[3 * k + 1], lf.xyz[3 * k + 2]);
      }
    }
    pg.setDrawRange(0, map.count);
    pg.attributes.position.needsUpdate = true;
    pg.attributes.color.needsUpdate = true;
    this.rays.geometry.setAttribute("position", new THREE.Float32BufferAttribute(rayPts, 3));
  }

  /** The focused run's landmarks so far. */
  get mapCount(): number {
    return this.map?.count ?? 0;
  }

  setHighlight(id: number | undefined): void {
    this.highlightId = id;
    this.updateHighlight();
  }

  private updateHighlight(): void {
    const run = this.focus?.track.run;
    const s = this.highlightId === undefined ? undefined : this.map?.slotOf(this.highlightId);
    const pi = run && this.frame >= 0 ? run.framePose[this.frame] : -1;
    const on = !!run && s !== undefined && pi >= 0;
    this.highlight.visible = on;
    this.highlightRay.visible = on;
    if (!on) return;
    const p = this.map!.positions.subarray(3 * s!, 3 * s! + 3);
    this.highlight.position.set(p[0], p[1], p[2]);
    const attr = this.highlightRay.geometry.attributes.position as THREE.BufferAttribute;
    attr.setXYZ(0, ...run!.poses[pi].p);
    attr.setXYZ(1, p[0], p[1], p[2]);
    attr.needsUpdate = true;
  }

  /** Where the followed camera is: the focused run's at this frame. */
  private followed(): THREE.Vector3 | undefined {
    const d = this.focus;
    if (!d || this.frame < 0) return undefined;
    const pi = d.track.run.framePose[this.frame];
    return pi >= 0 ? new THREE.Vector3(...d.positions[pi]) : undefined;
  }

  setFollow(on: boolean): void {
    this.follow = on;
    if (on) {
      const target = this.followed() ?? new THREE.Vector3();
      this.controls.target.copy(target);
      this.camera.position.copy(target).add(CHASE_OFFSET);
    }
  }

  /** Looks straight down, keeping the current target and distance. */
  topView(): void {
    const dist = Math.max(4, this.camera.position.distanceTo(this.controls.target));
    this.camera.position.copy(this.controls.target).add(new THREE.Vector3(0, -0.001, dist));
  }

  /** Frames every shown trajectory. */
  fit(): void {
    this.follow = false;
    const box = new THREE.Box3();
    for (const d of this.drawn) for (const p of d.positions) if (p.every(Number.isFinite)) box.expandByPoint(new THREE.Vector3(...p));
    if (box.isEmpty()) box.set(new THREE.Vector3(-2, -2, 0), new THREE.Vector3(2, 2, 0));
    const center = box.getCenter(new THREE.Vector3());
    const size = box.getSize(new THREE.Vector3()).length();
    const dist = (size / 2 / Math.tan(THREE.MathUtils.degToRad(this.camera.fov / 2))) * 1.1 + 1;
    this.controls.target.copy(center);
    this.camera.position.copy(center).add(new THREE.Vector3(-0.35, -0.6, 1).normalize().multiplyScalar(dist));
  }

  setShowAhead(on: boolean): void {
    this.showAhead = on;
    for (const d of this.drawn) d.ahead.visible = on;
  }

  setShowRays(on: boolean): void {
    this.showRays = on;
    this.rays.visible = on;
  }

  private resize(): void {
    const w = this.el.clientWidth;
    const h = this.el.clientHeight;
    if (!w || !h) return;
    this.renderer.setSize(w, h);
    this.camera.aspect = w / h;
    this.camera.updateProjectionMatrix();
    for (const m of this.lineMaterials) m.resolution.set(w, h);
  }

  render(): void {
    const now = performance.now();
    const dt = Math.min(0.1, (now - this.lastTime) / 1000);
    this.lastTime = now;
    if (this.follow) {
      const want = this.followed();
      if (want) {
        // Move target and camera together, smoothly, so orbiting still works.
        const step = want.sub(this.controls.target).multiplyScalar(1 - Math.exp(-dt * 8));
        this.controls.target.add(step);
        this.camera.position.add(step);
      }
    }
    this.controls.update();
    this.renderer.render(this.scene, this.camera);
  }
}
