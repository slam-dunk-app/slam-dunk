// The phone, in three places: a chip in the top bar with the connection in a word or two, a
// panel with the details (paired phones, recordings from before pairing), and the pairing
// screen with the QR code. The hub does the work (hub/slam_dunk_hub/phones.py); this only shows it.

import qrcode from "qrcode-generator";
import { api, type PhonesInfo } from "./api";
import { boardKnown, boardSize, phoneCalibrates } from "./board";
import { ago, button, el, icon, mb, toast, type IconName } from "./ui";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

type Tone = "ok" | "rec" | "warn" | "idle" | "busy";

let info: PhonesInfo | undefined;
let changed: () => void = () => {};

export function phones(): PhonesInfo | undefined {
  return info;
}

export function startPhones(onChange: () => void): void {
  changed = onChange;
  $("phone-chip").onclick = () => (info && info.phones.length === 0 && !connected(info) ? openPairing() : openPanel());
  $("scrim").onclick = closePanel;
  $("pairing-close").onclick = closePairing;
  document.addEventListener("keydown", (e) => {
    if (e.key !== "Escape") return;
    if (!$("pairing").hidden) closePairing();
    else if (!$("panel").hidden) closePanel();
  });
  const poll = async () => {
    try {
      const before = key(info);
      info = await api.phones();
      render();
      phoneCalibrates(info.status.calibrating);
      boardKnown(info.status.board_square_mm ?? null);
      // The hub tells the phone how large the squares are. Should this fail, the next one does.
      const size = boardSize();
      if (size) api.board(size).catch(() => undefined);
      if (key(info) !== before) changed();
    } catch {
      // The library says that the hub can't be reached.
      phoneCalibrates(undefined);
    }
    // Often: the hub is on this laptop, and pairing should show at once.
    setTimeout(poll, 500);
  };
  poll();
}

/** What the library cares about: a transfer starting or ending, phones coming or going. */
const key = (i?: PhonesInfo) =>
  `${i?.status.transfer?.recording_id ?? ""}|${i?.phones.length ?? 0}|${i?.status.state ?? ""}`;

const connected = (i: PhonesInfo) => i.status.state === "connected" || i.status.state === "busy";

function render(): void {
  if (!info) return;
  renderChip(info);
  if (!$("panel").hidden) renderPanel(info);
  if (!$("pairing").hidden) renderPairing(info);
}

// ---------------------------------------------------------------- the chip

/** The connection in a word or two, for the chip. */
function chip(i: PhonesInfo): { tone: Tone; text: string; icon?: IconName } {
  const { status, phones } = i;
  const name = status.phone?.name ?? phones[phones.length - 1]?.name ?? "Phone";
  switch (status.state) {
    case "connected":
      return { tone: "ok", text: status.transfer ? `${name} · receiving` : name };
    case "busy":
      return { tone: "rec", text: `${name} · recording` };
    case "interrupted":
      return { tone: "busy", text: "Reconnecting…" };
    case "incompatible":
      return { tone: "warn", text: `${name} · update needed` };
    default:
  }
  if (phones.length === 0) return { tone: "idle", text: "Pair a phone", icon: "plus" };
  switch (status.state) {
    case "not-paired":
      return { tone: "warn", text: `${name} · not paired` };
    case "searching":
      if (status.vpn) return { tone: "warn", text: "VPN on" };
      if (status.hotspot) return { tone: "warn", text: "App not open" };
      return { tone: "idle", text: "Not connected" };
    case "offline":
      return { tone: "idle", text: "Offline" };
    case "no-network-info":
    case "error":
      return { tone: "warn", text: "Problem" };
    default:
      return { tone: "idle", text: "Looking…" };
  }
}

function renderChip(i: PhonesInfo): void {
  const c = chip(i);
  const b = $("phone-chip");
  b.className = `chip tone-${c.tone}`;
  b.replaceChildren(c.icon ? icon(c.icon) : el("span", { class: "dot" }), el("span", {}, c.text));
  b.title = describe(i).filter(Boolean).join(" · ");
}

