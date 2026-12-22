// The viewer: a recording, and what each backend made of it.
//
// The recording's images are downloaded once; each backend's run (its output)
// is small and comes on its own. The *Backends* button in the top bar opens a
// panel with a row per backend: process the recording with it, watch it
// process, focus its result (a radio) or show and hide it (an eye). Before any
// backend has a result, the 3D view's place shows the same rows, to start one. The focused result is the one whose features,
// landmarks, status and numbers are shown, and whose world the others are
// aligned to (data/align.ts). The legend in the top left names each shown
// result's colour with its status, and the timeline has a named row for each.

import { api, type BackendInfo, type RecordingInfo, type RunInfo } from "./api";
import { align, IDENTITY, type Alignment } from "./data/align";
import { readOutput, readRecording } from "./data/mcap";
import { Recording } from "./data/recording";
import { Run, type Status } from "./data/run";
import { fullTitle } from "./library";
import { el, icon, showMenu, toast, type IconName, type MenuItem } from "./ui";
import { CameraView } from "./view/cameraView";
import { Images } from "./view/images";
import { backendColor, statusColor } from "./view/palette";
import { SceneView, type Track } from "./view/scene";
import { Timeline } from "./view/timeline";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

type Layout = "map" | "split" | "camera";

const STATUS_TEXT: Record<Status, [string, string]> = {
  initializing: ["Initializing", "Waiting for enough motion to start. Move the phone around, sideways rather than only turning."],
  tracking: ["Tracking", ""],
  weak: ["Few features", "Little texture in view. Tracking may drift until the camera sees more detail."],
  lost: ["Lost", "The backend stopped publishing poses."],
};

/** A backend as the viewer lists it: one the hub can run, or one that made a run here and is gone. */
interface Entry {
  id: string;
  name: string;
  description?: string;
  imu?: BackendInfo["imu"];
  installed: boolean;
  color: string;
}

/** A run whose output is loaded. */
interface Loaded {
  info: RunInfo;
  run: Run;
}

// ---------------------------------------------------------------- opening

function showError(e: unknown): void {
  $("loading").hidden = true;
  const box = $("error");
  box.hidden = false;
  box.textContent = `Couldn't open this recording. ${e instanceof Error ? e.message : String(e)}`;
  console.error(e);
}

function progress(text: string, fraction?: number): void {
  $("error").hidden = true;
  $("loading").hidden = false;
  $("loading-text").textContent = text;
  $("progress-bar").style.width = fraction === undefined ? "100%" : `${Math.round(fraction * 100)}%`;
  $("progress-bar").classList.toggle("indeterminate", fraction === undefined);
}

/** A file from the hub, with its download's progress. */
async function download(url: string, onProgress?: (got: number, total: number) => void): Promise<Blob> {
  const res = await fetch(url);
  if (!res.ok || !res.body) {
    const data = await res.json().catch(() => ({}));
    throw new Error(data.error ?? `The hub answered ${res.status}.`);
  }
  const total = Number(res.headers.get("Content-Length") ?? 0);
  const chunks: Uint8Array[] = [];
  let got = 0;
  const reader = res.body.getReader();
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    chunks.push(value);
    got += value.length;
    onProgress?.(got, total);
  }
  return new Blob(chunks as BlobPart[]);
}

async function loadRun(recording: Recording, info: RunInfo): Promise<Loaded> {
  // Every file of the output bag, in order.
  const parts = await Promise.all(
    Array.from({ length: Math.max(1, info.outputs) }, async (_, k) => readOutput(await download(api.outputUrl(info.id, k)))),
  );
  return { info, run: new Run(recording, parts.flat()) };
}

/** The newest run of each backend: a recording has at most one result from each. */
function latestRuns(info: RecordingInfo): Map<string, RunInfo> {
  const latest = new Map<string, RunInfo>();
  for (const r of info.runs) if (!latest.has(r.backend)) latest.set(r.backend, r);
  return latest;
}

