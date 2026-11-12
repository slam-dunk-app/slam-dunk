/** Gaussian blur kernels for blur.frag.glsl. */

export const MAX_TAPS = 16;

export interface Kernel {
  /** Tap 0 is the centre; every other tap is read on both sides. In texels. */
  readonly offsets: Float32Array;
  readonly weights: Float32Array;
  readonly taps: number;
}

/**
 * A Gaussian with standard deviation `sigma` texels, cut at 3σ and normalised. Neighbouring texels
 * are merged into one tap read between them, which the GPU's linear filter weighs exactly.
 */
export function gaussianKernel(sigma: number): Kernel {
  const radius = Math.ceil(3 * sigma);
  if (Math.ceil(radius / 2) + 1 > MAX_TAPS) {
    throw new Error(`Blur of σ = ${sigma} texels needs too many taps; downscale more first.`);
  }
  const discrete = Array.from({ length: radius + 1 }, (_, i) =>
    sigma > 0 ? Math.exp(-(i * i) / (2 * sigma * sigma)) : i === 0 ? 1 : 0,
  );
  const total = discrete.reduce((sum, w, i) => sum + (i === 0 ? w : 2 * w), 0);
  const w = discrete.map((x) => x / total);

  const offsets = [0];
  const weights = [w[0] ?? 1];
  for (let i = 1; i <= radius; i += 2) {
    const a = w[i] ?? 0;
    const b = w[i + 1] ?? 0;
    offsets.push(a + b > 0 ? (i * a + (i + 1) * b) / (a + b) : i);
    weights.push(a + b);
  }
  const pad = (xs: number[]) => Float32Array.from({ length: MAX_TAPS }, (_, i) => xs[i] ?? 0);
  return { offsets: pad(offsets), weights: pad(weights), taps: offsets.length };
}
