/**
 * Draws the camera feed and the liquid glass drops with WebGL 2.
 *
 * Per frame: the feed is drawn into a small offscreen image, blurred twice (lightly for the frost
 * inside the glass, heavily for the backdrop behind a page), and then glass.frag.glsl composes
 * the screen from the sharp feed, both blurs and the drops.
 */

import type { Box } from "../../core/layout.ts";
import type { Backdrop } from "../../core/stage.ts";
import { T } from "../../tokens/index.ts";
import blurSource from "./blur.frag.glsl?raw";
import feedSource from "./feed.frag.glsl?raw";
import glassSource from "./glass.frag.glsl?raw";
import { gaussianKernel, type Kernel } from "./kernel.ts";
import vertexSource from "./fullscreen.vert.glsl?raw";

const MAX_DROPS = 8;
/** The frost blur runs at a quarter, the backdrop blur at an eighth of the screen resolution. */
const FROST_DOWNSCALE = 4;
const BACKDROP_DOWNSCALE = 8;

export interface Rect {
  readonly x: number;
  readonly y: number;
  readonly width: number;
  readonly height: number;
}

export interface GlassFrame {
  /** The camera image, or null without one. */
  readonly feed: TexImageSource | null;
  /** True when the feed's pixels changed since the last frame (always, for video). */
  readonly feedChanged: boolean;
  /** Where the feed image lies on screen, in px. */
  readonly feedRect: Rect;
  readonly drops: readonly Box[];
  readonly backdrop: Backdrop;
}

interface Target {
  readonly texture: WebGLTexture;
  readonly framebuffer: WebGLFramebuffer;
  readonly width: number;
  readonly height: number;
}

type Uniforms = Record<string, WebGLUniformLocation | null>;

interface Program {
  readonly program: WebGLProgram;
  readonly uniforms: Uniforms;
}

/** "#rrggbbaa" → [r, g, b] in 0–1. */
export function rgb(hex: string): [number, number, number] {
  const n = Number.parseInt(hex.slice(1, 7), 16);
  return [(n >> 16) / 255, ((n >> 8) & 255) / 255, (n & 255) / 255];
}

export class GlassRenderer {
  readonly #gl: WebGL2RenderingContext;
  readonly #canvas: HTMLCanvasElement;
  readonly #feedProgram: Program;
  readonly #blurProgram: Program;
  readonly #glassProgram: Program;
  readonly #feedTexture: WebGLTexture;
  #feedSource: TexImageSource | null = null;
  #targets: { feed: Target; frostA: Target; frostB: Target; backA: Target; backB: Target } | null =
    null;
  #frostKernel: Kernel = gaussianKernel(0);
  #backdropKernel: Kernel = gaussianKernel(0);
  #width = 0;
  #height = 0;
  #scale = 1;

  /** Returns null where WebGL 2 is unavailable, lost, or can't build the shaders. */
  static create(canvas: HTMLCanvasElement): GlassRenderer | null {
    const gl = canvas.getContext("webgl2", {
      antialias: false,
      alpha: false,
      premultipliedAlpha: false,
      // Keeps the last frame readable, for screenshots of stills and videos.
      preserveDrawingBuffer: true,
    });
    if (!gl || gl.isContextLost()) return null;
    try {
      return new GlassRenderer(canvas, gl);
    } catch (error) {
      console.error(error);
      return null;
    }
  }

