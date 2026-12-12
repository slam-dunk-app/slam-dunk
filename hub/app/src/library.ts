// The library page: the runs the hub has, and adding a recording.
//
// Adding a recording uploads its files (the folder, or the zip the recording
// app shares) to the hub, which checks it, plays it through the backend and
// prepares the file the viewer opens. A run added in this tab opens in the
// viewer when it is ready.

import { api, type RunInfo } from "./api";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

interface Upload {
  sent: number;
  total: number;
}

/** Uploads in progress in this tab, by run id. */
const uploads = new Map<string, Upload>();
/** Runs added in this tab: open them once they're ready. */
const added = new Set<string>();
let runs: RunInfo[] = [];

export function startLibrary(openRun: (id: string) => void): void {
  $("start").hidden = false;
  const zip = $<HTMLInputElement>("file-zip");
  const folder = $<HTMLInputElement>("file-folder");
  $("choose-zip").onclick = (e) => {
    e.preventDefault();
    zip.click();
  };
  $("choose-folder").onclick = (e) => {
    e.preventDefault();
    folder.click();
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

  const drop = $("drop");
  window.addEventListener("dragover", (e) => {
    e.preventDefault();
    drop.classList.add("over");
  });
  window.addEventListener("dragleave", (e) => {
    if (!e.relatedTarget) drop.classList.remove("over");
  });
  window.addEventListener("drop", async (e) => {
    e.preventDefault();
    drop.classList.remove("over");
    const items = [...(e.dataTransfer?.items ?? [])];
    const entries = items.map((i) => i.webkitGetAsEntry()).filter((x): x is FileSystemEntry => !!x);
    if (entries.length !== 1) {
      showError(entries.length ? "Drop one recording at a time." : "That isn't a file or folder.");
      return;
    }
    try {
      const files = await collect(entries[0]);
      add(entries[0].name.replace(/\.zip$/i, ""), files);
    } catch (err) {
      showError(`Couldn't read what you dropped. ${err instanceof Error ? err.message : ""}`);
    }
  });

  refresh(openRun);
}

// ---------------------------------------------------------------- adding

interface UploadFile {
  path: string;
  file: File;
}

async function add(name: string, files: UploadFile[]): Promise<void> {
  $("error").hidden = true;
  // Skip the operating system's hidden files (.DS_Store and the like).
  files = files.filter((f) => !f.path.split("/").some((p) => p.startsWith(".")));
  if (!files.length) return showError("There are no files in it.");
  if (files.length === 1 && !/\.zip$/i.test(files[0].path)) {
    return showError("That isn't a recording. Drop the recording's folder or its .zip.");
  }
  let id: string | undefined;
  try {
    const run = await api.create(name);
    id = run.id;
    const upload: Upload = { sent: 0, total: files.reduce((n, f) => n + f.file.size, 0) };
    uploads.set(id, upload);
    added.add(id);
    runs = [run, ...runs];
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
    await api.start(id);
  } catch (err) {
    if (id) {
      uploads.delete(id);
      await api.remove(id).catch(() => undefined);
      runs = runs.filter((r) => r.id !== id);
    }
    showError(`The upload failed. ${err instanceof Error ? err.message : ""}`);
  }
  render();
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

function showError(message: string): void {
  const el = $("error");
  el.textContent = message;
  el.hidden = false;
}

// ---------------------------------------------------------------- list

async function refresh(openRun: (id: string) => void): Promise<void> {
  try {
    runs = await api.list();
    const ready = runs.find((r) => added.has(r.id) && r.status === "done");
    if (ready) {
      added.delete(ready.id);
      openRun(ready.id);
      return;
    }
    for (const r of runs) if (r.status === "failed") added.delete(r.id);
    render();
  } catch {
    showError("Can't reach the hub. Is it still running?");
  }
  const busy = uploads.size > 0 || runs.some((r) => ["checking", "queued", "processing"].includes(r.status));
  setTimeout(() => refresh(openRun), busy ? 1000 : 5000);
}

const PHASES: Record<string, string> = {
  playing: "Playing through OpenVINS",
  finishing: "OpenVINS is finishing",
  preparing: "Preparing the viewer",
};

function render(): void {
  const list = $("run-list");
  $("empty").hidden = runs.length > 0;
  list.replaceChildren(...runs.map(card));
}

function card(run: RunInfo): HTMLElement {
  const li = document.createElement("li");
  li.className = `run run-${run.status}`;
  const main = document.createElement(run.status === "done" ? "a" : "div");
  main.className = "run-main";
  if (main instanceof HTMLAnchorElement) main.href = `?run=${encodeURIComponent(run.id)}`;

  const name = document.createElement("span");
  name.className = "run-rec";
  name.textContent = run.name;
  const detail = document.createElement("span");
  detail.className = "run-path";
  detail.textContent = [
    run.recording.device,
    run.recording.duration_s ? `${Math.round(run.recording.duration_s)} s` : undefined,
    new Date(run.created * 1000).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" }),
  ]
    .filter(Boolean)
    .join(" · ");
  main.append(name, detail);

  const state = document.createElement("div");
  state.className = "run-state";
  const upload = uploads.get(run.id);
  if (run.status === "uploading" && upload) {
    state.append(bar(upload.total ? upload.sent / upload.total : 0), text(`Uploading ${mb(upload.sent)} of ${mb(upload.total)}`));
  } else if (run.status === "uploading" || run.status === "checking") {
    state.append(text("Checking…"));
  } else if (run.status === "queued") {
    state.append(text("Waiting for the run before it"));
  } else if (run.status === "processing") {
    const p = run.progress;
    state.append(bar(p ?? undefined), text(`${PHASES[run.phase ?? ""] ?? "Processing"}${p != null ? ` · ${Math.round(p * 100)}%` : "…"}`));
  } else if (run.status === "done") {
    const s = run.stats;
    state.append(
      text(
        [s.path_m != null ? `${s.path_m.toFixed(1)} m` : undefined, s.poses != null ? `${s.poses} poses` : undefined]
          .filter(Boolean)
          .join(" · "),
      ),
    );
  } else if (run.status === "failed") {
    const msg = text(run.message ?? "Failed.");
    msg.classList.add("run-error");
    state.append(msg);
  }
  if (run.status === "failed" && run.has_log) {
    const log = document.createElement("a");
    log.href = `api/runs/${encodeURIComponent(run.id)}/log`;
    log.target = "_blank";
    log.textContent = "Log";
    log.className = "run-log";
    state.append(log);
  }
  main.append(state);

  const del = document.createElement("button");
  del.className = "icon-button run-delete";
  del.title = run.status === "processing" ? "Stop and delete" : "Delete";
  del.setAttribute("aria-label", del.title);
  del.innerHTML = `<svg viewBox="0 0 24 24"><path d="M5 7h14M10 7V5h4v2M7 7l1 12h8l1-12"/></svg>`;
  del.onclick = async () => {
    if (!confirm(`Delete “${run.name}”? This removes the uploaded recording and the run.`)) return;
    uploads.delete(run.id);
    added.delete(run.id);
    runs = runs.filter((r) => r.id !== run.id);
    render();
    await api.remove(run.id).catch(() => showError("Couldn't delete it."));
  };

  li.append(main, del);
  return li;
}

function bar(fraction?: number): HTMLElement {
  const outer = document.createElement("div");
  outer.className = "progress";
  const inner = document.createElement("div");
  inner.className = fraction === undefined ? "indeterminate" : "";
  inner.style.width = fraction === undefined ? "100%" : `${Math.round(fraction * 100)}%`;
  outer.append(inner);
  return outer;
}

function text(s: string): HTMLElement {
  const el = document.createElement("span");
  el.className = "run-status";
  el.textContent = s;
  return el;
}

function mb(bytes: number): string {
  return bytes >= 1e9 ? `${(bytes / 1e9).toFixed(2)} GB` : `${Math.round(bytes / 1e6)} MB`;
}
