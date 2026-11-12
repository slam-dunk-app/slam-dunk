/** Starts the built mock and a headless Chromium to look at it. */

import { execFileSync } from "node:child_process";
import { existsSync } from "node:fs";
import { chromium, type Browser } from "playwright-core";
import { build, createServer, preview, type PreviewServer, type ViteDevServer } from "vite";

export const ROOT = new URL("..", import.meta.url).pathname;

/**
 * Chromium from $CHROMIUM, else `chromium` or `google-chrome` on the PATH, else the browser
 * Playwright downloads with `npx playwright-core install chromium`.
 */
function chromiumPath(): string | undefined {
  const fromEnv = process.env.CHROMIUM;
  if (fromEnv) return fromEnv;
  for (const name of ["chromium", "chromium-browser", "google-chrome", "google-chrome-stable"]) {
    try {
      const path = execFileSync("which", [name], { encoding: "utf8" }).trim();
      if (path && existsSync(path)) return path;
    } catch {
      // Not installed under this name.
    }
  }
  return undefined;
}

export async function launchBrowser(): Promise<Browser> {
  const executablePath = chromiumPath();
  return chromium.launch({
    ...(executablePath ? { executablePath } : {}),
    // Software WebGL, so the glass renders the same with or without a GPU.
    args: ["--use-angle=swiftshader", "--enable-unsafe-swiftshader", "--ignore-gpu-blocklist"],
  });
}

/** Builds the mock and serves it. Returns the server and its URL. */
export async function serveMock(): Promise<{ server: PreviewServer; url: string }> {
  await build({ root: ROOT, logLevel: "warn" });
  const server = await preview({
    root: ROOT,
    logLevel: "warn",
    preview: { port: 0, host: "127.0.0.1", strictPort: false },
  });
  const url = server.resolvedUrls?.local[0];
  if (!url) throw new Error("The preview server didn't report a URL");
  return { server, url };
}

/** Serves the sources with Vite's dev server, for test pages under tools/pages/. */
export async function serveDev(): Promise<{ server: ViteDevServer; url: string }> {
  const server = await createServer({
    root: ROOT,
    logLevel: "warn",
    server: { port: 0, host: "127.0.0.1", strictPort: false },
  });
  await server.listen();
  const url = server.resolvedUrls?.local[0];
  if (!url) throw new Error("The dev server didn't report a URL");
  return { server, url };
}
