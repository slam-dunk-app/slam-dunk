/** Small helpers to build DOM without HTML strings. */

import type { IconName } from "../../core/content.ts";

const ICONS = import.meta.glob<string>("../../../icons/*.svg", {
  query: "?raw",
  import: "default",
  eager: true,
});

const parsed = new Map<IconName, SVGSVGElement>();

/** An icon from icons/, sized in px, with its line width in the icon's 24-unit grid. */
export function icon(name: IconName, size: number, stroke?: number): SVGSVGElement {
  let template = parsed.get(name);
  if (!template) {
    const source = ICONS[`../../../icons/${name}.svg`];
    if (source === undefined) throw new Error(`No icon icons/${name}.svg`);
    const doc = new DOMParser().parseFromString(source, "image/svg+xml");
    template = doc.documentElement as unknown as SVGSVGElement;
    parsed.set(name, template);
  }
  const svg = document.importNode(template, true);
  svg.setAttribute("width", String(size));
  svg.setAttribute("height", String(size));
  svg.setAttribute("aria-hidden", "true");
  svg.setAttribute("focusable", "false");
  if (stroke !== undefined) svg.setAttribute("stroke-width", String(stroke));
  svg.classList.add("icon");
  return svg;
}

type Child = Node | string | null | false | undefined;
type Attrs = Record<string, string | number | boolean | null | undefined>;

/**
 * Creates an element. Attributes with false, null or undefined are left out; true gives an
 * empty attribute. "class" takes a space-separated list.
 */
export function h<K extends keyof HTMLElementTagNameMap>(
  tag: K,
  attrs: Attrs = {},
  ...children: Child[]
): HTMLElementTagNameMap[K] {
  const el = document.createElement(tag);
  for (const [key, value] of Object.entries(attrs)) {
    if (value === false || value === null || value === undefined) continue;
    el.setAttribute(key, value === true ? "" : String(value));
  }
  for (const child of children) {
    if (child === null || child === false || child === undefined) continue;
    el.append(child);
  }
  return el;
}
