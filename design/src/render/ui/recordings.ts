/**
 * The recordings page (behaviour.md, Recordings). Unlike the other pages it keeps its rows
 * between states, so they can move: they rise in when the page opens, light up and shrink while
 * pressed, open on a spring to show their actions, swipe away to be deleted and close the gap
 * they leave.
 *
 * Everything that moves is set in frame() from the screen's clock, so stills and videos come out
 * the same however fast they're rendered.
 */

import {
  formatDuration,
  formatSize,
  formatWhen,
  recordingPlace,
  recordingsSummary,
  TEXT,
} from "../../core/content.ts";
import { Animated } from "../../core/easing.ts";
import { snapSpring, spring, stepSpring, type SpringState } from "../../core/spring.ts";
import type { AppState, Recording } from "../../core/state.ts";
import { T } from "../../tokens/index.ts";
import { h, icon } from "./dom.ts";
import type { PageContext } from "./pages.ts";

/** Rows past this many come in together, so a long list doesn't take long to appear. */
const MAX_STAGGERED = 8;

/** Movement before a press becomes a swipe, in px. */
const SWIPE_SLOP = 8;

interface Row {
  readonly recording: Recording;
  /** Collapses to nothing when the row leaves. */
  readonly el: HTMLElement;
  readonly inner: HTMLElement;
  readonly divider: HTMLElement;
  /** Moves with the finger; carries the highlight. */
  readonly slide: HTMLElement;
  readonly when: HTMLElement;
  /** Length and size, and on the web whether it's downloaded yet. */
  readonly detail: HTMLElement;
  readonly red: HTMLElement;
  readonly trash: HTMLElement;
  readonly actions: HTMLElement;
  readonly actionsInner: HTMLElement;
  readonly pills: HTMLElement[];
  readonly rise: Animated;
  readonly lit: Animated;
  readonly pillsIn: Animated[];
  /** 1 while the row is in the list, 0 once it has left. */
  readonly present: SpringState;
  /** 1 while its actions show. */
  readonly open: SpringState;
  readonly press: SpringState;
  readonly swipe: SpringState;
  readonly trashGrow: SpringState;
  readonly solid: Animated;
  pressed: boolean;
  /** The finger is moving the row. */
  dragging: boolean;
  leaving: boolean;
}

export class RecordingsView {
  readonly element: HTMLElement;
  readonly #summary: HTMLElement;
  readonly #list: HTMLElement;
  readonly #empty: HTMLElement;
  readonly #emptyIn: Animated;
  readonly #rows = new Map<string, Row>();
  readonly #ctx: PageContext;
  readonly #act: (action: string) => void;
  #last: number | null = null;
  #reducedMotion = false;

  /**
   * `since` is when the page opened: the rows rise in from then. `act` runs a data-action, for
   * what isn't a click (a swipe).
   */
  constructor(s: AppState, since: number, ctx: PageContext, act: (action: string) => void) {
    this.#ctx = ctx;
    this.#act = act;
    this.#summary = h("small", {});
    this.#list = h("div", { class: "rows recordings" });
    this.#empty = h("p", { class: "empty" }, TEXT.noRecordings);
    this.#emptyIn = this.#riseIn(0, since);
    this.element = h(
      "div",
      {},
      h(
        "div",
        { class: "list-header" },
        this.#summary,
        // Files leave a browser only as downloads: no folder to show on the web.
        !s.web &&
          h(
            "button",
            {
              type: "button",
              class: "link pressable",
              "data-action": "folder",
              "data-key": "folder",
            },
            icon("folder", T.size.icon.link, T.size.icon.dropStroke),
            TEXT.showFolder,
          ),
      ),
      this.#list,
      this.#empty,
    );
    s.recordings.forEach((r, i) => {
      const row = this.#row(r, this.#riseIn(i, since), true);
      if (r.id === s.page?.selected) this.#setOpen(row, true, since, true);
      this.#rows.set(r.id, row);
      this.#list.append(row.el);
    });
    this.update(s, since, false);
  }

