import { describe, expect, it } from "vitest";
import document from "../../tokens.json" with { type: "json" };
import { canonicalJson, resolveTokens, TokenError } from "./dtcg.ts";
import { T, unusedTokens } from "./index.ts";

const px = (value: number) => ({ value, unit: "px" });
const srgb = (components: number[], alpha = 1) => ({ colorSpace: "srgb", components, alpha });

describe("tokens.json", () => {
  it("is valid and fully resolved", () => {
    const tokens = resolveTokens(document);
    expect(tokens.size).toBeGreaterThan(100);
  });

  it("has no token the mock doesn't use", () => {
    expect(T.size.drop.status).toBe(44);
    expect(unusedTokens()).toEqual([]);
  });

  it("resolves aliases to the aliased value", () => {
    expect(T.size.drop.close).toBe(T.size.drop.status);
    expect(T.color.switchKnobOn).toBe(T.color.card);
  });
});

describe("resolveTokens", () => {
  it("inherits $type from the nearest group", () => {
    const tokens = resolveTokens({
      a: { $type: "dimension", b: { c: { $value: px(4) } } },
    });
    expect(tokens.get("a.b.c")).toEqual({ type: "dimension", value: 4 });
  });

  it("converts units and colours to canonical form", () => {
    const tokens = canonicalJson(
      resolveTokens({
        d: { $type: "duration", $value: { value: 0.25, unit: "s" } },
        c: { $type: "color", $value: { ...srgb([1, 0.2314, 0.1882], 0.5), hex: "#ff3b30" } },
      }),
    );
    expect(tokens).toEqual({ d: 250, c: "#ff3b3080" });
  });

  it("resolves aliases inside composite values", () => {
    const tokens = resolveTokens({
      family: { $type: "fontFamily", $value: "system-ui" },
      body: {
        $type: "typography",
        $value: {
          fontFamily: "{family}",
          fontSize: px(15),
          fontWeight: 400,
          letterSpacing: px(0),
          lineHeight: 1.5,
        },
      },
    });
    expect(tokens.get("body")?.value).toMatchObject({ fontFamily: "system-ui", fontSize: 15 });
  });

  it.each([
    [{ a: { $value: 1 } }, "a: token without $type"],
    [{ a: { $type: "spring", $value: 1 } }, 'a: unsupported $type "spring"'],
    [{ a: { $type: "dimension", $value: { value: 1, unit: "rem" } } }, "a: unit must be one of px"],
    [{ a: { $type: "number", $value: "{b}" } }, "a: alias to unknown token {b}"],
    [
      { a: { $type: "number", $value: "{b}" }, b: { $type: "number", $value: "{a}" } },
      "alias cycle",
    ],
    [
      { a: { $type: "number", $value: "{b}" }, b: { $type: "dimension", $value: px(1) } },
      "a: alias points to a dimension token, expected number",
    ],
    [
      { a: { $type: "color", $value: { ...srgb([1, 0, 0]), hex: "#00ff00" } } },
      "doesn't match components",
    ],
    [{ a: { $type: "cubicBezier", $value: [0, 0, 2, 1] } }, "x1 and x2 must be 0–1"],
    [{ a: { $type: "number", $value: 1, $note: "x" } }, 'unexpected property "$note"'],
  ])("rejects %j", (doc, message) => {
    expect(() => resolveTokens(doc)).toThrow(TokenError);
    expect(() => resolveTokens(doc)).toThrow(message);
  });
});
