import { api } from "./api";
import { readRun } from "./data/mcap";
import { fullTitle, startLibrary } from "./library";
import { icon, type IconName } from "./ui";
import mark from "../../../design/app-icon/mark-dark.svg";
import favicon from "../../../design/app-icon/favicon.svg";
import { LandmarkMap, Run, type Status } from "./data/run";
import { CameraView } from "./view/cameraView";
import { Images } from "./view/images";
import { statusColor } from "./view/palette";
import { SceneView } from "./view/scene";
import { Timeline } from "./view/timeline";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

type Layout = "map" | "split" | "camera";

const STATUS_TEXT: Record<Status, [string, string]> = {
  initializing: ["Initializing", "Waiting for enough motion to start. Move the phone around, sideways rather than only turning."],
  tracking: ["Tracking", ""],
  weak: ["Few features", "Little texture in view. Tracking may drift until the camera sees more detail."],
  lost: ["Lost", "The backend stopped publishing poses."],
};

// ---------------------------------------------------------------- opening a run

const params = new URLSearchParams(location.search);

function showError(e: unknown): void {
  $("loading").hidden = true;
  const el = $("error");
  el.hidden = false;
  el.textContent = `Couldn't open this run. ${e instanceof Error ? e.message : String(e)}`;
  console.error(e);
}

function progress(text: string, fraction?: number): void {
  $("error").hidden = true;
  $("loading").hidden = false;
  $("loading-text").textContent = text;
  $("progress-bar").style.width = fraction === undefined ? "100%" : `${Math.round(fraction * 100)}%`;
  $("progress-bar").classList.toggle("indeterminate", fraction === undefined);
}

/** Download a run's viewer file from the hub and show it. */
async function openRun(id: string): Promise<void> {
  if (params.get("run") !== id) {
    location.search = `?run=${encodeURIComponent(id)}`;
    return;
  }
  $("opening").hidden = false;
  try {
    const info = await api.recording((await api.run(id)).recording_id);
    const name = fullTitle(info);
    document.title = `${name} · SLAM Dunk Hub`;
    $("opening-name").textContent = name;
    progress("Downloading…", 0);
    const res = await fetch(api.viewerUrl(id));
    if (!res.ok || !res.body) throw new Error(`The hub answered ${res.status}.`);
    const total = Number(res.headers.get("Content-Length") ?? 0);
    const chunks: Uint8Array[] = [];
    let got = 0;
    const reader = res.body.getReader();
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      chunks.push(value);
      got += value.length;
      progress(`Downloading ${(got / 1e6).toFixed(0)} of ${(total / 1e6).toFixed(0)} MB`, total ? got / total : undefined);
    }
    progress("Reading…", 0);
    const run = new Run(await readRun(new Blob(chunks as BlobPart[]), (f) => progress("Reading…", f)));
    if (!run.poses.length) throw new Error("It has no poses (/slam/pose): the backend never initialized.");
    startViewer(run, name, info.id);
  } catch (e) {
    showError(e);
  }
}

$("back").onclick = () => (location.href = location.pathname);

// ---------------------------------------------------------------- viewer

function fmtTime(t: number): string {
  const m = Math.floor(t / 60);
  const s = t - m * 60;
  return `${m}:${s.toFixed(1).padStart(4, "0")}`;
}

