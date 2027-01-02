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
    expect(el.querySelectorAll(".row")).toHaveLength(6);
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
    expect(under("camera")).toHaveLength(8);
    expect(under("camera")[2]).toEqual(["capability-unknown", "Stabilisation off"]);
    expect(under("camera")[3]).toEqual(["capability-unknown", "Distortion correction off"]);
    expect(under("camera")[4]).toEqual(["capability-unknown", "Edge enhancement off"]);
    expect(under("camera")[5]).toEqual(["capability-unknown", "White balance locked"]);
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
    const el = render("status", { frameRate: 60, frameRates: [10, 15, 30] });
    expect(actions(el)).toEqual(["open:settings"]);
    expect(el.querySelector('[data-action="open:settings"]')?.textContent).toBe("Change");
  });
});

describe("settings page", () => {
  it("has one labelled switch per setting", () => {
    const el = render("settings", { gps: false, magnetometer: false });
    const switches = [...el.querySelectorAll<HTMLElement>('[role="switch"]')];
    expect(switches.map((s) => s.getAttribute("aria-checked"))).toEqual([
      "true",
      "true",
      "true",
      "true",
      "false",
      "false",
      "true",
    ]);
    // The camera first: the frame rates depend on it.
    expect(switchLabels(el)).toEqual([
      "Automatic camera",
      "Automatic frame rate",
      "Automatic power grid",
      "IMU",
      "GPS",
      "Magnetometer",
      "Barometer",
    ]);
  });

  it("shows no switch for a sensor the device doesn't have", () => {
    const el = render("settings", { profile: "no-barometer" });
    expect(switchLabels(el)).not.toContain("Barometer");
    expect(switchLabels(el)).toContain("Magnetometer");
    const web = render("settings", { web: {}, profile: "chrome-android" });
    expect(switchLabels(web)).toEqual([
      "Automatic camera",
      "Automatic frame rate",
      "Automatic power grid",
      "IMU",
      "GPS",
    ]);
  });

  it("names the settings with an Automatic switch for what they set", () => {
    const rows = [...render("settings", {}).querySelectorAll<HTMLElement>(".auto-switch")].map(
      (b) => b.closest(".setting-head")?.querySelector("b")?.textContent,
    );
    expect(rows).toEqual(["Camera", "Frame rate", "Power grid"]);
  });

  it("offers JPEG and lossless compression, JPEG by default, and says what each does", () => {
    const inUse = (el: HTMLElement) => {
      const control = el.querySelector('[data-segmented="compression"]');
      return [
        control?.querySelector('[aria-checked="true"]')?.textContent,
        control?.nextElementSibling?.textContent,
      ];
    };
    expect(inUse(render("settings", {}))).toEqual([
      "JPEG",
      "Much smaller files, with a slight loss of detail.",
    ]);
    expect(inUse(render("settings", { losslessImages: true }))).toEqual([
      "Lossless",
      "Exact pixels, in much larger files.",
    ]);
  });

  const switchLabels = (el: HTMLElement) =>
    [...el.querySelectorAll<HTMLElement>('[role="switch"]')].map(
      (s) =>
        s.getAttribute("aria-label") ??
        el.querySelector(`#${s.getAttribute("aria-labelledby") ?? ""} b`)?.textContent,
    );
  describe("exposure", () => {
    const control = (el: HTMLElement) =>
      el.querySelector<HTMLElement>('[data-segmented="exposure"]');
    const segments = (el: HTMLElement) =>
      [...(control(el)?.querySelectorAll<HTMLButtonElement>('[role="radio"]') ?? [])].map((b) => [
        b.textContent,
        b.getAttribute("aria-checked"),
        !b.disabled,
      ]);
    const notes = (el: HTMLElement) =>
      [...(control(el)?.parentElement?.querySelectorAll(".setting-note") ?? [])].map(
        (p) => p.textContent,
      );

    it("is one flicker period by default: 10 ms on a 50 Hz grid", () => {
      const el = render("settings");
      expect(segments(el)).toEqual([
        ["Adaptive", "false", true],
        ["Locked", "false", true],
        ["10 ms", "true", true],
        ["20 ms", "false", true],
      ]);
      expect(notes(el)).toEqual(["Fixed exposure time of 10 ms."]);
    });

    it("names the times of a 60 Hz grid", () => {
      const el = render("settings", { mainsHz: 60 });
      expect(segments(el).map(([text]) => text)).toEqual([
        "Adaptive",
        "Locked",
        "8.3 ms",
        "16.7 ms",
      ]);
      expect(control(el)?.querySelector(".option-in-use")?.getAttribute("aria-label")).toBe(
        "8.3 milliseconds",
      );
    });

    it("says what each choice does", () => {
      const line = (exposure: "adaptive" | "start" | 2) => notes(render("settings", { exposure }));
      expect(line("adaptive")).toEqual(["Adjusts exposure automatically during recording."]);
      expect(line("start")).toEqual([
        "Selects a fixed exposure automatically at the start of a recording.",
      ]);
      expect(line(2)).toEqual(["Fixed exposure time of 20 ms."]);
    });

    it("dims two periods at a manual 60 fps, and says why", () => {
      const el = render("settings", { frameRate: 60 });
      expect(segments(el)).toEqual([
        ["Adaptive", "false", true],
        ["Locked", "false", true],
        ["10 ms", "true", true],
        ["20 ms", "false", false],
      ]);
      expect(notes(el)).toEqual(["Fixed exposure time of 10 ms.", "20 ms needs 30 fps or less."]);
      expect(render("settings", { frameRate: 60, mainsHz: 60 }).textContent).toContain(
        "16.7 ms needs 30 fps or less.",
      );
    });

    it("says when a frame rate needs an exposure time", () => {
      const el = render("settings", {
        frameRate: 15,
        frameRates: [10, 15, 30],
        autoFrameRates: [10, 30],
        exposure: "adaptive",
      });
      expect(lines(el)).toEqual(["15 fps needs an exposure time set. Recording at 10 fps."]);
    });

    it("can only fix it at the start without manual exposure", () => {
      const el = render("settings", { profile: "laptop", web: {} });
      expect(segments(el)).toEqual([
        ["Adaptive", "false", true],
        ["Locked", "true", true],
        ["10 ms", "false", false],
        ["20 ms", "false", false],
      ]);
      expect(control(el)?.querySelector(".option-chosen")?.textContent).toBe("10 ms");
      expect(notes(el)).toEqual([
        "Selects a fixed exposure automatically at the start of a recording.",
        "10 ms needs manual exposure, which this camera doesn't have. Using Locked instead.",
      ]);
    });
  });

  describe("power grid", () => {
    const control = (el: HTMLElement) => el.querySelector<HTMLElement>('[data-segmented="grid"]');
    const segments = (el: HTMLElement) =>
      [...(control(el)?.querySelectorAll<HTMLButtonElement>('[role="radio"]') ?? [])].map((b) => [
        b.textContent,
        b.getAttribute("aria-checked"),
        !b.disabled,
      ]);

    it("shows the grid guessed, greyed out, while automatic", () => {
      const el = render("settings", { mainsHz: 60 });
      expect(control(el)?.getAttribute("aria-disabled")).toBe("true");
      expect(segments(el)).toEqual([
        ["50 Hz", "false", false],
        ["60 Hz", "true", false],
      ]);
    });

    it("takes taps once set", () => {
      const el = render("settings", { grid: 50, mainsHz: 60 });
      expect(segments(el)).toEqual([
        ["50 Hz", "true", true],
        ["60 Hz", "false", true],
      ]);
    });
  });

  const group = (el: HTMLElement, key: "camera" | "frameRate" | "grid") =>
    el.querySelector<HTMLElement>(`[data-segmented="${key}"]`);
  /** The rates as [figure, checked, tappable], and the lines below them. */
  const rates = (el: HTMLElement) =>
    [...(group(el, "frameRate")?.querySelectorAll<HTMLButtonElement>('[role="radio"]') ?? [])].map(
      (b) => [b.textContent, b.getAttribute("aria-checked"), !b.disabled],
    );
  const lines = (el: HTMLElement) =>
    [
      ...(group(el, "frameRate")?.parentElement?.querySelectorAll(
        ".setting-note-info, .setting-note-warning",
      ) ?? []),
    ].map((p) => p.textContent);

  it("says what the frame rate and the power grid are", () => {
    const el = render("settings");
    const line = (key: "frameRate" | "grid") =>
      group(el, key)?.parentElement?.querySelector(".row-text small")?.textContent;
    expect(line("frameRate")).toBe("Images recorded per second.");
    expect(line("grid")).toBe(
      "Lights flicker with the local electricity grid. Exposure times match it to avoid brightness bands.",
    );
  });

  it("shows the rate automatic picked, greyed out", () => {
    const el = render("settings");
    expect(group(el, "frameRate")?.getAttribute("aria-disabled")).toBe("true");
    expect(rates(el)).toEqual([
      ["10", "false", false],
      ["15", "false", false],
      ["30", "false", false],
      ["60", "true", false],
    ]);
    expect(lines(el)).toEqual([]);
  });

  it("takes taps on the rates the camera can do once automatic is off", () => {
    const el = render("settings", { frameRate: 15, frameRates: [10, 15, 30] });
    expect(rates(el)).toEqual([
      ["10", "false", true],
      ["15", "true", true],
      ["30", "false", true],
      ["60", "false", false],
    ]);
    const tappable = [...el.querySelectorAll<HTMLButtonElement>('[data-action^="fps:"]')]
      .filter((b) => !b.disabled)
      .map((b) => b.dataset.action);
    expect(tappable).toEqual(["fps:10", "fps:15", "fps:30"]);
  });

  it("dims 60 fps at two periods, and says why", () => {
    const el = render("settings", { frameRate: 30, exposure: 2 });
    expect(rates(el)).toEqual([
      ["10", "false", true],
      ["15", "false", true],
      ["30", "true", true],
      ["60", "false", false],
    ]);
    expect(lines(el)).toEqual(["60 fps needs an exposure of 10 ms."]);
    const sixty = render("settings", {
      frameRate: 30,
      mainsHz: 60,
      exposure: 2,
    });
    expect(lines(sixty)).toEqual(["60 fps needs an exposure of 8.3 ms."]);
  });

  it("outlines a chosen rate the camera can't do and says what it records at", () => {
    const el = render("settings", { frameRate: 60, frameRates: [10, 15, 30] });
    const chosen = group(el, "frameRate")?.querySelector(".option-chosen");
    expect(chosen?.textContent).toBe("60");
    expect(chosen?.getAttribute("aria-label")).toBe(
      "60 frames per second, chosen, not available on this camera",
    );
    expect(group(el, "frameRate")?.querySelector(".option-in-use")?.textContent).toBe("30");
    expect(lines(el)).toEqual(["60 fps isn't available on this camera. Recording at 30 fps."]);
  });

  it("outlines a chosen rate the exposure time rules out, as from a backup", () => {
    const el = render("settings", { frameRate: 60, exposure: 2 });
    expect(group(el, "frameRate")?.querySelector(".option-chosen")?.textContent).toBe("60");
    expect(group(el, "frameRate")?.querySelector(".option-in-use")?.textContent).toBe("30");
    expect(lines(el)).toEqual(["60 fps needs an exposure of 10 ms. Recording at 30 fps."]);
  });
});

