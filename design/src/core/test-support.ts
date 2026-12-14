/** Shared by the core tests: the scenario fixtures and a context to run events in. */

import document from "../../scenarios.json" with { type: "json" };
import { initialState, type Scenarios, type StateSpec } from "../scenarios/index.ts";
import { T } from "../tokens/index.ts";
import type { AppEvent, AppState, Context } from "./state.ts";
import { update } from "./state.ts";

export const scenarios = document as Scenarios;

export const state = (spec: StateSpec = {}, now = 0): AppState =>
  initialState(scenarios, spec, now);

export const context = (now: number): Context => ({
  now,
  wall: Date.parse(scenarios.now) + now,
  thumbnail: { feed: "bright", x: 0.5, y: 0.5, zoom: 2.4 },
  timing: {
    closeDuration: T.motion.pageClose,
    cardAutoDismiss: T.motion.card.autoDismiss,
    undoWindow: T.motion.recordings.undoWindow,
    reofferAfter: T.motion.pairing.reofferAfter,
    confirmWithin: T.motion.pairing.confirmWithin,
    allowWithin: T.motion.pairing.allowWithin,
    openedOfferFor: T.motion.pairing.openedOfferFor,
  },
});

/** Runs events at the given times (ms), each followed by a tick. */
export function run(s: AppState, events: readonly [number, AppEvent][]): AppState {
  return events.reduce((acc, [at, e]) => {
    const ctx = context(at);
    return update(update(acc, e, ctx), { type: "tick" }, ctx);
  }, s);
}
