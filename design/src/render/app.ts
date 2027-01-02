/**
 * The app on the web: state, motion, glass and DOM wired together.
 *
 * This is the reference implementation the platforms follow. The camera is a still photo here
 * (feed.ts); everything else behaves as behaviour.md describes.
 */

import { boardSquareMm, calibrationName } from "../core/content.ts";
import { parseExposureChoice } from "../core/exposure.ts";
import { layout, type Viewport } from "../core/layout.ts";
import { Stage } from "../core/stage.ts";
import {
  camera,
  factoryValues,
  handlesBack,
  pageDrop,
  pageOpen,
  update,
  type AppEvent,
  type AppState,
  type Context,
  type Thumbnail,
  type PageId,
  type Toggle,
} from "../core/state.ts";
import { viewZoom } from "../core/cameras.ts";
import { isFrameRate } from "../core/frame-rate.ts";
import { isMainsHz } from "../core/grid.ts";
import type { TapTarget } from "../scenarios/index.ts";
import { T } from "../tokens/index.ts";
import type { Clock } from "./clock.ts";
import { feedRect, thumbnailElement, type Feed } from "./feed.ts";
import { GlassRenderer } from "./gl/glass.ts";
import { Screen } from "./ui/screen.ts";
import { applyTheme } from "./ui/theme.ts";
import { layoutTokens, stageTokens, timing } from "./ui/tokens.ts";
import "./ui/screen.css";

export interface AppOptions {
  readonly container: HTMLElement;
  readonly clock: Clock;
  readonly feeds: ReadonlyMap<string, Feed>;
  readonly feed: string;
  readonly state: AppState;
  /** The screen size and safe area, read every frame. */
  readonly viewport: () => Viewport;
  readonly reducedMotion: () => boolean;
  /** Wall-clock time (ms since the epoch) at monotonic time `now`. */
  readonly wall: (now: number) => number;
  /** Device pixels per px for the canvas. */
  readonly pixelRatio: () => number;
  /** Push a browser history entry while a page is open, so the browser's back closes it. */
  readonly history: boolean;
  /** Share and Show folder: the platforms hand these to the system. */
  readonly onSystemAction?: (
    action: "share" | "folder" | "download" | "copyLink" | "print" | "import" | "shareCalibration",
    id?: string,
  ) => void;
  /** Called after every change of state. */
  readonly onChange?: (state: AppState) => void;
  /**
   * The demo's stand-in laptop: after Pair, it reaches the phone this many ms later. Without it,
   * nothing does (scenarios say when).
   */
  readonly laptopReachesAfter?: number;
  /** The demo's stand-in board and solver: a calibration runs by itself. Without it, none does. */
  readonly simulateCalibration?: boolean;
}

/** While calibrating, the mock takes a view this often, in ms. */
const VIEW_EVERY = 500;

/** What the mock's calibrations find: the lens near its factory calibration, and an IMU mounted square to it. */
const SIMULATED_SHIFT = [2.3, 2.1, -0.4, -1.1] as const;
const SIMULATED_WIDE = { model: "equidistant", distortion: [0.012, -0.0041, 0.0013, -0.0002] };
const SIMULATED_NARROW = { model: "radtan", distortion: [0.0812, -0.1424, 0.0004, -0.0003] };
/** Without a factory calibration. */
const SIMULATED_INTRINSICS = [355.9, 355.8, 512, 384.2] as const;
/** Lenses wider than this, in degrees, come out as fisheyes. */
const SIMULATED_WIDE_FROM = 90;
const SIMULATED_IMU = {
  transform: [
    [0.002, -0.99999, -0.004, 0.0118],
    [-0.99999, -0.002, -0.001, -0.0342],
    [0.001, 0.004, -0.99999, 0.0021],
    [0, 0, 0, 1],
  ],
  timeOffsetMs: 3.1,
  distanceMeasured: true,
} as const;
/** How far SIMULATED_IMU's rotation is from the exchange of axes the mock's phone reports, in degrees. */
const SIMULATED_PHONE_DIFF_DEG = 0.3;

/** Thumbnail of a recording that stops now: a crop around the middle of the frame. */
const STOP_THUMBNAIL = { x: 0.5, y: 0.5, zoom: 2.4 } as const;

