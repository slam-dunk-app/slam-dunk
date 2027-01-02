/**
 * Turns the tokens into CSS custom properties, so styles.css holds no design values of its own.
 */

import type { Shadow, Typography } from "../../tokens/dtcg.ts";
import { T } from "../../tokens/index.ts";

/** CSS for the "system-ui" font family: the platform's UI font. */
const fontStack = (family: string): string =>
  family === "system-ui"
    ? 'system-ui, -apple-system, "SF Pro Text", Roboto, "Segoe UI", sans-serif'
    : family;

/** "#rrggbbaa" → "rgb(r g b / a)". */
export function css(hex: string): string {
  const n = Number.parseInt(hex.slice(1), 16) >>> 0;
  const a = Math.round(((n & 255) / 255) * 1000) / 1000;
  return `rgb(${n >>> 24} ${(n >>> 16) & 255} ${(n >>> 8) & 255} / ${a})`;
}

const shadow = (s: Shadow) => `${s.offsetX}px ${s.offsetY}px ${s.blur}px ${css(s.color)}`;
const font = (t: Typography) =>
  `${t.fontWeight} ${t.fontSize}px/${t.lineHeight} ${fontStack(t.fontFamily)}`;

const px = (n: number) => `${n}px`;

/** The custom properties, by name. */
export function themeProperties(): Record<string, string> {
  const vars: Record<string, string> = {};
  for (const [name, value] of Object.entries(T.color)) vars[`--color-${kebab(name)}`] = css(value);
  for (const [name, t] of Object.entries(T.type)) {
    vars[`--font-${kebab(name)}`] = font(t);
    vars[`--tracking-${kebab(name)}`] = px(t.letterSpacing);
  }
  vars["--font-ui"] = fontStack(T.font.ui);

  const s = T.size;
  Object.assign(vars, {
    "--size-icon": px(s.icon.drop),
    "--size-icon-action": px(s.icon.action),
    "--size-icon-stroke": String(s.icon.dropStroke),
    "--size-status-dot": px(s.statusDot),
    "--size-status-mark": px(s.statusMark),
    "--size-badge": px(s.badge),
    "--size-divider": px(s.divider),
    "--size-switch-width": px(s.switch.width),
    "--size-switch-height": px(s.switch.height),
    "--size-switch-outline": px(s.switch.outline),
    "--size-segmented-height": px(s.segmented.height),
    "--size-segmented-inset": px(s.segmented.inset),
    "--size-segmented-outline": px(s.segmented.outline),
    "--size-segmented-row": px(s.segmented.row),
    "--size-thumbnail": px(s.thumbnail),
    "--size-radio": px(s.radio),
    "--size-radio-dot": px(s.radioDot),
    "--size-coverage-dot-taken": px(s.coverageDotTaken),
    "--size-coverage-dot-seen": px(s.coverageDotSeen),
    "--size-row-min-height": px(s.rowMinHeight),
    "--size-row-icon-column": px(s.rowIconColumn),
    "--size-capability-height": px(s.capabilityHeight),
    "--size-card-min-height": px(s.cardMinHeight),
    "--size-dismiss-target": px(s.dismissTarget),
    "--size-timer-dot": px(s.timer.dot),
    "--size-timer-gap": px(s.timer.gap),
    "--size-timer-inset": px(s.timer.inset),
    "--size-touch-target": px(s.touchTarget),
    "--size-focus-ring": px(s.focusRing),
    "--size-focus-ring-offset": px(s.focusRingOffset),
  });

  const sp = T.space;
  Object.assign(vars, {
    "--space-card-side": px(sp.card.side),
    "--space-card-gap": px(sp.card.gap),
    "--space-card-padding-start": px(sp.card.paddingStart),
    "--space-card-padding-end": px(sp.card.paddingEnd),
    "--space-card-padding-vertical": px(sp.card.paddingVertical),
    "--space-page-side": px(sp.page.side),
    "--space-page-bottom": px(sp.page.bottom),
    "--space-page-title-gap": px(sp.page.titleGap),
    "--space-page-pin-gap": px(sp.page.pinGap),
    "--space-page-pins-bottom": px(sp.page.pinsBottom),
    "--space-page-row-gap": px(sp.page.rowGap),
    "--space-page-mark-gap": px(sp.page.markGap),
    "--space-page-actions-gap": px(sp.page.actionsGap),
    "--space-page-actions-top": px(sp.page.actionsTop),
    "--space-page-section-gap": px(sp.page.sectionGap),
    "--space-page-header-gap": px(sp.page.headerGap),
    "--space-page-capability-gap": px(sp.page.capabilityGap),
    "--space-page-capabilities-bottom": px(sp.page.capabilitiesBottom),
    "--space-button-padding-vertical": px(sp.button.paddingVertical),
    "--space-button-padding-horizontal": px(sp.button.paddingHorizontal),
    "--space-button-icon-gap": px(sp.button.iconGap),
    "--space-feed-message-padding": px(sp.feedMessage.padding),
    "--space-feed-message-gap": px(sp.feedMessage.gap),
    "--space-feed-message-button-vertical": px(sp.feedMessage.buttonPaddingVertical),
    "--space-feed-message-button-horizontal": px(sp.feedMessage.buttonPaddingHorizontal),
    "--space-recording-row": px(sp.recordingRow),
    "--space-row-padding-vertical": px(sp.rowPaddingVertical),
    "--space-row-highlight-outset": px(sp.rowHighlightOutset),
    "--space-row-highlight-inset": px(sp.rowHighlightInset),
    "--space-status-dot-right": px(sp.statusDotRight),
    "--space-status-dot-top": px(sp.statusDotTop),
    "--space-segmented-above": px(sp.segmented.above),
    "--space-segmented-below": px(sp.segmented.below),
    "--space-segmented-end": px(sp.segmented.end),
  });

  Object.assign(vars, {
    "--radius-card": px(T.radius.card),
    "--radius-thumbnail": px(T.radius.thumbnail),
    "--radius-row": px(T.radius.row),
    "--press-scale": String(T.motion.pressScale),
    "--radius-full": px(T.radius.full),
    "--shadow-icon": `drop-shadow(${shadow(T.shadow.icon)})`,
    "--shadow-text": shadow(T.shadow.text),
    "--shadow-card": shadow(T.shadow.card),
    "--shadow-pinned-card": shadow(T.shadow.pinnedCard),
    "--opacity-disabled-row": String(T.opacity.disabledRow),
    "--opacity-coverage-dot": String(T.opacity.coverageDot),
    "--opacity-unavailable-segment": String(T.opacity.unavailableSegment),
    "--glass-tint": String(T.glass.tint),
    "--glass-frost-blur": px(T.glass.frostBlur),
    "--glass-rim": String(T.glass.highlightBase + T.glass.fillLight.strength),
    "--glass-shadow": `0 ${px(T.glass.shadowOffset)} ${px(T.glass.shadowOuter)} rgb(0 0 0 / ${T.glass.shadowStrength})`,
  });
  return vars;
}

const kebab = (name: string) => name.replace(/[A-Z]/g, (c) => `-${c.toLowerCase()}`);

export function applyTheme(root: HTMLElement): void {
  for (const [name, value] of Object.entries(themeProperties()))
    root.style.setProperty(name, value);
}
