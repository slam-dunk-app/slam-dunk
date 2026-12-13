/**
 * Draws the app icon as SVG from its settings (../../app-icon/settings.json).
 *
 * The icon is a trajectory drawn as an S, the S of SLAM: a trail that fades in
 * from where the phone started and ends in a dot, the camera now. It uses the
 * hub viewer's colours (trajectory blue, white camera). Everything sits on
 * Android's adaptive-icon canvas of 108 units; launchers show the inner 72.
 * Everything is plain SVG text, so it runs anywhere; export.ts renders it to PNG
 * in Chromium.
 */

export type Theme = "dark" | "light";

/** Settings for one theme: dark is the graphite icon, light the warm-light one. */
export interface ThemeSettings {
  /** The background's vertical gradient, top colour then bottom colour. */
  background: [string, string];
  /** The trail's colour. */
  trail: string;
  /** The head's colour, the camera at the trail's end. */
  head: string;
}

export interface Settings {
  trail: {
    /** The trail as an SVG path on the 108-unit canvas, from start to head. */
    path: string;
    width: number;
    /** Opacity where the trail starts; it rises to full along the way. */
    fadeFrom: number;
    /** How far from start to head (0 to 1) the trail reaches full opacity. */
    fadeUntil: number;
  };
  /** The dot at the trail's end. */
  head: { x: number; y: number; radius: number };
  themes: Record<Theme, ThemeSettings>;
}

const f2 = (x: number): string => x.toFixed(2);

/** Ids must be unique within a page that inlines several icons. */
let uid = 0;

/** The first and last point of a path made of absolute commands. */
function ends(path: string): [[number, number], [number, number]] {
  const n = path.match(/-?\d*\.?\d+/g)?.map(Number) ?? [];
  const [x0, y0] = n;
  const [x1, y1] = n.slice(-2);
  if (n.length < 4 || x0 === undefined || y0 === undefined || x1 === undefined || y1 === undefined)
    throw new Error(`trail.path has too few points: ${path}`);
  return [
    [x0, y0],
    [x1, y1],
  ];
}

/** The trail and head, in the given colours. */
function drawing(P: string, s: Settings, trail: string, head: string): [string, string] {
  const [[x0, y0], [x1, y1]] = ends(s.trail.path);
  const defs =
    `<linearGradient id="${P}fade" gradientUnits="userSpaceOnUse" x1="${f2(x0)}" y1="${f2(y0)}" x2="${f2(x1)}" y2="${f2(y1)}">` +
    `<stop offset="0" stop-color="${trail}" stop-opacity="${s.trail.fadeFrom}"/>` +
    `<stop offset="${s.trail.fadeUntil}" stop-color="${trail}"/></linearGradient>`;
  const body =
    `<path d="${s.trail.path}" fill="none" stroke="url(#${P}fade)" stroke-width="${s.trail.width}" stroke-linecap="round" stroke-linejoin="round"/>` +
    `<circle cx="${s.head.x}" cy="${s.head.y}" r="${s.head.radius}" fill="${head}"/>`;
  return [defs, body];
}

const svg = (defs: string, body: string): string =>
  `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><defs>${defs}</defs>${body}</svg>`;

const backgroundGradient = (P: string, [b0, b1]: [string, string]): string =>
  `<linearGradient id="${P}bg" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="${b0}"/><stop offset="1" stop-color="${b1}"/></linearGradient>`;

/** The icon for a theme, with its background or (background: false) as a bare mark. */
export function icon(s: Settings, theme: Theme, { background = true } = {}): string {
  const P = `s${uid++}`;
  const t = s.themes[theme];
  const [defs, body] = drawing(P, s, t.trail, t.head);
  if (!background) return svg(defs, body);
  return svg(
    backgroundGradient(P, t.background) + defs,
    `<rect width="108" height="108" fill="url(#${P}bg)"/>` + body,
  );
}

/**
 * The one-colour version (white on transparent): Android's themed icons and iOS's
 * tinted icons use only its alpha, so the trail keeps its fade.
 */
export function monochrome(s: Settings): string {
  const P = `m${uid++}`;
  const [defs, body] = drawing(P, s, "#fff", "#fff");
  return svg(defs, body);
}

/** The background alone: Android's adaptive-icon background layer. */
export function background(s: Settings, theme: Theme): string {
  const P = `b${uid++}`;
  return svg(
    backgroundGradient(P, s.themes[theme].background),
    `<rect width="108" height="108" fill="url(#${P}bg)"/>`,
  );
}

/** Crops a drawing to the inner 72 units, the part launchers show. */
export const visible = (svgText: string): string =>
  svgText.replace('viewBox="0 0 108 108"', 'viewBox="18 18 72 72"');

/** Every SVG the icon is made of, by name. The same settings always give the same text. */
export function variants(s: Settings): {
  iconDark: string;
  iconLight: string;
  markDark: string;
  markLight: string;
  monochrome: string;
  backgroundDark: string;
  favicon: string;
} {
  uid = 0;
  const markDark = icon(s, "dark", { background: false });
  const markLight = icon(s, "light", { background: false });
  const inner = (x: string): string => x.replace(/^<svg[^>]*>/, "").replace(/<\/svg>$/, "");
  return {
    iconDark: icon(s, "dark"),
    iconLight: icon(s, "light"),
    markDark,
    markLight,
    monochrome: monochrome(s),
    backgroundDark: background(s, "dark"),
    // Both marks in one file, switched by the browser's colour scheme.
    favicon:
      `<svg xmlns="http://www.w3.org/2000/svg" viewBox="18 18 72 72"><style>` +
      `.d{display:none}@media (prefers-color-scheme:dark){.l{display:none}.d{display:inline}}</style>` +
      `<g class="l">${inner(markLight)}</g><g class="d">${inner(markDark)}</g></svg>`,
  };
}
