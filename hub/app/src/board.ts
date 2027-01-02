// The board the recording app calibrates the camera with, over the whole screen: the app looks at
// it from there (docs/calibration.md). The hub only shows it; the calibration runs on the phone.
//
// It must be the board the app looks for: Board.kt and charucoBoard() in android/calibration.

import { el, icon, type IconName } from "./ui";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

/** Squares across and down. The top left one is black, and every white one holds a marker. */
const SQUARES_X = 5;
const SQUARES_Y = 7;
/** Everything lies on a grid of 8 cells a square: a marker is 6 cells wide, in its square's middle. */
const CELLS = 8;
/** The white margin around the squares, in squares. */
const MARGIN = 0.5;

/**
 * The markers, row by row over the white squares: ids 0 to 16 of OpenCV's DICT_4X4_50. Each is
 * 4 x 4 cells in a black frame one cell wide, here as bits from the top left, 1 for white.
 */
const MARKERS = [
  0xb532, 0x0f9a, 0x332d, 0x9946, 0x549e, 0x79cd, 0x9e2e, 0xc4f2, 0xfeda, 0xcf56, 0xf991, 0x11a7, 0x0eb7, 0x2a0f, 0x24b1, 0x263e, 0x4665,
];

const MEASURE = "To include the IMU, measure the side of a large black square with a ruler and enter it.";
/** Instead, when the phone has the size from the hub. */
const measured = (mm: number) =>
  `The squares are ${mm.toFixed(1)} mm wide, based on your screen's size. The phone already has this.`;
/** Going full screen makes the squares larger than they were measured. */
const MEASURE_WINDOW = `${MEASURE} Full screen changes it, so measure after.`;

const STEPS: [IconName, string][] = [
  ["phone", "In SLAM Dunk, open Settings → Calibration and tap Calibrate."],
  ["ruler", MEASURE],
  ["camera", "Point the phone at the board from about 30 cm, and follow its hints."],
];

/** The black cells of each square, as [x, y] from the square's top left. */
const SQUARES: { sx: number; sy: number; black: [number, number][] }[] = [];
for (let sy = 0, marker = 0; sy < SQUARES_Y; sy++) {
  for (let sx = 0; sx < SQUARES_X; sx++) {
    const bits = (sx + sy) % 2 ? MARKERS[marker++] : null;
    const black: [number, number][] = [];
    for (let y = 0; y < CELLS; y++) {
      for (let x = 0; x < CELLS; x++) if (bits === null || isMarkerBlack(bits, x, y)) black.push([x, y]);
    }
    SQUARES.push({ sx, sy, black });
  }
}

function isMarkerBlack(bits: number, x: number, y: number): boolean {
  if (x < 1 || x > 6 || y < 1 || y > 6) return false; // the white around the marker
  if (x === 1 || x === 6 || y === 1 || y === 6) return true; // its frame
  return !((bits >> (15 - ((y - 2) * 4 + (x - 2)))) & 1);
}

/** A square's side as last drawn, in the screen's pixels. */
let squareSide = 0;

/**
 * How large a square is beside the whole screen, both in the screen's pixels; undefined while the
 * board isn't on show. How large that is in mm, the hub works out.
 */
export function boardSize(): { square: number; screen: [number, number]; zoomed: boolean } | undefined {
  if (!open || !$("board").classList.contains("shown") || document.hidden) return undefined;
  const ratio = window.devicePixelRatio || 1;
  // Full screen, the page is as wide as the screen (not always as high: a browser's bar may stay).
  const full = !!document.fullscreenElement;
  const width = (full ? innerWidth : screen.width) * ratio;
  // Chromium counts the page's zoom in devicePixelRatio but not in the screen's size; Firefox in
  // both, so there it cancels out. Without a zoom, Chromium's window is as wide as its page; with
  // one it isn't, nor with a sidebar: the hub finds out which.
  const firefox = CSS.supports("-moz-appearance", "none");
  const zoomed = !full && !firefox && Math.abs(outerWidth / innerWidth - 1) >= 0.01;
  return { square: squareSide, screen: [width, (width * screen.height) / screen.width], zoomed };
}

/** How long a square takes to appear, and how much later the last one starts than the first, in ms. */
const APPEAR_MS = 320;
const SPREAD_MS = 420;

/**
 * Draws the board as large as the space allows, lying down where that makes it larger (the app
 * finds it either way). A cell is a whole number of the screen's pixels, so every edge is sharp
 * and all squares are equally large. `ms` is the time since it started to appear: the squares
 * grow into place one after another, from the top left.
 */
