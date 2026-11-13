# App icon

A camera lens with one ring in orbit: the camera and the IMU, the two things
the app records, in one mark. The red dot is the record colour
(`color.record`).

It comes in two themes:

- **Graphite** (dark ground, white ring): the launcher icon on every platform.
- **Warm light** (light ground, ink ring): for light surfaces, such as a
  website in light mode.

## Files

| File                                  | What                                                                                                                                                                                                                               |
| ------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `icon-graphite.svg`, `icon-light.svg` | The icon with its background, on the 108-unit adaptive-icon canvas (see below).                                                                                                                                                    |
| `mark-dark.svg`, `mark-light.svg`     | The icon without background, for dark and for light surfaces. Cropped to the visible area.                                                                                                                                         |
| `monochrome.svg`                      | One colour (white on transparent), for themed and tinted icons. Only its alpha matters.                                                                                                                                            |
| `favicon.svg`                         | Both marks in one file; the browser's colour scheme picks one.                                                                                                                                                                     |
| `settings.json`                       | What the icon is drawn from (see [How it is made](#how-it-is-made)).                                                                                                                                                               |
| `rendered-from.txt`                   | The fingerprint of the sources the files were rendered from.                                                                                                                                                                       |
| `png/icon-{graphite,light}-*.png`     | The icon, round, at 256, 512 and 1024 px (slides, READMEs, documents).                                                                                                                                                             |
| `png/mark-{dark,light}-*.png`         | The marks at 256, 512 and 1024 px.                                                                                                                                                                                                 |
| `png/web/`                            | Favicons (16, 32, 48), `apple-touch-icon.png` (180), manifest icons (192, 512, and a maskable 512).                                                                                                                                |
| `png/ios/`                            | Layers for Icon Composer: `background-1024.png` (opaque) and `foreground-1024.png` (transparent); Icon Composer derives the dark and tinted variants. Also `app-icon-1024.png`, the whole icon, opaque, for a plain asset catalog. |
| `png/play-store-512.png`              | The Google Play listing icon.                                                                                                                                                                                                      |

The Android launcher icon is in
[`android/app/src/main/res`](../../android/app/src/main/res): the three layers
of an adaptive icon (`ic_launcher_background`, `_foreground`, `_monochrome`) as
PNGs in each `mipmap-*dpi` folder, combined by `mipmap-anydpi/ic_launcher.xml`.

## Canvas and safe zone

Everything is drawn on Android's adaptive-icon canvas of 108 units. Launchers
show the inner 72 and cut them to their own shape (circle, squircle, rounded
square). Only a centred circle of 66 units survives every shape; the whole
drawing stays inside it, with about 2 units to spare at the ring's tips. The
other platforms use the same inner 72 (cropped files), or the whole canvas
where a mask is applied later (the maskable web icon).

## On the web

```html
<link rel="icon" href="favicon.svg" type="image/svg+xml" />
<link rel="icon" href="favicon-32.png" sizes="32x32" type="image/png" />
<link rel="apple-touch-icon" href="apple-touch-icon.png" />
```

In a web app manifest: `icon-192.png` and `icon-512.png` with
`"purpose": "any"`, `icon-maskable-512.png` with `"purpose": "maskable"`.

## How it is made

[`settings.json`](settings.json) describes the icon: lens, dot, ring and one
group per theme. [`tools/app-icon/render.ts`](../tools/app-icon/render.ts)
draws it as SVG from those settings (the types there document each value),
and `npm run app-icon` writes every file here and the Android layers. The PNGs
are rendered from the SVGs by headless Chromium at each size, not scaled from
one large image. The glass, glow and fades rely on SVG masks, blur filters and
gradients that other renderers (Android's vector drawables, JVM SVG libraries)
draw wrongly; that is also why Android gets PNGs, and why they are committed:
building the apps shouldn't need Chromium.

To change the icon, edit `settings.json` (or the renderer), run
`npm run app-icon`, look at the result and commit everything it changed.
`npm test` fails while the files are out of date: it compares the SVGs with
the renderer's output; checks that every PNG listed in
[`tools/app-icon/targets.ts`](../tools/app-icon/targets.ts) is there, intact,
at its size, and with alpha only where allowed; and, since the PNGs' pixels
differ slightly between Chromium versions, compares the fingerprint of their
sources in `rendered-from.txt` instead of the pixels.