  private constructor(canvas: HTMLCanvasElement, gl: WebGL2RenderingContext) {
    this.#canvas = canvas;
    this.#gl = gl;
    this.#feedProgram = this.#program(feedSource, [
      "uSize",
      "uTarget",
      "uFeed",
      "uFeedRect",
      "uFeedOn",
      "uOffTop",
      "uOffBottom",
    ]);
    this.#blurProgram = this.#program(blurSource, [
      "uSource",
      "uTarget",
      "uStep",
      "uTaps",
      "uOffsets",
      "uWeights",
    ]);
    this.#glassProgram = this.#program(glassSource, GLASS_UNIFORMS);

    const buffer = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
    for (const p of [this.#feedProgram, this.#blurProgram, this.#glassProgram]) {
      const location = gl.getAttribLocation(p.program, "aPosition");
      gl.enableVertexAttribArray(location);
      gl.vertexAttribPointer(location, 2, gl.FLOAT, false, 0, 0);
    }

    this.#feedTexture = this.#texture(true);
    this.#setConstants();
  }

  /** Sets the canvas size in px and device pixels per px. */
  resize(width: number, height: number, scale: number): void {
    if (width === this.#width && height === this.#height && scale === this.#scale) return;
    this.#width = width;
    this.#height = height;
    this.#scale = scale;
    this.#canvas.width = Math.round(width * scale);
    this.#canvas.height = Math.round(height * scale);
    this.#disposeTargets();
    const small = (k: number) => [Math.ceil(width / k), Math.ceil(height / k)] as const;
    const [fw, fh] = small(FROST_DOWNSCALE);
    const [bw, bh] = small(BACKDROP_DOWNSCALE);
    this.#targets = {
      feed: this.#target(fw, fh),
      frostA: this.#target(fw, fh),
      frostB: this.#target(fw, fh),
      backA: this.#target(bw, bh),
      backB: this.#target(bw, bh),
    };
    this.#frostKernel = gaussianKernel(T.glass.frostBlur / FROST_DOWNSCALE);
    this.#backdropKernel = gaussianKernel(T.backdrop.blur / BACKDROP_DOWNSCALE);
  }

  draw(frame: GlassFrame): void {
    const gl = this.#gl;
    const targets = this.#targets;
    if (!targets) return;

    if (frame.feed && (frame.feed !== this.#feedSource || frame.feedChanged)) {
      gl.bindTexture(gl.TEXTURE_2D, this.#feedTexture);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, frame.feed);
      gl.generateMipmap(gl.TEXTURE_2D);
    }
    this.#feedSource = frame.feed;
    const feedOn = frame.feed ? 1 : 0;
    const rect = [frame.feedRect.x, frame.feedRect.y, frame.feedRect.width, frame.feedRect.height];

    // 1. The feed, small.
    const feed = this.#feedProgram;
    gl.useProgram(feed.program);
    this.#bindTexture(0, this.#feedTexture);
    gl.uniform1i(feed.uniforms.uFeed ?? null, 0);
    gl.uniform2f(feed.uniforms.uSize ?? null, this.#width, this.#height);
    gl.uniform4fv(feed.uniforms.uFeedRect ?? null, rect);
    gl.uniform1f(feed.uniforms.uFeedOn ?? null, feedOn);
    this.#drawInto(targets.feed, feed.uniforms.uTarget ?? null);

    // 2. Frost: blur across, then down.
    this.#blur(targets.feed, targets.frostA, [1, 0], this.#frostKernel);
    this.#blur(targets.frostA, targets.frostB, [0, 1], this.#frostKernel);
    // 3. Backdrop: half the resolution again, then a wider blur.
    this.#blur(targets.feed, targets.backA, [1, 0], this.#backdropKernel);
    this.#blur(targets.backA, targets.backB, [0, 1], this.#backdropKernel);

    // 4. The screen.
    const glass = this.#glassProgram;
    const u = glass.uniforms;
    gl.useProgram(glass.program);
    this.#bindTexture(0, this.#feedTexture);
    this.#bindTexture(1, targets.frostB.texture);
    this.#bindTexture(2, targets.backB.texture);
    gl.uniform2f(u.uSize ?? null, this.#width, this.#height);
    gl.uniform1f(u.uScale ?? null, this.#scale);
    gl.uniform4fv(u.uFeedRect ?? null, rect);
    gl.uniform1f(u.uFeedOn ?? null, feedOn);
    gl.uniform1f(u.uBackdropBlur ?? null, frame.backdrop.blur);
    gl.uniform1f(u.uBackdropDim ?? null, frame.backdrop.dim);
    const drops = new Float32Array(4 * MAX_DROPS);
    const count = Math.min(MAX_DROPS, frame.drops.length);
    for (let i = 0; i < count; i++) {
      const b = frame.drops[i];
      if (b) drops.set([b.x, b.y, Math.max(0, b.w / 2), Math.max(0, b.h / 2)], 4 * i);
    }
    gl.uniform1i(u.uDropCount ?? null, count);
    gl.uniform4fv(u.uDrops ?? null, drops);
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    gl.viewport(0, 0, this.#canvas.width, this.#canvas.height);
    gl.drawArrays(gl.TRIANGLES, 0, 3);
  }

  dispose(): void {
    this.#disposeTargets();
    const gl = this.#gl;
    gl.deleteTexture(this.#feedTexture);
    for (const p of [this.#feedProgram, this.#blurProgram, this.#glassProgram]) {
      gl.deleteProgram(p.program);
    }
  }

  #blur(source: Target, target: Target, [dx, dy]: [number, number], kernel: Kernel): void {
    const gl = this.#gl;
    const p = this.#blurProgram;
    gl.useProgram(p.program);
    this.#bindTexture(0, source.texture);
    gl.uniform1i(p.uniforms.uSource ?? null, 0);
    // The kernel is in texels of the target, which may be smaller than the source.
    gl.uniform2f(p.uniforms.uStep ?? null, dx / target.width, dy / target.height);
    gl.uniform1i(p.uniforms.uTaps ?? null, kernel.taps);
    gl.uniform1fv(p.uniforms.uOffsets ?? null, kernel.offsets);
    gl.uniform1fv(p.uniforms.uWeights ?? null, kernel.weights);
    this.#drawInto(target, p.uniforms.uTarget ?? null);
  }

  #drawInto(target: Target, sizeUniform: WebGLUniformLocation | null): void {
    const gl = this.#gl;
    gl.bindFramebuffer(gl.FRAMEBUFFER, target.framebuffer);
    gl.viewport(0, 0, target.width, target.height);
    gl.uniform2f(sizeUniform, target.width, target.height);
    gl.drawArrays(gl.TRIANGLES, 0, 3);
  }

  #bindTexture(unit: number, texture: WebGLTexture): void {
    const gl = this.#gl;
    gl.activeTexture(gl.TEXTURE0 + unit);
    gl.bindTexture(gl.TEXTURE_2D, texture);
  }

  #setConstants(): void {
    const gl = this.#gl;
    const off = [rgb(T.color.feedUnavailableTop), rgb(T.color.feedUnavailableBottom)] as const;

    gl.useProgram(this.#feedProgram.program);
    gl.uniform3fv(this.#feedProgram.uniforms.uOffTop ?? null, off[0]);
    gl.uniform3fv(this.#feedProgram.uniforms.uOffBottom ?? null, off[1]);

    const g = T.glass;
    const u = this.#glassProgram.uniforms;
    const set = (name: string, value: number) => {
      gl.uniform1f(u[name] ?? null, value);
    };
    gl.useProgram(this.#glassProgram.program);
    gl.uniform1i(u.uFeed ?? null, 0);
    gl.uniform1i(u.uFrosted ?? null, 1);
    gl.uniform1i(u.uBackdrop ?? null, 2);
    gl.uniform3fv(u.uOffTop ?? null, off[0]);
    gl.uniform3fv(u.uOffBottom ?? null, off[1]);
    gl.uniform3fv(u.uTintColor ?? null, rgb(T.color.glassTint));
    gl.uniform2f(u.uKeyLight ?? null, g.keyLight.x, g.keyLight.y);
    set("uFrost", g.frost);
    set("uTint", g.tint);
    set("uLift", g.lift);
    set("uRefraction", g.refraction);
    set("uRefractionBand", g.refractionBand);
    set("uMerge", g.merge);
    set("uAntialias", g.antialias);
    set("uShadowOffset", g.shadowOffset);
    set("uShadowInner", g.shadowInner);
    set("uShadowOuter", g.shadowOuter);
    set("uShadowStrength", g.shadowStrength);
    set("uRimWidth", g.rimWidth);
    set("uRimStrength", g.rimStrength);
    set("uHighlightWidth", g.highlightWidth);
    set("uHighlightInner", g.highlightInner);
    set("uHighlightBase", g.highlightBase);
    set("uKeyStrength", g.keyLight.strength);
    set("uKeyExponent", g.keyLight.exponent);
    set("uFillStrength", g.fillLight.strength);
    set("uFillExponent", g.fillLight.exponent);
  }

  #program(fragment: string, names: readonly string[]): Program {
    const gl = this.#gl;
    const program = gl.createProgram();
    gl.attachShader(program, this.#shader(gl.VERTEX_SHADER, vertexSource));
    gl.attachShader(program, this.#shader(gl.FRAGMENT_SHADER, fragment));
    gl.linkProgram(program);
    if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
      throw new Error(`Shader program failed to link: ${gl.getProgramInfoLog(program) ?? ""}`);
    }
    const uniforms: Uniforms = {};
    for (const name of names) uniforms[name] = gl.getUniformLocation(program, name);
    return { program, uniforms };
  }

  #shader(type: GLenum, source: string): WebGLShader {
    const gl = this.#gl;
    const shader = gl.createShader(type);
    if (!shader) throw new Error("Couldn't create a shader");
    gl.shaderSource(shader, source);
    gl.compileShader(shader);
    if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
      throw new Error(`Shader failed to compile: ${gl.getShaderInfoLog(shader) ?? ""}`);
    }
    return shader;
  }

  #texture(mipmaps: boolean): WebGLTexture {
    const gl = this.#gl;
    const texture = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, texture);
    gl.texParameteri(
      gl.TEXTURE_2D,
      gl.TEXTURE_MIN_FILTER,
      mipmaps ? gl.LINEAR_MIPMAP_LINEAR : gl.LINEAR,
    );
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    // A 1×1 black texture until the first image arrives.
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, 1, 1, 0, gl.RGBA, gl.UNSIGNED_BYTE, new Uint8Array(4));
    return texture;
  }

  #target(width: number, height: number): Target {
    const gl = this.#gl;
    const texture = this.#texture(false);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, width, height, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
    const framebuffer = gl.createFramebuffer();
    gl.bindFramebuffer(gl.FRAMEBUFFER, framebuffer);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, texture, 0);
    return { texture, framebuffer, width, height };
  }

  #disposeTargets(): void {
    if (!this.#targets) return;
    for (const t of Object.values(this.#targets)) {
      this.#gl.deleteFramebuffer(t.framebuffer);
      this.#gl.deleteTexture(t.texture);
    }
    this.#targets = null;
  }
}

const GLASS_UNIFORMS = [
  "uSize",
  "uScale",
  "uFeed",
  "uFeedRect",
  "uFeedOn",
  "uOffTop",
  "uOffBottom",
  "uFrosted",
  "uBackdrop",
  "uDropCount",
  "uDrops",
  "uBackdropBlur",
  "uBackdropDim",
  "uFrost",
  "uTint",
  "uTintColor",
  "uLift",
  "uRefraction",
  "uRefractionBand",
  "uMerge",
  "uAntialias",
  "uShadowOffset",
  "uShadowInner",
  "uShadowOuter",
  "uShadowStrength",
  "uRimWidth",
  "uRimStrength",
  "uHighlightWidth",
  "uHighlightInner",
  "uHighlightBase",
  "uKeyLight",
  "uKeyStrength",
  "uKeyExponent",
  "uFillStrength",
  "uFillExponent",
] as const;
