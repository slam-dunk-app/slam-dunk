#version 300 es
// Draws the camera feed, scaled to cover the screen, into a small offscreen image that the blur
// passes then soften. Without a camera image it draws the dark "no feed" gradient instead.
precision highp float;

uniform vec2 uSize;        // Target size in px (CSS px, before any downscaling).
uniform vec2 uTarget;      // Target size in texels.
uniform sampler2D uFeed;
uniform vec4 uFeedRect;    // Where the feed image lies on screen: x, y, width, height in px.
uniform float uFeedOn;     // 1 with a camera image, 0 without.
uniform vec3 uOffTop;
uniform vec3 uOffBottom;

out vec4 outColor;

void main() {
  vec2 p = vec2(gl_FragCoord.x, uTarget.y - gl_FragCoord.y) / uTarget * uSize;
  vec2 at = (p - uFeedRect.xy) / uFeedRect.zw;
  // Beside the image, where it doesn't cover the screen (while calibrating), as without one.
  float inside = step(0.0, at.x) * step(at.x, 1.0) * step(0.0, at.y) * step(at.y, 1.0);
  vec3 off = mix(uOffTop, uOffBottom, p.y / uSize.y);
  outColor = vec4(mix(off, texture(uFeed, clamp(at, 0.001, 0.999)).rgb, uFeedOn * inside), 1.0);
}
