// The hub's API (hub/vamr_hub/server.py). Paths are relative, so the app
// works wherever the hub serves it.

export interface RunInfo {
  id: string;
  name: string;
  created: number;
  status: "uploading" | "checking" | "queued" | "processing" | "done" | "failed";
  phase: "playing" | "finishing" | "preparing" | null;
  progress: number | null;
  message: string | null;
  /** Whether the backend's log exists (once processing has started). */
  has_log: boolean;
  recording: { device?: string | null; duration_s?: number; images?: number; imu?: boolean; warnings?: string[] };
  stats: {
    images?: number;
    poses?: number;
    feature_frames?: number;
    first_pose_s?: number | null;
    path_m?: number | null;
    start_end_m?: number | null;
  };
}

async function call<T>(method: string, path: string, body?: unknown): Promise<T> {
  const res = await fetch(`api/${path}`, {
    method,
    headers: body === undefined ? undefined : { "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(data.error ?? `The hub answered ${res.status}.`);
  return data as T;
}

const run = (id: string) => `runs/${encodeURIComponent(id)}`;

export const api = {
  list: () => call<RunInfo[]>("GET", "runs"),
  get: (id: string) => call<RunInfo>("GET", run(id)),
  create: (name: string) => call<RunInfo>("POST", "runs", { name }),
  start: (id: string) => call<RunInfo>("POST", `${run(id)}/start`),
  remove: (id: string) => call<unknown>("DELETE", run(id)),
  viewerUrl: (id: string) => `api/${run(id)}/viewer.mcap`,

  /** Upload one file of a recording; XHR rather than fetch, for the progress. */
  upload(id: string, path: string, file: File, onProgress: (sent: number) => void): Promise<void> {
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest();
      const url = `api/${run(id)}/files/${path.split("/").map(encodeURIComponent).join("/")}`;
      xhr.open("PUT", url);
      xhr.upload.onprogress = (e) => onProgress(e.loaded);
      xhr.onload = () => {
        if (xhr.status < 300) return resolve();
        let message = `The hub answered ${xhr.status}.`;
        try {
          message = JSON.parse(xhr.responseText).error ?? message;
        } catch {
          // keep the status
        }
        reject(new Error(message));
      };
      xhr.onerror = () => reject(new Error("The connection to the hub broke."));
      xhr.send(file);
    });
  },
};
