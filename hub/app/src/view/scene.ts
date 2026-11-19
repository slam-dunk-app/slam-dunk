// The 3D view: world frame z up (gravity), grid of 1 m cells on z = 0,
// trajectory, the camera as a frustum showing its current image, and the
// landmarks. Follows ROS/RViz conventions: right-handed, x/y/z axes drawn
// red/green/blue, metres.

import * as THREE from "three";
import { OrbitControls } from "three/examples/jsm/controls/OrbitControls.js";
import { Line2 } from "three/examples/jsm/lines/Line2.js";
import { LineGeometry } from "three/examples/jsm/lines/LineGeometry.js";
import { LineMaterial } from "three/examples/jsm/lines/LineMaterial.js";
import type { LandmarkMap, Run } from "../data/run";
import { palette } from "./palette";

const FRUSTUM_DEPTH = 0.3; // m
const CHASE_OFFSET = new THREE.Vector3(-1.6, -2.4, 1.8);
const FADE_AFTER_S = 15; // map points fade to this age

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

  private past: Line2;
  private rig = new THREE.Group();
  private imageCanvas = document.createElement("canvas");
  private imageTexture: THREE.CanvasTexture;
  private points: THREE.Points;
  private pointColors: Float32Array;
  private rays: THREE.LineSegments;
  private highlight: THREE.Group;
  private highlightRay: THREE.Line;

  private frame = -1;
  private highlightId?: number;
  private lastTime = performance.now();

  constructor(
    private run: Run,
    private map: LandmarkMap,
  ) {
    this.el.className = "scene";
    this.renderer.setPixelRatio(Math.min(devicePixelRatio, 2));
    this.el.appendChild(this.renderer.domElement);
    this.scene.background = new THREE.Color(palette.background);

    this.camera.up.set(0, 0, 1);
    this.controls = new OrbitControls(this.camera, this.renderer.domElement);
    this.controls.enableDamping = true;
    this.controls.dampingFactor = 0.12;
    this.controls.screenSpacePanning = true;

    this.addGrid();
    this.scene.add(new THREE.AxesHelper(0.5)); // world origin: x red, y green, z blue

    // Trajectory: the part already travelled, and (replay only) the rest, faint.
    const positions = run.poses.flatMap((p) => p.p);
    const ahead = this.line(positions, palette.trajectoryAhead, 1.5, 0.14);
    ahead.name = "ahead";
    this.scene.add(ahead);
    this.past = this.line(positions, palette.trajectory, 3, 1);
    this.scene.add(this.past);

    // Landmarks.
    const pg = new THREE.BufferGeometry();
    pg.setAttribute("position", new THREE.BufferAttribute(map.positions, 3));
    this.pointColors = new Float32Array(map.positions.length);
    pg.setAttribute("color", new THREE.BufferAttribute(this.pointColors, 3));
    pg.setDrawRange(0, 0);
    this.points = new THREE.Points(
      pg,
      new THREE.PointsMaterial({
        size: 5,
        sizeAttenuation: false,
        vertexColors: true,
        map: dot(),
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

    // The camera: frustum plus its current image on the far plane.
    this.imageCanvas.width = 320;
    this.imageCanvas.height = 240;
    this.imageTexture = new THREE.CanvasTexture(this.imageCanvas);
    this.imageTexture.colorSpace = THREE.SRGBColorSpace;
    this.buildRig();
    this.scene.add(this.rig);

    // Highlighted landmark (hovered in the camera view).
    this.highlight = new THREE.Group();
    const ring = new THREE.Mesh(
      new THREE.SphereGeometry(0.035, 16, 12),
      new THREE.MeshBasicMaterial({ color: palette.highlight }),
    );
    this.highlight.add(ring);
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
    this.lineMaterials.push(m);
    const l = new Line2(g, m);
    l.frustumCulled = false;
    return l;
  }

  private addGrid(): void {
    let [x0, y0, x1, y1] = [-3, -3, 3, 3];
    for (const { p } of this.run.poses) {
      x0 = Math.min(x0, p[0]);
      y0 = Math.min(y0, p[1]);
      x1 = Math.max(x1, p[0]);
      y1 = Math.max(y1, p[1]);
    }
    x0 = Math.floor(x0) - 3;
    y0 = Math.floor(y0) - 3;
    x1 = Math.ceil(x1) + 3;
    y1 = Math.ceil(y1) + 3;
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
      this.scene.add(new THREE.LineSegments(g, new THREE.LineBasicMaterial({ color })));
    }
  }

  private buildRig(): void {
    const { cam } = this.run.info ?? { cam: { width: 4, height: 3, fx: 3, fy: 3, cx: 2, cy: 1.5 } };
    const d = FRUSTUM_DEPTH;
    // Image corners at depth d, in the camera frame (x right, y down, z forward).
    const corner = (u: number, v: number) => new THREE.Vector3(((u - cam.cx) / cam.fx) * d, ((v - cam.cy) / cam.fy) * d, d);
    const c = [corner(0, 0), corner(cam.width, 0), corner(cam.width, cam.height), corner(0, cam.height)];
    const o = new THREE.Vector3();
    const pts = [o, c[0], o, c[1], o, c[2], o, c[3], c[0], c[1], c[1], c[2], c[2], c[3], c[3], c[0]];
    this.rig.add(
      new THREE.LineSegments(
        new THREE.BufferGeometry().setFromPoints(pts),
        new THREE.LineBasicMaterial({ color: palette.camera }),
      ),
    );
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

  /** Shows the moment of camera frame `frame`. */
  setFrame(frame: number, image?: ImageBitmap): void {
    if (image) {
      const g = this.imageCanvas.getContext("2d")!;
      g.drawImage(image, 0, 0, this.imageCanvas.width, this.imageCanvas.height);
      this.imageTexture.needsUpdate = true;
    }
    if (frame === this.frame) return;
    this.frame = frame;
    const run = this.run;
    const pi = run.framePose[frame];

    this.past.geometry.instanceCount = Math.max(0, pi);
    this.past.visible = pi > 0;
    this.rig.visible = pi >= 0;
    if (pi >= 0) {
      const pose = run.poses[pi];
      this.rig.position.set(...pose.p);
      this.rig.quaternion.set(...pose.q);
    }

    // Landmarks: tracked now in the tracked colour, older ones fading out.
    this.map.update(frame);
    const t = run.frames[frame].t;
    const mapC = new THREE.Color(palette.map);
    const bg = new THREE.Color(palette.background);
    const tmp = new THREE.Color();
    for (let s = 0; s < this.map.count; s++) {
      const age = Math.max(0, t - this.map.lastSeen[s]);
      tmp.copy(mapC).lerp(bg, Math.min(age / FADE_AFTER_S, 1) * 0.65);
      this.pointColors.set([tmp.r, tmp.g, tmp.b], 3 * s);
    }
    const tracked = new THREE.Color(palette.tracked);
    const li = run.frameLandmarks[frame];
    const rayPts: number[] = [];
    if (li >= 0 && pi >= 0) {
      const lf = run.landmarks[li];
      const o = run.poses[pi].p;
      for (let k = 0; k < lf.ids.length; k++) {
        const s = this.map.slotOf(lf.ids[k]);
        if (s === undefined) continue;
        this.pointColors.set([tracked.r, tracked.g, tracked.b], 3 * s);
        rayPts.push(...o, lf.xyz[3 * k], lf.xyz[3 * k + 1], lf.xyz[3 * k + 2]);
      }
    }
    const pg = this.points.geometry;
    pg.setDrawRange(0, this.map.count);
    pg.attributes.position.needsUpdate = true;
    pg.attributes.color.needsUpdate = true;
    this.rays.geometry.setAttribute("position", new THREE.Float32BufferAttribute(rayPts, 3));
    this.updateHighlight();
  }

  setHighlight(id: number | undefined): void {
    this.highlightId = id;
    this.updateHighlight();
  }

  private updateHighlight(): void {
    const s = this.highlightId === undefined ? undefined : this.map.slotOf(this.highlightId);
    const pi = this.frame >= 0 ? this.run.framePose[this.frame] : -1;
    const on = s !== undefined && pi >= 0;
    this.highlight.visible = on;
    this.highlightRay.visible = on;
    if (!on) return;
    const p = this.map.positions.subarray(3 * s!, 3 * s! + 3);
    this.highlight.position.set(p[0], p[1], p[2]);
    const attr = this.highlightRay.geometry.attributes.position as THREE.BufferAttribute;
    attr.setXYZ(0, ...this.run.poses[pi].p);
    attr.setXYZ(1, p[0], p[1], p[2]);
    attr.needsUpdate = true;
  }

  setFollow(on: boolean): void {
    this.follow = on;
    if (on) {
      const pi = this.run.framePose[Math.max(0, this.frame)];
      const target = pi >= 0 ? new THREE.Vector3(...this.run.poses[pi].p) : new THREE.Vector3();
      this.controls.target.copy(target);
      this.camera.position.copy(target).add(CHASE_OFFSET);
    }
  }

  /** Looks straight down, keeping the current target and distance. */
  topView(): void {
    const dist = Math.max(4, this.camera.position.distanceTo(this.controls.target));
    this.camera.position.copy(this.controls.target).add(new THREE.Vector3(0, -0.001, dist));
  }

  /** Frames the whole trajectory. */
  fit(): void {
    this.follow = false;
    const box = new THREE.Box3();
    for (const { p } of this.run.poses) box.expandByPoint(new THREE.Vector3(...p));
    if (box.isEmpty()) box.set(new THREE.Vector3(-2, -2, 0), new THREE.Vector3(2, 2, 0));
    const center = box.getCenter(new THREE.Vector3());
    const size = box.getSize(new THREE.Vector3()).length();
    const dist = (size / 2 / Math.tan(THREE.MathUtils.degToRad(this.camera.fov / 2))) * 1.1 + 1;
    this.controls.target.copy(center);
    this.camera.position.copy(center).add(new THREE.Vector3(-0.35, -0.6, 1).normalize().multiplyScalar(dist));
  }

  setShowAhead(on: boolean): void {
    this.showAhead = on;
    this.scene.getObjectByName("ahead")!.visible = on;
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
    if (this.follow && this.frame >= 0) {
      const pi = this.run.framePose[this.frame];
      if (pi >= 0) {
        // Move target and camera together, smoothly, so orbiting still works.
        const want = new THREE.Vector3(...this.run.poses[pi].p);
        const step = want.sub(this.controls.target).multiplyScalar(1 - Math.exp(-dt * 8));
        this.controls.target.add(step);
        this.camera.position.add(step);
      }
    }
    this.controls.update();
    this.renderer.render(this.scene, this.camera);
  }
}
