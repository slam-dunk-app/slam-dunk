/**
 * Draws the app icon as SVG from its settings (../../app-icon/settings.json).
 *
 * The icon is a camera lens with one ring in orbit, on Android's adaptive-icon
 * canvas of 108 units; launchers show the inner 72. Everything is plain SVG text,
 * so it runs anywhere; export.ts renders it to PNG in Chromium.
 */

export type Theme = "dark" | "light";

/** Settings for one theme: dark is the graphite icon, light the warm-light one. */
export interface ThemeSettings {
  /** The background's radial gradient, centre colour then edge colour. */
  background: [string, string];
  /** The ring's colour. */
  ring: string;
  /** The ring's width, relative to ring.width: a dark ring on light looks thinner. */
  weight: number;
  /** Glow in the ring's colour, 0 to 1 (its blur is ring.glowSize). */
  glow: number;
  /** A white glow around the ring that lifts it off the dark lens, 0 to 1 (blur: ring.glowSize). */
  halo: number;
  /** A soft-edged gap cut into the lens where the ring crosses it in front, in units; 0 for none. */
  gap: number;
  /** The ring mirrored in the lens glass, as a soft light band above it, 0 to 1. */
  reflection: number;
  /** A bright lower edge on the lens rim, where the ring passes, 0 to 1. */
  rimLight: number;
}

export interface Settings {
  /** Size of the whole drawing on the canvas; 0.74 keeps it inside the 66-unit safe zone. */
  scale: number;
  lens: {
    radius: number;
    /** Strength of the lens's highlights and reflections, 1 as designed. */
    reflections: number;
  };
  dot: { radius: number; glow: number; glowRadius: number };
  ring: {
    /** Semi-major axis of the ring, in units. */
    radius: number;
    /** Semi-minor over semi-major axis: how much of the ring's back you see. */
    openness: number;
    /** Tilt in degrees; negative rises to the right. */
    angle: number;
    width: number;
    /** Thinner behind, thicker in front: the width varies by ± this fraction. */
    taper: number;
    /** Dimmer behind, full in front: the back's opacity is 1 - fade. */
    fade: number;
    glowSize: number;
    /** How far above the ring its reflection in the lens sits, in units. */
    reflectionOffset: number;
  };
  /** The one-colour version cuts the lens where the ring crosses; the gap in units. */
  monochromeGap: number;
  themes: Record<Theme, ThemeSettings>;
}

const C = 54; // centre of the canvas
const RED = "#ff3b30"; // color.record
const f2 = (x: number): string => x.toFixed(2);

/** Ids must be unique within a page that inlines several icons. */
let uid = 0;

/** Point at angle t (degrees) on the ring; sin(t) > 0 is its front half. */
function ell(t: number, rx: number, ry: number, rot: number): [number, number] {
  const a = (t * Math.PI) / 180;
  const r = (rot * Math.PI) / 180;
  const x = rx * Math.cos(a);
  const y = ry * Math.sin(a);
  return [C + x * Math.cos(r) - y * Math.sin(r), C + x * Math.sin(r) + y * Math.cos(r)];
}

interface Ring {
  rx: number;
  ry: number;
  angle: number;
  width: number;
  taper: number;
}

/**
 * The ring as short segments, so its width can follow the taper. `front` keeps only
 * the half that crosses the lens.
 */
function segments(
  ring: Ring,
  colour: string,
  { extra = 0, scale = 1, front = false } = {},
): string {
  const n = 240;
  let out = "";
  for (let i = 0; i < n; i++) {
    const a = (360 * i) / n;
    const b = (360 * (i + 1)) / n;
    const depth = Math.sin((((a + b) / 2) * Math.PI) / 180);
    if (front && depth < 0) continue;
    const [x0, y0] = ell(a, ring.rx, ring.ry, ring.angle);
    const [x1, y1] = ell(b, ring.rx, ring.ry, ring.angle);
    const w = Math.max(0.15, ring.width * (1 + ring.taper * depth)) * scale + extra;
    out += `<path d="M${f2(x0)} ${f2(y0)} L${f2(x1)} ${f2(y1)}" stroke="${colour}" stroke-width="${f2(w)}" stroke-linecap="round"/>`;
  }
  return out;
}

