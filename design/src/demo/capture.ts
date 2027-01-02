/**
 * Capture mode (?capture): the bare app at the scenarios' device size, on a clock that only moves
 * when told to. tools/capture.ts drives it through `window.designMock` to take stills and videos.
 */

import type { Action, StateSpec } from "../scenarios/index.ts";
import "../scenarios/mock-api.ts";
import {
  cameraSet,
  codeLaptop,
  DEFAULT_FEED,
  deviceViewport,
  initialState,
  SETTLE,
} from "../scenarios/index.ts";
import { App } from "../render/app.ts";
import { ManualClock } from "../render/clock.ts";
import { loadFeeds } from "../render/feed.ts";
import { h } from "../render/ui/dom.ts";
import { FEEDS } from "./feeds.ts";
import { scenarioEpoch, scenarios } from "./shared.ts";

const FRAME = 1000 / 60;
const feeds = await loadFeeds(FEEDS);
const viewport = deviceViewport(scenarios);
const container = h("div", { class: "capture" });
document.body.style.margin = "0";
document.body.style.background = "#000";
document.body.append(container);

let app: App | null = null;
let clock = new ManualClock();
let pending: Action[] = [];

function run(action: Action, target: App): void {
  switch (action.event) {
    case "tap":
      target.tap(action.target);
      break;
    case "back":
      target.dispatch({ type: "back" });
      break;
    case "permissions":
      target.dispatch({ type: "permissionsChanged", permissions: action.set });
      break;
    case "storageFull":
      target.dispatch({ type: "storageFull" });
      break;
    case "calibrationFailed":
      target.dispatch({ type: "calibrationComputed", result: null });
      break;
    case "importFailed":
      target.dispatch({ type: "importFailed" });
      break;
    case "frameRates":
      target.dispatch({ type: "frameRatesChanged", frameRates: action.set });
      break;
    case "cameras":
      target.dispatch({ type: "camerasChanged", cameras: cameraSet(scenarios, action.set) });
      break;
    case "code":
      target.dispatch({ type: "codeSeen", laptop: codeLaptop(target.state, action.laptop) });
      break;
    case "connect": {
      const { id } = codeLaptop(target.state, action.laptop);
      const laptops = [{ id, connected: true, lastSeen: Date.parse(scenarios.now) }];
      target.dispatch({ type: "laptopsChanged", laptops });
      break;
    }
  }
}

function start(kind: "still" | "video", name: string): void {
  const list = kind === "still" ? scenarios.stills : scenarios.videos;
  const scenario = list.find((s) => s.name === name);
  if (!scenario) throw new Error(`No ${kind} named ${name}`);
  app?.destroy();
  clock = new ManualClock(0);
  const spec: StateSpec = scenario.state;
  app = new App({
    container,
    clock,
    feeds,
    feed: spec.feed ?? DEFAULT_FEED,
    state: initialState(scenarios, spec, 0),
    viewport: () => viewport,
    reducedMotion: () => false,
    wall: (now) => scenarioEpoch + now,
    pixelRatio: () => devicePixelRatio,
    history: false,
  });
  pending = [...(scenario.actions ?? [])];
}

function advanceTo(ms: number, drawEveryFrame: boolean): void {
  const target = app;
  if (!target) throw new Error("No scenario started");
  target.drawing = drawEveryFrame;
  for (;;) {
    // Actions run on the first frame at or after their time; their effect shows from the next.
    while (pending[0] && pending[0].at <= clock.now() + 1e-6) {
      const action = pending.shift();
      if (action) run(action, target);
    }
    if (clock.now() >= ms - 1e-6) break;
    clock.advance(Math.min(FRAME, ms - clock.now()), FRAME);
  }
  target.drawing = true;
  if (!drawEveryFrame) target.draw();
}

window.designMock = {
  stills: scenarios.stills.map((s) => ({ name: s.name, at: s.at ?? SETTLE })),
  videos: scenarios.videos.map((v) => ({ name: v.name, duration: v.duration })),
  start,
  advanceTo,
};
document.documentElement.dataset.ready = "";