/** Opens a recording, with the results of every backend that has processed it. */
export async function openRecording(id: string, params: URLSearchParams): Promise<void> {
  $("opening").hidden = false;
  try {
    const [backends, info] = await Promise.all([api.backends(), api.recording(id)]);
    const name = fullTitle(info);
    document.title = `${name} · SLAM Dunk Hub`;
    $("opening-name").textContent = name;
    if (info.status !== "ready") {
      throw new Error(info.status === "failed" ? (info.message ?? "It can't be used.") : "It hasn't fully arrived yet.");
    }
    // Making the images of a lossless recording waits for a backend that is running.
    const busy = info.runs.find((r) => r.status === "processing");
    progress(busy ? `Preparing the images; this may wait until ${busy.backend_name} is done…` : "Preparing the images…");
    const blob = await download(api.viewerUrl(id), (got, total) =>
      progress(`Downloading ${(got / 1e6).toFixed(0)} of ${(total / 1e6).toFixed(0)} MB`, total ? got / total : undefined),
    );
    progress("Reading…", 0);
    const recording = new Recording(await readRecording(blob, (f) => progress("Reading…", f)));
    const done = [...latestRuns(info).values()].filter((r) => r.status === "done");
    if (done.length) progress("Reading the results…");
    const loaded = await Promise.all(
      done.map((r) =>
        loadRun(recording, r).catch((e) => {
          console.error(e);
          toast(`Couldn't read ${r.backend_name}'s result. ${e instanceof Error ? e.message : ""}`, { error: true });
          return undefined;
        }),
      ),
    );
    $("opening").hidden = true;
    new Viewer(recording, info, backends, loaded.filter((l): l is Loaded => !!l), params);
  } catch (e) {
    showError(e);
  }
}

// ---------------------------------------------------------------- the viewer

function fmtTime(t: number): string {
  const m = Math.floor(t / 60);
  const s = t - m * 60;
  return `${m}:${s.toFixed(1).padStart(4, "0")}`;
}

class Viewer {
  private loaded = new Map<string, Loaded>();
  /** Runs being downloaded, and runs that couldn't be read (not tried again). */
  private loading = new Set<string>();
  private unreadable = new Set<string>();
  /** Backends whose Process was clicked, until the hub has their run. */
  private starting = new Set<string>();
  private focus?: string;
  private hidden: Set<string>;
  /** Each loaded run's alignment to the focused one; undefined if they don't overlap enough. */
  private alignments = new Map<string, Alignment | undefined>();
  private pickerOpen = false;
  /** The legend's rows, by backend: their status is updated every frame. */
  private legend = new Map<string, { row: HTMLElement; status: HTMLElement }>();

  private scene: SceneView;
  private camera: CameraView;
  private timeline: Timeline;
  private images: Images;
  private sceneFrame = el("div", { class: "view-frame" });
  private cameraFrame = el("div", { class: "view-frame" });
  /** In the 3D view's place until there's a result: the backends, to process the recording. */
  private start = el("div", { class: "start" });

  private t = 0;
  private playing = false;
  private speed = 1;
  private wanted = -1;
  private pickerSig = "";

  constructor(
    private recording: Recording,
    private info: RecordingInfo,
    private backends: BackendInfo[],
    loaded: Loaded[],
    private params: URLSearchParams,
  ) {
    for (const l of loaded) this.loaded.set(l.info.backend, l);
    this.hidden = new Set((params.get("hidden") ?? "").split(",").filter(Boolean));
    const wantFocus = params.get("focus");
    this.focus = wantFocus && this.loaded.has(wantFocus) ? wantFocus : this.entries().find((e) => this.loaded.has(e.id))?.id;
    this.hidden.delete(this.focus ?? "");

    $("app").hidden = false;
    $("run-name").textContent = fullTitle(info);
    const ri = recording.info;
    $("run-detail").textContent = [
      ri?.device,
      ri?.camera,
      ri && `${ri.cam.width}×${ri.cam.height}`,
      ri?.imuRate ? `IMU ${Math.round(ri.imuRate)} Hz` : "no IMU",
      `${recording.duration.toFixed(0)} s`,
    ]
      .filter(Boolean)
      .join(" · ");

    this.images = new Images(recording);
    this.scene = new SceneView(recording);
    this.camera = new CameraView(recording);
    this.timeline = new Timeline(recording);
    $("timeline").appendChild(this.timeline.el);
    this.sceneFrame.append(this.scene.el, viewControls(this.scene), this.start);
    this.camera.onHover = (id) => this.scene.setHighlight(id);

    this.setUpCamera();
    this.setUpLayouts();
    this.setUpPlayback();
    this.setUpPicker();
    $("back").onclick = () => (location.href = location.pathname);

    this.refresh();
    this.renderBackends();
    this.schedulePoll();
    requestAnimationFrame(this.tick);
    this.setPlaying(params.get("autoplay") !== "0" && !!this.focus);
  }