const mask = (id: string, inner: string): string =>
  `<mask id="${id}" maskUnits="userSpaceOnUse" x="-30" y="-30" width="168" height="168">${inner}</mask>`;
const WHITE = `<rect x="-30" y="-30" width="168" height="168" fill="#fff"/>`;
const blur = (id: string, std: number, margin = 20): string =>
  `<filter id="${id}" x="-${margin}%" y="-${margin}%" width="${100 + 2 * margin}%" height="${100 + 2 * margin}%"><feGaussianBlur stdDeviation="${f2(std)}"/></filter>`;

/** Shared by the colour and the one-colour versions: the fade and the part behind the lens. */
function ringMasks(P: string, s: Settings, ring: Ring): string {
  const r = s.lens.radius;
  const [t0, t1] = [ell(270, ring.rx, ring.ry, ring.angle), ell(90, ring.rx, ring.ry, ring.angle)];
  return (
    `<linearGradient id="${P}fadeg" gradientUnits="userSpaceOnUse" x1="${f2(t0[0])}" y1="${f2(t0[1])}" x2="${f2(t1[0])}" y2="${f2(t1[1])}"><stop offset="0" stop-color="#fff" stop-opacity="${f2(1 - s.ring.fade)}"/><stop offset="1" stop-color="#fff"/></linearGradient>` +
    `<clipPath id="${P}backside"><rect x="-200" y="-200" width="400" height="200" transform="translate(${C} ${C}) rotate(${ring.angle})"/></clipPath>` +
    mask(`${P}fade`, `<rect x="-30" y="-30" width="168" height="168" fill="url(#${P}fadeg)"/>`) +
    // The ring is drawn once, whole; this hides only the part behind the lens (the
    // lens disc on the ring's back side), so there is no seam where two halves meet.
    mask(
      `${P}behind`,
      WHITE +
        `<circle cx="${C}" cy="${C}" r="${f2(r + 0.3)}" fill="#000" clip-path="url(#${P}backside)"/>`,
    )
  );
}

