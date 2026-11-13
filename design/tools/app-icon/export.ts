/**
 * Renders the app icon from app-icon/settings.json: the SVGs and PNGs in app-icon/
 * and the Android launcher icon's layers in android/app/src/main/res/mipmap-*.
 *
 *   npm run app-icon
 *
 * The PNGs are drawn by Chromium at each target's exact pixel size, not scaled from
 * one large image. The icon relies on SVG masks, blur filters and gradients that
 * other renderers (Android's vector drawables, JVM SVG libraries) get wrong.
 */

import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname } from "node:path";
import { fileURLToPath } from "node:url";
import { launchBrowser } from "../browser.ts";
import { decodePng, encodePng } from "./png.ts";
import { variants, visible, type Settings } from "./render.ts";
import { sourceHash, STAMP, stampText } from "./source.ts";
import { TARGETS, type Drawing, type Target } from "./targets.ts";

const DESIGN = new URL("../../", import.meta.url);
const ICON = new URL("app-icon/", DESIGN);
const RES = new URL("../android/app/src/main/res/", DESIGN);

const settings = JSON.parse(readFileSync(new URL("settings.json", ICON), "utf8")) as Settings;
const v = variants(settings);

function write(url: URL, data: string | Buffer): void {
  const path = fileURLToPath(url);
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, data);
}

// The SVGs. Icons keep the whole 108-unit canvas; marks are cropped to what shows.
write(new URL("icon-graphite.svg", ICON), v.iconDark + "\n");
write(new URL("icon-light.svg", ICON), v.iconLight + "\n");
write(new URL("mark-dark.svg", ICON), visible(v.markDark) + "\n");
write(new URL("mark-light.svg", ICON), visible(v.markLight) + "\n");
write(new URL("monochrome.svg", ICON), v.monochrome + "\n");
write(new URL("favicon.svg", ICON), v.favicon + "\n");

const browser = await launchBrowser();
const page = await browser.newPage({
  deviceScaleFactor: 1,
  viewport: { width: 1024, height: 1024 },
});

/** Renders an SVG to a size × size PNG. */
async function raster(svgText: string, out: URL, target: Target): Promise<void> {
  const { size, round = false, opaque = false } = target;
  const src = `data:image/svg+xml;base64,${Buffer.from(svgText).toString("base64")}`;
  await page.setContent(
    `<html><body style="margin:0;background:transparent">` +
      `<div style="width:${size}px;height:${size}px;overflow:hidden;${round ? "border-radius:50%;" : ""}">` +
      `<img src="${src}" width="${size}" height="${size}" style="display:block"></div></body></html>`,
  );
  const shot = await page.screenshot({
    clip: { x: 0, y: 0, width: size, height: size },
    omitBackground: true,
  });
  write(out, encodePng(decodePng(shot), { opaque }));
}

const drawings: Record<Drawing, string> = {
  iconDark: v.iconDark,
  iconDarkVisible: visible(v.iconDark),
  iconLightVisible: visible(v.iconLight),
  markDark: v.markDark,
  markDarkVisible: visible(v.markDark),
  markLightVisible: visible(v.markLight),
  monochrome: v.monochrome,
  backgroundDark: v.backgroundDark,
  backgroundDarkVisible: visible(v.backgroundDark),
};
for (const target of TARGETS) {
  const root = target.root === "icon" ? ICON : RES;
  await raster(drawings[target.drawing], new URL(target.path, root), target);
}

await browser.close();
write(new URL(STAMP, DESIGN), stampText(sourceHash()));
console.log("Rendered the app icon into design/app-icon/ and the Android launcher icon.");
