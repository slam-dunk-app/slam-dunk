// @vitest-environment jsdom
import { describe, expect, it } from "vitest";
import { context, state } from "../../core/test-support.ts";
import type { PageId } from "../../core/state.ts";
import type { StateSpec } from "../../scenarios/index.ts";
import { pageContent } from "./pages.ts";

const render = (page: PageId, spec: StateSpec = {}) =>
  pageContent(state({ page, ...spec }), page, {
    wall: () => context(0).wall,
    thumbnail: () => document.createElement("span"),
  }).element;

/** The actions that can be reached: not inside something inert. */
const actions = (el: HTMLElement) =>
  [...el.querySelectorAll<HTMLElement>("[data-action]")]
    .filter((b) => !b.closest("[inert]"))
    .map((b) => b.dataset.action);

describe("status page", () => {
  it("pins each problem with its one fix above the sensor rows", () => {
    const el = render("status", { motion: "denied", camera: "busy" });
    expect(el.querySelector("h2")?.textContent).toBe("Status");
    expect(actions(el)).toEqual(["fix:camera", "fix:imu"]);
    expect([...el.querySelectorAll(".pin b")].map((b) => b.textContent)).toEqual([
      "Camera in use",
      "Motion sensors not allowed",
    ]);
    expect(el.querySelectorAll(".row")).toHaveLength(4);
  });

  it("greys out what's off", () => {
    const el = render("status", { gps: false });
    expect(el.querySelectorAll(".row-off")).toHaveLength(1);
  });
});

describe("status page, capabilities", () => {
  it("lists them under their sensor row, with a symbol each", () => {
    const el = render("status", { web: {}, profile: "chrome-android" });
    const under = (row: string) =>
      [...el.querySelectorAll(`[data-key="row-${row}"] + .capabilities .capability`)].map((c) => [
        c.classList[1],
        c.querySelector(".capability-name")?.textContent,
      ]);
    expect(under("camera")).toHaveLength(5);
    expect(under("camera")[2]).toEqual(["capability-unknown", "Stabilisation off"]);
    expect(under("imu")).toEqual([
      ["capability-no", "Raw sensors"],
      ["capability-yes", "Sample timing"],
    ]);
    expect(under("storage")).toEqual([["capability-yes", "Kept until downloaded"]]);
    expect(under("gps")).toEqual([]);
  });

  it("offers the fix for storage the browser may clear", () => {
    const el = render("status", { web: { keepFix: "install" }, profile: "firefox-android" });
    expect(actions(el)).toEqual(["fix:persistence"]);
    expect(el.querySelector('[data-action="fix:persistence"]')?.textContent).toBe("Install");
  });
});

describe("recordings page, web", () => {
  it("offers Download and Delete, and no folder", () => {
    const el = render("recordings", { web: { notDownloaded: 1 }, selected: 0 });
    expect(actions(el).filter((a) => !a?.startsWith("select:"))).toEqual([
      "download:f0",
      "delete:f0",
    ]);
    expect(el.querySelector(".recording small")?.textContent).toMatch(/· Not downloaded$/);
  });
});

describe("status page, frame rate", () => {
  it("offers settings as the fix for a manual rate the camera can't do", () => {
    const el = render("status", { frameRate: 60, frameRates: [10, 25, 30, 50] });
    expect(actions(el)).toEqual(["open:settings"]);
    expect(el.querySelector('[data-action="open:settings"]')?.textContent).toBe("Change");
  });
});

describe("settings page", () => {
  it("has one labelled switch per setting", () => {
    const el = render("settings", { gps: false });
    const switches = [...el.querySelectorAll<HTMLElement>('[role="switch"]')];
    expect(switches.map((s) => s.getAttribute("aria-checked"))).toEqual(["true", "false", "true"]);
    for (const s of switches) {
      const label = el.querySelector(`#${s.getAttribute("aria-labelledby") ?? ""}`);
      expect(label?.textContent).toMatch(/^(IMU|GPS|Automatic frame rate)/);
    }
  });

  /** The rates as [figure, checked, tappable], and the lines below them. */
  const rates = (el: HTMLElement) =>
    [...el.querySelectorAll<HTMLButtonElement>('[role="radio"]')].map((b) => [
      b.textContent,
      b.getAttribute("aria-checked"),
      !b.disabled,
    ]);
  const lines = (el: HTMLElement) =>
    [...el.querySelectorAll(".frame-rate-note, .frame-rate-size")].map((p) => p.textContent);

  it("shows the rate automatic picked, greyed out", () => {
    const el = render("settings");
    expect(el.querySelector('[role="radiogroup"]')?.getAttribute("aria-disabled")).toBe("true");
    expect(rates(el)).toEqual([
      ["10", "false", false],
      ["25", "false", false],
      ["30", "false", false],
      ["50", "true", false],
      ["60", "false", false],
    ]);
    expect(lines(el)).toEqual(["About 1.4 GB per minute"]);
  });

  it("takes taps on the rates the camera can do once automatic is off", () => {
    const el = render("settings", { frameRate: 25, frameRates: [10, 25, 30] });
    expect(rates(el)).toEqual([
      ["10", "false", true],
      ["25", "true", true],
      ["30", "false", true],
      ["50", "false", false],
      ["60", "false", false],
    ]);
    const tappable = [...el.querySelectorAll<HTMLButtonElement>('[data-action^="fps:"]')]
      .filter((b) => !b.disabled)
      .map((b) => b.dataset.action);
    expect(tappable).toEqual(["fps:10", "fps:25", "fps:30"]);
  });

  it("outlines a chosen rate the camera can't do and says what it records at", () => {
    const el = render("settings", { frameRate: 60, frameRates: [10, 25, 30, 50] });
    const chosen = el.querySelector(".frame-rate-chosen");
    expect(chosen?.textContent).toBe("60");
    expect(chosen?.getAttribute("aria-label")).toBe(
      "60 frames per second, chosen, not available on this camera",
    );
    expect(el.querySelector(".frame-rate-in-use")?.textContent).toBe("50");
    expect(lines(el)).toEqual([
      "60 fps isn't available on this camera. Recording at 50 fps.",
      "About 1.4 GB per minute",
    ]);
  });
});

describe("recordings page", () => {
  it("lists recordings newest first and shows actions only for the selected one", () => {
    const el = render("recordings", { selected: 1 });
    const titles = [...el.querySelectorAll(".recording-button b")].map((b) => b.textContent);
    expect(titles[0]).toMatch(/^Today, /);
    expect(titles.at(-1)).toMatch(/^10 Nov, /);
    const expanded = [...el.querySelectorAll("[aria-expanded]")].map((b) =>
      b.getAttribute("aria-expanded"),
    );
    expect(expanded).toEqual(["false", "true", "false", "false", "false"]);
    expect(actions(el).filter((a) => /^(share|folder|delete):/.test(a ?? ""))).toEqual([
      "share:f1",
      "folder:f1",
      "delete:f1",
    ]);
  });

  it("says so when there is nothing", () => {
    const el = render("recordings", { recordings: "none" });
    expect(el.querySelector(".empty")?.textContent).toBe("No recordings yet.");
    expect(actions(el)).toEqual(["folder"]);
  });
});
