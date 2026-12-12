// The phone card on the library page: pairing, the connection to the phone
// and what it is fetching. The hub does the work (hub/vamr_hub/phones.py);
// this only shows it.

import qrcode from "qrcode-generator";
import { api, type PhonesInfo } from "./api";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

type Tone = "ok" | "busy" | "warn" | "idle";

let info: PhonesInfo | undefined;
/** The user asked to pair another phone. */
let pairing = false;
let shownCode = "";

export function startPhones(onChange: () => void): void {
  const poll = async () => {
    try {
      const before = JSON.stringify(info?.status.transfer ?? null) + (info?.phones.length ?? 0);
      info = await api.phones();
      render();
      const after = JSON.stringify(info.status.transfer ?? null) + info.phones.length;
      if (before !== after) onChange();
    } catch {
      // The library shows that the hub can't be reached.
    }
    // Often: the hub is on this laptop, and pairing should show at once.
    setTimeout(poll, 500);
  };
  poll();
}

function render(): void {
  if (!info) return;
  const { status, phones } = info;
  const connected = status.state === "connected";
  const showCode = phones.length === 0 || pairing || status.state === "not-paired";

  const [tone, title, hint] = describe(info);
  $("phone-dot").className = `dot tone-${tone}`;
  $("phone-title").textContent = title;
  $("phone-hint").textContent = hint;
  $("phone-hint").hidden = !hint;

  const transfer = status.transfer;
  $("phone-transfer").hidden = !transfer;
  if (transfer) {
    const fraction = transfer.total ? transfer.done / transfer.total : 0;
    $("phone-transfer-bar").style.width = `${Math.round(fraction * 100)}%`;
    $("phone-transfer-text").textContent = `Fetching ${transfer.name} · ${mb(transfer.done)} of ${mb(transfer.total)}`;
  }

  // Pairing: the steps and the code.
  $("phone-pair").hidden = !showCode;
  if (showCode && info.code !== shownCode) {
    shownCode = info.code;
    // Error correction L: a screen doesn't get scratched, and fewer modules make bigger ones.
    const qr = qrcode(0, "L");
    qr.addData(info.code);
    qr.make();
    $("phone-qr").innerHTML = qr.createSvgTag({ cellSize: 4, margin: 3, scalable: true });
  }
  $("phone-pair-cancel").hidden = !(pairing && phones.length > 0);
  $("phone-pair-cancel").onclick = () => {
    pairing = false;
    render();
  };

  // The paired phones.
  const list = $("phone-list");
  list.hidden = phones.length === 0;
  list.replaceChildren(
    ...phones.map((p) => {
      const li = document.createElement("li");
      const here = connected && status.phone?.id === p.id;
      const name = document.createElement("span");
      name.className = "phone-name";
      name.textContent = p.name;
      const seen = document.createElement("span");
      seen.className = "phone-seen";
      seen.textContent = here ? "Connected" : p.last_seen ? `Last seen ${ago(p.last_seen)}` : "Not seen yet";
      const forget = document.createElement("button");
      forget.className = "text-button";
      forget.textContent = "Unpair";
      forget.onclick = async () => {
        if (!confirm(`Unpair ${p.name}? To use it again, scan the pairing code again.`)) return;
        info = await api.forget(p.id);
        render();
      };
      li.append(name, seen, forget);
      return li;
    }),
  );
  $("phone-add").hidden = showCode;
  $("phone-add").onclick = () => {
    pairing = true;
    render();
  };

  // The phone's recordings from before pairing: fetched only when asked.
  const older = connected ? (status.older ?? []) : [];
  $("phone-older").hidden = older.length === 0;
  $("phone-older-title").textContent =
    older.length === 1
      ? `1 recording on ${status.phone?.name} from before pairing`
      : `${older.length} recordings on ${status.phone?.name} from before pairing`;
  $("phone-older-list").replaceChildren(
    ...older.map((r) => {
      const li = document.createElement("li");
      const name = document.createElement("span");
      name.textContent = r.name ?? r.id;
      const size = document.createElement("span");
      size.className = "phone-seen";
      size.textContent = r.size != null ? mb(r.size) : "";
      const fetch = document.createElement("button");
      fetch.className = "text-button";
      fetch.textContent = "Fetch";
      fetch.onclick = async () => {
        fetch.disabled = true;
        info = await api.fetchOlder(status.phone!.id, r.id);
      };
      li.append(name, size, fetch);
      return li;
    }),
  );
}

/** The connection's state, as tone, a title and a hint what to do. */
function describe({ status, phones }: PhonesInfo): [Tone, string, string] {
  const name = status.phone?.name ?? "The phone";
  const connect = "Turn on your phone's hotspot, connect this laptop to it, and open VAMR Recorder.";
  switch (status.state) {
    case "connected":
      return ["ok", `Connected to ${name}`, status.transfer ? "" : "New recordings come over by themselves."];
    case "busy":
      return ["busy", `${name} is recording`, "Recordings come over once it stops."];
    case "not-paired":
      return ["busy", `${name} isn't paired with this laptop`, "Point VAMR Recorder at the code below, and tap Pair."];
    case "incompatible":
      return ["warn", `${name} runs another version of VAMR Recorder`, "Update the app and the hub to the same version."];
    case "searching":
      if (status.vpn) {
        return ["warn", "A VPN is on", "Turn it off: it keeps this laptop from reaching the phone."];
      }
      if (status.hotspot) {
        return [
          "warn",
          "VAMR Recorder doesn't answer",
          "This laptop is on a hotspot. Open VAMR Recorder on the phone, and allow it to find devices on the local network.",
        ];
      }
      return ["idle", phones.length ? "No phone connected" : "No phone yet", connect];
    case "offline":
      return ["idle", "This laptop isn't on a network", connect];
    case "interrupted":
      return ["busy", "Lost the connection to the phone", "Trying again…"];
    case "no-network-info":
      return ["warn", "Can't see this laptop's network", "Start the hub with scripts/hub.sh, which reports it."];
    case "error":
      return ["warn", "Something went wrong", status.message ?? "Trying again…"];
    default:
      return ["idle", "Looking for the phone…", ""];
  }
}

function ago(t: number): string {
  const s = Date.now() / 1000 - t;
  if (s < 90) return "just now";
  if (s < 3600) return `${Math.round(s / 60)} min ago`;
  if (s < 86400) return `${Math.round(s / 3600)} h ago`;
  return new Date(t * 1000).toLocaleDateString(undefined, { dateStyle: "medium" });
}

function mb(bytes: number): string {
  return bytes >= 1e9 ? `${(bytes / 1e9).toFixed(2)} GB` : `${Math.round(bytes / 1e6)} MB`;
}
