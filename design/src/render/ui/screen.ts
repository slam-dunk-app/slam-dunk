/**
 * The app's screen in the DOM: the drops' contents, the camera message, the pages and the card.
 * The glass itself is drawn on the canvas underneath (gl/glass.ts).
 *
 * `render` runs when the state changes and rebuilds what depends on it. `frame` runs every frame
 * and sets everything that moves, from the stage and the clock.
 */

import { feedMessage, overall, TEXT, unsupportedMessage } from "../../core/content.ts";
import { Animated } from "../../core/easing.ts";
import { closePosition, restingLayout, type Box, type Viewport } from "../../core/layout.ts";
import { iconOpacity, shutterLook, type Backdrop, type Stage } from "../../core/stage.ts";
import type { Rect } from "../gl/glass.ts";
import {
  pageDrop,
  pageOpen,
  parentPage,
  shutterEnabled,
  toggleOn,
  type AppState,
  type DropId,
  type PageId,
} from "../../core/state.ts";
import {
  calibrationCount,
  calibrationHint,
  formatTimer,
  recordingCalibration,
} from "../../core/content.ts";
import type { Transition } from "../../tokens/dtcg.ts";
import { T } from "../../tokens/index.ts";
import { h, icon } from "./dom.ts";
import { badge, pageContent, PAGE_TITLE_ID, type PageContext } from "./pages.ts";
import type { RecordingsView } from "./recordings.ts";
import { layoutTokens } from "./tokens.ts";

/** A drop takes taps once its icon is at least this visible. */
const TAPPABLE = 0.5;

/**
 * The icons are an odd number of px wide, so centred on a whole-px position their edges fall on
 * half pixels and blur. Shifting each fixed-size drop box by half a px puts them on whole pixels.
 */
const ICON_ALIGN = (T.size.icon.drop % 2) / 2;

const RESTING_SIZE: Record<Exclude<DropId, "shutter">, number> = {
  status: T.size.drop.status,
  recordings: T.size.drop.side,
  settings: T.size.drop.side,
};

const DROP_ICON = { recordings: "recordings", settings: "settings" } as const;

/** The corners the mock's made-up board shows in each view. */
const CORNERS = 24;

interface SwitchMotion {
  readonly knob: Animated;
  readonly color: Animated;
}

/**
 * A segmented control (the camera list, the frame rates): where its thumb is (an option index)
 * and how enabled it looks.
 */
interface SegmentedMotion {
  readonly thumb: Animated;
  readonly enabled: Animated;
}

export class Screen {
  readonly element: HTMLElement;
  readonly canvas: HTMLCanvasElement;
  readonly #drops: Record<DropId, HTMLButtonElement>;
  readonly #disc: HTMLElement;
  readonly #timer: HTMLElement;
  readonly #hint: HTMLElement;
  readonly #hintText: HTMLElement;
  /** Above the record pill while recording: which calibration the recording carries. */
  readonly #recordingCalibration: HTMLElement;
  readonly #coverage: HTMLElement;
  readonly #timerDot: HTMLElement;
  readonly #timerText: HTMLElement;
  readonly #message: HTMLElement;
  readonly #page: HTMLElement;
  readonly #pageScroll: HTMLElement;
  readonly #card: HTMLElement;
  readonly #cardBadge: HTMLElement;
  readonly #cardText: HTMLElement;
  readonly #cardDismiss: HTMLElement;
  readonly #cardAction: HTMLButtonElement;
  readonly #unsupported: HTMLElement;
  readonly #undo: HTMLElement;
  #recordings: RecordingsView | null = null;

  readonly #pageOpacity = new Animated(0);
  readonly #messageOpacity = new Animated(1);
  readonly #cardOpacity = new Animated(0);
  readonly #cardMove = new Animated(0);
  readonly #undoOpacity = new Animated(0);
  readonly #undoMove = new Animated(0);
  readonly #switches = new Map<string, SwitchMotion>();
  readonly #segmented = new Map<string, SegmentedMotion>();

  #shownPage: PageId | null = null;
  #shownCard: number | null = null;
  #pageKey = "";
  #lastTimer = "00:00";
  #viewport: Viewport | null = null;

  readonly context: PageContext;