export class App {
  readonly #o: AppOptions;
  readonly #screen: Screen;
  #glass: GlassRenderer | null = null;
  readonly #stage: Stage;
  readonly #stopFrames: () => void;
  readonly #abort = new AbortController();
  #state: AppState;
  #feed: string;
  #last: number;
  #viewport: Viewport;
  #historyEntry = false;

  constructor(options: AppOptions) {
    this.#o = options;
    this.#state = options.state;
    this.#feed = options.feed;
    this.#last = options.clock.now();
    this.#viewport = options.viewport();

    this.#screen = new Screen({
      wall: () => options.wall(options.clock.now()),
      thumbnail: (t: Thumbnail) => thumbnailElement(options.feeds.get(t.feed), t),
      act: (action) => {
        this.#act(action);
      },
    });
    applyTheme(this.#screen.element);
    options.container.replaceChildren(this.#screen.element);
    this.#startGlass();

    this.#stage = new Stage(
      layout(this.#state, this.#viewport, layoutTokens()),
      this.#backdropTarget(),
    );
    this.#resize(this.#viewport);
    this.#screen.render(this.#state, null, this.#last, options.reducedMotion());
    if (pageOpen(this.#state)) this.#pushHistory();

    const signal = this.#abort.signal;
    this.#screen.element.addEventListener(
      "click",
      (e) => {
        this.#onClick(e);
      },
      { signal },
    );
    // The square size is kept as it is typed, so it survives a look at the camera alone.
    this.#screen.element.addEventListener(
      "change",
      (e) => {
        const input = e.target as HTMLInputElement;
        const mm = input.dataset.key === "board-square" ? boardSquareMm(input.value) : null;
        if (mm !== null) this.dispatch({ type: "setBoardSquare", mm });
      },
      { signal },
    );
    document.addEventListener(
      "keydown",
      (e) => {
        if (e.key === "Escape" && handlesBack(this.#state)) {
          e.preventDefault();
          this.dispatch({ type: "back" });
        }
      },
      { signal },
    );
    window.addEventListener(
      "popstate",
      () => {
        if (!this.#historyEntry) return;
        this.#historyEntry = false;
        this.dispatch({ type: "back" });
        // Back from a submenu leads to another page, which needs an entry of its own.
        if (pageOpen(this.#state)) this.#pushHistory();
      },
      { signal },
    );

    // A GPU reset loses the context: fall back until it's restored, then build the glass again.
    const canvas = this.#screen.canvas;
    canvas.addEventListener(
      "webglcontextlost",
      (e) => {
        e.preventDefault();
        this.#glass = null;
        this.#screen.useFallback(true);
      },
      { signal },
    );
    canvas.addEventListener(
      "webglcontextrestored",
      () => {
        this.#startGlass();
      },
      { signal },
    );

    this.#stopFrames = options.clock.onFrame((now) => {
      this.#frame(now);
    });
    this.#frame(this.#last);
  }

  get state(): AppState {
    return this.#state;
  }

  get element(): HTMLElement {
    return this.#screen.element;
  }

  dispatch(event: AppEvent): void {
    const now = this.#o.clock.now();
    const context: Context = {
      now,
      wall: this.#o.wall(now),
      thumbnail: { feed: this.#feed, ...STOP_THUMBNAIL },
      timing: timing(),
    };
    const previous = this.#state;
    const next = update(previous, event, context);
    if (next === previous) return;
    this.#state = next;

    if (pageOpen(next) && !pageOpen(previous)) this.#pushHistory();
    if (!pageOpen(next) && pageOpen(previous) && this.#historyEntry) {
      // Closed from inside the app: drop the history entry it pushed.
      this.#historyEntry = false;
      history.back();
    }
    this.#screen.render(next, previous, now, this.#o.reducedMotion());
    this.#o.onChange?.(next);
  }

  /** Switches the simulated camera to another photo. */
  setFeed(id: string): void {
    if (!this.#o.feeds.has(id)) throw new Error(`Unknown feed ${id}`);
    this.#feed = id;
  }

  /** Taps a control by its scenario name, as a finger would (through the DOM). */
  tap(target: TapTarget): void {
    const el = this.#find(target);
    if (!el) throw new Error(`Nothing to tap for ${target} in this state`);
    el.click();
  }

  destroy(): void {
    this.#stopFrames();
    this.#abort.abort();
    this.#glass?.dispose();
    this.#screen.element.remove();
  }

  #find(target: TapTarget): HTMLElement | null {
    const root = this.#screen.element;
    const q = (selector: string) => root.querySelector<HTMLElement>(selector);
    if (target === "close") {
      const page = this.#state.page;
      return page ? q(`[data-action="drop:${pageDrop(page.id)}"]`) : null;
    }
    if (target.startsWith("remove:")) {
      const index = Number(target.slice("remove:".length));
      return root.querySelectorAll<HTMLElement>('[data-action^="remove:"]')[index] ?? null;
    }
    if (target.startsWith("select:")) {
      const index = Number(target.slice("select:".length));
      return root.querySelectorAll<HTMLElement>('[data-action^="select:"]')[index] ?? null;
    }
    switch (target) {
      case "status":
      case "recordings":
      case "settings":
      case "shutter":
        return q(`[data-action="drop:${target}"]`);
      case "share":
      case "download":
      case "delete":
        // The open row's: the others' actions are there too, but inert.
        return (
          [...root.querySelectorAll<HTMLElement>(`[data-action^="${target}:"]`)].find(
            (el) => !el.closest("[inert]"),
          ) ?? null
        );
      default:
        return q(`[data-action="${target}"]`);
    }
  }

  #onClick(e: MouseEvent): void {
    const el = (e.target as Element).closest<HTMLElement>("[data-action]");
    const action = el?.dataset.action;
    if (action) this.#act(action);
  }

  /** Does what a control's data-action says. */
  #act(action: string): void {
    const [kind, arg = ""] = action.split(/:(.*)/s);
    switch (kind) {
      case "drop":
        this.dispatch(
          arg === "shutter"
            ? { type: "tapShutter" }
            : { type: "tapDrop", drop: arg as "status" | "recordings" | "settings" },
        );
        break;
      case "fix":
        this.dispatch(
          arg === "persistence"
            ? { type: "keepStorage" }
            : { type: "requestAccess", sensor: arg as "camera" | "imu" | "gps" },
        );
        break;
      case "download":
        this.dispatch({ type: "downloadRecording", id: arg });
        this.#o.onSystemAction?.("download", arg);
        break;
      case "copyLink":
        this.#o.onSystemAction?.("copyLink");
        break;
      case "open":
        this.dispatch({ type: "openPage", page: arg as PageId });
        break;
      case "toggle":
        this.dispatch({ type: "toggleSetting", setting: arg as Toggle });
        break;
      case "camera":
        this.dispatch({ type: "pickCamera", id: arg });
        break;
      case "fps": {
        const rate = Number(arg);
        if (isFrameRate(rate)) this.dispatch({ type: "pickFrameRate", rate });
        break;
      }
      case "exposure": {
        const choice = parseExposureChoice(arg);
        if (choice !== null) this.dispatch({ type: "pickExposure", choice });
        break;
      }
      case "compression":
        if (arg === "jpeg" || arg === "lossless") {
          this.dispatch({ type: "pickImages", lossless: arg === "lossless" });
        }
        break;
      case "grid": {
        const mains = Number(arg);
        if (isMainsHz(mains)) this.dispatch({ type: "pickGrid", mains });
        break;
      }
      case "select":
        this.dispatch({ type: "selectRecording", id: arg });
        break;
      case "delete":
        this.dispatch({ type: "deleteRecording", id: arg });
        break;
      case "dismiss":
        this.dispatch({ type: "dismissCard" });
        break;
      case "share":
        this.#o.onSystemAction?.("share", arg);
        break;
      case "share-calibration":
        this.#o.onSystemAction?.("shareCalibration", arg);
        break;
      case "folder":
        this.#o.onSystemAction?.("folder", arg || undefined);
        break;
      case "undo":
        this.dispatch({ type: "undoDelete" });
        break;
      case "pair": {
        // The demo's laptop is always on the hotspot: it reaches the phone a moment later.
        const laptop = this.#state.card?.laptop;
        const after = this.#o.laptopReachesAfter;
        this.dispatch({ type: "pair" });
        if (laptop && after !== undefined) {
          setTimeout(() => {
            const at = this.#o.wall(this.#o.clock.now());
            const laptops = [{ id: laptop.id, connected: true, lastSeen: at }];
            this.dispatch({ type: "laptopsChanged", laptops });
          }, after);
        }
        break;
      }
      case "allowLocalNetwork":
        // The apps ask the system, or open the app's settings; here it's allowed at once.
        this.dispatch({ type: "allowLocalNetwork" });
        this.dispatch({ type: "permissionsChanged", permissions: { localNetwork: "granted" } });
        break;
      case "remove":
        this.dispatch({ type: "removeLaptop", id: arg });
        break;
      case "choose":
        this.dispatch({ type: "chooseCalibration", id: arg });
        break;
      case "choose-factory":
        this.dispatch({ type: "chooseFactoryCalibration", camera: arg });
        break;
      case "calibration-camera":
        this.dispatch({ type: "toggleCalibrationCamera", camera: arg });
        break;
      case "details":
        this.dispatch({ type: "toggleDetails", id: arg });
        break;
      case "kind":
        this.dispatch({ type: "pickCalibrationKind", withImu: arg === "imu" });
        break;
      case "try-again":
        this.dispatch({ type: "tryAgain" });
        break;
      case "ask-delete":
        this.dispatch({ type: "askDeleteCalibration", id: arg });
        break;
      case "delete-calibration":
        this.dispatch({ type: "deleteCalibration", id: arg });
        break;
      case "new-calibration":
        this.dispatch({ type: "newCalibration", camera: arg });
        break;
      case "start-calibration":
        this.#startCalibration(arg === "imu");
        break;
      case "move-again":
        this.dispatch({ type: "moveAgain" });
        break;
      case "save-calibration":
        this.#saveCalibration();
        break;
      case "discard":
        this.dispatch({ type: "back" });
        break;
      case "print":
      case "import":
        this.#o.onSystemAction?.(kind);
        break;
    }
  }

  /** Camera and IMU takes the square size with it; while the field holds none, it doesn't start. */
  #startCalibration(withImu: boolean): void {
    if (withImu) {
      const input = this.#screen.element.querySelector<HTMLInputElement>(
        '[data-key="board-square"]',
      );
      const mm = boardSquareMm(input?.value ?? "");
      if (mm === null) {
        input?.focus();
        return;
      }
      // Left as it was, it keeps where it comes from.
      if (input?.value !== input?.defaultValue) this.dispatch({ type: "setBoardSquare", mm });
    }
    this.dispatch({ type: "startCalibration", withImu });
  }

  /** Save on the calibration page: the platforms write a file, the mock only lists it. */
  #saveCalibration(): void {
    const result = this.#state.calibrationResult;
    if (!result) return;
    const input = this.#screen.element.querySelector<HTMLInputElement>(".name input");
    const createdAt = this.#o.wall(this.#o.clock.now());
    this.dispatch({
      type: "calibrationSaved",
      calibration: {
        id: `c${createdAt}`,
        name: (input?.value ?? "").trim() || calibrationName(result, createdAt),
        createdAt,
        camera: camera(this.#state)?.id ?? "",
        errorPx: result.errorPx,
        ownErrorPx: result.ownErrorPx,
        values: result.values,
      },
    });
  }

  /**
   * The mock has no camera to see a board with: while calibrating, a view comes every
   * VIEW_EVERY ms, the board moving in between; while the phone is moved about the board stays in
   * view; and the result comes as soon as all that is over.
   */
  #simulateCalibration(now: number): void {
    const c = this.#state.calibrating;
    if (!c || !this.#o.simulateCalibration) return;
    if (c.computing) {
      const s = this.#state;
      const own = factoryValues(s);
      const wide = (camera(s)?.fovDeg ?? 0) > SIMULATED_WIDE_FROM;
      const intrinsics = own.intrinsics ?? SIMULATED_INTRINSICS;
      const imu =
        c.movingSince === null
          ? null
          : {
              ...SIMULATED_IMU,
              squareM: s.settings.boardSquareMm / 1000,
              phoneDiffDeg: own.transform ? SIMULATED_PHONE_DIFF_DEG : null,
            };
      this.dispatch({
        type: "calibrationComputed",
        result: {
          errorPx: 0.31,
          ownErrorPx: own.intrinsics ? 1.84 : null,
          // Every sixth view is kept out of the fit, to test it on.
          values: {
            ...(wide ? SIMULATED_WIDE : SIMULATED_NARROW),
            intrinsics: intrinsics.map((k, i) => k + (SIMULATED_SHIFT[i] ?? 0)),
            fitErrorPx: 0.27,
            views: c.views,
            testViews: Math.floor(c.views / 6),
            imu,
          },
          moved: imu !== null,
          imuProblem: null,
        },
      });
      return;
    }
    if (c.movingSince !== null) {
      if (c.sight === "none") {
        this.dispatch({ type: "calibrationProgress", views: c.views, sight: "seen" });
      }
      return;
    }
    const elapsed = now - c.startedAt;
    const views = Math.floor(elapsed / VIEW_EVERY);
    const sight =
      elapsed < VIEW_EVERY / 2 ? "none" : elapsed % VIEW_EVERY < VIEW_EVERY / 2 ? "seen" : "moving";
    if (views !== c.views || sight !== c.sight) {
      this.dispatch({ type: "calibrationProgress", views, sight });
    }
  }

  /** Behind an open page the feed frosts and darkens. */
  #backdropTarget(): { blur: number; dim: number } {
    const open = pageOpen(this.#state);
    return { blur: open ? 1 : 0, dim: open ? T.backdrop.dim : 0 };
  }

  /** Builds the glass renderer, or switches to the fallback where it can't run. */
  #startGlass(): void {
    this.#glass = GlassRenderer.create(this.#screen.canvas);
    // Without WebGL 2: the feed as an image and plain frosted drops (see glass.md).
    this.#screen.useFallback(!this.#glass);
    if (this.#glass) {
      this.#glass.resize(this.#viewport.width, this.#viewport.height, this.#o.pixelRatio());
    } else {
      console.warn("The glass can't be drawn here: using the simpler fallback.");
    }
  }

  #pushHistory(): void {
    if (!this.#o.history || this.#historyEntry) return;
    history.pushState({ recordingAppPage: true }, "");
    this.#historyEntry = true;
  }

  #resize(v: Viewport): void {
    this.#viewport = v;
    this.#screen.element.style.width = `${v.width}px`;
    this.#screen.element.style.height = `${v.height}px`;
    this.#screen.resize(v);
    this.#glass?.resize(v.width, v.height, this.#o.pixelRatio());
  }

  #frame(now: number): void {
    // A long pause (a background tab) shouldn't fling the springs.
    const dt = Math.min(100, Math.max(0, now - this.#last));
    this.#last = now;
    this.dispatch({ type: "tick" });
    this.#simulateCalibration(now);

    const v = this.#o.viewport();
    if (
      v.width !== this.#viewport.width ||
      v.height !== this.#viewport.height ||
      JSON.stringify(v.safe) !== JSON.stringify(this.#viewport.safe)
    ) {
      this.#resize(v);
    }
    this.#glass?.resize(v.width, v.height, this.#o.pixelRatio());

    const s = this.#state;
    const still = this.#o.reducedMotion();
    this.#stage.step(
      dt,
      layout(s, v, layoutTokens()),
      this.#backdropTarget(),
      stageTokens(),
      still,
    );

    if (this.drawing) this.#draw(now);
    this.#screen.frame(s, this.#stage, now, still);
  }

  /**
   * Whether frames draw the glass. Capture mode turns it off while it fast-forwards to the moment
   * of a still, which saves the GPU from drawing frames nobody sees, then calls draw().
   */
  drawing = true;

  /** Draws the glass for the current state of the motion, without advancing it. */
  draw(): void {
    this.#draw(this.#last);
  }

  #draw(now: number): void {
    const feed = this.#o.feeds.get(this.#feed);
    if (!feed) return;
    const cameraOn = this.#state.permissions.camera === "granted" && camera(this.#state) !== null;
    const used = camera(this.#state);
    const zoom = used ? viewZoom(used, this.#state.measurements.cameras) : 1;
    const rect = feedRect(
      feed,
      this.#viewport,
      now,
      this.#o.reducedMotion(),
      zoom,
      this.#state.calibrating !== null,
    );
    this.#screen.placeFeed(rect);
    if (!this.#glass) {
      this.#screen.fallbackFrame(cameraOn ? { url: feed.url, rect } : null, this.#stage.backdrop);
      return;
    }
    this.#glass.draw({
      feed: cameraOn ? feed.image : null,
      feedChanged: false,
      feedRect: rect,
      drops: [
        this.#stage.drop("status"),
        this.#stage.drop("recordings"),
        this.#stage.drop("shutter"),
        this.#stage.drop("settings"),
      ],
      backdrop: this.#stage.backdrop,
    });
  }
}
