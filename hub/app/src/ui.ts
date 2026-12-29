// Small building blocks for the library page: elements, icons, toasts, menus.

import laptopIcon from "../../../design/icons/laptop.svg?raw";
import deleteIcon from "../../../design/icons/delete.svg?raw";
import downloadIcon from "../../../design/icons/download.svg?raw";
import checkIcon from "../../../design/icons/check.svg?raw";
import closeIcon from "../../../design/icons/close.svg?raw";
import cameraIcon from "../../../design/icons/camera.svg?raw";
import alertIcon from "../../../design/icons/alert.svg?raw";
import folderIcon from "../../../design/icons/folder.svg?raw";

type Child = Node | string | null | undefined | false;

/** An element with attributes (strings; `class` included) and children. */
export function el<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  attrs: Record<string, string | boolean | undefined> = {},
  ...children: Child[]
): HTMLElementTagNameMap[K] {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v === undefined || v === false) continue;
    e.setAttribute(k, v === true ? "" : v);
  }
  for (const c of children) if (c) e.append(c);
  return e;
}

/** Icons drawn like the recording app's (design/icons: 24 units, 1.8 stroke, round). */
const stroke = (paths: string) =>
  `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">${paths}</svg>`;

const ICONS = {
  laptop: laptopIcon,
  delete: deleteIcon,
  download: downloadIcon,
  check: checkIcon,
  close: closeIcon,
  camera: cameraIcon,
  alert: alertIcon,
  folder: folderIcon,
  phone: stroke('<rect x="6.5" y="2.5" width="11" height="19" rx="2.5"/><path d="M11 18.5h2"/>'),
  hotspot: stroke(
    '<circle cx="12" cy="12" r="1.6"/><path d="M8.5 15.5a5 5 0 0 1 0-7M15.5 8.5a5 5 0 0 1 0 7M5.6 18.4a9 9 0 0 1 0-12.8M18.4 5.6a9 9 0 0 1 0 12.8"/>',
  ),
  import: stroke('<path d="M12 3.5v11M7.5 10l4.5 4.5 4.5-4.5M4.5 15.5v3a2 2 0 0 0 2 2h11a2 2 0 0 0 2-2v-3"/>'),
  more: stroke('<circle cx="5.5" cy="12" r=".6"/><circle cx="12" cy="12" r=".6"/><circle cx="18.5" cy="12" r=".6"/>'),
  play: `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><path fill="currentColor" d="M8 5.2v13.6a1 1 0 0 0 1.5.86l11-6.8a1 1 0 0 0 0-1.72l-11-6.8A1 1 0 0 0 8 5.2z"/></svg>`,
  plus: stroke('<path d="M12 5v14M5 12h14"/>'),
  // The calibration board: a chessboard's corner.
  board: `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round"><rect x="4" y="4" width="16" height="16" rx="2.5"/><path fill="currentColor" stroke="none" d="M4 6.5A2.5 2.5 0 0 1 6.5 4H12v8H4zM12 12h8v5.5a2.5 2.5 0 0 1-2.5 2.5H12z"/></svg>`,
  ruler: stroke('<rect x="2.5" y="7.5" width="19" height="9" rx="2"/><path d="M6.5 7.5v3.5M10.2 7.5v5M13.8 7.5v3.5M17.5 7.5v5"/>'),
  // Opening a recording: a play button, drawn like the other line icons.
  open: stroke('<path d="M8 5.5v13l10.5-6.5z"/>'),
  eye: stroke('<path d="M2.5 12s3.5-6.5 9.5-6.5 9.5 6.5 9.5 6.5-3.5 6.5-9.5 6.5S2.5 12 2.5 12z"/><circle cx="12" cy="12" r="2.8"/>'),
  eyeOff: stroke(
    '<path d="M10.6 5.6A9.7 9.7 0 0 1 12 5.5c6 0 9.5 6.5 9.5 6.5a16 16 0 0 1-2.4 3.2M6.6 6.6C3.9 8.3 2.5 12 2.5 12s3.5 6.5 9.5 6.5a9.6 9.6 0 0 0 5.4-1.6"/><path d="M9.9 9.9a2.8 2.8 0 0 0 4.2 4.2"/><path d="M3.5 3.5l17 17"/>',
  ),
  chevron: stroke('<path d="M7 10l5 5 5-5"/>'),
  again: stroke('<path d="M20 12a8 8 0 1 1-2.3-5.7L20 8.5"/><path d="M20 4v4.5h-4.5"/>'),
  log: stroke('<path d="M14 3.5H7a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8.5z"/><path d="M14 3.5v5h5M8.5 13h7M8.5 16.5h5"/>'),
  stop: stroke('<rect x="6.5" y="6.5" width="11" height="11" rx="2"/>'),
  rotate: stroke('<path d="M20.5 12a8.5 8.5 0 1 1-2.5-6l2.5 2.5"/><path d="M20.5 3.5v5h-5"/>'),
  // A tracked feature and where it was in the frames before.
  tracks: `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="currentColor"><circle cx="18" cy="6" r="2.6"/><circle cx="13.6" cy="9.6" r="1.7" opacity=".8"/><circle cx="10.4" cy="13.6" r="1.35" opacity=".6"/><circle cx="7.8" cy="17.4" r="1.05" opacity=".45"/><circle cx="5.2" cy="20.4" r=".8" opacity=".3"/></svg>`,
  // A file with a zipper down its middle.
  zip: stroke(
    '<path d="M14 3.5H7a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8.5z"/><path d="M14 3.5v5h5"/><path d="M11 3.5h1M10 6.5h1M11 9.5h1M10 12.5h1"/><rect x="9.6" y="15" width="2.8" height="3" rx=".8"/>',
  ),
  recordings: stroke('<rect x="3" y="5.5" width="18" height="13" rx="2.5"/><circle cx="12" cy="12" r="3.2"/>'),
} as const;