  // ---------------------------------------------------------------- backends

  /** The hub's backends, in its order, then any that made a run here but are gone. */
  private entries(): Entry[] {
    const listed = this.backends.map((b) => b.id);
    const gone = [...latestRuns(this.info).values()].filter((r) => !listed.includes(r.backend));
    const goneIds = gone.map((r) => r.backend);
    return [
      ...this.backends.map((b) => ({ ...b, installed: true, color: backendColor(b.id, listed, goneIds) })),
      ...gone.map((r) => ({ id: r.backend, name: r.backend_name, installed: false, color: backendColor(r.backend, listed, goneIds) })),
    ];
  }

  private entry(id: string): Entry | undefined {
    return this.entries().find((e) => e.id === id);
  }

  private focused(): Loaded | undefined {
    return this.focus ? this.loaded.get(this.focus) : undefined;
  }

  /** The frames shown: those the focused run processed (see Run.shown), or all. */
  private shown(): Int32Array {
    return this.focused()?.run.shown ?? this.recording.all;
  }

  private setFocus(id: string): void {
    if (!this.loaded.has(id) || id === this.focus) return;
    this.focus = id;
    this.hidden.delete(id);
    this.refresh();
    this.renderBackends();
  }

  private setHidden(id: string, hidden: boolean): void {
    if (id === this.focus) return;
    if (hidden) this.hidden.add(id);
    else this.hidden.delete(id);
    this.refresh();
    this.renderBackends();
  }

  /** After a change of runs, focus or visibility: align, and show it everywhere. */
  private refresh(): void {
    if (this.focus && !this.loaded.has(this.focus)) this.focus = undefined;
    if (!this.focus) this.focus = this.entries().find((e) => this.loaded.has(e.id))?.id;
    const focus = this.focused();

    this.alignments.clear();
    if (focus) {
      for (const [id, l] of this.loaded) {
        if (id === this.focus) continue;
        const kind = focus.info.inertial && l.info.inertial ? "yaw" : "sim3";
        this.alignments.set(id, align(focus.run.poses, l.run.poses, kind));
      }
    }

    const tracks: Track[] = [];
    for (const e of this.entries()) {
      const l = this.loaded.get(e.id);
      if (!l || this.hidden.has(e.id)) continue;
      const transform = e.id === this.focus ? IDENTITY : this.alignments.get(e.id)?.transform;
      if (!transform) continue; // can't be put into the focused run's world
      tracks.push({ key: e.id, run: l.run, color: e.color, transform });
    }
    this.scene.setTracks(tracks, this.focus);
    this.camera.setRun(focus?.run);
    const shown = this.entries().filter((e) => this.loaded.has(e.id) && !this.hidden.has(e.id));
    this.timeline.setLanes(
      shown.map((e) => ({ run: this.loaded.get(e.id)!.run, name: e.name, color: e.color, focus: e.id === this.focus })),
    );
    this.buildLegend(shown);
    $("stats").hidden = !focus;

    const u = new URL(location.href);
    if (this.focus) u.searchParams.set("focus", this.focus);
    else u.searchParams.delete("focus");
    if (this.hidden.size) u.searchParams.set("hidden", [...this.hidden].join(","));
    else u.searchParams.delete("hidden");
    history.replaceState(null, "", u);

    this.wanted = -1; // show the frame again, with the new runs
  }

  // ---------------------------------------------------------------- the backends panel

  private setUpPicker(): void {
    const button = $("backends-button");
    const panel = $("backends-panel");
    button.onclick = (e) => {
      e.stopPropagation();
      this.setPicker(!this.pickerOpen);
    };
    // Closes on a click anywhere else, but not on a row's menu, which opens over it. By the path
    // the click took: a click in the panel re-renders it, so its target is gone by now.
    document.addEventListener("click", (e) => {
      if (!this.pickerOpen) return;
      const path = e.composedPath();
      if (path.includes(panel) || path.includes(button) || path.some((n) => n instanceof Element && n.classList.contains("menu"))) return;
      this.setPicker(false);
    });
  }

