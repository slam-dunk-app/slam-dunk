/**
 * The design tokens, typed, as the mock uses them.
 *
 * This file plays the part that the generated Tokens.kt and Tokens.swift play on Android and iOS:
 * it turns tokens.json into named constants. The web reads tokens.json directly, so nothing here
 * is generated. Token paths are checked by the compiler, values when the module loads.
 */

import document from "../../tokens.json" with { type: "json" };
import { resolveTokens, type TokenType, type ValueOf } from "./dtcg.ts";

/** Dot-separated paths of all tokens in tokens.json. */
type Paths<T, Prefix extends string = ""> = {
  [K in keyof T & string]: K extends `$${string}`
    ? never
    : T[K] extends { $value: unknown }
      ? `${Prefix}${K}`
      : Paths<T[K], `${Prefix}${K}.`>;
}[keyof T & string];

export type TokenPath = Paths<typeof document>;

const resolved = resolveTokens(document);
const used = new Set<string>();

function get<T extends TokenType>(type: T, path: TokenPath): ValueOf[T] {
  const token = resolved.get(path);
  if (!token) throw new Error(`Unknown token ${path}`);
  if (token.type !== type) throw new Error(`Token ${path} is a ${token.type}, not a ${type}`);
  used.add(path);
  return token.value as ValueOf[T];
}

const color = (p: TokenPath) => get("color", p);
const px = (p: TokenPath) => get("dimension", p);
const ms = (p: TokenPath) => get("duration", p);
const num = (p: TokenPath) => get("number", p);
const transition = (p: TokenPath) => get("transition", p);
const shadow = (p: TokenPath) => get("shadow", p);
const type = (p: TokenPath) => get("typography", p);