export type IconName = keyof typeof ICONS;

export function icon(name: IconName, cls = "icon"): HTMLElement {
  const span = el("span", { class: cls, "aria-hidden": "true" });
  span.innerHTML = ICONS[name];
  return span;
}

/** A button with an icon and/or a label. */
export function button(
  label: string,
  onclick: (e: MouseEvent) => void,
  opts: { icon?: IconName; cls?: string; title?: string } = {},
): HTMLButtonElement {
  const b = el(
    "button",
    { type: "button", class: opts.cls ?? "button", title: opts.title, "aria-label": label || opts.title },
    opts.icon ? icon(opts.icon) : null,
    label ? el("span", {}, label) : null,
  );
  b.onclick = (e) => {
    e.stopPropagation();
    onclick(e);
  };
  return b;
}

// ---------------------------------------------------------------- toasts

/**
 * A short message at the bottom. With an action (Undo), it waits for it a few seconds; `onGone`
 * runs once it's gone without the action.
 */
export function toast(
  message: string,
  opts: { error?: boolean; action?: { label: string; run: () => void }; onGone?: () => void; ms?: number } = {},
): void {
  const box = document.getElementById("toasts");
  if (!box) return;
  const t = el("div", { class: `toast${opts.error ? " toast-error" : ""}`, role: "status" }, el("span", {}, message));
  let acted = false;
  const gone = () => {
    t.classList.add("leaving");
    setTimeout(() => t.remove(), 200);
    if (!acted) opts.onGone?.();
  };
  if (opts.action) {
    const { label, run } = opts.action;
    t.append(
      button(label, () => {
        acted = true;
        run();
        clearTimeout(timer);
        gone();
      }, { cls: "toast-action" }),
    );
  }
  box.append(t);
  const timer = setTimeout(gone, opts.ms ?? (opts.action ? 5000 : 6000));
}

// ---------------------------------------------------------------- menus

