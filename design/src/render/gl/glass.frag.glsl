#version 300 es
// The liquid glass. glass.md explains every step; the uniform names follow tokens.json.
//
// The drops are rounded boxes, merged into one smooth shape. Inside the shape the feed is
// refracted towards the edges, frosted a little, tinted, and lit along the rim. Outside it the
// shape casts a faint shadow and a thin dark rim. Behind an open page the feed itself frosts and
// darkens (the backdrop).
precision highp float;

#define MAX_DROPS 8

uniform vec2 uSize;          // Screen size in px.
uniform float uScale;        // Device pixels per px.

uniform sampler2D uFeed;     // The camera image.
uniform vec4 uFeedRect;      // Where it lies on screen: x, y, width, height in px.
uniform float uFeedOn;
uniform vec3 uOffTop;
uniform vec3 uOffBottom;
uniform sampler2D uFrosted;  // The feed on screen, blurred by glass.frostBlur.
uniform sampler2D uBackdrop; // The feed on screen, blurred by backdrop.blur.

uniform int uDropCount;
uniform vec4 uDrops[MAX_DROPS];  // Centre x, y and half width, half height, in px.

uniform float uBackdropBlur;  // 0–1: how far the backdrop has frosted.
uniform float uBackdropDim;   // 0–1: how far it has darkened.

uniform float uFrost;
uniform float uTint;
uniform vec3 uTintColor;
uniform float uLift;
uniform float uRefraction;
uniform float uRefractionBand;
uniform float uMerge;
uniform float uAntialias;
uniform float uShadowOffset;
uniform float uShadowInner;
uniform float uShadowOuter;
uniform float uShadowStrength;
uniform float uRimWidth;
uniform float uRimStrength;
uniform float uHighlightWidth;
uniform float uHighlightInner;
uniform float uHighlightBase;
uniform vec2 uKeyLight;       // Direction the edge must face to catch the key light.
uniform float uKeyStrength;
uniform float uKeyExponent;
uniform float uFillStrength;
uniform float uFillExponent;

out vec4 outColor;

// Signed distance to a box with half extents b and corner radius r: negative inside.
float roundedBox(vec2 p, vec2 b, float r) {
  vec2 q = abs(p) - b + r;
  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

// Smooth minimum: two shapes closer than k flow into each other.
float smoothMin(float a, float b, float k) {
  float h = max(k - abs(a - b), 0.0) / k;
  return min(a, b) - h * h * k * 0.25;
}

// Distance to the merged drops. Drops shrunk below half a pixel are gone.
float drops(vec2 p) {
  float d = 1e4;
  for (int i = 0; i < MAX_DROPS; i++) {
    if (i >= uDropCount) break;
    vec4 b = uDrops[i];
    if (b.z < 0.5 || b.w < 0.5) continue;
    d = smoothMin(d, roundedBox(p - b.xy, b.zw, min(b.z, b.w)), uMerge);
  }
  return d;
}

vec3 sharp(vec2 p) {
  vec2 at = (p - uFeedRect.xy) / uFeedRect.zw;
  // Beside the image, where it doesn't cover the screen (while calibrating), as without one.
  float inside = step(0.0, at.x) * step(at.x, 1.0) * step(0.0, at.y) * step(at.y, 1.0);
  vec3 off = mix(uOffTop, uOffBottom, p.y / uSize.y);
  return mix(off, texture(uFeed, clamp(at, 0.001, 0.999)).rgb, uFeedOn * inside);
}

// The blurred images were rendered offscreen, where row 0 is the bottom of the screen.
vec2 offscreen(vec2 p) { return vec2(p.x / uSize.x, 1.0 - p.y / uSize.y); }
vec3 frosted(vec2 p) { return texture(uFrosted, offscreen(p)).rgb; }
vec3 backdrop(vec2 p) { return texture(uBackdrop, offscreen(p)).rgb; }

void main() {
  vec2 p = vec2(gl_FragCoord.x, uSize.y * uScale - gl_FragCoord.y) / uScale;

  // The feed, frosting and darkening behind an open page.
  vec3 color = mix(sharp(p), backdrop(p), uBackdropBlur) * (1.0 - uBackdropDim);

  // Soft shadow below the drops, and a thin dark rim just outside their edge.
  float d = drops(p);
  float shadow = 1.0 - smoothstep(uShadowInner, uShadowOuter, drops(p - vec2(0.0, uShadowOffset)));
  color *= 1.0 - shadow * uShadowStrength;
  float outside = smoothstep(-0.6 * uAntialias, 0.4 * uAntialias, d);
  color *= 1.0 - (1.0 - smoothstep(0.0, uRimWidth, d)) * outside * uRimStrength;

  if (d < uAntialias) {
    // Edge normal from the distance field's gradient.
    vec2 e = vec2(0.75, 0.0);
    vec2 n = vec2(drops(p + e.xy) - drops(p - e.xy), drops(p + e.yx) - drops(p - e.yx));
    n /= max(length(n), 1e-4);

    // Refraction: near the edge the glass shows what lies further inwards, like a lens.
    float edge = smoothstep(-uRefractionBand, 0.0, d);
    vec2 q = p - n * edge * edge * edge * uRefraction;

    vec3 back = backdrop(q);
    vec3 glass = mix(mix(sharp(q), back, uBackdropBlur), mix(frosted(q), back, uBackdropBlur), uFrost);
    glass *= 1.0 - uBackdropDim;
    glass = mix(glass, uTintColor, uTint) + uLift;

    // Light on the rim: a key light from the top left, a weaker fill from the bottom right.
    float band = smoothstep(-uHighlightWidth, -uHighlightInner, d);
    float key = pow(max(dot(n, normalize(uKeyLight)), 0.0), uKeyExponent);
    float fill = pow(max(dot(n, -normalize(uKeyLight)), 0.0), uFillExponent);
    glass += band * band * (uHighlightBase + uKeyStrength * key + uFillStrength * fill);

    color = mix(color, glass, clamp(0.5 - d / uAntialias, 0.0, 1.0));
  }

  // Dither by a fraction of one 8-bit step, so the dark "no feed" gradient doesn't band.
  float noise = fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453);
  outColor = vec4(color + (noise - 0.5) / 255.0, 1.0);
}
