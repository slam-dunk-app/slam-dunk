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

describe("settings page", () => {
  it("has one labelled switch per setting", () => {
    const el = render("settings", { gps: false });
    const switches = [...el.querySelectorAll<HTMLElement>('[role="switch"]')];
    expect(switches.map((s) => s.getAttribute("aria-checked"))).toEqual(["true", "false"]);
    for (const s of switches) {
      const label = el.querySelector(`#${s.getAttribute("aria-labelledby") ?? ""}`);
      expect(label?.textContent).toMatch(/^(IMU|GPS)/);
    }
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