export interface MenuItem {
  label: string;
  run: () => void;
  danger?: boolean;
  icon?: IconName;
  /** Shown in smaller text after the label. */
  detail?: string;
}

let openMenu: HTMLElement | null = null;

export function closeMenu(): void {
  openMenu?.remove();
  openMenu = null;
}

/** A small menu under (or above) the anchor; closes on the next click anywhere or Escape. */
export function showMenu(anchor: HTMLElement, items: (MenuItem | "divider")[]): void {
  closeMenu();
  const menu = el("div", { class: "menu", role: "menu" });
  for (const it of items) {
    if (it === "divider") {
      menu.append(el("div", { class: "menu-divider" }));
      continue;
    }
    const b = el(
      "button",
      { type: "button", role: "menuitem", class: `menu-item${it.danger ? " danger" : ""}` },
      it.icon ? icon(it.icon, "icon menu-icon") : null,
      el("span", { class: "menu-label" }, it.label),
      it.detail ? el("span", { class: "menu-detail" }, it.detail) : null,
    );
    b.onclick = (e) => {
      e.stopPropagation();
      closeMenu();
      it.run();
    };
    menu.append(b);
  }
  document.body.append(menu);
  const r = anchor.getBoundingClientRect();
  const m = menu.getBoundingClientRect();
  const left = Math.min(Math.max(8, r.right - m.width), window.innerWidth - m.width - 8);
  const below = r.bottom + 6 + m.height < window.innerHeight;
  menu.style.left = `${left}px`;
  menu.style.top = `${below ? r.bottom + 6 : r.top - 6 - m.height}px`;
  openMenu = menu;
  (menu.querySelector("button") as HTMLButtonElement | null)?.focus({ preventScroll: true });
}

document.addEventListener("click", (e) => {
  if (openMenu && !openMenu.contains(e.target as Node)) closeMenu();
});
document.addEventListener("keydown", (e) => {
  if (e.key === "Escape") closeMenu();
});
window.addEventListener("resize", closeMenu);
window.addEventListener("scroll", closeMenu, true);

// ---------------------------------------------------------------- formatting

export function mb(bytes: number): string {
  return bytes >= 1e9 ? `${(bytes / 1e9).toFixed(2)} GB` : `${Math.max(1, Math.round(bytes / 1e6))} MB`;
}

/** 0:42, 12:05, 1:02:03. */
export function duration(s: number): string {
  const t = Math.round(s);
  const h = Math.floor(t / 3600);
  const m = Math.floor((t % 3600) / 60);
  const sec = String(t % 60).padStart(2, "0");
  return h ? `${h}:${String(m).padStart(2, "0")}:${sec}` : `${m}:${sec}`;
}

const pad = (n: number) => String(n).padStart(2, "0");

export function clock(d: Date): string {
  return `${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/** "Today", "Yesterday", "Friday 11 December", "11 December 2025". */
export function dayLabel(d: Date, now = new Date()): string {
  const day = (x: Date) => new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime();
  const diff = Math.round((day(now) - day(d)) / 86_400_000);
  if (diff === 0) return "Today";
  if (diff === 1) return "Yesterday";
  if (diff > 1 && diff < 7) return d.toLocaleDateString(undefined, { weekday: "long", day: "numeric", month: "long" });
  return d.toLocaleDateString(undefined, {
    day: "numeric",
    month: "long",
    year: d.getFullYear() === now.getFullYear() ? undefined : "numeric",
  });
}

/** "just now", "5 min ago", "2 h ago", or the date. */
export function ago(t: number): string {
  const s = Date.now() / 1000 - t;
  if (s < 90) return "just now";
  if (s < 3600) return `${Math.round(s / 60)} min ago`;
  if (s < 86400) return `${Math.round(s / 3600)} h ago`;
  return new Date(t * 1000).toLocaleDateString(undefined, { day: "numeric", month: "short" });
}