describe("settings page, camera", () => {
  const group = (el: HTMLElement) => el.querySelector<HTMLElement>('[data-segmented="camera"]');
  /** The cameras as [name, detail, checked, tappable]. */
  const cameras = (el: HTMLElement) =>
    [...(group(el)?.querySelectorAll<HTMLButtonElement>('[role="radio"]') ?? [])].map((b) => [
      b.querySelector("b")?.textContent,
      b.querySelector("small")?.textContent,
      b.getAttribute("aria-checked"),
      !b.disabled,
    ]);
  const note = (el: HTMLElement) =>
    group(el)?.parentElement?.querySelector(".setting-note")?.textContent ?? null;

  it("lists every camera, back before front, and greys them out while automatic is on", () => {
    const el = render("settings");
    expect(group(el)?.getAttribute("aria-disabled")).toBe("true");
    expect(cameras(el)).toEqual([
      ["Ultra-wide", "108° · up to 60 fps", "true", false],
      ["Main", "72° · up to 60 fps", "false", false],
      ["Front", "74° · up to 30 fps", "false", false],
    ]);
    expect(note(el)).toBeNull();
  });

  it("names a flagship's cameras by kind and zoom, and calls a telephoto narrow", () => {
    const el = render("settings", { cameraSet: "flagship" });
    expect(cameras(el).map(([name, detail]) => `${name}: ${detail}`)).toEqual([
      "Ultra-wide: 112° · up to 60 fps",
      "Main: 72° · up to 60 fps",
      "Telephoto 3×: 27° · narrow view",
      "Telephoto 5×: 17° · narrow view",
      "Front ultra-wide: 96° · up to 30 fps",
      "Front main: 72° · up to 30 fps",
    ]);
  });

  it("takes taps on the cameras that can record once automatic is off", () => {
    const el = render("settings", { cameraChoice: { id: "0", name: "Main" } });
    expect(cameras(el).map(([name, , checked, tappable]) => [name, checked, tappable])).toEqual([
      ["Ultra-wide", "false", true],
      ["Main", "true", true],
      ["Front", "false", true],
    ]);
  });

  it("keeps a chosen camera that isn't on this device, outlined, and says what it records with", () => {
    const el = render("settings", { cameraChoice: { id: "0/5", name: "Telephoto 3×" } });
    const chosen = group(el)?.querySelector(".option-chosen");
    expect(chosen?.querySelector("b")?.textContent).toBe("Telephoto 3×");
    expect(chosen?.getAttribute("aria-label")).toBe(
      "Telephoto 3×, Not on this device, chosen, not available",
    );
    expect(group(el)?.querySelector(".option-in-use b")?.textContent).toBe("Ultra-wide");
    expect(note(el)).toBe("The telephoto 3× isn't on this device. Recording with the ultra-wide.");
  });

  it("shows a front camera without a note", () => {
    const el = render("settings", { cameraChoice: { id: "1", name: "Front" } });
    expect(note(el)).toBeNull();
  });

  it("shows the only camera as a row, with nothing to choose", () => {
    const el = render("settings", { web: {}, profile: "laptop" });
    expect(group(el)).toBeNull();
    expect(el.querySelector('[data-switch="autoCamera"]')).toBeNull();
    expect(el.querySelector(".rows > div.row small")?.textContent).toBe(
      "Front camera · the only one",
    );
  });

  it("says where the cameras are without camera access", () => {
    const el = render("settings", { camera: "denied" });
    expect(group(el)).toBeNull();
    expect(el.querySelector('[data-switch="autoCamera"]')).not.toBeNull();
    expect(el.querySelector(".setting-note")?.textContent).toBe(
      "The cameras show here once the app may use the camera.",
    );
  });
});