  private setPicker(open: boolean): void {
    this.pickerOpen = open;
    $("backends-panel").hidden = !open;
    $("backends-button").setAttribute("aria-expanded", String(open));
    $("backends-button").classList.toggle("on", open);
    this.pickerSig = "";
    this.renderBackends();
  }

  /** The button (the focused result, and whether anything is processing) and, if open, the panel. */
  private renderBackends(): void {
    const latest = latestRuns(this.info);
    const entries = this.entries();
    const sig = JSON.stringify([
      this.pickerOpen,
      entries.map((e) => e.id),
      [...latest.values()].map((r) => [r.id, r.status, r.phase, r.progress && Math.round(r.progress * 100), r.has_log]),
      [...this.loaded.keys()],
      [...this.loading],
      [...this.starting],
      this.focus,
      [...this.hidden],
    ]);
    if (sig === this.pickerSig) return;
    this.pickerSig = sig;

    const focus = this.focus ? this.entry(this.focus) : undefined;
    // What is processing now; only if nothing is, what waits for it.
    const runs = [...latest.values()];
    const working = runs.find((r) => r.status === "processing") ?? runs.find((r) => r.status === "queued");
    const button = $("backends-button");
    const label = el("span", { class: "picker-label" }, focus ? focus.name : "Backends");
    if (focus) {
      const sw = el("span", { class: "line-swatch" });
      sw.style.setProperty("--c", focus.color);
      button.replaceChildren(sw, label);
    } else {
      button.replaceChildren(label);
    }
    if (working) {
      const r = ring(working.status === "processing" && working.phase !== "finishing" ? (working.progress ?? 0) : undefined);
      r.style.setProperty("--c", this.entry(working.backend)?.color ?? "");
      button.append(r);
    }
    button.append(icon("chevron", "icon picker-chevron"));
    button.title = working ? `Backends: ${working.backend_name} is processing (B)` : "Backends: process, focus, show or hide (B)";

    // Nothing to show yet: the 3D view's place offers the backends instead.
    const empty = this.loaded.size === 0 && this.loading.size === 0;
    this.sceneFrame.classList.toggle("empty", empty);
    this.start.hidden = !empty;
    if (empty) {
      this.start.replaceChildren(
        el(
          "div",
          { class: "start-box" },
          el("h2", {}, working ? "Processing this recording" : "Process this recording"),
          el(
            "p",
            {},
            working
              ? "Its result shows here when it's done. You can queue other backends meanwhile."
              : "This recording hasn't been processed yet. To see its trajectory and map, click Process next to a backend. Process it with several to compare them.",
          ),
          el("div", { class: "picker-rows" }, ...entries.map((e) => this.row(e, latest.get(e.id)))),
        ),
      );
    }

    if (!this.pickerOpen) return;
    $("backends-panel").replaceChildren(
      el("div", { class: "picker-rows", role: "radiogroup", "aria-label": "The result in focus" }, ...entries.map((e) => this.row(e, latest.get(e.id)))),
    );
  }

