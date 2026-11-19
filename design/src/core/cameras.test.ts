import { describe, expect, it } from "vitest";
import {
  autoCamera,
  cameraInUse,
  cameraNames,
  formatZoom,
  kind,
  orderCameras,
  phrase,
  unavailableCamera,
  type Camera,
  type Facing,
} from "./cameras.ts";

const cam = (id: string, facing: Facing, fovDeg: number, main = false, rates = true): Camera => ({
  id,
  facing,
  fovDeg,
  main,
  frameRates: rates ? [10, 25, 30] : [],
  stabilisationOff: true,
});

const phone = [cam("1", "front", 74, true), cam("0", "back", 72, true), cam("0/3", "back", 108)];

describe("names", () => {
  it("name cameras by kind, relative to the main camera of their side", () => {
    expect(Object.fromEntries(cameraNames(phone))).toEqual({
      "1": "Front",
      "0": "Main",
      "0/3": "Ultra-wide",
    });
  });

  it("tell two of a kind apart by zoom, and numbers where even that is the same", () => {
    const all = [cam("0", "back", 72, true), cam("a", "back", 27.2), cam("b", "back", 16.5)];
    expect([...cameraNames(all).values()]).toEqual(["Main", "Telephoto 3×", "Telephoto 5×"]);
    const twins = [cam("0", "back", 72, true), cam("a", "back", 27), cam("b", "back", 27)];
    expect([...cameraNames(twins).values()]).toEqual(["Main", "Telephoto 3× 1", "Telephoto 3× 2"]);
  });

  it("call the only front camera Front, several by kind", () => {
    const two = [cam("1", "front", 72, true), cam("2", "front", 96)];
    expect([...cameraNames(two).values()]).toEqual(["Front main", "Front ultra-wide"]);
  });

  it("find the main camera without the platform's mark, by the most normal view", () => {
    const all = [cam("x", "back", 110), cam("y", "back", 75), cam("z", "back", 25)];
    expect(all.map((c) => kind(c, all))).toEqual(["ultra-wide", "main", "telephoto"]);
  });

  it("read well in a sentence", () => {
    expect(["Ultra-wide", "Main", "Front", "Front main", "Telephoto 3×"].map(phrase)).toEqual([
      "the ultra-wide",
      "the main camera",
      "the front camera",
      "the front main camera",
      "the telephoto 3×",
    ]);
  });

  it("format zoom as camera apps do", () => {
    expect([0.55, 1, 2.5, 3.04].map(formatZoom)).toEqual(["0.6×", "1×", "2.5×", "3×"]);
  });
});

describe("choice", () => {
  it("lists back before front, wide to narrow", () => {
    expect(orderCameras(phone).map((c) => c.id)).toEqual(["0/3", "0", "1"]);
  });

  it("automatic: the widest back camera that can record, else the front, else the widest", () => {
    expect(autoCamera(phone)?.id).toBe("0/3");
    const noUltraWide = phone.map((c) => (c.id === "0/3" ? { ...c, frameRates: [] } : c));
    expect(autoCamera(noUltraWide)?.id).toBe("0");
    expect(autoCamera([cam("u", "front", 64, true)])?.id).toBe("u");
    expect(autoCamera([cam("0", "back", 70, true, false)])?.id).toBe("0");
    expect(autoCamera([])).toBeNull();
  });

  it("uses a manual choice only where it can record, and says when it can't", () => {
    const main = { id: "0", name: "Main" };
    expect(cameraInUse(main, phone)?.id).toBe("0");
    expect(unavailableCamera(main, phone)).toBeNull();
    const gone = { id: "9", name: "Telephoto" };
    expect(cameraInUse(gone, phone)?.id).toBe("0/3");
    expect(unavailableCamera(gone, phone)).toBe(gone);
    const broken = phone.map((c) => (c.id === "0" ? { ...c, frameRates: [] } : c));
    expect(unavailableCamera(main, broken)).toBe(main);
    expect(unavailableCamera("auto", [])).toBeNull();
  });
});
