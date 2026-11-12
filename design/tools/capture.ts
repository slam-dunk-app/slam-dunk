/**
 * Renders the stills and videos of scenarios.json from the mock.
 *
 *   node tools/capture.ts stills [name ...]
 *   node tools/capture.ts videos [name ...] [--fps 60]
 *
 * Output goes to out/stills/ (PNG, plus index.html to review them side by side) and out/videos/
 * (H.264 MP4). Needs ffmpeg for videos. Each frame is rendered on a fixed clock, so the output
 * doesn't depend on how fast the machine is.
 */

import { spawn } from "node:child_process";
import { mkdir, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { parseArgs } from "node:util";
import type { Page } from "playwright-core";
import type { DesignMock } from "../src/scenarios/mock-api.ts";
import type { Scenarios } from "../src/scenarios/index.ts";
import { launchBrowser, ROOT, serveMock } from "./browser.ts";

const { positionals, values } = parseArgs({
  allowPositionals: true,
  options: {
    fps: { type: "string", default: "60" },
    scale: { type: "string", default: "2" },
  },
});
const [kind, ...only] = positionals;
if (kind !== "stills" && kind !== "videos") {
  console.error("Usage: node tools/capture.ts stills|videos [name ...] [--fps 60] [--scale 2]");
  process.exit(2);
}
const fps = Number(values.fps);
const scale = Number(values.scale);

const scenarios = JSON.parse(await readFile(join(ROOT, "scenarios.json"), "utf8")) as Scenarios;
const out = join(ROOT, "out", kind);
await mkdir(out, { recursive: true });

function selected<T extends { name: string }>(list: readonly T[]): T[] {
  const unknown = only.filter((n) => !list.some((s) => s.name === n));
  if (unknown.length) throw new Error(`No ${kind} named ${unknown.join(", ")}`);
  return list.filter((s) => !only.length || only.includes(s.name));
}

const mock = (page: Page) => ({
  start: (k: "still" | "video", name: string) =>
    page.evaluate(([k, n]) => window.designMock?.start(k, n), [k, name] as const),
  advanceTo: (ms: number, drawEveryFrame: boolean) =>
    page.evaluate(([t, d]) => window.designMock?.advanceTo(t, d), [ms, drawEveryFrame] as const),
  info: () =>
    page.evaluate(() => {
      const m: DesignMock | undefined = window.designMock;
      if (!m) throw new Error("Capture mode isn't running");
      return { stills: [...m.stills], videos: [...m.videos] };
    }),
});

/** The screen fills the page's viewport, so a viewport screenshot is the screen. */
async function shot(page: Page): Promise<Buffer> {
  return page.screenshot({ animations: "allow", caret: "initial", timeout: 120_000 });
}

async function stills(page: Page): Promise<void> {
  const m = mock(page);
  const timing = new Map((await m.info()).stills.map((s) => [s.name, s.at]));
  const list = selected(scenarios.stills);
  for (const still of list) {
    await m.start("still", still.name);
    await m.advanceTo(timing.get(still.name) ?? 0, false);
    await writeFile(join(out, `${still.name}.png`), await shot(page));
    console.log(`still  ${still.name}`);
  }
  await writeFile(join(out, "index.html"), reviewSheet(scenarios.stills));
}

async function videos(page: Page): Promise<void> {
  const m = mock(page);
  for (const video of selected(scenarios.videos)) {
    await m.start("video", video.name);
    const frames = Math.round((video.duration / 1000) * fps);
    const file = join(out, `${video.name}.mp4`);
    const ffmpeg = spawn(
      process.env.FFMPEG ?? "ffmpeg",
      [
        ...["-loglevel", "error", "-y", "-f", "image2pipe", "-framerate", String(fps), "-i", "-"],
        ...["-c:v", "libx264", "-preset", "slow", "-crf", "18", "-pix_fmt", "yuv420p"],
        ...["-movflags", "+faststart", file],
      ],
      { stdio: ["pipe", "inherit", "inherit"] },
    );
    const done = new Promise<void>((resolve, reject) => {
      ffmpeg.on("error", reject);
      ffmpeg.on("close", (code) => {
        if (code === 0) resolve();
        else reject(new Error(`ffmpeg exited with ${code}`));
      });
    });
    for (let i = 0; i < frames; i++) {
      await m.advanceTo((i * 1000) / fps, false);
      const png = await shot(page);
      if (!ffmpeg.stdin.write(png)) await new Promise((r) => ffmpeg.stdin.once("drain", r));
    }
    ffmpeg.stdin.end();
    await done;
    console.log(`video  ${video.name} (${frames} frames)`);
  }
}

const escape = (s: string) =>
  s.replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c] ?? c);

/** A page with every still and its description, to compare platforms side by side. */
function reviewSheet(list: Scenarios["stills"]): string {
  const items = list
    .map(
      (s) => `<figure>
  <img src="${escape(s.name)}.png" alt="" width="${scenarios.device.width}" height="${scenarios.device.height}" loading="lazy">
  <figcaption><b>${escape(s.name)}</b>${escape(s.description)}</figcaption>
</figure>`,
    )
    .join("\n");
  return `<!doctype html>
<html lang="en">
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Recording app stills</title>
<style>
  body { margin: 0; padding: 32px 16px; background: #0c0c0d; color: #ecebe8; font: 14px/1.45 system-ui, sans-serif; }
  h1 { margin: 0 auto 24px; max-width: 1400px; font-size: 22px; }
  main { display: grid; grid-template-columns: repeat(auto-fill, minmax(220px, 1fr)); gap: 32px 20px; max-width: 1400px; margin: 0 auto; }
  figure { margin: 0; }
  img { display: block; width: 100%; height: auto; border-radius: 24px; background: #000; }
  figcaption { margin-top: 8px; color: #9d9ca1; }
  figcaption b { display: block; color: #ecebe8; font-weight: 600; }
</style>
<h1>Recording app · stills</h1>
<main>
${items}
</main>
</html>
`;
}

const { server, url } = await serveMock();
const browser = await launchBrowser();
try {
  const page = await browser.newPage({
    viewport: { width: scenarios.device.width, height: scenarios.device.height },
    deviceScaleFactor: scale,
    timezoneId: scenarios.timeZone,
    reducedMotion: "no-preference",
  });
  page.on("pageerror", (e) => {
    console.error(e);
    process.exitCode = 1;
  });
  await page.goto(`${url}?capture`);
  await page.waitForSelector("html[data-ready]", { state: "attached" });

  if (kind === "stills") await stills(page);
  else await videos(page);
} finally {
  await browser.close();
  await new Promise<void>((resolve) =>
    server.httpServer.close(() => {
      resolve();
    }),
  );
}
