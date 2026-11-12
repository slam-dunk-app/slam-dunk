/**
 * Reader for the subset of the W3C Design Tokens Format (2025.10) that tokens.json uses.
 *
 * It validates every token, resolves aliases and reduces each value to its canonical form:
 * colours as "#rrggbbaa", dimensions as px numbers, durations as ms numbers. The canonical form
 * is also what every platform's generated tokens must reproduce (see README.md, "Conformance").
 *
 * This module has no dependencies on the browser or on Node, so the mock and the tools share it.
 */

export type TokenType =
  | "color"
  | "dimension"
  | "duration"
  | "number"
  | "fontFamily"
  | "fontWeight"
  | "cubicBezier"
  | "transition"
  | "shadow"
  | "typography";

export type CubicBezier = readonly [number, number, number, number];

export interface Transition {
  readonly duration: number;
  readonly delay: number;
  readonly timingFunction: CubicBezier;
}

export interface Shadow {
  readonly color: string;
  readonly offsetX: number;
  readonly offsetY: number;
  readonly blur: number;
  readonly spread: number;
}

export interface Typography {
  readonly fontFamily: string;
  readonly fontSize: number;
  readonly fontWeight: number;
  readonly letterSpacing: number;
  readonly lineHeight: number;
}

/** A token value in canonical form, keyed by its type. */
export interface ValueOf {
  color: string;
  dimension: number;
  duration: number;
  number: number;
  fontFamily: string;
  fontWeight: number;
  cubicBezier: CubicBezier;
  transition: Transition;
  shadow: Shadow;
  typography: Typography;
}

export type CanonicalValue = ValueOf[TokenType];

export interface ResolvedToken {
  readonly type: TokenType;
  readonly value: CanonicalValue;
}

/** Every token, keyed by its dot-separated path, in document order. */
export type ResolvedTokens = ReadonlyMap<string, ResolvedToken>;

export class TokenError extends Error {
  readonly path: string;

  constructor(path: string, message: string) {
    super(`${path || "(root)"}: ${message}`);
    this.name = "TokenError";
    this.path = path;
  }
}

const TYPES: ReadonlySet<string> = new Set<TokenType>([
  "color",
  "dimension",
  "duration",
  "number",
  "fontFamily",
  "fontWeight",
  "cubicBezier",
  "transition",
  "shadow",
  "typography",
]);

const GROUP_PROPERTIES: ReadonlySet<string> = new Set(["$type", "$description", "$extensions"]);
const TOKEN_PROPERTIES: ReadonlySet<string> = new Set([
  "$value",
  "$type",
  "$description",
  "$extensions",
]);
const ALIAS = /^\{([^{}]+)\}$/;

type Json = null | boolean | number | string | readonly Json[] | { readonly [key: string]: Json };
type JsonObject = Readonly<Record<string, Json>>;

interface RawToken {
  readonly type: TokenType;
  readonly value: Json;
}

const isObject = (v: unknown): v is JsonObject =>
  typeof v === "object" && v !== null && !Array.isArray(v);

/**
 * Validates a parsed tokens.json and returns every token in canonical form.
 * Throws a TokenError naming the first offending token.
 */
export function resolveTokens(document: unknown): ResolvedTokens {
  if (!isObject(document)) throw new TokenError("", "expected an object");
  const raw = new Map<string, RawToken>();
  collect(document, "", undefined, raw);

  const resolved = new Map<string, ResolvedToken>();
  const resolving = new Set<string>();

  const resolve = (path: string, expected: TokenType | undefined, from: string): ResolvedToken => {
    const done = resolved.get(path);
    if (done) return check(done, expected, from);
    const token = raw.get(path);
    if (!token) throw new TokenError(from, `alias to unknown token {${path}}`);
    if (resolving.has(path)) throw new TokenError(from, `alias cycle through {${path}}`);
    resolving.add(path);
    const value = canonical(token.type, token.value, path, (p, t) => resolve(p, t, path));
    resolving.delete(path);
    const result: ResolvedToken = { type: token.type, value };
    resolved.set(path, result);
    return check(result, expected, from);
  };

  // In document order; `resolved` is in the order aliases were followed.
  const ordered = new Map<string, ResolvedToken>();
  for (const path of raw.keys()) ordered.set(path, resolve(path, undefined, path));
  return ordered;
}

function check(token: ResolvedToken, expected: TokenType | undefined, from: string): ResolvedToken {
  if (expected && token.type !== expected) {
    throw new TokenError(from, `alias points to a ${token.type} token, expected ${expected}`);
  }
  return token;
}

function collect(
  node: JsonObject,
  path: string,
  inherited: TokenType | undefined,
  out: Map<string, RawToken>,
): void {
  const own = node.$type;
  if (own !== undefined && (typeof own !== "string" || !TYPES.has(own))) {
    throw new TokenError(path, `unsupported $type ${JSON.stringify(own)}`);
  }
  const type = (own as TokenType | undefined) ?? inherited;
  checkDescription(node, path);

  if ("$value" in node) {
    for (const key of Object.keys(node)) {
      if (!TOKEN_PROPERTIES.has(key)) throw new TokenError(path, `unexpected property "${key}"`);
    }
    if (!type) throw new TokenError(path, "token without $type (on itself or a parent group)");
    out.set(path, { type, value: node.$value });
    return;
  }

  for (const [key, child] of Object.entries(node)) {
    if (key.startsWith("$")) {
      if (!GROUP_PROPERTIES.has(key)) throw new TokenError(path, `unexpected property "${key}"`);
      continue;
    }
    const childPath = path ? `${path}.${key}` : key;
    if (/[{}.]/.test(key)) throw new TokenError(childPath, "names must not contain { } or .");
    if (!isObject(child)) throw new TokenError(childPath, "expected a token or a group");
    collect(child, childPath, type, out);
  }
}