  #riseIn(index: number, since: number): Animated {
    const t = T.motion.recordings;
    const a = new Animated(0);
    a.set(1, since, {
      ...t.rowIn,
      delay: t.rowIn.delay + t.stagger * Math.min(index, MAX_STAGGERED),
    });
    return a;
  }

  /** Brings the rows in line with the state. */
  update(s: AppState, now: number, reducedMotion: boolean): void {
    this.#reducedMotion = reducedMotion;
    this.#summary.textContent = recordingsSummary(s.recordings);
    const ids = new Set(s.recordings.map((r) => r.id));
    for (const [id, row] of this.#rows) {
      if (!ids.has(id) && !row.leaving) {
        row.leaving = true;
        row.present.target = 0;
        row.el.toggleAttribute("inert", true);
      }
    }
    for (const r of s.recordings) {
      let row = this.#rows.get(r.id);
      if (!row || row.leaving) {
        // New, or back after an undo: it grows into its place.
        row?.el.remove();
        const rise = new Animated(1);
        row = this.#row(r, rise, false);
        this.#rows.set(r.id, row);
      }
      row.when.textContent = formatWhen(r.startedAt, this.#ctx.wall());
      row.detail.textContent = recordingDetail(s, r);
    }
    // Newest first, leaving rows where they were.
    const order = [...this.#rows.values()].sort(
      (a, b) => b.recording.startedAt - a.recording.startedAt,
    );
    order.forEach((row, i) => {
      if (this.#list.children[i] !== row.el)
        this.#list.insertBefore(row.el, this.#list.children[i] ?? null);
    });
    for (const row of this.#rows.values()) {
      this.#setOpen(row, row.recording.id === s.page?.selected, now, false);
    }
  }

  #setOpen(row: Row, open: boolean, now: number, jump: boolean): void {
    const target = open ? 1 : 0;
    if (row.open.target === target) return;
    row.open.target = target;
    row.lit.set(open || row.pressed ? 1 : 0, now, T.motion.card.fadeIn);
    if (jump) {
      snapSpring(row.open);
      row.lit.jump(target);
    }
    row.slide.querySelector("[aria-expanded]")?.setAttribute("aria-expanded", String(open));
    row.actions.toggleAttribute("inert", !open);
    row.pillsIn.forEach((p, i) => {
      if (!open) p.jump(0);
      else if (jump) p.jump(1);
      else p.set(1, now, { ...T.motion.card.fadeIn, delay: T.motion.recordings.stagger * i });
    });
  }

  #row(r: Recording, rise: Animated, initial: boolean): Row {
    const pill = (
      action: string,
      name: "share" | "folder" | "delete" | "download",
      label: string,
      extra = "",
    ) =>
      h(
        "button",
        {
          type: "button",
          class: `secondary pressable${extra}`,
          "data-action": `${action}:${r.id}`,
          "data-key": action,
        },
        icon(name, T.size.icon.action, T.size.icon.dropStroke),
        label,
      );
    // On the web: Download in place of Share, and no Folder.
    const web = r.downloaded !== undefined;
    const pills = web
      ? [
          pill("download", "download", TEXT.download),
          pill("delete", "delete", TEXT.delete, " danger"),
        ]
      : [
          pill("share", "share", TEXT.share),
          pill("folder", "folder", TEXT.folder),
          pill("delete", "delete", TEXT.delete, " danger"),
        ];
    const detail = h("small", {}, "");
    const actionsInner = h("div", { class: "recording-actions" }, ...pills);
    const actions = h("div", { class: "recording-actions-clip" }, actionsInner);
    const when = h("b", {}, "");
    const button = h(
      "button",
      {
        type: "button",
        class: "recording-button",
        "aria-expanded": "false",
        "data-action": `select:${r.id}`,
        "data-key": `select-${r.id}`,
      },
      this.#ctx.thumbnail(r.thumbnail),
      h("span", { class: "row-text" }, when, detail),
    );
    const slide = h("div", { class: "recording-slide" }, button, actions);
    const trash = h(
      "span",
      { class: "recording-trash" },
      icon("delete", T.size.icon.drop, T.size.icon.dropStroke),
    );
    const red = h("span", { class: "recording-red", "aria-hidden": "true" }, trash);
    const divider = h("i", { class: "recording-divider" });
    const inner = h("div", { class: "recording-inner" }, divider, red, slide);
    const el = h("div", { class: "recording" }, inner);
    actions.toggleAttribute("inert", true);
    const row: Row = {
      recording: r,
      el,
      inner,
      divider,
      slide,
      when,
      detail,
      red,
      trash,
      actions,
      actionsInner,
      pills,
      rise,
      lit: new Animated(0),
      pillsIn: pills.map(() => new Animated(0)),
      present: spring(initial ? 1 : 0),
      open: spring(0),
      press: spring(1),
      swipe: spring(0),
      trashGrow: spring(1),
      solid: new Animated(T.gesture.idleOpacity),
      dragging: false,
      pressed: false,
      leaving: false,
    };
    row.present.target = 1;
    // Delete goes through #delete, as a swipe does.
    pills.at(-1)?.addEventListener("click", (e) => {
      e.stopPropagation();
      this.#delete(row, false);
    });
    this.#gestures(row);
    return row;
  }

  /**
   * Press to light up, swipe left to delete. The row follows the finger 1:1; on release a spring
   * takes it from there, at the finger's speed, back home or out to the left.
   */
  #gestures(row: Row): void {
    const slide = row.slide;
    const g = T.gesture;
    let start: { x: number; y: number; id: number; from: number } | null = null;
    let lastX = 0;
    let lastT = 0;
    let velocity = 0;
    const press = (on: boolean) => {
      row.pressed = on;
      row.lit.set(on || row.open.target === 1 ? 1 : 0, this.#last ?? 0, T.motion.card.fadeIn);
    };
    slide.addEventListener("pointerdown", (e) => {
      if (row.leaving) return;
      // Pick the row up where it is, even mid-spring.
      const at = row.swipe.value;
      start = {
        x: e.clientX,
        y: e.clientY,
        id: e.pointerId,
        from: at > 0 ? at / g.resistance : at,
      };
      row.dragging = false;
      lastX = e.clientX;
      lastT = e.timeStamp;
      velocity = 0;
      if ((e.target as Element).closest(".recording-button")) press(true);
    });
    slide.addEventListener("pointermove", (e) => {
      if (start?.id !== e.pointerId) return;
      const dx = e.clientX - start.x;
      if (
        !row.dragging &&
        Math.abs(dx) > SWIPE_SLOP &&
        Math.abs(dx) > Math.abs(e.clientY - start.y)
      ) {
        row.dragging = true;
        slide.setPointerCapture(e.pointerId);
        press(false);
        row.lit.set(1, this.#last ?? 0, T.motion.card.fadeIn);
      }
      if (!row.dragging) return;
      const dt = (e.timeStamp - lastT) / 1000;
      if (dt > 0) velocity = (e.clientX - lastX) / dt;
      lastX = e.clientX;
      lastT = e.timeStamp;
      // Left follows the finger; right only gives a little, to say there's nothing there.
      const finger = start.from + dx;
      const at = finger > 0 ? finger * g.resistance : Math.max(finger, -slide.offsetWidth);
      row.swipe.value = row.swipe.target = at;
      row.swipe.velocity = 0;
    });
    const end = (e: PointerEvent) => {
      if (start?.id !== e.pointerId) return;
      start = null;
      press(false);
      if (!row.dragging) return;
      row.dragging = false;
      const width = slide.offsetWidth;
      const armed = -row.swipe.value >= g.deleteThreshold * width;
      const flick = velocity < -g.flickVelocity && -row.swipe.value >= g.flickMinimum * width;
      row.swipe.velocity = velocity;
      if ((armed && velocity <= g.flickVelocity) || flick) this.#delete(row, true);
      else row.swipe.target = 0;
      // A swipe is not a tap.
      slide.addEventListener(
        "click",
        (c) => {
          c.stopPropagation();
        },
        { capture: true, once: true },
      );
    };
    slide.addEventListener("pointerup", end);
    slide.addEventListener("pointercancel", end);
  }

  /**
   * Deletes the row. Swiped, it slides out past the left edge, highlight and all; with the Delete
   * pill it stays put. Either way it fades and shrinks a little while it closes its gap.
   */
  #delete(row: Row, swiped: boolean): void {
    if (swiped) row.swipe.target = -(row.slide.offsetWidth + 2 * T.space.rowHighlightOutset);
    this.#act(`delete:${row.recording.id}`);
  }

  /** Sets everything that moves. */
  frame(now: number): void {
    const dt = this.#last === null ? 0 : Math.max(0, now - this.#last) / 1000;
    this.#last = now;
    const reduced = this.#reducedMotion;
    const p = T.motion.rowSpring;
    const step = (s: SpringState) => {
      if (reduced) snapSpring(s);
      else stepSpring(s, p, dt);
    };

    this.#empty.hidden = this.#rows.size > 0;
    const emptyIn = this.#emptyIn.value(now);
    this.#empty.style.opacity = String(emptyIn);
    this.#empty.style.transform = reduced
      ? ""
      : `translateY(${(1 - emptyIn) * T.motion.recordings.rowInOffset}px)`;

    let first = true;
    for (const [id, row] of this.#rows) {
      for (const s of [row.present, row.open, row.press, row.swipe]) step(s);
      if (reduced) snapSpring(row.trashGrow);
      else stepSpring(row.trashGrow, T.motion.popSpring, dt);

      // Rise in, collapse when leaving.
      const rise = row.rise.value(now);
      const present = Math.max(0, Math.min(1, row.present.value));
      const settledIn = row.present.target === 1 && Math.abs(row.present.value - 1) < 0.001;
      row.el.style.height = settledIn ? "" : `${row.inner.offsetHeight * present}px`;
      row.el.style.opacity = String(rise * present);
      // A leaving row fades and shrinks a little (as a card goes) while it closes its gap; one
      // that comes back (an undo) does the reverse.
      const shrink = T.motion.card.scale + (1 - T.motion.card.scale) * present;
      row.el.style.transform = reduced
        ? ""
        : `translateY(${(1 - rise) * T.motion.recordings.rowInOffset}px) scale(${shrink})`;
      if (row.leaving && present <= 0.001 && Math.abs(row.present.velocity) < 0.01) {
        row.el.remove();
        this.#rows.delete(id);
        continue;
      }
      row.divider.hidden = first;
      if (!row.leaving) first = false;

      // Actions open on the spring; pills fade and grow in one after another.
      const open = Math.max(0, row.open.value);
      const settledOpen = row.open.target === 1 && Math.abs(row.open.value - 1) < 0.001;
      row.actions.style.height = settledOpen ? "" : `${row.actionsInner.offsetHeight * open}px`;
      row.pills.forEach((pill, i) => {
        const v = row.pillsIn[i]?.value(now) ?? 1;
        pill.style.opacity = String(v);
        pill.style.transform = reduced ? "" : `scale(${0.85 + 0.15 * v})`;
      });

      // Press and swipe. A row being swiped lights up, so it reads as a card sliding over the red.
      row.press.target = row.pressed && !reduced ? T.motion.pressScale : 1;
      const swipe = row.swipe.value;
      const resting = !row.dragging && Math.abs(swipe) < 0.5 && Math.abs(row.swipe.target) < 0.5;
      if (resting && !row.pressed && row.open.target === 0 && row.lit.target === 1) {
        row.lit.set(0, now, T.motion.card.fadeIn);
      }
      row.slide.style.transform = `translateX(${swipe}px) scale(${row.press.value})`;
      row.slide.style.setProperty("--lit", String(row.lit.value(now)));

      // A red pill grows from the right, a gap clear of the row.
      const width = row.slide.offsetWidth || 1;
      const gap = T.space.rowSwipeGap;
      const pill = Math.max(0, -swipe - gap);
      row.red.hidden = pill <= 0;
      row.red.style.width = `${pill}px`;
      row.red.style.borderRadius = `${Math.min(T.radius.row, pill / 2)}px`;
      const armed = -swipe >= T.gesture.deleteThreshold * width;
      const solid = armed ? 1 : T.gesture.idleOpacity;
      if (row.solid.target !== solid) row.solid.set(solid, now, T.motion.card.fadeIn);
      row.red.style.opacity = String(row.solid.value(now));
      // The trash icon grows a little when letting go would delete. It's centred in the red while
      // that's small, then rests near its right end.
      row.trashGrow.target = armed ? T.gesture.armedIconScale : 1;
      const icon = T.size.icon.drop;
      const grow = Math.min(1, pill / (icon + 2 * gap));
      const shift = Math.max(0, pill / 2 - 2 * gap - icon / 2);
      row.trash.style.opacity = String(grow);
      row.trash.style.transform = `translateX(${shift}px) scale(${(0.6 + 0.4 * grow) * row.trashGrow.value})`;
    }
  }
}

/** "1:42 · 1.4 GB", then " · Not downloaded" on the web until it is, or where it is (laptops). */
function recordingDetail(s: AppState, r: Recording): string {
  const base = `${formatDuration(r.durationMs)} · ${formatSize(r.sizeBytes)}`;
  if (r.downloaded === false) return `${base} · ${TEXT.notDownloaded}`;
  const place = recordingPlace(s, r);
  return place ? `${base} · ${place}` : base;
}