function draw(ms = Infinity): void {
  const space = $("board-space");
  const canvas = $<HTMLCanvasElement>("board-canvas");
  const ratio = window.devicePixelRatio || 1;
  const width = space.clientWidth * ratio;
  const height = space.clientHeight * ratio;
  const across = (SQUARES_X + 2 * MARGIN) * CELLS;
  const down = (SQUARES_Y + 2 * MARGIN) * CELLS;
  const upright = Math.min(width / across, height / down);
  const lying = Math.min(width / down, height / across);
  const turned = lying > upright;
  const cell = Math.max(1, Math.floor(Math.max(upright, lying)));

  // Setting the size clears the canvas.
  canvas.width = (turned ? down : across) * cell;
  canvas.height = (turned ? across : down) * cell;
  canvas.style.width = `${canvas.width / ratio}px`;
  canvas.style.height = `${canvas.height / ratio}px`;
  // In the middle, but on whole pixels too: between them, the edges would blur.
  canvas.style.left = `${Math.floor((width - canvas.width) / 2) / ratio}px`;
  canvas.style.top = `${Math.floor((height - canvas.height) / 2) / ratio}px`;
  const c = canvas.getContext("2d")!;
  c.fillStyle = "#000";
  const side = (squareSide = CELLS * cell);
  for (const { sx, sy, black } of SQUARES) {
    // A quarter turn clockwise; mirrored, the app wouldn't find it.
    const [px, py] = turned ? [SQUARES_Y - 1 - sy, sx] : [sx, sy];
    const start = ((px + py) / (SQUARES_X + SQUARES_Y - 2)) * SPREAD_MS;
    const t = Math.min(1, Math.max(0, (ms - start) / APPEAR_MS));
    if (t === 0) continue;
    const left = (px + MARGIN) * side;
    const top = (py + MARGIN) * side;
    c.save();
    if (t < 1) {
      const eased = 1 - (1 - t) ** 3;
      const scale = 0.7 + 0.3 * eased;
      c.globalAlpha = eased;
      c.translate(left + side / 2, top + side / 2);
      c.scale(scale, scale);
      c.translate(-side / 2, -side / 2);
    } else {
      c.translate(left, top);
    }
    c.beginPath();
    for (const [x, y] of black) {
      const [cx, cy] = turned ? [CELLS - 1 - y, x] : [x, y];
      c.rect(cx * cell, cy * cell, cell, cell);
    }
    c.fill();
    c.restore();
  }
}

let frame = 0;

/** The squares appear one after another, then the board stays as it is. */
function appear(): void {
  const start = performance.now();
  const step = () => {
    const ms = performance.now() - start;
    draw(ms);
    frame = ms < SPREAD_MS + APPEAR_MS ? requestAnimationFrame(step) : 0;
  };
  step();
}

/** Keeps the screen on: a calibration takes minutes without a touch of the laptop. */
let awake: WakeLockSentinel | null = null;

async function keepAwake(): Promise<void> {
  try {
    const lock = await navigator.wakeLock.request("screen");
    if (!open) await lock.release();
    else awake = lock;
  } catch {
    // Not in this browser, or not now: the board shows all the same.
  }
}

/** How long the page takes to turn white, and back (style.css), in ms. */
const FADE_MS = 200;
/** Whether it is open: while it fades out it still shows, but no longer counts. */
let open = false;
/** Whether the phone opened it: then the phone closes it too. */
let byPhone = false;
/** What had the focus before, to give it back. */
let focused: Element | null = null;

/** Whether the board has the whole screen: on its own, or with the browser (F11). */
const isFull = () => !!document.fullscreenElement || matchMedia("(display-mode: fullscreen)").matches;

/** Offers full screen where the board doesn't have it. */
function renderFull(): void {
  $("board-full").hidden = isFull();
  renderSteps();
}

/** Whether the phone is being calibrated, as last heard. */
let calibrating = false;
/** The squares' true size in mm, if the phone has it. */
let known: number | null = null;

/** The phone took the squares' size from the hub, or didn't: then it has to be measured. */
export function boardKnown(now: number | null): void {
  if (now === known) return;
  known = now;
  if (open) renderSteps();
}

