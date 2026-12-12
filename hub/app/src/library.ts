// The library: the recordings the hub has, as cards by day, newest first.
//
// Recordings come from a paired phone (see phone.ts) or are imported here (the folder, or the
// zip the recording app shares). The hub checks each one. Processing a recording plays it
// through the backend and prepares the file the viewer opens: a run. A card shows the
// recording's latest run; earlier ones are in its menu.

import { api, type RecordingInfo, type RunInfo } from "./api";
import { openPairing, phones, startPhones } from "./phone";
import { button, clock, dayLabel, duration, el, icon, mb, showMenu, toast, type MenuItem } from "./ui";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

interface Upload {
  sent: number;
  total: number;
}

/** Imports in progress in this tab, by recording id. */
const uploads = new Map<string, Upload>();
/** Runs started in this tab: say when they're ready. */
const started = new Set<string>();
/** Deleted, but still undoable: hidden, and removed on the hub once the undo has gone. */
const deleting = new Set<string>();
let recordings: RecordingInfo[] = [];
let loaded = false;
let open: (runId: string) => void = () => {};
let refreshSoon = () => {};

export function startLibrary(openRun: (id: string) => void): void {
  open = openRun;
  $("home").hidden = false;

  const zip = $<HTMLInputElement>("file-zip");
  const folder = $<HTMLInputElement>("file-folder");
  const chooseImport = (anchor: HTMLElement) =>
    showMenu(anchor, [
      { label: "A folder…", detail: "the recording's folder", run: () => folder.click() },
      { label: "A zip file…", detail: "as the app shares it", run: () => zip.click() },
    ]);
  $("import").onclick = (e) => {
    e.stopPropagation();
    chooseImport($("import"));
  };
  zip.onchange = () => {
    const f = zip.files?.[0];
    if (f) add(f.name.replace(/\.zip$/i, ""), [{ path: f.name, file: f }]);
    zip.value = "";
  };
  folder.onchange = () => {
    const files = [...(folder.files ?? [])].map((f) => ({ path: f.webkitRelativePath || f.name, file: f }));
    if (files.length) add(files[0].path.split("/")[0], files);
    folder.value = "";
  };
  $("empty-pair").onclick = () => openPairing();
  $("empty-import").onclick = (e) => {
    e.stopPropagation();
    chooseImport($("empty-import"));
  };

  // The whole window takes a dropped recording; the overlay shows only while dragging.
  let depth = 0;
  const overlay = $("drop-overlay");
  const dragging = (e: DragEvent) => [...(e.dataTransfer?.types ?? [])].includes("Files");
  window.addEventListener("dragenter", (e) => {
    if (!dragging(e) || $("home").hidden) return;
    depth++;
    overlay.hidden = false;
  });
  window.addEventListener("dragleave", () => {
    depth = Math.max(0, depth - 1);
    if (depth === 0) overlay.hidden = true;
  });
  window.addEventListener("dragover", (e) => e.preventDefault());
  window.addEventListener("drop", async (e) => {
    e.preventDefault();
    depth = 0;
    overlay.hidden = true;
    if ($("home").hidden) return;
    const items = [...(e.dataTransfer?.items ?? [])];
    const entries = items.map((i) => i.webkitGetAsEntry()).filter((x): x is FileSystemEntry => !!x);
    if (entries.length !== 1) {
      toast(entries.length ? "Drop one recording at a time." : "That isn't a file or folder.", { error: true });
      return;
    }
    try {
      const files = await collect(entries[0]);
      add(entries[0].name.replace(/\.zip$/i, ""), files);
    } catch (err) {
      toast(`Couldn't read what you dropped. ${err instanceof Error ? err.message : ""}`, { error: true });
    }
  });

  // Leaving with a deletion still undoable: it's meant, so do it.
  window.addEventListener("pagehide", () => {
    for (const id of deleting) api.removeRecordingNow(id);
  });

  startPhones(() => {
    render();
    refreshSoon();
  });
  refresh();
}