function startViewer(run: Run, name: string, recordingId: string): void {
  $("opening").hidden = true;
  $("app").hidden = false;

  const info = run.info;
  $("run-name").textContent = name;
  $("run-detail").textContent = [
    info?.device,
    info?.camera,
    info && `${info.cam.width}×${info.cam.height}`,
    info?.imuRate && `IMU ${Math.round(info.imuRate)} Hz`,
    `${run.duration.toFixed(0)} s`,
  ]
    .filter(Boolean)
    .join(" · ");

  const map = new LandmarkMap(run);
  const images = new Images(run);
  const scene = new SceneView(run, map);
  const camera = new CameraView(run);
  const timeline = new Timeline(run);
  $("timeline").appendChild(timeline.el);

  // Each view sits in a frame with its own small controls.
  const sceneFrame = document.createElement("div");
  sceneFrame.className = "view-frame";
  sceneFrame.append(scene.el, viewControls(scene));
  const cameraFrame = document.createElement("div");
  cameraFrame.className = "view-frame";
  // Upright, as the phone was held, unless turned by hand for this recording before.
  const turnsKey = `slam-dunk-hub:turns:${recordingId}`;
  const setTurns = (turns: number, remember: boolean) => {
    camera.setTurns(turns);
    $("stage").classList.toggle("portrait", turns % 2 === 1);
    if (remember) {
      try {
        localStorage.setItem(turnsKey, String(turns % 4));
      } catch {
        // Not remembered (private window, say): fine.
      }
    }
  };
  let turns = run.uprightTurns();
  try {
    const saved = localStorage.getItem(turnsKey);
    if (saved !== null && /^[0-3]$/.test(saved)) turns = Number(saved);
  } catch {
    // As worked out.
  }
  const rotate = () => {
    turns = (turns + 1) % 4;
    setTurns(turns, true);
  };
  cameraFrame.append(camera.el, cameraControls(camera, rotate));

  camera.onHover = (id) => scene.setHighlight(id);

  // Layouts.
  const swap = document.createElement("button");
  swap.className = "swap icon-button";
  swap.title = "Swap views";
  swap.innerHTML = `<svg viewBox="0 0 24 24"><path d="M4 9h13l-3-3M20 15H7l3 3"/></svg>`;
  let layout: Layout = (["map", "split", "camera"] as const).find((l) => l === params.get("layout")) ?? "split";
  const setLayout = (l: Layout) => {
    layout = l;
    const [main, pip] = l === "map" ? [sceneFrame, cameraFrame] : [cameraFrame, sceneFrame];
    $("slot-main").replaceChildren(main);
    $("slot-pip").replaceChildren(pip, swap);
    const stage = $("stage");
    stage.classList.remove("layout-map", "layout-split", "layout-camera");
    stage.classList.add(`layout-${l}`);
    for (const b of $("layouts").querySelectorAll("button")) b.classList.toggle("on", b.dataset.layout === l);
    const u = new URL(location.href);
    u.searchParams.set("layout", l);
    history.replaceState(null, "", u);
  };
  swap.onclick = () => setLayout(layout === "map" ? "camera" : layout === "camera" ? "map" : "split");
  for (const b of $("layouts").querySelectorAll("button")) b.onclick = () => setLayout(b.dataset.layout as Layout);
  setLayout(layout);
  setTurns(turns, false);

  // Playback.
  let t = 0;
  let playing = false;
  let speed = 1;
  let wanted = -1;
  const setPlaying = (p: boolean) => {
    if (p && t >= run.duration) t = 0;
    playing = p;
    $("play").classList.toggle("playing", p);
    $("play").setAttribute("aria-label", p ? "Pause" : "Play");
  };
  const setSpeed = (s: number) => {
    speed = s;
    for (const b of $("speeds").querySelectorAll("button")) b.classList.toggle("on", Number(b.dataset.speed) === s);
  };
  const seek = (to: number) => {
    t = Math.min(run.duration, Math.max(0, to));
  };
  const step = (n: number) => {
    setPlaying(false);
    seek(run.frames[run.stepFrom(t, n)].t);
  };
  $("play").onclick = () => setPlaying(!playing);
  for (const b of $("speeds").querySelectorAll("button")) b.onclick = () => setSpeed(Number(b.dataset.speed));
  timeline.onSeek = seek;
  setSpeed(1);

  window.addEventListener("keydown", (e) => {
    if (e.target instanceof HTMLInputElement) return;
    const k = e.key;
    if (k === " ") setPlaying(!playing);
    else if (k === "ArrowRight") e.shiftKey ? seek(t + 1) : step(1);
    else if (k === "ArrowLeft") e.shiftKey ? seek(t - 1) : step(-1);
    else if (k === "Home") seek(0);
    else if (k === "1") setLayout("map");
    else if (k === "2") setLayout("split");
    else if (k === "3") setLayout("camera");
    else if (k === "f") $("vc-follow").click();
    else if (k === "t") $("vc-top").click();
    else if (k === "r") $("vc-fit").click();
    else if (k === "o") rotate();
    else return;
    e.preventDefault();
  });

  const showFrame = (f: number) => {
    // 3D at once; the camera view when its image is decoded, so the
    // features are always drawn on their own image.
    scene.setFrame(f);
    images.get(f).then((img) => {
      if (f !== wanted) return;
      scene.setFrame(f, img);
      camera.setFrame(f, img);
    });
    if (playing) images.prefetch(f, Math.ceil(6 * speed));

    const status = run.frameStatus[f];
    const [word, hint] = STATUS_TEXT[status];
    const card = $("status");
    card.style.setProperty("--status", statusColor[status]);
    card.querySelector(".status-word")!.textContent = word;
    card.querySelector(".status-hint")!.textContent = hint;
    card.classList.toggle("has-hint", !!hint);

    const pi = run.framePose[f];
    const nf = run.featureCount(f);
    $("s-dist").textContent = pi >= 0 ? `${run.poseDistance[pi].toFixed(1)} m` : "–";
    $("s-speed").textContent = pi >= 0 ? `${run.speedAt(pi).toFixed(2)} m/s` : "–";
    $("s-feat").textContent = String(nf);
    $("s-map").textContent = map.count.toLocaleString("en");
  };

  let last = performance.now();
  const tick = (now: number) => {
    const dt = (now - last) / 1000;
    last = now;
    if (playing) {
      t += dt * speed;
      if (t >= run.duration) {
        t = run.duration;
        setPlaying(false);
      }
    }
    const f = run.frameAt(t);
    if (f !== wanted) {
      wanted = f;
      showFrame(f);
    }
    $("time").textContent = `${fmtTime(t)} / ${fmtTime(run.duration)}`;
    $("time").title = `Frame ${f + 1} of ${run.frames.length}`;
    timeline.setTime(t);
    scene.render();
    requestAnimationFrame(tick);
  };
  requestAnimationFrame(tick);
  setPlaying(params.get("autoplay") !== "0");
}