/** The steps, with those ticked off that are done: the phone is calibrating, or has the size. */
function renderSteps(): void {
  const list = $("board-steps");
  if (!list.children.length) {
    list.append(...STEPS.map(() => el("li", {}, el("span", { class: "step-icon" }), el("span"))));
  }
  STEPS.forEach(([name, text], i) => {
    const done = name === "phone" ? calibrating : name === "ruler" && known !== null;
    const [item, shown] = [list.children[i], done ? "check" : name];
    if (item.getAttribute("data-icon") !== shown) {
      item.setAttribute("data-icon", shown);
      item.children[0].replaceChildren(icon(shown));
    }
    item.classList.toggle("done", done);
    // Nobody measured the size: say where it comes from instead.
    const result = name === "ruler" && known !== null;
    const now = result ? measured(known!) : name === "ruler" && !isFull() ? MEASURE_WINDOW : text;
    item.children[1].textContent = now;
    if (done) item.setAttribute("aria-label", `Done: ${now}`);
    else item.removeAttribute("aria-label");
  });
}

async function openBoard(): Promise<void> {
  if (open) return;
  open = true;
  focused = document.activeElement;
  renderSteps();
  const board = $("board");
  const still = matchMedia("(prefers-reduced-motion: reduce)").matches;
  board.classList.remove("shown", "leaving");
  board.hidden = false;
  // Nothing yet: the board would jump to its new size as the page goes full screen.
  draw(0);
  $("board-close").focus();
  keepAwake();
  // Where the browser refuses, the board fills the window and offers full screen: browsers allow
  // it only after a click, so not when the phone opens the board.
  await Promise.all([board.requestFullscreen?.().catch(() => undefined), settled()]);
  if (!open) {
    // Closed before the page went full screen: leave that too.
    if (document.fullscreenElement) document.exitFullscreen().catch(() => undefined);
    return;
  }
  renderFull();
  if (!isFull()) $("board-full").focus();
  board.classList.add("shown");
  if (still) draw();
  else appear();
}

/** Resolves once the page is white and has kept its size for a moment. */
function settled(): Promise<void> {
  return new Promise((done) => {
    let timer = setTimeout(finish, FADE_MS);
    const again = () => {
      clearTimeout(timer);
      timer = setTimeout(finish, 120);
    };
    window.addEventListener("resize", again);
    function finish() {
      window.removeEventListener("resize", again);
      done();
    }
  });
}

function closeBoard(): void {
  if (!open) return;
  open = false;
  cancelAnimationFrame(frame);
  frame = 0;
  awake?.release().catch(() => undefined);
  awake = null;
  const board = $("board");
  board.classList.add("leaving");
  setTimeout(() => {
    // Opened again meanwhile.
    if (open) return;
    board.hidden = true;
    if (document.fullscreenElement) document.exitFullscreen().catch(() => undefined);
    if (focused instanceof HTMLElement) focused.focus({ preventScroll: true });
  }, FADE_MS);
}

/** When the phone was last heard from, and how long it may be gone before its calibration counts as over, in ms. */
let heardAt = 0;
const GONE_MS = 60_000;

/**
 * The connected phone is being calibrated, or not any more: the board opens and closes with it.
 * Closed here meanwhile, it stays closed until the next calibration; opened here, it stays open.
 * `undefined` if no phone is connected: a connection lost for a moment changes nothing, but a
 * phone that stays away (its app was closed, say) mustn't keep the board and the screen on.
 */
export function phoneCalibrates(now: boolean | undefined): void {
  if (now !== undefined) heardAt = Date.now();
  else if (calibrating && Date.now() - heardAt > GONE_MS) now = false;
  if (now === undefined || now === calibrating) return;
  calibrating = now;
  if (now && !open) {
    byPhone = true;
    openBoard();
  } else if (!now && open && byPhone) {
    closeBoard();
  }
  if (open) renderSteps();
}

export function startBoard(): void {
  $("board-open").onclick = () => {
    byPhone = false;
    openBoard();
  };
  $("board-close").onclick = closeBoard;
  $("board-full").onclick = async () => {
    await $("board").requestFullscreen?.().catch(() => undefined);
    if (open && isFull()) $("board-close").focus();
  };
  // While it appears, each step draws it at the size it has then.
  new ResizeObserver(() => {
    if (!open || !$("board").classList.contains("shown")) return;
    renderFull();
    if (!frame) draw();
  }).observe($("board-space"));
  // Escape leaves full screen without a key event, and with it the board.
  document.addEventListener("fullscreenchange", () => {
    if (document.fullscreenElement) renderFull();
    else closeBoard();
  });
  document.addEventListener("keydown", (e) => {
    if (e.key === "Escape") closeBoard();
  });
  // The browser lets the screen sleep again once the tab was hidden.
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "visible" && open) keepAwake();
  });
}
