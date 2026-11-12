import { describe, expect, it } from "vitest";
import { gaussianKernel, MAX_TAPS } from "./kernel.ts";

const sum = (k: ReturnType<typeof gaussianKernel>) =>
  k.weights.reduce((s, w, i) => s + (i === 0 ? w : 2 * w), 0);

describe("gaussianKernel", () => {
  it.each([0, 1, 2.5, 4, 5.4])("is normalised for σ = %s", (sigma) => {
    expect(sum(gaussianKernel(sigma))).toBeCloseTo(1, 6);
  });

  it("keeps the variance of the Gaussian", () => {
    const k = gaussianKernel(4);
    let variance = 0;
    for (let i = 1; i < k.taps; i++) variance += 2 * (k.weights[i] ?? 0) * (k.offsets[i] ?? 0) ** 2;
    // Merging taps loses a little variance; the cut at 3σ a little more.
    expect(Math.sqrt(variance)).toBeGreaterThan(3.8);
    expect(Math.sqrt(variance)).toBeLessThan(4.05);
  });

  it("refuses kernels that don't fit the shader", () => {
    expect(() => gaussianKernel(12)).toThrow(/too many taps/);
    expect(gaussianKernel(10).taps).toBeLessThanOrEqual(MAX_TAPS);
  });
});