function toggle(id: string, label: string, title: string, on: boolean, set: (on: boolean) => void): HTMLButtonElement {
  const b = document.createElement("button");
  b.id = id;
  b.textContent = label;
  b.title = title;
  b.classList.toggle("on", on);
  b.onclick = () => {
    const now = !b.classList.contains("on");
    b.classList.toggle("on", now);
    set(now);
  };
  return b;
}

function action(id: string, label: string, title: string, run: () => void): HTMLButtonElement {
  const b = document.createElement("button");
  b.id = id;
  b.textContent = label;
  b.title = title;
  b.onclick = run;
  return b;
}

function viewControls(scene: SceneView): HTMLElement {
  const bar = document.createElement("div");
  bar.className = "view-controls";
  const follow = toggle("vc-follow", "Follow", "Keep the camera in view (F)", scene.follow, (on) => scene.setFollow(on));
  bar.append(
    follow,
    action("vc-top", "Top", "Look straight down (T)", () => scene.topView()),
    action("vc-fit", "Whole path", "Show the whole trajectory (R)", () => {
      scene.fit();
      follow.classList.remove("on");
    }),
    toggle("vc-ahead", "Path ahead", "Show the rest of the trajectory, faintly", scene.showAhead, (on) => scene.setShowAhead(on)),
    toggle("vc-rays", "Rays", "Lines from the camera to the landmarks it tracks", scene.showRays, (on) => scene.setShowRays(on)),
  );
  scene.setShowRays(scene.showRays);
  return bar;
}

/** A control shown as an icon; its label stays for screen readers, its title as the tooltip. */
function iconOnly(b: HTMLButtonElement, name: IconName): HTMLButtonElement {
  b.setAttribute("aria-label", b.textContent ?? "");
  b.replaceChildren(icon(name));
  b.classList.add("icon-only");
  return b;
}

function cameraControls(camera: CameraView, rotate: () => void): HTMLElement {
  const bar = document.createElement("div");
  bar.className = "view-controls";
  bar.append(
    iconOnly(action("vc-rotate", "Rotate", "Turn the picture a quarter turn (O)", rotate), "rotate"),
    iconOnly(
      toggle("vc-tracks", "Tracks", "Tracks: where each feature was in the last frames", camera.showTracks, (on) => camera.setShowTracks(on)),
      "tracks",
    ),
  );
  return bar;
}

// ---------------------------------------------------------------- boot

// The app's mark (design/app-icon) as the tab's icon and in the top bar.
document.querySelector<HTMLLinkElement>('link[rel="icon"]')!.href = favicon;
for (const id of ["brand-mark", "empty-mark"]) $<HTMLImageElement>(id).src = mark;
$("import-icon").replaceWith(icon("import"));
$("drop-icon").replaceWith(icon("import", "icon drop-icon"));

const runParam = params.get("run");
if (runParam) openRun(runParam);
else startLibrary(openRun);
