// The library page: the recordings the hub has, with their runs, and adding
// a recording.
//
// Recordings come from a paired phone (see phone.ts) or are uploaded here (the
// folder, or the zip the recording app shares). The hub checks each one.
// Processing a recording plays it through the backend and prepares the file
// the viewer opens: a run. A run started in this tab opens in the viewer when
// it is ready.

import { api, type RecordingInfo, type RunInfo } from "./api";
import { startPhones } from "./phone";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

interface Upload {
  sent: number;
  total: number;
}

/** Uploads in progress in this tab, by recording id. */
const uploads = new Map<string, Upload>();
/** Runs started in this tab: open them once they're ready. */
const started = new Set<string>();
let recordings: RecordingInfo[] = [];
let refreshSoon = () => {};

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

  startPhones(() => refreshSoon());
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
    }
    showError(`The upload failed. ${err instanceof Error ? err.message : ""}`);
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

function showError(message: string): void {
  const el = $("error");
  el.textContent = message;
  el.hidden = false;
}

// ---------------------------------------------------------------- list

let timer: ReturnType<typeof setTimeout> | undefined;
const UNREACHABLE = "Can't reach the hub. Is it still running?";

async function refresh(openRun: (id: string) => void): Promise<void> {
  clearTimeout(timer);
  refreshSoon = () => refresh(openRun);
  try {
    recordings = await api.recordings();
    const runs = recordings.flatMap((r) => r.runs);
    const ready = runs.find((r) => started.has(r.id) && r.status === "done");
    if (ready) {
      started.delete(ready.id);
      openRun(ready.id);
      return;
    }
    for (const r of runs) if (r.status === "failed") started.delete(r.id);
    if ($("error").textContent === UNREACHABLE) $("error").hidden = true;
    render();
  } catch {
    showError(UNREACHABLE);
  }
  const busy =
    uploads.size > 0 ||
    recordings.some(
      (r) =>
        ["uploading", "receiving", "checking"].includes(r.status) ||
        r.runs.some((run) => ["queued", "processing"].includes(run.status)),
    );
  timer = setTimeout(() => refresh(openRun), busy ? 1000 : 4000);
}

const PHASES: Record<string, string> = {
  playing: "Playing through OpenVINS",
  finishing: "OpenVINS is finishing",
  preparing: "Preparing the viewer",
};

function render(): void {
  $("empty").hidden = recordings.length > 0;
  $("recording-list").replaceChildren(...recordings.map(recordingCard));
}

function recordingCard(rec: RecordingInfo): HTMLElement {
  const li = document.createElement("li");
  li.className = `rec rec-${rec.status}`;

  const head = document.createElement("div");
  head.className = "rec-head";
  const main = document.createElement("div");
  main.className = "rec-main";
  const name = document.createElement("span");
  name.className = "rec-name";
  name.textContent = rec.name;
  const detail = document.createElement("span");
  detail.className = "rec-detail";
  detail.textContent = [
    rec.info.device ?? (rec.source.kind === "phone" ? rec.source.phone_name : undefined),
    rec.info.duration_s ? `${Math.round(rec.info.duration_s)} s` : undefined,
    new Date(rec.created * 1000).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" }),
  ]
    .filter(Boolean)
    .join(" · ");
  main.append(name, detail);

  const state = document.createElement("div");
  state.className = "rec-state";
  const upload = uploads.get(rec.id);
  if (rec.status === "uploading" && upload) {
    state.append(bar(upload.total ? upload.sent / upload.total : 0), text(`Uploading ${mb(upload.sent)} of ${mb(upload.total)}`));
  } else if (rec.status === "receiving") {
    const p = rec.progress ?? 0;
    const from = rec.source.kind === "phone" ? rec.source.phone_name : "the phone";
    state.append(bar(p), text(`Fetching from ${from} · ${Math.round(p * 100)}%`));
  } else if (rec.status === "uploading" || rec.status === "checking") {
    state.append(text("Checking…"));
  } else if (rec.status === "failed") {
    state.append(error(rec.message ?? "Failed."));
  }
  if (state.childElementCount) main.append(state);

  const actions = document.createElement("div");
  actions.className = "rec-actions";
  if (rec.status === "ready") {
    const process = document.createElement("button");
    process.className = "pill";
    process.textContent = rec.runs.length ? "Process again" : "Process";
    process.onclick = async () => {
      process.disabled = true;
      try {
        const run = await api.process(rec.id);
        started.add(run.id);
      } catch (err) {
        showError(`Couldn't start it. ${err instanceof Error ? err.message : ""}`);
      }
      refreshSoon();
    };
    actions.append(process);
  }
  actions.append(
    deleteButton("Delete", async () => {
      if (!confirm(`Delete “${rec.name}”? This removes the recording and its runs from this laptop.`)) return;
      uploads.delete(rec.id);
      recordings = recordings.filter((r) => r.id !== rec.id);
      render();
      await api.removeRecording(rec.id).catch(() => showError("Couldn't delete it."));
    }),
  );
  head.append(main, actions);
  li.append(head);

  if (rec.runs.length) {
    const runs = document.createElement("ul");
    runs.className = "run-list";
    runs.append(...rec.runs.map(runRow));
    li.append(runs);
  }
  return li;
}