function checkDescription(node: JsonObject, path: string): void {
  if ("$description" in node && typeof node.$description !== "string") {
    throw new TokenError(path, "$description must be a string");
  }
}

type Lookup = (path: string, type: TokenType) => ResolvedToken;

function canonical(type: TokenType, value: Json, path: string, lookup: Lookup): CanonicalValue {
  const alias = typeof value === "string" ? ALIAS.exec(value) : null;
  if (alias?.[1] !== undefined) return lookup(alias[1], type).value;

  const sub = <T extends TokenType>(t: T, v: Json | undefined, field: string): ValueOf[T] => {
    if (v === undefined) throw new TokenError(path, `missing ${field}`);
    return canonical(t, v, `${path}.${field}`, lookup) as ValueOf[T];
  };

  switch (type) {
    case "color":
      return color(value, path);
    case "dimension":
      return measure(value, path, { px: 1 });
    case "duration":
      return measure(value, path, { ms: 1, s: 1000 });
    case "number":
      return finite(value, path);
    case "fontFamily":
      if (typeof value !== "string" || value === "") {
        throw new TokenError(path, "fontFamily must be a non-empty string");
      }
      return value;
    case "fontWeight": {
      const weight = finite(value, path);
      if (weight < 1 || weight > 1000) throw new TokenError(path, "fontWeight must be 1–1000");
      return weight;
    }
    case "cubicBezier":
      return bezier(value, path);
    case "transition": {
      const v = fields(value, path, ["duration", "delay", "timingFunction"]);
      return {
        duration: sub("duration", v.duration, "duration"),
        delay: sub("duration", v.delay, "delay"),
        timingFunction: sub("cubicBezier", v.timingFunction, "timingFunction"),
      };
    }
    case "shadow": {
      const v = fields(value, path, ["color", "offsetX", "offsetY", "blur", "spread"]);
      return {
        color: sub("color", v.color, "color"),
        offsetX: sub("dimension", v.offsetX, "offsetX"),
        offsetY: sub("dimension", v.offsetY, "offsetY"),
        blur: sub("dimension", v.blur, "blur"),
        spread: sub("dimension", v.spread, "spread"),
      };
    }
    case "typography": {
      const v = fields(value, path, [
        "fontFamily",
        "fontSize",
        "fontWeight",
        "letterSpacing",
        "lineHeight",
      ]);
      return {
        fontFamily: sub("fontFamily", v.fontFamily, "fontFamily"),
        fontSize: sub("dimension", v.fontSize, "fontSize"),
        fontWeight: sub("fontWeight", v.fontWeight, "fontWeight"),
        letterSpacing: sub("dimension", v.letterSpacing, "letterSpacing"),
        lineHeight: sub("number", v.lineHeight, "lineHeight"),
      };
    }
  }
}

function fields(value: Json, path: string, names: readonly string[]): JsonObject {
  if (!isObject(value)) throw new TokenError(path, "expected an object");
  for (const key of Object.keys(value)) {
    if (!names.includes(key)) throw new TokenError(path, `unexpected field "${key}"`);
  }
  return value;
}

function finite(value: Json, path: string): number {
  if (typeof value !== "number" || !Number.isFinite(value)) {
    throw new TokenError(path, "expected a finite number");
  }
  return value;
}

function measure(value: Json, path: string, units: Readonly<Record<string, number>>): number {
  const v = fields(value, path, ["value", "unit"]);
  const unit = v.unit;
  const factor = typeof unit === "string" ? units[unit] : undefined;
  if (factor === undefined) {
    throw new TokenError(path, `unit must be one of ${Object.keys(units).join(", ")}`);
  }
  return finite(v.value ?? null, path) * factor;
}

function bezier(value: Json, path: string): CubicBezier {
  if (!Array.isArray(value) || value.length !== 4) {
    throw new TokenError(path, "cubicBezier must be [x1, y1, x2, y2]");
  }
  const [x1, y1, x2, y2] = (value as readonly Json[]).map((n) => finite(n, path)) as [
    number,
    number,
    number,
    number,
  ];
  if (x1 < 0 || x1 > 1 || x2 < 0 || x2 > 1) throw new TokenError(path, "x1 and x2 must be 0–1");
  return [x1, y1, x2, y2];
}

const byte = (unit: number): string =>
  Math.round(unit * 255)
    .toString(16)
    .padStart(2, "0");

function color(value: Json, path: string): string {
  const v = fields(value, path, ["colorSpace", "components", "alpha", "hex"]);
  if (v.colorSpace !== "srgb") throw new TokenError(path, 'only the "srgb" colour space is used');
  const components = v.components;
  if (!Array.isArray(components) || components.length !== 3) {
    throw new TokenError(path, "components must be [r, g, b]");
  }
  const rgb = (components as readonly Json[]).map((c) => finite(c, path));
  const alpha = v.alpha === undefined ? 1 : finite(v.alpha, path);
  if ([...rgb, alpha].some((c) => c < 0 || c > 1)) {
    throw new TokenError(path, "components and alpha must be 0–1");
  }
  const hex = `#${rgb.map(byte).join("")}`;
  if (v.hex !== undefined && (typeof v.hex !== "string" || v.hex.toLowerCase() !== hex)) {
    throw new TokenError(path, `hex ${JSON.stringify(v.hex)} doesn't match components (${hex})`);
  }
  return hex + byte(alpha);
}

/**
 * The canonical form as plain JSON: each token path mapped to its value. Platforms compare their
 * generated tokens against this (see README.md).
 */
export function canonicalJson(tokens: ResolvedTokens): Record<string, CanonicalValue> {
  return Object.fromEntries([...tokens].map(([path, token]) => [path, token.value]));
}
