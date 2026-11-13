import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { variants, visible, type Settings } from "./render.ts";
import { decodePng } from "./png.ts";
import { recordedHash, sourceHash } from "./source.ts";
import { TARGETS } from "./targets.ts";

const ICON = new URL("../../app-icon/", import.meta.url);
const read = (name: string): string => readFileSync(new URL(name, ICON), "utf8").trimEnd();
const settings = JSON.parse(read("settings.json")) as Settings;

const RERENDER =
  "The app icon's files are out of date: run `npm run app-icon` and commit the result.";

describe("app icon", () => {
  it("has committed SVGs that match the settings and the renderer", () => {
    const v = variants(settings);
    expect(read("icon-graphite.svg"), RERENDER).toBe(v.iconDark);
    expect(read("icon-light.svg"), RERENDER).toBe(v.iconLight);
    expect(read("mark-dark.svg"), RERENDER).toBe(visible(v.markDark));
    expect(read("mark-light.svg"), RERENDER).toBe(visible(v.markLight));
    expect(read("monochrome.svg"), RERENDER).toBe(v.monochrome);
    expect(read("favicon.svg"), RERENDER).toBe(v.favicon);
  });

  it("has PNGs rendered from the current sources", () => {
    expect(recordedHash(), RERENDER).toBe(sourceHash());
  });

  it("has every PNG, at its size, with alpha only where allowed", () => {
    const res = new URL("../../../android/app/src/main/res/", import.meta.url);
    for (const t of TARGETS) {
      const file = new URL(t.path, t.root === "icon" ? ICON : res);
      let png: Buffer;
      try {
        png = readFileSync(file);
      } catch {
        throw new Error(`Missing ${t.path}. ${RERENDER}`);
      }
      // Width and height from the header; decoding also checks that the file is intact.
      const { width, height, rgba } = decodePng(png);
      expect([width, height], t.path).toEqual([t.size, t.size]);
      expect(png[25], `${t.path}: colour type (2 = RGB, 6 = RGBA)`).toBe(t.opaque ? 2 : 6);
      // Opaque files are fully opaque; the others have transparent pixels somewhere
      // (corners of round icons, the space around marks and layers).
      const transparent = rgba.some((value, i) => i % 4 === 3 && value === 0);
      expect(transparent, `${t.path}: has transparent pixels`).toBe(!t.opaque);
    }
  });

  it("gives the same SVGs every time", () => {
    expect(variants(settings)).toEqual(variants(settings));
  });
});