  private row(e: Entry, run: RunInfo | undefined): HTMLElement {
    const row = el("div", { class: "brow" });
    row.style.setProperty("--c", e.color);
    const swatch = el("span", { class: "line-swatch" });
    const name = el("span", { class: "brow-name" }, e.name);
    const detail = el("span", { class: "brow-detail" });
    const text = el("span", { class: "brow-text" }, el("span", { class: "brow-title" }, swatch, name), detail);
    const radio = el("span", { class: "brow-radio", "aria-hidden": "true" });
    const actions = el("span", { class: "brow-actions" });
    const more = (items: (MenuItem | "divider")[]) => {
      const b = el("button", { type: "button", class: "brow-icon", title: "More", "aria-label": `More about ${e.name}` }, icon("more"));
      b.onclick = (ev) => {
        ev.stopPropagation();
        showMenu(b, items);
      };
      return b;
    };

    // Not processed (or being started).
    if (!run || this.starting.has(e.id)) {
      row.classList.add("none");
      const starting = this.starting.has(e.id);
      const noImu = e.imu === "required" && !this.info.info.imu;
      // Only what needs saying; the description is the button's tooltip.
      detail.textContent = starting ? "Starting…" : noImu ? "Needs IMU data, and this recording has none" : "";
      const go = el("button", { type: "button", class: "button small", disabled: noImu || starting || !e.installed }, "Process");
      go.title = `Process this recording with ${e.name}${e.description ? `: ${e.description}` : ""}`;
      go.onclick = () => this.process(e);
      actions.append(go);
      row.append(radio, el("span", { class: "brow-main" }, text), actions);
      return row;
    }

    if (run.status === "queued" || run.status === "processing") {
      row.classList.add("busy");
      const at =
        run.status === "queued" ? "Waiting to be processed" : run.phase === "finishing" ? "Finishing" : `Processing · ${Math.round((run.progress ?? 0) * 100)} %`;
      detail.replaceChildren(ring(run.status === "processing" && run.phase !== "finishing" ? (run.progress ?? 0) : undefined), at);
      actions.append(more(this.menu(e, run)));
      row.append(radio, el("span", { class: "brow-main" }, text), actions);
      return row;
    }

    if (run.status === "failed" || this.unreadable.has(run.id)) {
      row.classList.add("failed");
      detail.textContent = run.status === "failed" ? `Failed: ${run.message ?? "see the log"}` : "Its result couldn't be read";
      detail.title = detail.textContent;
      if (e.installed) {
        const again = el("button", { type: "button", class: "button small" }, "Try again");
        again.onclick = () => this.process(e);
        actions.append(again);
      }
      actions.append(more(this.menu(e, run)));
      row.append(radio, el("span", { class: "brow-main" }, text), actions);
      return row;
    }

    const l = this.loaded.get(e.id);
    if (!l) {
      row.classList.add("busy");
      detail.replaceChildren(ring(), "Loading the result…");
      row.append(radio, el("span", { class: "brow-main" }, text), actions);
      return row;
    }

    // Done: focus it (the radio), show or hide it (the eye).
    const isFocus = e.id === this.focus;
    const hidden = this.hidden.has(e.id);
    row.classList.add("done");
    row.classList.toggle("focus", isFocus);
    row.classList.toggle("off", hidden);
    // Only what needs saying: a result that has no pose, or can't be put into the focused one's world.
    if (l.run.firstPoseT === undefined) detail.textContent = "Never initialized: no poses";
    else if (!isFocus && this.focus && !this.alignments.get(e.id)) {
      detail.textContent = `Too little overlap to align with ${this.entry(this.focus)?.name}`;
    }
    radio.classList.add("on");
    const main = el(
      "button",
      { type: "button", class: "brow-main", role: "radio", "aria-checked": String(isFocus), title: isFocus ? `${e.name} is in focus` : `Focus ${e.name}` },
      radio,
      text,
    );
    main.onclick = () => this.setFocus(e.id);
    const eye = el(
      "button",
      {
        type: "button",
        class: "brow-icon eye",
        disabled: isFocus,
        "aria-pressed": String(!hidden),
        "aria-label": hidden ? `Show ${e.name}` : `Hide ${e.name}`,
        title: isFocus ? "The result in focus is always shown" : hidden ? `Show ${e.name}` : `Hide ${e.name}`,
      },
      icon(hidden ? "eyeOff" : "eye"),
    );
    eye.onclick = () => this.setHidden(e.id, !hidden);
    actions.append(eye, more(this.menu(e, l.info)));
    row.append(main, actions);
    return row;
  }

  private menu(e: Entry, run: RunInfo): (MenuItem | "divider")[] {
    const items: (MenuItem | "divider")[] = [];
    const working = run.status === "queued" || run.status === "processing";
    if (working) {
      items.push({ label: run.status === "queued" ? "Don't process" : "Stop processing", icon: "stop", run: () => this.remove(e, run) });
    } else {
      if (run.status === "done" && e.installed) items.push({ label: "Process again", icon: "again", run: () => this.process(e) });
    }
    if (run.has_log) items.push({ label: "Show the log", icon: "log", run: () => window.open(api.logUrl(run.id), "_blank") });
    if (!working) items.push({ label: "Delete the result", icon: "delete", danger: true, run: () => this.remove(e, run) });
    return items;
  }