  constructor(context: PageContext) {
    this.context = context;
    this.canvas = h("canvas", { class: "feed", "aria-hidden": "true" });
    this.#message = h(
      "div",
      { class: "feed-message", hidden: true },
      icon("camera-off", T.size.icon.feedMessage, T.size.icon.feedMessageStroke),
      h("h3", {}),
      h("p", {}),
      h("button", { type: "button", "data-action": "fix:camera" }),
    );
    this.#pageScroll = h("div", { class: "page-scroll" });
    this.#undo = h(
      "div",
      { class: "card undo-card", role: "status", "aria-live": "polite" },
      h("span", { class: "card-text" }, TEXT.recordingDeleted),
      h("button", { type: "button", class: "action", "data-action": "undo" }, TEXT.undo),
    );
    this.#undo.inert = true;
    this.#page = h(
      "section",
      {
        class: "page",
        role: "dialog",
        "aria-modal": "true",
        "aria-labelledby": PAGE_TITLE_ID,
        hidden: true,
      },
      this.#pageScroll,
      this.#undo,
    );

    const drop = (id: DropId, label: string) =>
      h("button", {
        type: "button",
        class: `drop drop-${id}`,
        "data-action": `drop:${id}`,
        "aria-label": label,
      });
    this.#drops = {
      status: drop("status", TEXT.status.ok),
      recordings: drop("recordings", TEXT.pageTitle.recordings),
      settings: drop("settings", TEXT.pageTitle.settings),
      shutter: drop("shutter", TEXT.startRecording),
    };
    for (const id of ["status", "recordings", "settings"] as const) {
      const size = RESTING_SIZE[id];
      this.#drops[id].style.width = this.#drops[id].style.height = `${size}px`;
    }
    this.#disc = h("span", { class: "shutter-disc" });
    this.#timerDot = h("i", {});
    this.#timerText = h("span", {}, this.#lastTimer);
    this.#timer = h(
      "span",
      { class: "timer", "aria-hidden": "true" },
      this.#timerDot,
      this.#timerText,
    );
    this.#drops.shutter.append(this.#disc, this.#timer);
    this.#hintText = h("b", {});
    this.#coverage = h("div", { class: "coverage", "aria-hidden": "true", hidden: true });
    this.#recordingCalibration = h("div", { class: "recording-calibration", hidden: true });
    this.#hint = h(
      "div",
      { class: "calibration-hint", role: "status", "aria-live": "polite", hidden: true },
      this.#hintText,
    );

    this.#cardBadge = h("span", {});
    this.#cardText = h("span", { class: "card-text" });
    this.#cardDismiss = h(
      "button",
      {
        type: "button",
        class: "card-dismiss",
        "data-action": "dismiss",
        "aria-label": TEXT.dismiss,
      },
      icon("close", T.size.icon.dismiss, T.size.icon.dismissStroke),
    );
    // In place of the cross on a card that offers something: Got it, Download.
    this.#cardAction = h("button", { type: "button", class: "action", hidden: true });
    this.#card = h(
      "div",
      { class: "card", role: "status", "aria-live": "polite" },
      this.#cardBadge,
      this.#cardText,
      this.#cardDismiss,
      this.#cardAction,
    );
    this.#unsupported = h(
      "div",
      { class: "unsupported", hidden: true },
      h(
        "div",
        { class: "feed-message" },
        icon("globe", T.size.icon.feedMessage, T.size.icon.feedMessageStroke),
        h("h3", {}),
        h("p", {}),
        h("button", { type: "button", "data-action": "copyLink" }),
      ),
    );

    this.element = h(
      "div",
      { class: "screen" },
      this.canvas,
      this.#message,
      this.#coverage,
      this.#hint,
      this.#recordingCalibration,
      this.#page,
      this.#drops.status,
      this.#drops.recordings,
      this.#drops.settings,
      this.#drops.shutter,
      this.#card,
      this.#unsupported,
    );
  }

  /** Places what depends on the screen size and safe area. */
  resize(v: Viewport): void {
    this.#viewport = v;
    const t = layoutTokens();
    const status = restingLayout(v, t).status;
    const close = closePosition(v, t);
    this.#card.style.top = `${status.y + status.h / 2 + T.space.card.belowStatus}px`;
    this.#card.style.left = `${v.safe.left + T.space.card.side}px`;
    this.#card.style.right = `${v.safe.right + T.space.card.side}px`;
    this.#undo.style.bottom = `${v.safe.bottom + T.space.edge.bottom}px`;
    this.#recordingCalibration.style.bottom = `${v.safe.bottom + 2 * T.space.edge.bottom + T.size.recordingPill.height}px`;
    this.#undo.style.left = `${v.safe.left + T.space.card.side}px`;
    this.#undo.style.right = `${v.safe.right + T.space.card.side}px`;
    const s = this.#pageScroll.style;
    s.paddingTop = `${close.y + close.h / 2 + T.space.page.belowClose}px`;
    s.paddingBottom = `${v.safe.bottom + T.space.page.bottom}px`;
    s.paddingLeft = `${v.safe.left + T.space.page.side}px`;
    s.paddingRight = `${v.safe.right + T.space.page.side}px`;
    const inner = this.#unsupported.firstElementChild as HTMLElement | null;
    if (inner) {
      inner.style.padding = `${v.safe.top + T.space.feedMessage.padding}px ${T.space.feedMessage.padding}px`;
    }
    this.#message.style.padding = `${v.safe.top + T.space.feedMessage.padding}px ${T.space.feedMessage.padding}px`;
    this.#hint.style.top = `${v.safe.top + T.space.edge.top}px`;
  }

  /**
   * Brings the DOM in line with a new state. With reduced motion, things that would slide jump
   * instead; fades stay.
   */
  render(s: AppState, previous: AppState | null, now: number, reducedMotion: boolean): void {
    this.#reducedMotion = reducedMotion;
    this.#renderDrops(s);
    this.#renderMessage(s, now);
    this.#renderCalibrating(s);
    this.#recordingCalibration.hidden = !s.recording;
    if (s.recording) this.#recordingCalibration.textContent = recordingCalibration(s);
    this.#renderPage(s, previous, now);
    this.#renderCard(s, now);
    this.#renderUnsupported(s);
  }

  /** A browser the app doesn't run in: its message takes the whole screen. */
  #renderUnsupported(s: AppState): void {
    const m = unsupportedMessage(s);
    this.#unsupported.hidden = !m;
    for (const el of this.element.children) {
      if (el !== this.#unsupported)
        (el as HTMLElement).inert = Boolean(m) || (el as HTMLElement).inert;
    }
    if (!m) return;
    const [, title, body, button] = this.#unsupported.firstElementChild?.children ?? [];
    if (title) title.textContent = m.title;
    if (body) body.textContent = m.body;
    if (button instanceof HTMLElement) {
      button.hidden = !m.action;
      button.textContent = m.action ?? "";
    }
  }

  #reducedMotion = false;

  /** A transition that moves something, or none with reduced motion. */
  #move(t: Transition): Transition | null {
    return this.#reducedMotion ? null : t;
  }

  #renderDrops(s: AppState): void {
    const origin = s.page && pageOpen(s) ? pageDrop(s.page.id) : null;
    // On a submenu the drop leads back to the page it belongs to.
    const submenu = s.page !== null && parentPage(s.page.id) !== null;
    const level = overall(s);

    const status = this.#drops.status;
    status.replaceChildren(
      origin === "status"
        ? icon("close", T.size.icon.drop, T.size.icon.dropStroke)
        : h(
            "span",
            { class: "status-icon" },
            icon("status", T.size.icon.drop, T.size.icon.dropStroke),
            level !== "ok" && h("i", { class: `status-dot status-dot-${level}` }),
          ),
    );
    status.setAttribute("aria-label", origin === "status" ? TEXT.close : TEXT.status[level]);

    for (const id of ["recordings", "settings"] as const) {
      const el = this.#drops[id];
      el.replaceChildren(
        icon(
          origin === id ? (submenu ? "back" : "close") : DROP_ICON[id],
          T.size.icon.drop,
          T.size.icon.dropStroke,
        ),
      );
      el.setAttribute(
        "aria-label",
        origin === id ? (submenu ? TEXT.back : TEXT.close) : TEXT.pageTitle[id],
      );
    }

    for (const id of ["status", "recordings", "settings", "shutter"] as const) {
      const el = this.#drops[id];
      el.classList.toggle("drop-top", origin === id);
      // While a page is open only its close button stays reachable.
      el.inert =
        Boolean((s.recording ?? s.calibrating) && id !== "shutter") ||
        (origin !== null && origin !== id);
    }
    this.#drops.shutter.disabled = !shutterEnabled(s);
    this.#drops.shutter.setAttribute(
      "aria-label",
      s.calibrating
        ? TEXT.finishCalibration
        : s.recording
          ? TEXT.stopRecording
          : TEXT.startRecording,
    );
  }

  /**
   * While calibrating: what to do next, and a dot on every corner of the board in the views
   * taken, over the feed. The mock has no camera to see a board with, so each view puts the
   * board's corners somewhere made up.
   */
  #renderCalibrating(s: AppState): void {
    const c = s.calibrating;
    this.#hint.hidden = !c;
    this.#coverage.hidden = !c;
    if (!c) {
      this.#coverage.replaceChildren();
      return;
    }
    this.#hintText.textContent = calibrationHint(c);
    const views: HTMLElement[] = [];
    // The views taken matter only while views are taken.
    if (c.movingSince === null && !c.computing) {
      for (let view = 0; view < c.views; view++) views.push(...corners(view, "taken"));
    }
    // The board in the current frame: where the next view will be.
    if (c.sight !== "none" && !c.computing) views.push(...corners(c.views, "seen"));
    this.#coverage.replaceChildren(...views);
  }

  #renderMessage(s: AppState, now: number): void {
    const m = feedMessage(s);
    this.#message.hidden = !m;
    if (m) {
      const [, title, body, button] = this.#message.children;
      if (title) title.textContent = m.title;
      if (body) body.textContent = m.body;
      if (button instanceof HTMLElement) {
        button.hidden = m.action === null;
        button.textContent = m.action ?? "";
      }
    }
    this.#messageOpacity.set(s.page ? 0 : 1, now, T.motion.feedMessageFade);
    this.#message.inert = Boolean(s.page);
  }

  #renderPage(s: AppState, previous: AppState | null, now: number): void {
    const page = s.page;
    if (!page) {
      if (this.#shownPage) {
        this.#page.hidden = true;
        this.#pageScroll.replaceChildren();
        this.#recordings = null;
        this.#undoOpacity.jump(0);
        this.#undoMove.jump(0);
        this.#shownPage = null;
        this.#pageKey = "";
      }
      return;
    }

    // A fix can lead from one open page straight to another: that opens it too. So do a page and
    // its submenu, to each other, and a calibration's result and a new try.
    const opening =
      page.phase === "open" &&
      (previous?.page?.phase !== "open" ||
        previous.page.id !== page.id ||
        previous.page.since !== page.since);
    if (page.phase === "closing") {
      // Content goes at once; the backdrop and the drops take their time.
      this.#pageOpacity.jump(0);
      this.#page.inert = true;
      this.#renderUndo(s, now);
      if (previous?.page?.phase === "open") {
        this.#drops[pageDrop(page.id)].focus({ preventScroll: true });
      }
      return;
    }

    // The recordings page keeps its rows and moves them itself.
    const key =
      page.id === "recordings"
        ? JSON.stringify([page.id, page.since])
        : JSON.stringify([
            page.id,
            page.selected,
            page.camera,
            page.confirming,
            page.since,
            s.permissions,
            // The square's field shows what was typed: rebuilt under a tap, the button would miss it.
            { ...s.settings, boardSquareMm: null },
            s.measurements,
            s.calibrations,
            s.calibrationResult,
          ]);
    if (key !== this.#pageKey || this.#shownPage !== page.id) {
      const scroll = opening ? 0 : this.#pageScroll.scrollTop;
      // What was typed stays while the same page changes around it.
      const typed = opening
        ? []
        : [...this.#pageScroll.querySelectorAll<HTMLInputElement>("input[data-key]")].map(
            (i) => [i.dataset.key, i.value] as const,
          );
      const focused = (document.activeElement as HTMLElement | null)?.dataset.key;
      const content = pageContent(s, page.id, this.context);
      this.#recordings = content.recordings;
      this.#pageScroll.replaceChildren(content.element);
      this.#pageScroll.scrollTop = scroll;
      for (const [key, value] of typed) {
        const input = this.#pageScroll.querySelector<HTMLInputElement>(`input[data-key="${key}"]`);
        if (input) input.value = value;
      }
      if (focused) this.#pageScroll.querySelector<HTMLElement>(`[data-key="${focused}"]`)?.focus();
      this.#pageKey = key;
    }
    this.#page.hidden = false;
    this.#page.inert = false;
    // Back from calibrating a camera that isn't in use: to it, further down.
    if (opening && page.camera !== null) {
      this.#pageScroll
        .querySelector(".other-camera-open")
        ?.scrollIntoView({ block: "nearest", behavior: "instant" });
    }
    this.#shownPage = page.id;
    this.#recordings?.update(s, now, this.#reducedMotion);
    this.#renderUndo(s, now);

    this.#renderSwitches(s, now);
    if (opening) {
      this.#pageOpacity.jump(0);
      this.#pageOpacity.set(1, now, T.motion.pageContentIn);
      this.#page.querySelector<HTMLElement>(`#${PAGE_TITLE_ID}`)?.focus({ preventScroll: true });
    }
  }

  /** "Recording deleted · Undo" while a deletion can be undone: the card, from below. */
  #renderUndo(s: AppState, now: number): void {
    const show = s.deleted !== null && s.page?.id === "recordings" && pageOpen(s);
    if (show && this.#undoOpacity.target === 0) {
      this.#undoOpacity.set(1, now, T.motion.card.fadeIn);
      this.#undoMove.set(1, now, this.#move(T.motion.card.moveIn));
    } else if (!show && this.#undoOpacity.target === 1) {
      this.#undoOpacity.set(0, now, T.motion.card.fadeOut);
      this.#undoMove.set(0, now, this.#move(T.motion.card.moveOut));
    }
    this.#undo.inert = !show;
  }

  #renderSwitches(s: AppState, now: number): void {
    for (const key of [
      "autoCamera",
      "autoFrameRate",
      "autoGrid",
      "imu",
      "gps",
      "magnetometer",
      "barometer",
    ] as const) {
      const on = toggleOn(s.settings, key) ? 1 : 0;
      let motion = this.#switches.get(key);
      if (!motion) {
        motion = { knob: new Animated(on), color: new Animated(on) };
        this.#switches.set(key, motion);
      }
      motion.knob.set(on, now, this.#move(T.motion.switchKnob));
      motion.color.set(on, now, T.motion.switchColor);
    }
    // Each control's thumb index comes from the page (data-thumb), so it is decided in one place.
    for (const el of this.#pageScroll.querySelectorAll<HTMLElement>("[data-segmented]")) {
      const key = el.dataset.segmented ?? "";
      const index = Number(el.dataset.thumb ?? -1);
      const enabled = el.getAttribute("aria-disabled") === "true" ? 0 : 1;
      let motion = this.#segmented.get(key);
      if (!motion) {
        motion = { thumb: new Animated(index), enabled: new Animated(enabled) };
        this.#segmented.set(key, motion);
      }
      // From nothing in use to something (a camera that could do no rate), the thumb appears
      // rather than slides.
      if (index < 0 || motion.thumb.target < 0) motion.thumb.jump(index);
      else motion.thumb.set(index, now, this.#move(T.motion.segmentedThumb));
      motion.enabled.set(enabled, now, T.motion.switchColor);
    }
  }

  #renderCard(s: AppState, now: number): void {
    const card = s.card;
    if (card && card.id !== this.#shownCard) {
      // Pairing isn't a problem: its cards have their own badges (behaviour.md, "Laptops").
      this.#cardBadge.replaceChildren(
        badge(
          card.kind === "pair" || card.kind === "waiting" || card.kind === "hotspot"
            ? "laptop"
            : card.kind === "paired"
              ? "healthy"
              : card.level,
        ),
      );
      this.#cardText.textContent = card.text;
      const offer =
        card.kind === "intro"
          ? TEXT.gotIt
          : card.kind === "download"
            ? TEXT.download
            : card.kind === "pair"
              ? TEXT.pair
              : card.kind === "localNetwork"
                ? s.permissions.localNetwork === "blocked"
                  ? TEXT.openSettings
                  : TEXT.allow
                : null;
      this.#cardDismiss.hidden = offer !== null;
      this.#cardAction.hidden = offer === null;
      this.#cardAction.textContent = offer ?? "";
      this.#cardAction.dataset.action =
        card.kind === "download"
          ? `download:${card.recordingId ?? ""}`
          : card.kind === "pair"
            ? "pair"
            : card.kind === "localNetwork"
              ? "allowLocalNetwork"
              : "dismiss";
      this.#cardOpacity.jump(0);
      this.#cardMove.jump(0);
      this.#cardOpacity.set(1, now, T.motion.card.fadeIn);
      this.#cardMove.set(1, now, this.#move(T.motion.card.moveIn));
    } else if (!card && this.#shownCard !== null) {
      this.#cardOpacity.set(0, now, T.motion.card.fadeOut);
      this.#cardMove.set(0, now, this.#move(T.motion.card.moveOut));
    }
    this.#shownCard = card?.id ?? null;
    this.#card.inert = !card;
  }

  #fallbackFeed: HTMLImageElement | null = null;

  /** Switches to drawing the feed and the drops without WebGL (glass.md, "Without the shader"). */
  useFallback(on: boolean): void {
    this.element.classList.toggle("no-glass", on);
    this.canvas.hidden = on;
    if (on && !this.#fallbackFeed) {
      this.#fallbackFeed = h("img", { class: "feed-fallback", alt: "", "aria-hidden": "true" });
      this.canvas.after(this.#fallbackFeed);
    } else if (!on && this.#fallbackFeed) {
      this.#fallbackFeed.remove();
      this.#fallbackFeed = null;
    }
  }

  /** The fallback's feed: placed like the glass would place it, frosted by CSS filters. */
  /** Where the feed lies on screen: the board's corners are drawn over it. */
  placeFeed(rect: Rect): void {
    Object.assign(this.#coverage.style, {
      left: `${rect.x}px`,
      top: `${rect.y}px`,
      width: `${rect.width}px`,
      height: `${rect.height}px`,
    });
  }

  fallbackFrame(feed: { url: string; rect: Rect } | null, backdrop: Backdrop): void {
    const img = this.#fallbackFeed;
    if (!img) return;
    img.hidden = !feed;
    if (!feed) return;
    if (img.getAttribute("src") !== feed.url) img.src = feed.url;
    const r = feed.rect;
    Object.assign(img.style, {
      width: `${r.width}px`,
      height: `${r.height}px`,
      transform: `translate3d(${r.x}px, ${r.y}px, 0)`,
      filter:
        backdrop.blur > 0.001 || backdrop.dim > 0.001
          ? `blur(${backdrop.blur * T.backdrop.blur}px) brightness(${1 - backdrop.dim})`
          : "",
    });
  }

  /** Sets everything that moves. */
  frame(s: AppState, stage: Stage, now: number, reducedMotion: boolean): void {
    for (const id of ["status", "recordings", "settings"] as const) {
      const box = stage.drop(id);
      const size = RESTING_SIZE[id];
      const el = this.#drops[id];
      const offset = size / 2 - ICON_ALIGN;
      el.style.transform = `translate3d(${box.x - offset}px, ${box.y - offset}px, 0)`;
      el.style.setProperty("--glass-scale", String(Math.max(0, box.w / size)));
      this.#fade(el, iconOpacity(box, size, T.opacity.dropIconVisible, T.opacity.dropIconHidden));
    }

    const shutter = stage.drop("shutter");
    const look = shutterLook(shutter, {
      shutter: T.size.drop.shutter,
      pillWidth: T.size.recordingPill.width,
      discIdle: T.size.shutterDisc.idle,
      discStop: T.size.shutterDisc.stop,
      stopRadius: T.size.shutterDisc.stopRadius,
      stopInset: T.size.shutterDisc.stopInset,
    });
    place(this.#drops.shutter, shutter);
    const opacity = iconOpacity(
      shutter,
      T.size.drop.shutter,
      T.opacity.dropIconVisible,
      T.opacity.dropIconHidden,
    );
    this.#fade(
      this.#drops.shutter,
      opacity * (shutterEnabled(s) ? 1 : T.opacity.disabledShutter),
      shutterEnabled(s),
    );
    const d = look.disc;
    Object.assign(this.#disc.style, {
      width: `${d.size}px`,
      height: `${d.size}px`,
      borderRadius: `${d.radius}px`,
      transform: `translate3d(${d.x - d.size / 2}px, ${d.y - d.size / 2}px, 0)`,
    });
    this.#timer.style.opacity = String(look.timerOpacity);
    // The pill of a recording shows its time; that of a calibration, its views.
    const since = s.recording?.startedAt ?? s.calibrating?.startedAt;
    if (since !== undefined) {
      const elapsed = now - since;
      const text = s.calibrating ? calibrationCount(s.calibrating, now) : formatTimer(elapsed);
      if (text !== this.#lastTimer) this.#timerText.textContent = this.#lastTimer = text;
      const dim = elapsed % T.motion.blinkPeriod >= T.motion.blinkPeriod / 2;
      this.#timerDot.style.opacity = String(dim && !reducedMotion ? T.opacity.blinkDim : 1);
    }

    this.#message.style.opacity = String(this.#messageOpacity.value(now));
    this.#pageScroll.style.opacity = String(this.#pageOpacity.value(now));
    this.#recordings?.frame(now);
    const undo = this.#undoOpacity.value(now);
    const undoMove = this.#undoMove.value(now);
    const c = T.motion.card;
    this.#undo.style.opacity = String(undo);
    this.#undo.style.visibility = undo > 0 ? "visible" : "hidden";
    // The warning card's motion, mirrored: from below.
    this.#undo.style.transform = `translateY(${-c.offset * (1 - undoMove)}px) scale(${c.scale + (1 - c.scale) * undoMove})`;

    const cardOpacity = this.#cardOpacity.value(now);
    const move = this.#cardMove.value(now);
    const { offset, scale } = T.motion.card;
    this.#card.style.opacity = String(cardOpacity);
    this.#card.style.visibility = cardOpacity > 0 ? "visible" : "hidden";
    this.#card.style.transform = `translateY(${offset * (1 - move)}px) scale(${scale + (1 - scale) * move})`;

    this.#frameSwitches(now);
    this.#frameSegmented(now);
  }

  #frameSegmented(now: number): void {
    for (const el of this.#pageScroll.querySelectorAll<HTMLElement>("[data-segmented]")) {
      const motion = this.#segmented.get(el.dataset.segmented ?? "");
      if (!motion) continue;
      const thumb = motion.thumb.value(now);
      el.style.setProperty("--thumb", String(thumb));
      // None is the target -1, set without a transition. The position itself dips below 0 while
      // the thumb overshoots on its way to the first segment, so it can't tell.
      el.style.setProperty("--thumb-visible", motion.thumb.target < 0 ? "0" : "1");
      el.style.setProperty("--enabled", String(motion.enabled.value(now)));
    }
  }

  #frameSwitches(now: number): void {
    const t = T.size.switch;
    const travel = t.width - t.knobOn - 2 * T.space.switchKnobOn;
    for (const el of this.#pageScroll.querySelectorAll<HTMLElement>("[data-switch]")) {
      const motion = this.#switches.get(el.dataset.switch ?? "");
      if (!motion) continue;
      const k = motion.knob.value(now);
      const c = motion.color.value(now);
      const knob = el.firstElementChild as HTMLElement | null;
      el.style.setProperty("--on", String(c));
      if (knob) {
        const size = t.knobOff + (t.knobOn - t.knobOff) * c;
        const inset = T.space.switchKnobOff + (T.space.switchKnobOn - T.space.switchKnobOff) * c;
        Object.assign(knob.style, {
          width: `${size}px`,
          height: `${size}px`,
          transform: `translate3d(${inset + k * travel}px, ${inset}px, 0)`,
        });
      }
    }
  }

  #fade(el: HTMLElement, opacity: number, tappable = true): void {
    el.style.opacity = String(opacity);
    el.style.pointerEvents = tappable && opacity >= TAPPABLE ? "" : "none";
  }

  get viewport(): Viewport | null {
    return this.#viewport;
  }
}

/** The corners of the mock's made-up board in one view: a 4 × 6 grid, in each somewhere else at another size. */
function corners(view: number, kind: "taken" | "seen"): HTMLElement[] {
  const size = 18 + ((view * 7) % 12);
  const left = (view * 37) % (100 - size);
  const top = (view * 53) % (100 - size * 1.5);
  return Array.from({ length: CORNERS }, (_, corner) => {
    const dot = h("i", { class: kind });
    dot.style.left = `${left + ((corner % 4) / 3) * size}%`;
    dot.style.top = `${top + (Math.floor(corner / 4) / 5) * size * 1.5}%`;
    return dot;
  });
}

function place(el: HTMLElement, b: Box): void {
  el.style.width = `${Math.max(0, b.w)}px`;
  el.style.height = `${Math.max(0, b.h)}px`;
  el.style.transform = `translate3d(${b.x - b.w / 2}px, ${b.y - b.h / 2}px, 0)`;
}
