/** Token bundles for the core modules, which take their numbers as arguments. */

import type { LayoutTokens } from "../../core/layout.ts";
import type { StageTokens } from "../../core/stage.ts";
import type { Timing } from "../../core/state.ts";
import { T } from "../../tokens/index.ts";

export const layoutTokens = (): LayoutTokens => ({
  drop: T.size.drop,
  recordingPill: T.size.recordingPill,
  edge: T.space.edge,
});

export const stageTokens = (): StageTokens => ({
  spring: T.motion.dropSpring,
  backdropTimeConstant: T.motion.backdropTimeConstant,
});

export const timing = (): Timing => ({
  closeDuration: T.motion.pageClose,
  cardAutoDismiss: T.motion.card.autoDismiss,
  undoWindow: T.motion.recordings.undoWindow,
  reofferAfter: T.motion.pairing.reofferAfter,
  confirmWithin: T.motion.pairing.confirmWithin,
  allowWithin: T.motion.pairing.allowWithin,
  openedOfferFor: T.motion.pairing.openedOfferFor,
});