  private async process(e: Entry): Promise<void> {
    if (this.starting.has(e.id)) return;
    this.starting.add(e.id);
    this.renderBackends();
    try {
      const run = await api.process(this.info.id, e.id);
      // Processing again replaces the result: the old one is gone on the hub.
      if (this.loaded.has(e.id)) {
        this.loaded.delete(e.id);
        this.refresh();
      }
      this.info = { ...this.info, runs: [run, ...this.info.runs.filter((r) => r.backend !== e.id)] };
    } catch (err) {
      toast(`Couldn't start ${e.name}. ${err instanceof Error ? err.message : ""}`, { error: true });
    }
    this.starting.delete(e.id);
    this.renderBackends();
    this.pollSoon();
  }

  private async remove(e: Entry, run: RunInfo): Promise<void> {
    try {
      await api.removeRun(run.id);
    } catch {
      toast(`Couldn't delete ${e.name}'s result.`, { error: true });
      return;
    }
    this.info = { ...this.info, runs: this.info.runs.filter((r) => r.id !== run.id) };
    if (this.loaded.get(e.id)?.info.id === run.id) {
      this.loaded.delete(e.id);
      this.refresh();
    }
    this.renderBackends();
    this.pollSoon();
  }

  // ---------------------------------------------------------------- keeping up with the hub

  private pollTimer?: ReturnType<typeof setTimeout>;

  private schedulePoll(): void {
    clearTimeout(this.pollTimer);
    const busy = this.info.runs.some((r) => r.status === "queued" || r.status === "processing") || this.loading.size > 0;
    this.pollTimer = setTimeout(() => this.poll(), busy ? 1000 : 4000);
  }

  private pollSoon(): void {
    clearTimeout(this.pollTimer);
    this.pollTimer = setTimeout(() => this.poll(), 300);
  }

  private async poll(): Promise<void> {
    try {
      const before = latestRuns(this.info);
      this.info = await api.recording(this.info.id);
      const latest = latestRuns(this.info);
      let changed = false;
      for (const [backend, l] of this.loaded) {
        // Deleted, or replaced by a new run (processed again elsewhere).
        if (latest.get(backend)?.id !== l.info.id) {
          this.loaded.delete(backend);
          changed = true;
        }
      }
      for (const [backend, run] of latest) {
        const was = before.get(backend);
        const name = run.backend_name;
        if (run.status === "failed" && was?.id === run.id && was.status !== "failed") {
          toast(`${name} failed. ${run.message ?? ""}`, { error: true, ms: 10000 });
        }
        if (run.status !== "done" || this.loaded.has(backend) || this.loading.has(run.id) || this.unreadable.has(run.id)) continue;
        this.loading.add(run.id);
        loadRun(this.recording, run)
          .then((l) => {
            if (latestRuns(this.info).get(backend)?.id !== run.id) return; // gone meanwhile
            this.loaded.set(backend, l);
            if (was && was.id === run.id && was.status !== "done") {
              toast(`${name} is done.`, { action: { label: "Focus", run: () => this.setFocus(backend) }, ms: 8000 });
            }
            this.refresh();
          })
          .catch((e) => {
            console.error(e);
            this.unreadable.add(run.id);
            toast(`Couldn't read ${name}'s result. ${e instanceof Error ? e.message : ""}`, { error: true });
          })
          .finally(() => {
            this.loading.delete(run.id);
            this.renderBackends();
          });
      }
      if (changed) this.refresh();
      this.renderBackends();
      this.renderStatus(this.wanted);
    } catch {
      // The hub is away for a moment: try again.
    }
    this.schedulePoll();
  }

  // ---------------------------------------------------------------- views

  private setUpCamera(): void {
    // Upright, as the phone was held, unless turned by hand for this recording before: from the
    // poses of a run that used the IMU, else from the recording's first IMU samples.
    const turnsKey = `slam-dunk-hub:turns:${this.info.id}`;
    const inertial = [this.focused(), ...this.loaded.values()].filter((l): l is Loaded => !!l && l.info.inertial);
    let turns = inertial.map((l) => l.run.uprightTurns()).find((t) => t !== undefined) ?? this.recording.uprightTurns() ?? 0;
    try {
      const saved = localStorage.getItem(turnsKey);
      if (saved !== null && /^[0-3]$/.test(saved)) turns = Number(saved);
    } catch {
      // As worked out.
    }
    const setTurns = (n: number, remember: boolean) => {
      this.camera.setTurns(n);
      $("stage").classList.toggle("portrait", n % 2 === 1);
      if (remember) {
        try {
          localStorage.setItem(turnsKey, String(n % 4));
        } catch {
          // Not remembered (private window, say): fine.
        }
      }
    };
    this.rotate = () => {
      turns = (turns + 1) % 4;
      setTurns(turns, true);
    };
    this.cameraFrame.append(this.camera.el, cameraControls(this.camera, () => this.rotate()));
    setTurns(turns, false);
  }

