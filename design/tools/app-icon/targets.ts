/**
 * Every PNG the app icon is rendered to: where it goes, from which drawing, at which
 * size. export.ts renders them; the test checks that each exists with that size and
 * alpha. Paths are relative to app-icon/ ("icon") or to the Android app's res/ ("res").
 */

export type Drawing =
  | "iconDark" // the graphite icon, whole 108-unit canvas
  | "iconDarkVisible" // the graphite icon, cropped to the visible 72 units
  | "iconLightVisible"
  | "markDark" // no background, whole canvas
  | "markDarkVisible"
  | "markLightVisible"
  | "monochrome"
  | "backgroundDark"
  | "backgroundDarkVisible";

export interface Target {
  root: "icon" | "res";
  path: string;
  drawing: Drawing;
  size: number;
  /** Cut to a circle, with transparent corners. */
  round?: boolean;
  /** No alpha channel in the file. */
  opaque?: boolean;
}

const targets: Target[] = [];
const add = (t: Target): void => {
  targets.push(t);
};

// Web: favicons and manifest icons round; the apple-touch icon square and opaque
// (iOS rounds it); the maskable icon is the whole canvas, so the drawing sits well
// inside the 80 % safe circle.
for (const size of [16, 32, 48])
  add({
    root: "icon",
    path: `png/web/favicon-${size}.png`,
    drawing: "iconDarkVisible",
    size,
    round: true,
  });
add({
  root: "icon",
  path: "png/web/apple-touch-icon.png",
  drawing: "iconDarkVisible",
  size: 180,
  opaque: true,
});
for (const size of [192, 512])
  add({
    root: "icon",
    path: `png/web/icon-${size}.png`,
    drawing: "iconDarkVisible",
    size,
    round: true,
  });
add({
  root: "icon",
  path: "png/web/icon-maskable-512.png",
  drawing: "iconDark",
  size: 512,
  opaque: true,
});

// iOS: the layers for Icon Composer (an opaque, full-bleed background and the
// foreground on transparent; the system masks, lights, and derives the dark and
// tinted variants), and the whole icon as one opaque image, for a plain asset catalog.
add({
  root: "icon",
  path: "png/ios/background-1024.png",
  drawing: "backgroundDarkVisible",
  size: 1024,
  opaque: true,
});
add({ root: "icon", path: "png/ios/foreground-1024.png", drawing: "markDarkVisible", size: 1024 });
add({
  root: "icon",
  path: "png/ios/app-icon-1024.png",
  drawing: "iconDarkVisible",
  size: 1024,
  opaque: true,
});

// Google Play listing: square and opaque; Play rounds it.
add({
  root: "icon",
  path: "png/play-store-512.png",
  drawing: "iconDarkVisible",
  size: 512,
  opaque: true,
});

// General use: round icons and marks.
for (const size of [256, 512, 1024]) {
  add({
    root: "icon",
    path: `png/icon-graphite-${size}.png`,
    drawing: "iconDarkVisible",
    size,
    round: true,
  });
  add({
    root: "icon",
    path: `png/icon-light-${size}.png`,
    drawing: "iconLightVisible",
    size,
    round: true,
  });
  add({ root: "icon", path: `png/mark-dark-${size}.png`, drawing: "markDarkVisible", size });
  add({ root: "icon", path: `png/mark-light-${size}.png`, drawing: "markLightVisible", size });
}

// Android: the adaptive icon's three layers on the whole 108 dp canvas, per density.
for (const [density, scale] of [
  ["mdpi", 1],
  ["hdpi", 1.5],
  ["xhdpi", 2],
  ["xxhdpi", 3],
  ["xxxhdpi", 4],
] as const) {
  const size = Math.round(108 * scale);
  const dir = `mipmap-${density}`;
  add({
    root: "res",
    path: `${dir}/ic_launcher_background.png`,
    drawing: "backgroundDark",
    size,
    opaque: true,
  });
  add({ root: "res", path: `${dir}/ic_launcher_foreground.png`, drawing: "markDark", size });
  add({ root: "res", path: `${dir}/ic_launcher_monochrome.png`, drawing: "monochrome", size });
}

export const TARGETS: readonly Target[] = targets;