describe("calibration", () => {
  it("is the first row of the settings, which says what is in use", () => {
    const row = (spec: StateSpec) => render("settings", spec).querySelector(".rows > *");
    expect(row({})?.textContent).toContain("CalibrationFactory calibration");
    expect(row({})?.getAttribute("data-action")).toBe("open:calibration");
    expect(row({ calibration: 0 })?.textContent).toContain("Pixel 9 Pro, desk · 0.21 px");
    const none = row({ profile: "no-own-values", calibrations: "none" });
    expect(none?.querySelector(".setting-note-warning")).not.toBeNull();
  });

  it("is chosen on its page, with details for each and the ways to more", () => {
    const el = render("calibration");
    const choices = [...el.querySelectorAll('.choice-button[role="radio"]')];
    expect(choices.map((c) => c.getAttribute("aria-checked"))).toEqual(["false", "false", "true"]);
    expect(actions(el).filter((a) => !a?.startsWith("choose"))).toEqual([
      "new-calibration:0/3",
      "import:0/3",
      "details:c0",
      "details:c1",
      "details:own:0/3",
      "calibration-camera:0",
      "calibration-camera:1",
    ]);
    expect(el.querySelector(".facts")).toBeNull();
  });

  it("shows the other cameras as a row with what each goes by, one opened at a time", () => {
    const others = (spec: StateSpec) =>
      [...render("calibration", spec).querySelectorAll(".other-camera")].map((e) =>
        e.textContent.trim(),
      );
    expect(others({ calibration: [0, 2] })).toEqual([
      "MainMain, desk · 0.27 px",
      "FrontFactory calibration",
    ]);
    expect(others({ profile: "no-own-values", calibrations: "none" })[0]).toBe("MainNone yet");
    const open = render("calibration", { calibrationCamera: "0" });
    expect(actions(open)).toContain("new-calibration:0");
    expect(actions(open)).toContain("choose:c2");
    // The camera in use keeps the page's one white pill.
    expect(open.querySelectorAll(".action")).toHaveLength(1);
  });

  it("is one section on a device with one camera", () => {
    const el = render("calibration", { web: {}, profile: "laptop" });
    expect(el.querySelector(".other-cameras")).toBeNull();
    expect(el.textContent).not.toContain("In use");
  });

  it("shows details and Delete for the one opened, and asks before deleting", () => {
    const el = render("calibration", { details: 0 });
    expect(el.querySelectorAll(".facts")).toHaveLength(1);
    expect(el.querySelector(".facts")?.textContent).toContain("358.2 × 357.9347.5 × 347.4");
    expect(actions(el)).toContain("share-calibration:c0");
    expect(actions(el)).toContain("ask-delete:c0");
    expect(actions(el).some((a) => a?.startsWith("delete-calibration:"))).toBe(false);
    // The factory calibration can't be deleted.
    const own = render("calibration", { details: "own" });
    expect(own.querySelector(".facts")?.textContent).toContain("347.5 × 347.4");
    expect(actions(own).some((a) => a?.startsWith("ask-delete:"))).toBe(false);
    expect(actions(own)).toContain("share-calibration:own:0/3");
  });

  it("starts from a page with the steps for what is calibrated", () => {
    const el = render("newCalibration");
    expect(el.querySelectorAll(".step")).toHaveLength(5);
    expect(el.querySelector<HTMLInputElement>('[data-key="board-square"]')?.value).toBe("35");
    expect(actions(el)).toEqual(["kind:camera", "kind:imu", "print", "start-calibration:imu"]);
    const camera = render("newCalibration", { calibrationWithImu: false });
    expect(camera.querySelectorAll(".step")).toHaveLength(3);
    expect(camera.querySelector('[data-key="board-square"]')).toBeNull();
    expect(actions(camera).at(-1)).toBe("start-calibration:camera");
  });

  it("offers the camera alone without a usable IMU", () => {
    const el = render("newCalibration", { motion: "denied" });
    expect(actions(el)).toEqual(["print", "start-calibration:camera"]);
  });

  it("ends with the verdict, and after a poor one offers to try again first", () => {
    const good = render("newCalibration", { result: { errorPx: 0.31, imu: "found" } });
    expect(good.querySelector("h2")?.textContent).toBe("Good calibration");
    expect(actions(good)).toEqual(["details:result", "save-calibration", "discard"]);
    const missing = render("newCalibration", { result: { errorPx: 0.31, imu: "noMatch" } });
    expect(actions(missing)[0]).toBe("move-again");
    const poor = render("newCalibration", { result: { errorPx: 1.8 } });
    expect(actions(poor)).toEqual(["details:result", "try-again", "save-calibration"]);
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