export const T = {
  color: {
    record: color("color.record"),
    healthy: color("color.status.healthy"),
    warning: color("color.status.warning"),
    error: color("color.status.error"),
    onWarning: color("color.status.onWarning"),
    onError: color("color.status.onError"),
    text: color("color.text.primary"),
    textSecondary: color("color.text.secondary"),
    textTertiary: color("color.text.tertiary"),
    textDanger: color("color.text.danger"),
    card: color("color.surface.card"),
    control: color("color.surface.control"),
    pressed: color("color.surface.pressed"),
    actionBackground: color("color.action.background"),
    actionForeground: color("color.action.foreground"),
    switchOutlineOff: color("color.switch.outlineOff"),
    switchKnobOff: color("color.switch.knobOff"),
    switchTrackOn: color("color.switch.trackOn"),
    switchKnobOn: color("color.switch.knobOn"),
    segmentedTrack: color("color.segmented.track"),
    segmentedThumb: color("color.segmented.thumb"),
    segmentedThumbText: color("color.segmented.thumbText"),
    segmentedOutline: color("color.segmented.outline"),
    divider: color("color.divider"),
    dismiss: color("color.icon.dismiss"),
    feedUnavailableTop: color("color.feed.unavailableTop"),
    feedUnavailableBottom: color("color.feed.unavailableBottom"),
    feedMessageIcon: color("color.feed.messageIcon"),
    feedMessageText: color("color.feed.messageText"),
    glassTint: color("color.glass.tint"),
  },
  font: {
    ui: get("fontFamily", "font.family.ui"),
  },
  type: {
    pageTitle: type("typography.pageTitle"),
    rowTitle: type("typography.rowTitle"),
    sectionTitle: type("typography.sectionTitle"),
    detail: type("typography.detail"),
    statusWord: type("typography.statusWord"),
    segment: type("typography.segment"),
    action: type("typography.action"),
    cardTitle: type("typography.cardTitle"),
    card: type("typography.card"),
    timer: type("typography.timer"),
    feedMessageTitle: type("typography.feedMessageTitle"),
    feedMessageBody: type("typography.feedMessageBody"),
    feedMessageAction: type("typography.feedMessageAction"),
  },
  size: {
    drop: {
      status: px("size.drop.status"),
      side: px("size.drop.side"),
      shutter: px("size.drop.shutter"),
      close: px("size.drop.close"),
      merged: px("size.drop.merged"),
      hidden: px("size.drop.hidden"),
    },
    recordingPill: {
      width: px("size.recordingPill.width"),
      height: px("size.recordingPill.height"),
    },
    shutterDisc: {
      idle: px("size.shutterDisc.idle"),
      stop: px("size.shutterDisc.stop"),
      stopRadius: px("size.shutterDisc.stopRadius"),
      stopInset: px("size.shutterDisc.stopInset"),
    },
    timer: {
      inset: px("size.timer.inset"),
      dot: px("size.timer.dot"),
      gap: px("size.timer.gap"),
    },
    icon: {
      drop: px("size.icon.drop"),
      dropStroke: px("size.icon.dropStroke"),
      action: px("size.icon.action"),
      link: px("size.icon.link"),
      check: px("size.icon.check"),
      checkStroke: px("size.icon.checkStroke"),
      badge: px("size.icon.badge"),
      badgeStroke: px("size.icon.badgeStroke"),
      dismiss: px("size.icon.dismiss"),
      dismissStroke: px("size.icon.dismissStroke"),
      feedMessage: px("size.icon.feedMessage"),
      feedMessageStroke: px("size.icon.feedMessageStroke"),
      capability: px("size.icon.capability"),
      capabilityStroke: px("size.icon.capabilityStroke"),
    },
    statusDot: px("size.statusDot"),
    statusMark: px("size.statusMark"),
    badge: px("size.badge"),
    divider: px("size.divider"),
    switch: {
      width: px("size.switch.width"),
      height: px("size.switch.height"),
      outline: px("size.switch.outline"),
      knobOff: px("size.switch.knobOff"),
      knobOn: px("size.switch.knobOn"),
    },
    segmented: {
      height: px("size.segmented.height"),
      inset: px("size.segmented.inset"),
      outline: px("size.segmented.outline"),
      row: px("size.segmented.row"),
    },
    thumbnail: px("size.thumbnail"),
    radio: px("size.radio.ring"),
    radioDot: px("size.radio.dot"),
    coverageDotTaken: px("size.coverageDot.taken"),
    coverageDotSeen: px("size.coverageDot.seen"),
    rowMinHeight: px("size.row.minHeight"),
    rowIconColumn: px("size.row.iconColumn"),
    capabilityHeight: px("size.row.capabilityHeight"),
    cardMinHeight: px("size.cardMinHeight"),
    dismissTarget: px("size.dismissTarget"),
    touchTarget: px("size.touchTarget"),
    focusRing: px("size.focusRing.width"),
    focusRingOffset: px("size.focusRing.offset"),
  },
  space: {
    edge: {
      top: px("space.edge.top"),
      side: px("space.edge.side"),
      bottom: px("space.edge.bottom"),
      bottomSide: px("space.edge.bottomSide"),
    },
    card: {
      side: px("space.card.side"),
      belowStatus: px("space.card.belowStatus"),
      gap: px("space.card.gap"),
      paddingStart: px("space.card.paddingStart"),
      paddingEnd: px("space.card.paddingEnd"),
      paddingVertical: px("space.card.paddingVertical"),
    },
    page: {
      belowClose: px("space.page.belowClose"),
      side: px("space.page.side"),
      bottom: px("space.page.bottom"),
      titleGap: px("space.page.titleGap"),
      pinGap: px("space.page.pinGap"),
      pinsBottom: px("space.page.pinsBottom"),
      rowGap: px("space.page.rowGap"),
      markGap: px("space.page.markGap"),
      actionsGap: px("space.page.actionsGap"),
      actionsTop: px("space.page.actionsTop"),
      sectionGap: px("space.page.sectionGap"),
      headerGap: px("space.page.headerGap"),
      capabilityGap: px("space.page.capabilityGap"),
      capabilitiesBottom: px("space.page.capabilitiesBottom"),
    },
    button: {
      paddingVertical: px("space.button.paddingVertical"),
      paddingHorizontal: px("space.button.paddingHorizontal"),
      iconGap: px("space.button.iconGap"),
    },
    feedMessage: {
      padding: px("space.feedMessage.padding"),
      gap: px("space.feedMessage.gap"),
      buttonPaddingVertical: px("space.feedMessage.buttonPaddingVertical"),
      buttonPaddingHorizontal: px("space.feedMessage.buttonPaddingHorizontal"),
    },
    switchKnobOff: px("space.switchKnobOff"),
    switchKnobOn: px("space.switchKnobOn"),
    recordingRow: px("space.recordingRow"),
    rowPaddingVertical: px("space.row.paddingVertical"),
    rowHighlightOutset: px("space.row.highlightOutset"),
    rowHighlightInset: px("space.row.highlightInset"),
    rowSwipeGap: px("space.row.swipeGap"),
    statusDotRight: px("space.statusDot.right"),
    statusDotTop: px("space.statusDot.top"),
    segmented: {
      above: px("space.segmented.above"),
      below: px("space.segmented.below"),
      end: px("space.segmented.end"),
    },
  },
  radius: {
    card: px("radius.card"),
    thumbnail: px("radius.thumbnail"),
    row: px("radius.row"),
    full: px("radius.full"),
  },
  shadow: {
    icon: shadow("shadow.icon"),
    text: shadow("shadow.text"),
    card: shadow("shadow.card"),
    pinnedCard: shadow("shadow.pinnedCard"),
  },
  opacity: {
    disabledRow: num("opacity.disabledRow"),
    unavailableSegment: num("opacity.unavailableSegment"),
    disabledShutter: num("opacity.disabledShutter"),
    dropIconVisible: num("opacity.dropIconVisible"),
    dropIconHidden: num("opacity.dropIconHidden"),
    coverageDot: num("opacity.coverageDot"),
    blinkDim: num("opacity.blinkDim"),
  },
  glass: {
    frost: num("glass.frost"),
    tint: num("glass.tint"),
    lift: num("glass.lift"),
    frostBlur: px("glass.frostBlur"),
    refraction: px("glass.refraction"),
    refractionBand: px("glass.refractionBand"),
    merge: px("glass.merge"),
    antialias: px("glass.antialias"),
    shadowOffset: px("glass.shadowOffset"),
    shadowInner: px("glass.shadowInner"),
    shadowOuter: px("glass.shadowOuter"),
    shadowStrength: num("glass.shadowStrength"),
    rimWidth: px("glass.rimWidth"),
    rimStrength: num("glass.rimStrength"),
    highlightWidth: px("glass.highlightWidth"),
    highlightInner: px("glass.highlightInner"),
    highlightBase: num("glass.highlightBase"),
    keyLight: {
      x: num("glass.keyLight.x"),
      y: num("glass.keyLight.y"),
      strength: num("glass.keyLight.strength"),
      exponent: num("glass.keyLight.exponent"),
    },
    fillLight: {
      strength: num("glass.fillLight.strength"),
      exponent: num("glass.fillLight.exponent"),
    },
  },
  backdrop: {
    blur: px("backdrop.blur"),
    dim: num("backdrop.dim"),
  },
  motion: {
    dropSpring: {
      stiffness: num("motion.spring.drop.stiffness"),
      dampingRatio: num("motion.spring.drop.dampingRatio"),
    },
    backdropTimeConstant: ms("motion.backdrop.timeConstant"),
    pageContentIn: transition("motion.page.contentIn"),
    pageClose: ms("motion.page.closeDuration"),
    card: {
      fadeIn: transition("motion.card.fadeIn"),
      moveIn: transition("motion.card.moveIn"),
      fadeOut: transition("motion.card.fadeOut"),
      moveOut: transition("motion.card.moveOut"),
      offset: px("motion.card.offset"),
      scale: num("motion.card.scale"),
      autoDismiss: ms("motion.card.autoDismiss"),
    },
    switchKnob: transition("motion.switch.knob"),
    switchColor: transition("motion.switch.color"),
    segmentedThumb: transition("motion.segmented.thumb"),
    feedMessageFade: transition("motion.feedMessage.fade"),
    blinkPeriod: ms("motion.blink.period"),
    rowSpring: {
      stiffness: num("motion.spring.row.stiffness"),
      dampingRatio: num("motion.spring.row.dampingRatio"),
    },
    popSpring: {
      stiffness: num("motion.spring.pop.stiffness"),
      dampingRatio: num("motion.spring.pop.dampingRatio"),
    },
    recordings: {
      rowIn: transition("motion.recordings.rowIn"),
      rowInOffset: px("motion.recordings.rowInOffset"),
      stagger: ms("motion.recordings.stagger"),
      undoWindow: ms("motion.recordings.undoWindow"),
    },
    pairing: {
      reofferAfter: ms("motion.pairing.reofferAfter"),
      confirmWithin: ms("motion.pairing.confirmWithin"),
      allowWithin: ms("motion.pairing.allowWithin"),
      openedOfferFor: ms("motion.pairing.openedOfferFor"),
    },
    pressScale: num("motion.press.scale"),
  },
  gesture: {
    deleteThreshold: num("gesture.deleteThreshold"),
    flickVelocity: num("gesture.flickVelocity"),
    flickMinimum: num("gesture.flickMinimum"),
    resistance: num("gesture.resistance"),
    idleOpacity: num("gesture.idleOpacity"),
    armedIconScale: num("gesture.armedIconScale"),
  },
} as const;

/** Paths of tokens in tokens.json that nothing above reads. Should be empty. */
export function unusedTokens(): string[] {
  return [...resolved.keys()].filter((path) => !used.has(path));
}
