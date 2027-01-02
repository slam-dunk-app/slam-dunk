// The hub's API (hub/slam_dunk_hub/server.py). Paths are relative, so the app
// works wherever the hub serves it.

/** A SLAM backend the hub can run: see hub/slam_dunk_hub/backends.py. */
export interface BackendInfo {
  id: string;
  name: string;
  description: string;
  /** Whether it needs the recording's IMU data, uses it if there, or runs on the camera alone. */
  imu: "required" | "optional" | "unused";
}

export interface RunInfo {
  id: string;
  recording_id: string;
  created: number;
  /** The backend's id, and its name when it ran. */
  backend: string;
  backend_name: string;
  /** Whether it used the IMU: then world z is up and positions are in metres. */
  inertial: boolean;
  status: "queued" | "processing" | "done" | "failed";
  phase: "playing" | "finishing" | null;
  progress: number | null;
  message: string | null;
  /** Whether the backend's log exists (once processing has started). */
  has_log: boolean;
  /** How many files its output bag has, once done (rosbag2 may split a bag). */
  outputs: number;
  stats: {
    images?: number;
    poses?: number;
    feature_frames?: number;
    first_pose_s?: number | null;
    path_m?: number | null;
    start_end_m?: number | null;
  };
}

export interface RecordingInfo {
  id: string;
  name: string;
  created: number;
  status: "uploading" | "receiving" | "checking" | "ready" | "failed";
  progress: number | null;
  message: string | null;
  source: { kind: "upload" } | { kind: "phone"; phone_id: string; phone_name: string; phone_recording: string };
  info: { device?: string | null; duration_s?: number; images?: number; imu?: boolean; warnings?: string[] };
  /** Newest first. */
  runs: RunInfo[];
}

export interface PhoneInfo {
  id: string;
  name: string;
  paired: number;
  last_seen: number | null;
}

/** What the hub knows about phones: see Phones in hub/slam_dunk_hub/phones.py. */
export interface PhonesInfo {
  hub: { id: string; name: string };
  /** The pairing code the QR code shows. */
  code: string;
  phones: PhoneInfo[];
  status: {
    state:
      | "starting"
      | "no-network-info"
      | "offline"
      | "searching"
      | "incompatible"
      | "not-paired"
      | "connected"
      | "busy"
      | "interrupted"
      | "error";
    gateway?: string;
    /** Only while connected: the user is calibrating the phone, and needs the board. */
    calibrating?: boolean;
    /** The true size of the squares on show, if the phone has it: nobody needs to measure it. */
    board_square_mm?: number | null;
    phone?: { id: string; name: string };
    vpn?: boolean;
    hotspot?: boolean;
    message?: string;
    transfer?: { recording_id: string; name: string; done: number; total: number };
    /** The phone's recordings from before pairing, fetched only when asked. */
    older?: { id: string; name: string | null; created: number | null; size: number | null }[];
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

const rec = (id: string) => `recordings/${encodeURIComponent(id)}`;
const run = (id: string) => `runs/${encodeURIComponent(id)}`;
const phone = (id: string) => `phones/${encodeURIComponent(id)}`;

export const api = {
  backends: () => call<BackendInfo[]>("GET", "backends"),
  recordings: () => call<RecordingInfo[]>("GET", "recordings"),
  recording: (id: string) => call<RecordingInfo>("GET", rec(id)),
  create: (name: string) => call<RecordingInfo>("POST", "recordings", { name }),
  finish: (id: string) => call<RecordingInfo>("POST", `${rec(id)}/finish`),
  process: (id: string, backend: string) => call<RunInfo>("POST", `${rec(id)}/runs`, { backend }),
  removeRecording: (id: string) => call<unknown>("DELETE", rec(id)),
  /** Deletes even as the page goes away. */
  removeRecordingNow: (id: string) => void fetch(`api/${rec(id)}`, { method: "DELETE", keepalive: true }),
  thumbnailUrl: (id: string) => `api/${rec(id)}/thumbnail.jpg`,
  run: (id: string) => call<RunInfo>("GET", run(id)),
  removeRun: (id: string) => call<unknown>("DELETE", run(id)),
  /** The recording's images for the viewer. */
  viewerUrl: (id: string) => `api/${rec(id)}/viewer.mcap`,
  /** What the backend published in the run: file `part` of its output bag. */
  outputUrl: (id: string, part: number) => `api/${run(id)}/output/${part}.mcap`,
  logUrl: (id: string) => `api/${run(id)}/log`,

  phones: () => call<PhonesInfo>("GET", "phones"),
  newCode: () => call<PhonesInfo>("POST", "phones/code"),
  /** The board is on show: a square's side and the screen's size, in the same pixels; `zoomed` if the screen's may be multiplied by the page's zoom. */
  board: (size: { square: number; screen: [number, number]; zoomed: boolean }) => call<unknown>("PUT", "phones/board", size),
  forget: (id: string) => call<PhonesInfo>("DELETE", phone(id)),
  fetchOlder: (phoneId: string, recording: string) =>
    call<PhonesInfo>("POST", `${phone(phoneId)}/fetch/${encodeURIComponent(recording)}`),

  /** Upload one file of a recording; XHR rather than fetch, for the progress. */
  upload(id: string, path: string, file: File, onProgress: (sent: number) => void): Promise<void> {
    return new Promise((resolve, reject) => {
      const xhr = new XMLHttpRequest();
      const url = `api/${rec(id)}/files/${path.split("/").map(encodeURIComponent).join("/")}`;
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