/** The lens: blue-steel rim, near-black layered glass, soft blue reflections. */
function lens(P: string, r: number, reflections: number, rimLight: number): [string, string] {
  const R = (k: number): string => f2(Math.min(1, k * reflections));
  const defs =
    `<linearGradient id="${P}prim" x1=".15" y1="0" x2=".85" y2="1"><stop offset="0" stop-color="#9db0d2"/><stop offset=".38" stop-color="#4a5a7c"/><stop offset=".7" stop-color="#1c2438"/><stop offset="1" stop-color="#55678c"/></linearGradient>` +
    `<linearGradient id="${P}prim2" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#151c2c"/><stop offset="1" stop-color="#2a3550"/></linearGradient>` +
    `<radialGradient id="${P}pglass" cx=".45" cy=".42" r=".7"><stop offset="0" stop-color="#1b2850"/><stop offset=".6" stop-color="#0b1230"/><stop offset="1" stop-color="#03050d"/></radialGradient>` +
    `<radialGradient id="${P}pcore" cx=".5" cy=".5" r=".5"><stop offset="0" stop-color="#0a0f22"/><stop offset="1" stop-color="#02030a"/></radialGradient>` +
    blur(`${P}psoft`, 1.1, 30);
  const body =
    `<circle cx="${C}" cy="${C}" r="${r}" fill="url(#${P}prim)"/>` +
    `<path d="M${f2(C - r * 0.93)} ${f2(C + r * 0.1)} A${f2(r * 0.94)} ${f2(r * 0.94)} 0 0 1 ${f2(C + r * 0.1)} ${f2(C - r * 0.93)}" fill="none" stroke="#dbe6ff" stroke-opacity="${R(0.75)}" stroke-width="${f2(r * 0.05)}" stroke-linecap="round" filter="url(#${P}psoft)"/>` +
    `<circle cx="${C}" cy="${C}" r="${f2(r * 0.86)}" fill="url(#${P}prim2)"/>` +
    `<circle cx="${C}" cy="${C}" r="${f2(r * 0.86)}" fill="none" stroke="#8ea3cc" stroke-opacity=".35" stroke-width=".5"/>` +
    `<circle cx="${C}" cy="${C}" r="${f2(r * 0.77)}" fill="#020308"/>` +
    `<circle cx="${C}" cy="${C}" r="${f2(r * 0.7)}" fill="url(#${P}pglass)"/>` +
    `<circle cx="${C}" cy="${C}" r="${f2(r * 0.5)}" fill="none" stroke="#2b3a6a" stroke-opacity=".7" stroke-width="${f2(r * 0.025)}"/>` +
    `<circle cx="${C}" cy="${C}" r="${f2(r * 0.36)}" fill="url(#${P}pcore)"/>` +
    `<path d="M${f2(C - r * 0.56)} ${f2(C + r * 0.08)} A${f2(r * 0.57)} ${f2(r * 0.57)} 0 0 1 ${f2(C + r * 0.08)} ${f2(C - r * 0.56)}" fill="none" stroke="#6f97ea" stroke-opacity="${R(0.5)}" stroke-width="${f2(r * 0.2)}" stroke-linecap="round" filter="url(#${P}psoft)"/>` +
    `<path d="M${f2(C + r * 0.55)} ${f2(C + r * 0.16)} A${f2(r * 0.57)} ${f2(r * 0.57)} 0 0 1 ${f2(C + r * 0.16)} ${f2(C + r * 0.55)}" fill="none" stroke="#8b6cff" stroke-opacity="${R(0.3)}" stroke-width="${f2(r * 0.1)}" stroke-linecap="round" filter="url(#${P}psoft)"/>` +
    `<ellipse cx="${f2(C - r * 0.33)}" cy="${f2(C - r * 0.36)}" rx="${f2(r * 0.12)}" ry="${f2(r * 0.05)}" fill="#eef3ff" opacity="${R(0.55)}" transform="rotate(-42 ${f2(C - r * 0.33)} ${f2(C - r * 0.36)})"/>` +
    (rimLight > 0
      ? `<path d="M${f2(C + r * 0.93 * Math.cos(0.35))} ${f2(C + r * 0.93 * Math.sin(0.35))} A${f2(r * 0.93)} ${f2(r * 0.93)} 0 0 1 ${f2(C + r * 0.93 * Math.cos(2.6))} ${f2(C + r * 0.93 * Math.sin(2.6))}" fill="none" stroke="#e6eeff" stroke-opacity="${rimLight}" stroke-width="${f2(r * 0.07)}" stroke-linecap="round" filter="url(#${P}psoft)"/>`
      : "");
  return [defs, body];
}

const svg = (defs: string, body: string, scale: number): string =>
  `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><defs>${defs}</defs>` +
  `<g transform="translate(54 54) scale(${scale}) translate(-54 -54)">${body}</g></svg>`;

function ringOf(s: Settings, weight = 1): Ring {
  return {
    rx: s.ring.radius,
    ry: s.ring.radius * s.ring.openness,
    angle: s.ring.angle,
    width: s.ring.width * weight,
    taper: s.ring.taper,
  };
}

