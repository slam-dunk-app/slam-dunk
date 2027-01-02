/**
 * Smoke test in a real browser: the built demo loads without errors, the drops open and close
 * pages by tap, Escape and the browser's back, recording starts and stops; and the glass keeps
 * the feed the right way up in all its layers.
 *
 *   node tools/smoke.ts
 */

import assert from "node:assert/strict";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import { launchBrowser, ROOT, serveDev, serveMock } from "./browser.ts";

const { server, url } = await serveMock();
const dev = await serveDev();
const browser = await launchBrowser();
const errors: string[] = [];

async function check(name: string, run: () => Promise<void>): Promise<void> {
  await run();
  console.log(`ok  ${name}`);
}

try {
  const page = await browser.newPage({ viewport: { width: 1280, height: 1000 } });
  page.on("pageerror", (e) => errors.push(String(e)));
  page.on("console", (m) => {
    if (m.type() === "error") errors.push(m.text());
  });
  await page.goto(url);
  const screen = page.locator(".screen");
  await screen.waitFor();
  const drop = (name: string) => page.locator(`[data-action="drop:${name}"]`);
  const dialog = page.getByRole("dialog");

  await check("tap opens a page, tap on the close button closes it", async () => {
    await drop("recordings").click();
    await dialog.waitFor();
    assert.equal(await drop("recordings").getAttribute("aria-label"), "Close");
    await page.waitForTimeout(800);
    await drop("recordings").click();
    await dialog.waitFor({ state: "hidden" });
  });

  await check("Escape closes a page", async () => {
    await page.waitForTimeout(600);
    await drop("settings").click();
    await dialog.waitFor();
    await page.waitForTimeout(800);
    await page.keyboard.press("Escape");
    await dialog.waitFor({ state: "hidden" });
  });

  await check("a tap on Start right after typing the square size starts", async () => {
    await page.waitForTimeout(600);
    await drop("settings").click();
    await page.locator('[data-action="open:calibration"]').click();
    await page.locator('[data-action^="new-calibration:"]').click();
    await page.waitForTimeout(800);
    await page.locator('[data-key="board-square"]').fill("34.8");
    const start = await page.locator('[data-action="start-calibration:imu"]').boundingBox();
    assert.ok(start);
    await page.mouse.click(start.x + start.width / 2, start.y + start.height / 2, { delay: 50 });
    await page.locator(".calibration-hint:not([hidden])").waitFor();
    await page.keyboard.press("Escape");
    await dialog.waitFor({ state: "hidden" });
  });

  await check("the browser's back closes a page", async () => {
    await page.waitForTimeout(600);
    await drop("status").click();
    await dialog.waitFor();
    await page.waitForTimeout(800);
    await page.goBack();
    await dialog.waitFor({ state: "hidden" });
  });

  await check("a switch toggles and keeps focus", async () => {
    await page.waitForTimeout(600);
    await drop("settings").click();
    await page.waitForTimeout(800);
    const gps = page.getByRole("switch", { name: /GPS/ });
    await gps.click();
    assert.equal(await gps.getAttribute("aria-checked"), "false");
    assert.equal(await page.evaluate(() => document.activeElement?.getAttribute("role")), "switch");
    await page.screenshot({ path: "out/smoke-settings.png" });
    await gps.click();
    await page.keyboard.press("Escape");
    await dialog.waitFor({ state: "hidden" });
  });

  await check("recording starts and stops, and the recording is listed", async () => {
    await page.waitForTimeout(600);
    await drop("shutter").click();
    assert.equal(await drop("shutter").getAttribute("aria-label"), "Stop recording");
    await page.waitForTimeout(1500);
    await page.screenshot({ path: "out/smoke-recording.png" });
    await drop("shutter").click();
    await page.waitForTimeout(800);
    await drop("recordings").click();
    await page.waitForTimeout(800);
    assert.equal(await page.locator(".recording").count(), 6);
    await page.keyboard.press("Escape");
  });

  await check("denying the camera shows the message and disables recording", async () => {
    await page.waitForTimeout(600);
    await page.getByRole("group", { name: "Camera" }).getByText("Denied").click();
    await page.getByText("Camera access needed").waitFor();
    assert.equal(await drop("shutter").isDisabled(), true);
    await page.screenshot({ path: "out/smoke-desktop.png" });
    await page.getByRole("button", { name: "Grant access" }).click();
    await page.getByText("Camera access needed").waitFor({ state: "hidden" });
  });

  const phone = await browser.newPage({
    viewport: { width: 390, height: 844 },
    deviceScaleFactor: 2,
    isMobile: true,
    hasTouch: true,
  });
  phone.on("pageerror", (e) => errors.push(String(e)));
  await phone.goto(url);
  await phone.locator(".screen").waitFor();
  await check("on a phone, the app fills the screen", async () => {
    const box = await phone.locator(".screen").boundingBox();
    assert.deepEqual([box?.width, box?.height], [390, 844]);
    await phone.waitForTimeout(500);
    await phone.screenshot({ path: "out/smoke-phone.png" });
  });

  const plain = await browser.newPage({ viewport: { width: 390, height: 844 } });
  plain.on("pageerror", (e) => errors.push(String(e)));
  // A browser without WebGL 2.
  await plain.addInitScript(`{
    const original = HTMLCanvasElement.prototype.getContext;
    HTMLCanvasElement.prototype.getContext = function (type, ...rest) {
      return type === "webgl2" ? null : original.call(this, type, ...rest);
    };
  }`);
  await plain.goto(url);
  await check("without WebGL 2, the feed and drops still show and work", async () => {
    await plain.locator(".screen.no-glass").waitFor();
    await plain.locator(".feed-fallback").waitFor();
    await plain.waitForTimeout(500);
    await plain.screenshot({ path: "out/smoke-no-glass.png" });
    await plain.locator('[data-action="drop:status"]').click();
    await plain.getByRole("dialog").waitFor();
    await plain.waitForTimeout(900);
    await plain.screenshot({ path: "out/smoke-no-glass-status.png" });
  });

  const broken = await browser.newPage({ viewport: { width: 390, height: 844 } });
  // WebGL 2 is there, but the shaders don't compile.
  await broken.addInitScript(`{
    const original = WebGL2RenderingContext.prototype.getShaderParameter;
    WebGL2RenderingContext.prototype.getShaderParameter = function (shader, name) {
      return name === this.COMPILE_STATUS ? false : original.call(this, shader, name);
    };
  }`);
  await broken.goto(url);
  await check("when the shaders fail, the fallback takes over", async () => {
    await broken.locator(".screen.no-glass").waitFor();
    await broken.locator('[data-action="drop:settings"]').click();
    await broken.getByRole("dialog").waitFor();
  });

  const lost = await browser.newPage({ viewport: { width: 390, height: 844 } });
  lost.on("pageerror", (e) => errors.push(String(e)));
  await lost.goto(url);
  await lost.locator(".screen").waitFor();
  await check(
    "a lost GPU context falls back, and the glass returns when it's restored",
    async () => {
      await lost.evaluate(() => {
        const canvas = document.querySelector<HTMLCanvasElement>("canvas.feed");
        const ext = canvas?.getContext("webgl2")?.getExtension("WEBGL_lose_context");
        ext?.loseContext();
        (window as unknown as { restoreGlass: () => void }).restoreGlass = () =>
          ext?.restoreContext();
      });
      await lost.locator(".screen.no-glass").waitFor();
      await lost.evaluate(() => {
        (window as unknown as { restoreGlass: () => void }).restoreGlass();
      });
      await lost.locator(".screen:not(.no-glass)").waitFor();
      await lost.waitForTimeout(300);
      assert.equal(await lost.locator(".feed-fallback").count(), 0);
    },
  );

  const local = await browser.newPage({ viewport: { width: 1280, height: 1000 } });
  local.on("pageerror", (e) => errors.push(String(e)));
  local.on("console", (m) => {
    if (m.type() === "error") errors.push(m.text());
  });
  await check("the built mock opens straight from the file system", async () => {
    await local.goto(pathToFileURL(join(ROOT, "out", "mock", "index.html")).href);
    await local.locator(".screen:not(.no-glass)").waitFor();
    await local.locator('[data-action="drop:status"]').click();
    await local.getByRole("dialog").waitFor();
  });

  const check2 = await browser.newPage();
  check2.on("pageerror", (e) => errors.push(String(e)));
  await check2.goto(`${dev.url}tools/pages/glass-check.html`);
  await check2.waitForSelector("html[data-done]", { state: "attached" });
  await check("the glass keeps the feed the right way up", async () => {
    const results = await check2.evaluate(
      () => (window as unknown as { glassCheck: Record<string, [number, number]> }).glassCheck,
    );
    for (const [layer, [top, bottom]] of Object.entries(results)) {
      assert.ok(top > bottom + 100, `${layer}: top ${top}, bottom ${bottom}`);
    }
  });

  assert.deepEqual(errors, []);
} finally {
  await dev.server.close();
  await browser.close();
  await new Promise<void>((resolve) => {
    server.httpServer.close(() => {
      resolve();
    });
  });
}