// ---------------------------------------------------------------- importing

interface UploadFile {
  path: string;
  file: File;
}

async function add(name: string, files: UploadFile[]): Promise<void> {
  // Skip the operating system's hidden files (.DS_Store and the like).
  files = files.filter((f) => !f.path.split("/").some((p) => p.startsWith(".")));
  if (!files.length) return toast("There are no files in it.", { error: true });
  if (files.length === 1 && !/\.zip$/i.test(files[0].path)) {
    return toast("That isn't a recording. Import the recording's folder or its .zip.", { error: true });
  }
  let id: string | undefined;
  try {
    const rec = await api.create(name);
    id = rec.id;
    const upload: Upload = { sent: 0, total: files.reduce((n, f) => n + f.file.size, 0) };
    uploads.set(id, upload);
    recordings = [{ ...rec, runs: [] }, ...recordings];
    render();
    for (const f of files) {
      const before = upload.sent;
      await api.upload(id, f.path, f.file, (sent) => {
        upload.sent = before + sent;
        render();
      });
      upload.sent = before + f.file.size;
    }
    uploads.delete(id);
    render();
    await api.finish(id);
  } catch (err) {
    if (id) {
      uploads.delete(id);
      await api.removeRecording(id).catch(() => undefined);
      recordings = recordings.filter((r) => r.id !== id);
      render();
    }
    toast(`The import failed. ${err instanceof Error ? err.message : ""}`, { error: true });
  }
  refreshSoon();
}

