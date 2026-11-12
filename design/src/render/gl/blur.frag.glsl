#version 300 es
// One direction of a separable Gaussian blur. Each tap reads between two texels, so the linear
// filter adds both with the right weights (half the texture reads of a plain kernel).
precision highp float;

#define MAX_TAPS 16

uniform sampler2D uSource;
uniform vec2 uTarget;               // Size of the target in texels (may differ from the source).
uniform vec2 uStep;                 // One target texel along the blur direction, in uv.
uniform int uTaps;
uniform float uOffsets[MAX_TAPS];   // In texels; uOffsets[0] is 0.
uniform float uWeights[MAX_TAPS];

out vec4 outColor;

void main() {
  vec2 uv = gl_FragCoord.xy / uTarget;
  vec3 sum = texture(uSource, uv).rgb * uWeights[0];
  for (int i = 1; i < MAX_TAPS; i++) {
    if (i >= uTaps) break;
    vec2 d = uStep * uOffsets[i];
    sum += (texture(uSource, uv + d).rgb + texture(uSource, uv - d).rgb) * uWeights[i];
  }
  outColor = vec4(sum, 1.0);
}
