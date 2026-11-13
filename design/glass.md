# The liquid glass

How the glass drops and the frosted backdrop are drawn. Every parameter is a
token under `glass` or `backdrop` in [`tokens.json`](tokens.json). The
reference implementation is the WebGL shader
[`src/render/gl/glass.frag.glsl`](src/render/gl/glass.frag.glsl), whose uniforms
carry the same names.

The glass is one fixed look, the same over every scene: mostly transparent, so
the feed shows through almost sharp, bending only near the edges. It doesn't
adapt its colour to the background.

## Inputs per frame

- The camera image and where it lies on screen (scaled to cover the screen).
- Two blurred copies of the feed as it appears on screen: one blurred by
  `glass.frostBlur` (the frost inside the glass) and one by `backdrop.blur`
  (behind a page). Both are Gaussian blurs; the values are standard deviations
  in px. They can be computed at reduced resolution: the mock blurs at a
  quarter and an eighth of the screen resolution.
- The drops: centre, width and height of each, in px, straight from the
  springs. A drop below half a pixel in either direction is skipped.
- The backdrop state: `blur` from 0 (sharp) to 1 (fully frosted) and `dim`
  from 0 to `backdrop.dim`, both following their targets as described in
  [`behaviour.md`](behaviour.md).

All lengths are in px (dp on Android, pt on iOS). Colours are sRGB, mixed as
stored (no linearisation), which is what the approved look was tuned with.

## The shape

Each drop is a rounded box whose corner radius is half its shorter side, so a
square drop is a circle and a wide one is a pill. Its signed distance
(negative inside) is

```
box(p, half, r) = length(max(|p| - half + r, 0)) + min(max(qx, qy), 0) - r
                  where q = |p| - half + r
```

The drops merge with a smooth minimum, so drops closer than `glass.merge`
flow into each other like liquid:

```
smoothMin(a, b, k) = min(a, b) - h² k / 4,   h = max(k - |a - b|, 0) / k
d(p) = smoothMin over all drops of box(p - centre, half, min(half))
```

`d(p)` is the distance from point `p` to the merged shape. Everything below
works on this one field.

## Outside the glass

1. **Backdrop:** `color = mix(sharp(p), backdropBlur(p), blur) × (1 - dim)`.
2. **Shadow:** the field shifted down by `glass.shadowOffset` gives a soft
   shadow. It is full strength at distance `glass.shadowInner` and gone at
   `glass.shadowOuter`:
   `color ×= 1 - (1 - smoothstep(shadowInner, shadowOuter, d(p - (0, shadowOffset)))) × shadowStrength`.
3. **Rim:** a thin dark line just outside the edge, fading out over
   `glass.rimWidth`, with strength `glass.rimStrength`. It is masked to the
   outside of the edge with a smooth step over the antialiasing width.

## Inside the glass

Where `d(p) < glass.antialias`:

1. **Edge normal** `n`: the normalised gradient of `d`, by central differences
   of ±0.75 px.
2. **Refraction:** near the edge the glass shows what lies further inwards,
   like the rim of a lens. With `e = smoothstep(-refractionBand, 0, d)`,
   sample at `q = p - n × e³ × glass.refraction`. Deep inside (more than
   `glass.refractionBand` from the edge) nothing bends.
3. **Frost:** `glass = mix(sharp(q), frosted(q), glass.frost)`; behind a page
   both are replaced by the backdrop blur in proportion to `blur`, then
   darkened by `dim`, exactly like the feed outside.
4. **Tint and lift:** `glass = mix(glass, color.glass.tint, glass.tint) + glass.lift`.
   The tint darkens slightly, so white icons hold on bright scenes; the lift
   keeps dark scenes from swallowing the glass.
5. **Light on the rim:** inside a band from `glass.highlightWidth` to
   `glass.highlightInner` inside the edge
   (`band = smoothstep(-highlightWidth, -highlightInner, d)`):
   ```
   key  = max(n · normalize(keyLight), 0) ^ keyLight.exponent
   fill = max(n · -normalize(keyLight), 0) ^ fillLight.exponent
   glass += band² × (highlightBase + keyLight.strength × key + fillLight.strength × fill)
   ```
   `glass.keyLight.x`, `.y` is the direction the edge must face to catch the
   key light: up and to the left. The fill light comes from the opposite side.
6. **Antialiasing:** the result blends into the outside over
   `glass.antialias`: `mix(outside, glass, clamp(0.5 - d / antialias, 0, 1))`.

Icons, text and the record button's disc are drawn on top of the glass, not in
it. Icons carry `shadow.icon` so they stay readable on bright scenes.

## Without the shader

Where the shader can't run (no WebGL 2 in a browser), the layout, motion and behaviour stay the same and
only the glass gets simpler:

- The feed is drawn as an image. Behind a page it is blurred by
  `blur × backdrop.blur` and darkened by `dim`, with the platform's own blur.
- Each drop is a frosted disc (or pill): the feed behind it blurred by
  `glass.frostBlur`, tinted towards `color.glass.tint` by `glass.tint`, with a
  1 px light rim at `glass.highlightBase + glass.fillLight.strength` opacity
  and the glass's shadow (`glass.shadowOffset`, `glass.shadowOuter`,
  `glass.shadowStrength`). Its size follows the drop's springs.
- Drops don't merge and nothing refracts.

The mock switches to this on its own when WebGL 2 is missing.

## On the platforms

The maths is small and portable; only the plumbing differs.

- **Android:** OpenGL ES 3, running this directory's WebGL 2 shaders
  unchanged (GLSL ES 3.00 is the same language). One extra pass copies the
  camera's external texture into a regular texture first. Every phone from
  Android 10 on has OpenGL ES 3, so no fallback is needed.
- **iOS:** a Metal shader, as a SwiftUI `layerEffect` (iOS 17+) or in the
  preview's Metal pipeline, with the blurs from Metal Performance Shaders.
- **Web:** WebGL 2, as in the mock.

To check a port, render the stills (see the README) and compare them side by
side with the mock's.