/** The connection in a sentence or two: a title and what to do. */
function describe({ status, phones }: PhonesInfo): [string, string] {
  const name = status.phone?.name ?? "The phone";
  const connect = "Turn on the phone's hotspot, connect this laptop to it, and open SLAM Dunk.";
  switch (status.state) {
    case "connected":
      return [`Connected to ${name}`, "New recordings come over by themselves."];
    case "busy":
      return [`${name} is recording`, "The recording comes over once it stops."];
    case "not-paired":
      return [`${name} isn't paired with this laptop`, "Pair it to fetch its recordings."];
    case "incompatible":
      return [`${name} runs another version of SLAM Dunk`, "Update the app and the hub to the same version."];
    case "searching":
      if (status.vpn) return ["A VPN is on", "Turn it off: it keeps this laptop from reaching the phone."];
      if (status.hotspot) {
        return ["SLAM Dunk doesn't answer", "Open it on the phone, and allow it to find devices on the local network."];
      }
      return [phones.length ? "No phone connected" : "No phone paired", connect];
    case "offline":
      return ["This laptop isn't on a network", connect];
    case "interrupted":
      return ["Lost the connection to the phone", "Trying again…"];
    case "no-network-info":
      return ["Can't see this laptop's network", "Start the hub with scripts/hub.sh, which reports it."];
    case "error":
      return ["Something went wrong", status.message ?? "Trying again…"];
    default:
      return ["Looking for the phone…", ""];
  }
}

// ---------------------------------------------------------------- the panel

function openPanel(): void {
  $("panel").hidden = false;
  $("scrim").hidden = false;
  if (info) renderPanel(info);
  requestAnimationFrame(() => requestAnimationFrame(() => document.body.classList.add("panel-open")));
}

function closePanel(): void {
  document.body.classList.remove("panel-open");
  setTimeout(() => {
    if (document.body.classList.contains("panel-open")) return;
    $("panel").hidden = true;
    $("scrim").hidden = true;
  }, 220);
}

/** Phones whose Unpair was clicked once: the second click unpairs. */
const confirming = new Set<string>();
const fetching = new Set<string>();

function renderPanel(i: PhonesInfo): void {
  const { status, phones } = i;
  const [title, hint] = describe(i);
  const c = chip(i);
  const here = connected(i) ? status.phone?.id : undefined;

  const rows = phones.map((p) => {
    const sure = confirming.has(p.id);
    const unpair = button(
      sure ? "Unpair?" : "Unpair",
      async () => {
        if (!confirming.has(p.id)) {
          confirming.add(p.id);
          renderPanel(i);
          setTimeout(() => {
            confirming.delete(p.id);
            if (info) renderPanel(info);
          }, 3000);
          return;
        }
        confirming.delete(p.id);
        try {
          info = await api.forget(p.id);
          render();
          changed();
        } catch (err) {
          toast(`Couldn't unpair it. ${err instanceof Error ? err.message : ""}`, { error: true });
        }
      },
      { cls: `text-button${sure ? " danger" : ""}` },
    );
    const seen =
      p.id === here
        ? status.state === "busy"
          ? "Recording"
          : "Connected"
        : p.last_seen
          ? `Last seen ${ago(p.last_seen)}`
          : "Not connected yet";
    return el(
      "li",
      { class: "panel-row" },
      el("span", { class: `row-icon${p.id === here ? " on" : ""}` }, icon("phone")),
      el("span", { class: "row-main" }, el("span", { class: "row-title" }, p.name), el("span", { class: "row-detail" }, seen)),
      unpair,
    );
  });

  const older = here ? (status.older ?? []) : [];
  const olderRows = older.map((r) => {
    const busy = fetching.has(r.id);
    const fetch = button(
      busy ? "Fetching…" : "Fetch",
      async () => {
        fetching.add(r.id);
        renderPanel(i);
        try {
          info = await api.fetchOlder(status.phone!.id, r.id);
          changed();
        } catch (err) {
          fetching.delete(r.id);
          toast(`Couldn't fetch it. ${err instanceof Error ? err.message : ""}`, { error: true });
        }
      },
      { cls: "button small" },
    );
    fetch.disabled = busy;
    const detail = [r.created ? ago(r.created) : null, r.size != null ? mb(r.size) : null].filter(Boolean).join(" · ");
    return el(
      "li",
      { class: "panel-row" },
      el("span", { class: "row-icon" }, icon("recordings")),
      el("span", { class: "row-main" }, el("span", { class: "row-title" }, r.name ?? r.id), el("span", { class: "row-detail" }, detail)),
      fetch,
    );
  });

  const parts: (HTMLElement | null)[] = [
    el(
      "header",
      { class: "panel-head" },
      el("h2", {}, "Phones"),
      button("", closePanel, { icon: "close", cls: "icon-button", title: "Close" }),
    ),
    el(
      "div",
      { class: `panel-status tone-${c.tone}` },
      el("span", { class: "dot" }),
      el("div", {}, el("div", { class: "panel-status-title" }, title), hint ? el("div", { class: "panel-status-hint" }, hint) : null),
    ),
    phones.length ? el("ul", { class: "panel-list" }, ...rows) : null,
    button(
      phones.length ? "Pair another phone" : "Pair a phone",
      () => {
        closePanel();
        openPairing();
      },
      { icon: "plus", cls: "button wide" },
    ),
    older.length
      ? el(
          "section",
          { class: "panel-section" },
          el("h3", {}, `On ${status.phone?.name ?? "the phone"}, from before pairing`),
          el("ul", { class: "panel-list" }, ...olderRows),
        )
      : null,
  ];
  $("panel").replaceChildren(...parts.filter((p): p is HTMLElement => p !== null));
}