/** All files under a dropped file or folder, with their paths. */
async function collect(entry: FileSystemEntry): Promise<UploadFile[]> {
  if (entry.isFile) {
    const file = await new Promise<File>((ok, fail) => (entry as FileSystemFileEntry).file(ok, fail));
    return [{ path: entry.fullPath.replace(/^\//, ""), file }];
  }
  const reader = (entry as FileSystemDirectoryEntry).createReader();
  const children: FileSystemEntry[] = [];
  // readEntries returns the entries in batches until it returns none.
  for (;;) {
    const batch = await new Promise<FileSystemEntry[]>((ok, fail) => reader.readEntries(ok, fail));
    if (!batch.length) break;
    children.push(...batch);
  }
  return (await Promise.all(children.map(collect))).flat();
}

// ---------------------------------------------------------------- loading

let timer: ReturnType<typeof setTimeout> | undefined;

async function refresh(): Promise<void> {
  clearTimeout(timer);
  refreshSoon = () => refresh();
  try {
    recordings = await api.recordings();
    loaded = true;
    $("offline").hidden = true;
    for (const run of recordings.flatMap((r) => r.runs)) {
      if (!started.has(run.id)) continue;
      if (run.status === "done") {
        started.delete(run.id);
        const rec = recordings.find((r) => r.id === run.recording_id);
        toast(`${rec ? title(rec) : "The recording"} is ready to play.`, { action: { label: "Play", run: () => open(run.id) }, ms: 10000 });
      } else if (run.status === "failed") {
        started.delete(run.id);
      }
    }
    render();
  } catch {
    $("offline").hidden = false;
  }
  const busy =
    uploads.size > 0 ||
    recordings.some(
      (r) => ["uploading", "receiving", "checking"].includes(r.status) || r.runs.some((run) => ["queued", "processing"].includes(run.status)),
    );
  timer = setTimeout(refresh, busy ? 1000 : 4000);
}

// ---------------------------------------------------------------- the cards

/** When it was recorded: the phone names recordings by their start, else when it came here. */
function recordedAt(rec: RecordingInfo): Date {
  const m = /(\d{4})-(\d{2})-(\d{2})[_ T](\d{2})[-:](\d{2})[-:](\d{2})/.exec(rec.name);
  if (m) {
    const [y, mo, d, h, mi, s] = m.slice(1).map(Number);
    return new Date(y, mo - 1, d, h, mi, s);
  }
  return new Date(rec.created * 1000);
}

/** A title for the viewer: "Today, 20:22", or the name if it doesn't say when. */
export function fullTitle(rec: RecordingInfo): string {
  if (!/\d{4}-\d{2}-\d{2}[_ T]\d{2}[-:]\d{2}/.test(rec.name)) return rec.name;
  const at = recordedAt(rec);
  return `${dayLabel(at)}, ${clock(at)}`;
}

/** The card's title: the time, or the name if it doesn't say when. */
function title(rec: RecordingInfo): string {
  return /\d{4}-\d{2}-\d{2}[_ T]\d{2}[-:]\d{2}/.test(rec.name) ? clock(recordedAt(rec)) : rec.name;
}

function render(): void {
  const shown = recordings
    .filter((r) => !deleting.has(r.id))
    .map((r) => ({ rec: r, at: recordedAt(r) }))
    .sort((a, b) => b.at.getTime() - a.at.getTime());

  const empty = loaded && shown.length === 0;
  $("empty").hidden = !empty;
  if (empty) renderEmpty();

  const days = new Map<string, RecordingInfo[]>();
  for (const { rec, at } of shown) {
    const day = dayLabel(at);
    days.set(day, [...(days.get(day) ?? []), rec]);
  }

  // The list is refreshed every few seconds, mostly unchanged: touch only the cards that changed,
  // so pictures don't reload and hovered cards stay as they are.
  const structure = JSON.stringify([...days].map(([day, recs]) => [day, recs.map((r) => r.id)]));
  const ids = new Set(shown.map((s) => s.rec.id));
  for (const id of [...cards.keys()]) if (!ids.has(id)) cards.delete(id);
  for (const id of [...thumbs.keys()]) if (!ids.has(id)) thumbs.delete(id);
  if (structure === shownStructure) {
    for (const { rec } of shown) {
      const old = cards.get(rec.id);
      const now = cardFor(rec);
      if (old && old.el !== now) old.el.replaceWith(now);
    }
    return;
  }
  shownStructure = structure;
  $("sections").replaceChildren(
    ...[...days].map(([day, recs]) =>
      el("section", { class: "day" }, el("h2", { class: "day-title" }, day), el("div", { class: "grid" }, ...recs.map(cardFor))),
    ),
  );
}

/** The cards on show, by recording, with what they were made from. */
const cards = new Map<string, { sig: string; el: HTMLElement }>();
/** Each recording's picture, loaded once and moved into its card whenever the card is rebuilt. */
const thumbs = new Map<string, HTMLImageElement>();
/** Recordings the hub has no picture for. */
const noThumb = new Set<string>();
let shownStructure = "";

/** The card for a recording: the one on show if nothing it shows has changed. */
function cardFor(rec: RecordingInfo): HTMLElement {
  const upload = uploads.get(rec.id);
  const sig = JSON.stringify([rec, upload?.sent, upload?.total, starting.has(rec.id)]);
  const shown = cards.get(rec.id);
  if (shown?.sig === sig) return shown.el;
  const made = card(rec);
  cards.set(rec.id, { sig, el: made });
  return made;
}

function renderEmpty(): void {
  const info = phones();
  const paired = info?.phones ?? [];
  $("empty-title").textContent = paired.length ? "No recordings yet" : "Welcome";
  $("empty-text").textContent = paired.length
    ? `Recordings from ${paired.map((p) => p.name).join(" and ")} show up here as soon as they're recorded.`
    : "Pair your phone to fetch its recordings, or import one you already have.";
  $("empty-pair").hidden = paired.length > 0;
}

const PHASES: Record<string, string> = {
  playing: "Processing",
  finishing: "Finishing",
  preparing: "Preparing the viewer",
};

/** What a card shows: the state in a line, progress if any, and its one action. */
interface Look {
  line: string;
  tone?: "error";
  progress?: number | null;
  action?: { label: string; icon?: "play"; run: () => void; primary?: boolean };
  playable?: string;
}

function look(rec: RecordingInfo): Look {
  const from = rec.source.kind === "phone" ? rec.source.phone_name : null;
  const upload = uploads.get(rec.id);
  switch (rec.status) {
    case "uploading":
      return upload
        ? { line: `Importing · ${mb(upload.sent)} of ${mb(upload.total)}`, progress: upload.total ? upload.sent / upload.total : 0 }
        : { line: "Importing…", progress: null };
    case "receiving":
      return { line: `Coming over from ${from ?? "the phone"} · ${Math.round((rec.progress ?? 0) * 100)} %`, progress: rec.progress ?? 0 };
    case "checking":
      return { line: "Checking…", progress: null };
    case "failed":
      return { line: rec.message ?? "This recording can't be used.", tone: "error" };
    default:
  }
  // The duration is on the picture.
  const meta = [from ?? rec.info.device];
  if (starting.has(rec.id)) return { line: "Starting…", progress: null };
  const run = rec.runs[0];
  if (!run) return { line: meta.filter(Boolean).join(" · "), action: { label: "Process", run: () => process(rec) } };
  switch (run.status) {
    case "queued":
      return { line: "Waiting to be processed", progress: null };
    case "processing":
      return {
        line: `${PHASES[run.phase ?? ""] ?? "Processing"}${run.progress != null ? ` · ${Math.round(run.progress * 100)} %` : "…"}`,
        progress: run.progress,
      };
    case "failed":
      return { line: "Processing failed", tone: "error", action: { label: "Try again", run: () => process(rec) } };
    case "done": {
      const path = run.stats.path_m != null ? `${run.stats.path_m.toFixed(1)} m` : null;
      return {
        line: [...meta, path].filter(Boolean).join(" · "),
        action: { label: "Play", icon: "play", run: () => open(run.id), primary: true },
        playable: run.id,
      };
    }
  }
}

function card(rec: RecordingInfo): HTMLElement {
  const l = look(rec);
  const thumb = el("div", { class: "thumb" });
  if (rec.status === "ready" && !noThumb.has(rec.id)) {
    let img = thumbs.get(rec.id);
    if (!img) {
      const made = el("img", { src: api.thumbnailUrl(rec.id), alt: "", loading: "lazy", decoding: "async" });
      made.onerror = () => {
        noThumb.add(rec.id);
        thumbs.delete(rec.id);
        made.remove();
      };
      made.onload = () => made.classList.add("loaded");
      thumbs.set(rec.id, made);
      img = made;
    }
    thumb.append(img);
  }
  thumb.append(icon("recordings", "icon thumb-placeholder"));
  if (rec.info.duration_s && rec.status === "ready") thumb.append(el("span", { class: "thumb-badge" }, duration(rec.info.duration_s)));
  if (l.playable) thumb.append(el("span", { class: "thumb-play" }, icon("play")));
  if (l.progress !== undefined) {
    const bar = el("div", { class: `thumb-progress${l.progress === null ? " indeterminate" : ""}` }, el("div"));
    if (l.progress !== null) (bar.firstElementChild as HTMLElement).style.width = `${Math.round(l.progress * 100)}%`;
    thumb.append(bar);
  }

  const more = button("", () => showMenu(more, menu(rec)), { icon: "more", cls: "icon-button more", title: "More" });
  const actions = el("div", { class: "card-actions" });
  if (l.action) {
    const a = l.action;
    actions.append(button(a.label, a.run, { icon: a.icon, cls: a.primary ? "button primary small" : "button small" }));
  }
  actions.append(more);

  const c = el(
    "article",
    { class: `card${l.playable ? " playable" : ""}${l.progress !== undefined ? " working" : ""}` },
    thumb,
    el(
      "div",
      { class: "card-body" },
      el(
        "div",
        { class: "card-text" },
        el("div", { class: "card-title", title: rec.name }, title(rec)),
        el("div", { class: `card-line${l.tone ? ` ${l.tone}` : ""}` }, l.line),
      ),
      actions,
    ),
  );
  if (l.playable) {
    const run = l.playable;
    thumb.onclick = () => open(run);
    thumb.setAttribute("role", "button");
    thumb.setAttribute("aria-label", `Play ${title(rec)}`);
    thumb.tabIndex = 0;
    thumb.onkeydown = (e) => {
      if (e.key === "Enter" || e.key === " ") open(run);
    };
  }
  return c;
}

function menu(rec: RecordingInfo): (MenuItem | "divider")[] {
  const items: (MenuItem | "divider")[] = [];
  const [latest, ...earlier] = rec.runs;
  const working = latest && ["queued", "processing"].includes(latest.status);
  if (rec.status === "ready" && latest && !working) items.push({ label: "Process again", run: () => process(rec) });
  if (working) items.push({ label: "Stop processing", run: () => removeRun(latest) });
  for (const run of earlier.filter((r) => r.status === "done")) {
    items.push({ label: "Play an earlier result", detail: when(run), run: () => open(run.id) });
  }
  if (latest?.has_log) items.push({ label: "Show the log", run: () => window.open(api.logUrl(latest.id), "_blank") });
  // Results take space: they can go without the recording.
  if (latest && !working) items.push({ label: "Delete this result", run: () => removeRun(latest) });
  if (earlier.length) {
    items.push({
      label: earlier.length === 1 ? "Delete the earlier result" : `Delete ${earlier.length} earlier results`,
      run: () => removeRuns(earlier),
    });
  }
  if (items.length) items.push("divider");
  items.push({ label: "Delete", danger: true, run: () => remove(rec) });
  return items;
}

const when = (run: RunInfo) => {
  const d = new Date(run.created * 1000);
  return `${d.toLocaleDateString(undefined, { day: "numeric", month: "short" })}, ${clock(d)}`;
};

/** Recordings whose Process was clicked, until the hub has the run: one click, one run. */
const starting = new Set<string>();

async function process(rec: RecordingInfo): Promise<void> {
  if (starting.has(rec.id)) return;
  starting.add(rec.id);
  render();
  try {
    const run = await api.process(rec.id);
    started.add(run.id);
    recordings = recordings.map((r) => (r.id === rec.id ? { ...r, runs: [run, ...r.runs] } : r));
  } catch (err) {
    toast(`Couldn't start processing. ${err instanceof Error ? err.message : ""}`, { error: true });
  }
  starting.delete(rec.id);
  render();
  refreshSoon();
}

async function removeRuns(runs: RunInfo[]): Promise<void> {
  for (const run of runs) started.delete(run.id);
  const results = await Promise.allSettled(runs.map((r) => api.removeRun(r.id)));
  if (results.some((r) => r.status === "rejected")) toast("Couldn't delete all of them.", { error: true });
  refreshSoon();
}

async function removeRun(run: RunInfo): Promise<void> {
  started.delete(run.id);
  await api.removeRun(run.id).catch(() => toast("Couldn't stop it.", { error: true }));
  refreshSoon();
}

/** Delete, with a few seconds to undo it: only then is it removed on the hub. */
function remove(rec: RecordingInfo): void {
  deleting.add(rec.id);
  uploads.delete(rec.id);
  render();
  toast(`Deleted ${title(rec)}`, {
    action: {
      label: "Undo",
      run: () => {
        deleting.delete(rec.id);
        render();
      },
    },
    onGone: async () => {
      try {
        await api.removeRecording(rec.id);
      } catch {
        toast("Couldn't delete it.", { error: true });
      }
      deleting.delete(rec.id);
      refreshSoon();
    },
  });
}
