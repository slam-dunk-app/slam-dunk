#version 300 es
// One triangle that covers the whole viewport.
in vec2 aPosition;
void main() {
  gl_Position = vec4(aPosition, 0.0, 1.0);
}