function runRow(run: RunInfo): HTMLElement {
  const li = document.createElement("li");
  li.className = `run run-${run.status}`;
  const main = document.createElement(run.status === "done" ? "a" : "div");
  main.className = "run-main";
  if (main instanceof HTMLAnchorElement) main.href = `?run=${encodeURIComponent(run.id)}`;

  const when = new Date(run.created * 1000).toLocaleString(undefined, { dateStyle: "short", timeStyle: "short" });
  const label = document.createElement("span");
  label.className = "run-label";
  label.textContent = `Run · ${when}`;
  main.append(label);

  if (run.status === "queued") {
    main.append(text("Waiting for the run before it"));
  } else if (run.status === "processing") {
    const p = run.progress;
    main.append(text(`${PHASES[run.phase ?? ""] ?? "Processing"}${p != null ? ` · ${Math.round(p * 100)}%` : "…"}`), bar(p ?? undefined));
  } else if (run.status === "done") {
    const s = run.stats;
    main.append(
      text(
        ["View", s.path_m != null ? `${s.path_m.toFixed(1)} m` : undefined, s.poses != null ? `${s.poses} poses` : undefined]
          .filter(Boolean)
          .join(" · "),
      ),
    );
  } else if (run.status === "failed") {
    main.append(error(run.message ?? "Failed."));
  }
  if (run.status === "failed" && run.has_log) {
    const log = document.createElement("a");
    log.href = api.logUrl(run.id);
    log.target = "_blank";
    log.textContent = "Log";
    log.className = "run-log";
    main.append(log);
  }

  const del = deleteButton(run.status === "processing" ? "Stop and delete" : "Delete run", async () => {
    if (!confirm("Delete this run? The recording stays.")) return;
    started.delete(run.id);
    await api.removeRun(run.id).catch(() => showError("Couldn't delete it."));
    refreshSoon();
  });
  li.append(main, del);
  return li;
}

function deleteButton(title: string, onclick: () => void): HTMLElement {
  const del = document.createElement("button");
  del.className = "icon-button delete";
  del.title = title;
  del.setAttribute("aria-label", title);
  del.innerHTML = `<svg viewBox="0 0 24 24"><path d="M5 7h14M10 7V5h4v2M7 7l1 12h8l1-12"/></svg>`;
  del.onclick = onclick;
  return del;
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
  el.className = "status-text";
  el.textContent = s;
  return el;
}

function error(s: string): HTMLElement {
  const el = text(s);
  el.classList.add("error-text");
  return el;
}

function mb(bytes: number): string {
  return bytes >= 1e9 ? `${(bytes / 1e9).toFixed(2)} GB` : `${Math.round(bytes / 1e6)} MB`;
}
