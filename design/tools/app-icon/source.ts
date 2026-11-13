/**
 * The fingerprint of what the app icon's files are rendered from. The PNGs depend on
 * Chromium's antialiasing, so they can't be compared byte for byte on another
 * machine; instead export.ts records this hash next to them, and the test checks
 * that it still matches the sources.
 */

import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";

const DESIGN = new URL("../../", import.meta.url);

export const SOURCES = [
  "app-icon/settings.json",
  "tools/app-icon/render.ts",
  "tools/app-icon/export.ts",
  "tools/app-icon/targets.ts",
  "tools/app-icon/png.ts",
];

/** The file in app-icon/ that records the hash. */
export const STAMP = "app-icon/rendered-from.txt";

export function sourceHash(): string {
  const hash = createHash("sha256");
  for (const path of SOURCES)
    hash
      .update(path)
      .update("\0")
      .update(readFileSync(new URL(path, DESIGN)))
      .update("\0");
  return hash.digest("hex");
}

/** The hash recorded when the files were last rendered, or undefined. */
export function recordedHash(): string | undefined {
  try {
    return /^[0-9a-f]{64}$/m.exec(readFileSync(new URL(STAMP, DESIGN), "utf8"))?.[0];
  } catch {
    return undefined;
  }
}

export const stampText = (hash: string): string =>
  `The files in this folder and the Android launcher icon were rendered by\n` +
  `\`npm run app-icon\` from ${SOURCES.join(", ")}\n` +
  `(relative to design/), whose SHA-256 was:\n\n${hash}\n`;