// ---------------------------------------------------------------- pairing

/** The code on show when the pairing screen opened: the hub shows a new one once it's used. */
let codeAtOpen = "";
let shownCode = "";
let pairedName: string | null = null;

export function openPairing(): void {
  if (!info) return;
  codeAtOpen = info.code;
  pairedName = null;
  $("pairing").hidden = false;
  renderPairing(info);
}

function closePairing(): void {
  $("pairing").hidden = true;
}

function renderPairing(i: PhonesInfo): void {
  const { status } = i;
  // Paired: the code was used. Say so a moment, then close.
  if (pairedName === null && i.code !== codeAtOpen) {
    pairedName = status.phone?.name ?? "the phone";
    setTimeout(closePairing, 1800);
    changed();
  }
  const paired = pairedName !== null;
  if (!paired && i.code !== shownCode) {
    shownCode = i.code;
    // Error correction L: a screen doesn't get scratched, and fewer modules make bigger ones.
    const qr = qrcode(0, "L");
    qr.addData(i.code);
    qr.make();
    // No margin: the box's padding is the quiet zone (style.css).
    $("pairing-qr").innerHTML = qr.createSvgTag({ cellSize: 4, margin: 0, scalable: true });
  }

  // Which steps are done, as far as the hub can tell.
  const answered = !["starting", "no-network-info", "offline", "searching"].includes(status.state);
  const onHotspot = answered || (status.state === "searching" && !!status.hotspot);
  const steps: [IconName, string, boolean][] = [
    // The code is a link: the camera app opens it in SLAM Dunk, or at its download page.
    ["camera", "Scan this code with your Android phone's camera. It opens SLAM Dunk, or the page to get it.", answered || paired],
    ["hotspot", "Turn on the phone's hotspot, and connect this laptop to it.", onHotspot || paired],
    ["phone", "Tap Pair in SLAM Dunk.", paired],
  ];
  const current = steps.findIndex(([, , done]) => !done);
  $("pairing-steps").replaceChildren(
    ...steps.map(([name, text, done], n) =>
      el(
        "li",
        { class: done ? "done" : n === current ? "current" : "" },
        el("span", { class: "step-icon" }, icon(done ? "check" : name)),
        el("span", { class: "step-text" }, text),
      ),
    ),
  );

  let tone: Tone = "idle";
  let text: string;
  if (paired) {
    tone = "ok";
    text = `Paired with ${pairedName}`;
  } else if (status.state === "searching" && status.vpn) {
    tone = "warn";
    text = "A VPN is on. Turn it off: it hides the phone.";
  } else if (status.state === "searching" && status.hotspot) {
    tone = "busy";
    text = "Waiting for SLAM Dunk to answer…";
  } else if (status.state === "searching" || status.state === "offline") {
    tone = "busy";
    text = "Waiting for this laptop to join the phone's hotspot…";
  } else if (answered && status.phone) {
    tone = "busy";
    text = `Found ${status.phone.name}. Waiting for Pair…`;
  } else {
    text = "Looking for the phone…";
  }
  $("pairing-status").className = `pairing-status tone-${tone}`;
  $("pairing-status").replaceChildren(paired ? icon("check") : el("span", { class: "dot" }), el("span", {}, text));
  $("pairing").classList.toggle("is-paired", paired);
}