/** The icon for a theme, with its background or (background: false) as a bare mark. */
export function icon(s: Settings, theme: Theme, { background = true } = {}): string {
  const P = `s${uid++}`;
  const t = s.themes[theme];
  const r = s.lens.radius;
  const ring = ringOf(s, t.weight);
  const [lensDefs, lensBody] = lens(P, r, s.lens.reflections, t.rimLight);

  let defs =
    lensDefs +
    `<radialGradient id="${P}dglow" cx=".5" cy=".5" r=".5"><stop offset="0" stop-color="${RED}" stop-opacity=".85"/><stop offset=".35" stop-color="${RED}" stop-opacity=".3"/><stop offset="1" stop-color="${RED}" stop-opacity="0"/></radialGradient>` +
    ringMasks(P, s, ring);

  // The red dot and its glow.
  let lensPart =
    lensBody +
    (s.dot.glow > 0
      ? `<circle cx="${C}" cy="${C}" r="${f2(s.dot.radius * s.dot.glowRadius)}" fill="url(#${P}dglow)" opacity="${s.dot.glow}"/>`
      : "") +
    `<circle cx="${C}" cy="${C}" r="${s.dot.radius}" fill="${RED}"/>`;

  // Where the ring crosses the lens in front: a soft-edged gap.
  if (t.gap > 0) {
    defs +=
      blur(`${P}gapblur`, t.gap * 0.45) +
      mask(
        `${P}cut`,
        WHITE +
          `<g mask="url(#${P}fade)"><g filter="url(#${P}gapblur)">${segments(ring, "#000", { extra: 2 * t.gap, front: true })}</g></g>`,
      );
    lensPart = `<g mask="url(#${P}cut)">${lensPart}</g>`;
  }

  // The ring mirrored in the lens glass: a soft light band just above it.
  if (t.reflection > 0) {
    const off = s.ring.reflectionOffset;
    defs +=
      `<clipPath id="${P}glassclip"><circle cx="${C}" cy="${C}" r="${f2(r * 0.84)}"/></clipPath>` +
      blur(`${P}reflblur`, 0.9 + off * 0.15);
    lensPart += `<g clip-path="url(#${P}glassclip)"><g filter="url(#${P}reflblur)" opacity="${t.reflection}" transform="translate(0 ${f2(-off)})">${segments(ring, "#a9c1ff", { scale: 1.1, front: true })}</g></g>`;
  }

  // The halo, then the glow, then the ring.
  let over = "";
  const glows: [number, string][] = [
    [t.halo, "#ffffff"],
    [t.glow, t.ring],
  ];
  glows.forEach(([opacity, colour], i) => {
    if (opacity <= 0) return;
    defs += blur(`${P}glow${i}`, s.ring.glowSize, 40);
    over += `<g filter="url(#${P}glow${i})" opacity="${opacity}">${segments(ring, colour, { extra: s.ring.glowSize * 1.2 })}</g>`;
  });
  over += `<g>${segments(ring, t.ring)}</g>`;

  const body = lensPart + `<g mask="url(#${P}behind)"><g mask="url(#${P}fade)">${over}</g></g>`;
  if (!background) return svg(defs, body, s.scale);
  const [b0, b1] = t.background;
  return (
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><defs><radialGradient id="${P}bg" cx=".5" cy=".4" r=".8"><stop offset="0" stop-color="${b0}"/><stop offset="1" stop-color="${b1}"/></radialGradient>${defs}</defs>` +
    `<rect width="108" height="108" fill="url(#${P}bg)"/>` +
    `<g transform="translate(54 54) scale(${s.scale}) translate(-54 -54)">${body}</g></svg>`
  );
}

/**
 * The one-colour version (white on transparent): Android's themed icons and iOS's
 * tinted icons use only its alpha. The rim is solid, the glass half transparent, the
 * dot solid, and the ring is cut out of the lens where it crosses it.
 */
export function monochrome(s: Settings): string {
  const P = `m${uid++}`;
  const r = s.lens.radius;
  const ring = ringOf(s);
  const defs =
    ringMasks(P, s, ring) +
    mask(`${P}rim`, WHITE + `<circle cx="${C}" cy="${C}" r="${f2(r * 0.8)}" fill="#000"/>`) +
    mask(`${P}cut`, WHITE + segments(ring, "#000", { extra: 2 * s.monochromeGap, front: true })) +
    mask(
      `${P}glass`,
      WHITE + `<circle cx="${C}" cy="${C}" r="${f2(s.dot.radius + 1.4)}" fill="#000"/>`,
    );
  const lensPart =
    `<g mask="url(#${P}cut)"><circle cx="${C}" cy="${C}" r="${r}" fill="#fff" mask="url(#${P}rim)"/>` +
    `<circle cx="${C}" cy="${C}" r="${f2(r * 0.7)}" fill="#fff" opacity=".45" mask="url(#${P}glass)"/>` +
    `<circle cx="${C}" cy="${C}" r="${s.dot.radius}" fill="#fff"/></g>`;
  const ringPart = `<g mask="url(#${P}behind)"><g mask="url(#${P}fade)">${segments(ring, "#fff")}</g></g>`;
  return svg(defs, lensPart + ringPart, s.scale);
}

/** The background alone: Android's adaptive-icon background layer. */
export function background(s: Settings, theme: Theme): string {
  const P = `b${uid++}`;
  const [b0, b1] = s.themes[theme].background;
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><defs><radialGradient id="${P}bg" cx=".5" cy=".4" r=".8"><stop offset="0" stop-color="${b0}"/><stop offset="1" stop-color="${b1}"/></radialGradient></defs><rect width="108" height="108" fill="url(#${P}bg)"/></svg>`;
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