  private rotate = () => {};
  private layout: Layout = "split";
  private setLayout: (l: Layout) => void = () => {};

  private setUpLayouts(): void {
    const swap = document.createElement("button");
    swap.className = "swap icon-button";
    swap.title = "Swap views";
    swap.innerHTML = `<svg viewBox="0 0 24 24"><path d="M4 9h13l-3-3M20 15H7l3 3"/></svg>`;
    this.setLayout = (l: Layout) => {
      this.layout = l;
      const [main, pip] = l === "map" ? [this.sceneFrame, this.cameraFrame] : [this.cameraFrame, this.sceneFrame];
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
    swap.onclick = () => this.setLayout(this.layout === "map" ? "camera" : this.layout === "camera" ? "map" : "split");
    for (const b of $("layouts").querySelectorAll<HTMLButtonElement>("button")) b.onclick = () => this.setLayout(b.dataset.layout as Layout);
    this.setLayout((["map", "split", "camera"] as const).find((l) => l === this.params.get("layout")) ?? "split");
  }

  private setPlaying(p: boolean): void {
    if (p && this.t >= this.recording.duration) this.t = 0;
    this.playing = p;
    $("play").classList.toggle("playing", p);
    $("play").setAttribute("aria-label", p ? "Pause" : "Play");
  }

  private setUpPlayback(): void {
    const setSpeed = (s: number) => {
      this.speed = s;
      for (const b of $("speeds").querySelectorAll<HTMLButtonElement>("button")) b.classList.toggle("on", Number(b.dataset.speed) === s);
    };
    const seek = (to: number) => {
      this.t = Math.min(this.recording.duration, Math.max(0, to));
    };
    const step = (n: number) => {
      this.setPlaying(false);
      seek(this.recording.frames[this.recording.stepFrom(this.shown(), this.t, n)].t);
    };
    $("play").onclick = () => this.setPlaying(!this.playing);
    for (const b of $("speeds").querySelectorAll<HTMLButtonElement>("button")) b.onclick = () => setSpeed(Number(b.dataset.speed));
    this.timeline.onSeek = seek;
    setSpeed(1);

    window.addEventListener("keydown", (e) => {
      if (e.target instanceof HTMLInputElement || e.metaKey || e.ctrlKey || e.altKey) return;
      const k = e.key;
      if (k === " ") this.setPlaying(!this.playing);
      else if (k === "ArrowRight") e.shiftKey ? seek(this.t + 1) : step(1);
      else if (k === "ArrowLeft") e.shiftKey ? seek(this.t - 1) : step(-1);
      else if (k === "Home") seek(0);
      else if (k === "1") this.setLayout("map");
      else if (k === "2") this.setLayout("split");
      else if (k === "3") this.setLayout("camera");
      else if (k === "f") $("vc-follow").click();
      else if (k === "t") $("vc-top").click();
      else if (k === "r") $("vc-fit").click();
      else if (k === "o") this.rotate();
      else if (k === "b") this.setPicker(!this.pickerOpen);
      else if (k === "Escape" && this.pickerOpen) this.setPicker(false);
      else return;
      e.preventDefault();
    });
  }

  /**
   * The legend in the top left: a row per shown result, its colour and name, with its status at
   * this moment; the focused one is highlighted, and the hint is its. Click a row to focus it.
   */
  private buildLegend(shown: Entry[]): void {
    this.legend.clear();
    const box = $("legend");
    if (!shown.length) {
      box.replaceChildren();
      return;
    }
    box.replaceChildren(
      ...shown.map((e) => {
        const isFocus = e.id === this.focus;
        const status = el("span", { class: "legend-status" }, el("span", { class: "dot" }), el("span", { class: "status-word" }));
        const sw = el("span", { class: "line-swatch" });
        const row = el(
          isFocus ? "div" : "button",
          { class: `legend-row${isFocus ? " focus" : ""}`, type: isFocus ? undefined : "button", title: isFocus ? `${e.name}: in focus` : `Focus ${e.name}` },
          sw,
          el("span", { class: "legend-name" }, e.name),
          status,
        );
        row.style.setProperty("--c", e.color);
        if (!isFocus) row.onclick = () => this.setFocus(e.id);
        this.legend.set(e.id, { row, status });
        return row;
      }),
    );
  }

  private renderStatus(f: number): void {
    const card = $("status");
    const focus = this.focused();
    let hint = "";
    if (focus && f >= 0) {
      for (const [id, { status }] of this.legend) {
        const s = this.loaded.get(id)!.run.frameStatus[f];
        status.style.setProperty("--status", statusColor[s]);
        status.querySelector(".status-word")!.textContent = STATUS_TEXT[s][0];
      }
      hint = STATUS_TEXT[focus.run.frameStatus[f]][1];
      $("status-none").hidden = true;
    } else {
      const runs = [...latestRuns(this.info).values()];
      const working = runs.find((r) => r.status === "processing") ?? runs.find((r) => r.status === "queued");
      $("status-none").hidden = false;
      $("status-none").querySelector(".status-word")!.textContent = working ? "Processing" : "Not processed yet";
      hint = working ? `${working.backend_name} is processing this recording.` : "";
    }
    card.querySelector(".status-hint")!.textContent = hint;
    card.classList.toggle("has-hint", !!hint);
  }

  private showFrame(f: number): void {
    // 3D at once; the camera view when its image is decoded, so the
    // features are always drawn on their own image.
    this.scene.setFrame(f);
    this.images.get(f).then((img) => {
      if (f !== this.wanted) return;
      this.scene.setFrame(f, img);
      this.camera.setFrame(f, img);
    });
    if (this.playing) this.images.prefetch(this.shown(), f, Math.ceil(6 * this.speed));
    this.renderStatus(f);

    const focus = this.focused();
    if (!focus) return;
    const run = focus.run;
    const pi = run.framePose[f];
    const metres = focus.info.inertial;
    $("s-dist").textContent = pi >= 0 ? `${run.poseDistance[pi].toFixed(1)}${metres ? " m" : ""}` : "–";
    $("s-speed").textContent = pi >= 0 ? `${run.speedAt(pi).toFixed(2)}${metres ? " m/s" : ""}` : "–";
    $("s-feat").textContent = String(run.featureCount(f));
    $("s-map").textContent = this.scene.mapCount.toLocaleString("en");
  }

  private last = performance.now();

  private tick = (now: number) => {
    const dt = (now - this.last) / 1000;
    this.last = now;
    const duration = this.recording.duration;
    if (this.playing) {
      this.t += dt * this.speed;
      if (this.t >= duration) {
        this.t = duration;
        this.setPlaying(false);
      }
    }
    const shown = this.shown();
    const f = this.recording.frameAt(shown, this.t);
    if (f !== this.wanted) {
      this.wanted = f;
      this.showFrame(f);
    }
    $("time").textContent = `${fmtTime(this.t)} / ${fmtTime(duration)}`;
    $("time").title = `Frame ${f + 1} of ${this.recording.frames.length}`;
    this.timeline.setTime(this.t);
    this.scene.render();
    requestAnimationFrame(this.tick);
  };
}

const SPIN_MS = 900;

/** A progress ring: filled to `fraction`, or spinning if undefined. */
function ring(fraction?: number): HTMLElement {
  const r = el("span", { class: `ring${fraction === undefined ? " spinning" : ""}`, "aria-hidden": "true" });
  // Rings are made anew whenever the rows are; starting each where the turn is now keeps the
  // spinning smooth (SPIN_MS is the animation's length in style.css).
  if (fraction === undefined) r.style.animationDelay = `-${performance.now() % SPIN_MS}ms`;
  if (fraction !== undefined) r.style.setProperty("--p", `${Math.round(Math.min(1, Math.max(0, fraction)) * 100)}%`);
  return r;
}

// ---------------------------------------------------------------- view controls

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
