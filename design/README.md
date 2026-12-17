# Design system of the recording app

The recording app runs on Android; iOS and web versions are designed but not
built yet. All of them are to look and behave the same, and this directory is
where that sameness is defined. It holds the
design as data and text, and a working mock built from them.

Open the mock to see it: `npm run dev` (see [Working on it](#working-on-it)).

## What is here

|               | File                               | Role                                                                             |
| ------------- | ---------------------------------- | -------------------------------------------------------------------------------- |
| **Binding**   | [`tokens.json`](tokens.json)       | Every number: colours, sizes, spacing, type, glass, motion.                      |
|               | [`behaviour.md`](behaviour.md)     | What the app does: layout rules, states, motion, pages, text, accessibility.     |
|               | [`glass.md`](glass.md)             | How the liquid glass is drawn.                                                   |
|               | [`icons/`](icons)                  | The icons, as SVG.                                                               |
|               | [`app-icon/`](app-icon)            | The app icon: SVG and PNG for every platform and size.                           |
|               | [`scenarios.json`](scenarios.json) | Named states and scripted sequences that every platform renders, for comparison. |
| **Reference** | [`src/`](src)                      | The mock: the app on the web, built from the files above.                        |
| **Built**     | `out/` (not committed)             | The built mock (one HTML file), stills, videos and canonical tokens.             |

The binding files decide. The mock shows how they are meant to look and move,
especially motion, which is hard to put into words. Where the mock and the
binding files disagree, the mock has a bug.

## How the platforms use it

Each app reads this directory **at build time** with its own build tool. Nothing
generated is committed anywhere, so nothing can drift:

| Platform | Tokens                                                                            | Icons                                                                            |
| -------- | --------------------------------------------------------------------------------- | -------------------------------------------------------------------------------- |
| Android  | A Gradle task reads `tokens.json` and writes `Tokens.kt` into `build/generated/`. | A Gradle task turns the SVGs into path data, drawn at each place's stroke width. |
| iOS      | A SwiftPM build-tool plugin writes `Tokens.swift` at build time.                  | The asset catalog takes the SVGs.                                                |
| Web      | Imports `tokens.json` directly ([`src/tokens/index.ts`](src/tokens/index.ts)).    | Imports the SVGs directly.                                                       |

For this to work the apps live in this repository, next to `design/`. Only
the Android row is built so far.

The one exception is the [app icon](app-icon): `npm run app-icon` renders it
from its settings, and the result is committed, here and in the Android app's
resources, because only a browser renders it correctly and building the apps
shouldn't need one. `npm test` fails when the committed files are out of date.

The mock's code is split the way the apps should be:

| Module                                                                      | What it holds                                | Mirror on the platforms                  |
| --------------------------------------------------------------------------- | -------------------------------------------- | ---------------------------------------- |
| [`src/core/state.ts`](src/core/state.ts)                                    | State and every rule that changes it (pure). | Port it and its tests.                   |
| [`src/core/layout.ts`](src/core/layout.ts)                                  | Where each drop goes (pure).                 | Port it.                                 |
| [`src/core/stage.ts`](src/core/stage.ts), [`spring.ts`](src/core/spring.ts) | Springs and the backdrop over time.          | Native springs with the same parameters. |
| [`src/core/content.ts`](src/core/content.ts)                                | Everything the pages say.                    | Port it.                                 |
| [`src/render/`](src/render)                                                 | Drawing: WebGL glass, DOM.                   | Native UI.                               |

### Conformance

Three checks keep the platforms honest:

1. **Tokens.** `npm run tokens` writes `out/tokens.canonical.json`: every token,
   aliases resolved, in one canonical form (colours as `#rrggbbaa`, lengths as
   px numbers, durations as ms numbers). Each platform's tests turn their
   generated tokens back into this form and compare. That catches a generator
   that converts something wrongly.
2. **Behaviour.** The scenario tests in
   [`src/core/state.test.ts`](src/core/state.test.ts) describe the rules; each
   platform ports them.
3. **Look and motion.** `npm run stills` and `npm run videos` render every
   scenario in [`scenarios.json`](scenarios.json). Each platform renders the
   same scenarios on the same device size, and we compare them side by side
   (`out/stills/index.html` is a review sheet). Not pixel by pixel: fonts and
   antialiasing differ.

## Tokens

[`tokens.json`](tokens.json) follows the
[W3C Design Tokens Format](https://www.designtokens.org/tr/2025.10/format/)
(2025.10), so it documents itself and other tools can read it. We use these
types: `color`, `dimension`, `duration`, `number`, `fontFamily`, `fontWeight`,
`cubicBezier`, `transition`, `shadow` and `typography`. Conventions:

- **Lengths are in `px`, meaning dp on Android and pt on iOS.**
- **Colours are sRGB**, with `hex` given alongside the components.
- **Durations are in `ms`.** Transitions use cubic Bézier easing, as in CSS.
- **Springs** have no token type, so a spring is a group of two numbers,
  `stiffness` (k, per unit mass, in 1/s²) and `dampingRatio` (ζ). In Compose:
  `spring(dampingRatio = ζ, stiffness = k)`. In SwiftUI:
  `.spring(response: 2π/√k, dampingFraction: ζ)`.
- **`font.family.ui` is `system-ui`**: the platform's UI font (SF Pro, Roboto).
- **Aliases** (`"{size.drop.status}"`) say that two values are the same by
  design, not by chance.
- Every token is used by the mock; a test fails on unused tokens.

[`src/tokens/dtcg.ts`](src/tokens/dtcg.ts) validates the file and resolves it.
The tests run it, so a malformed token fails `npm test`.

## Changing the design

1. Change `tokens.json`, `behaviour.md`, `glass.md` or an icon.
2. Make the mock follow, if it needs code (most token changes don't).
3. `npm run check`, then look at the result: `npm run dev`, `npm run stills`.
4. In the pull request, say what changed and attach the affected stills.

A new token needs a use in the mock ([`src/tokens/index.ts`](src/tokens/index.ts)
names them all). New text goes into `src/core/content.ts` and the text table in
`behaviour.md`.

## Working on it

Needs [Node.js](https://nodejs.org) 24 or later. The smoke test, stills and
videos also need Chromium (found on the `PATH`, or set
`CHROMIUM=/path/to/chrome`, or run `npx playwright-core install chromium`) and,
for videos, [ffmpeg](https://ffmpeg.org). The optional Nix shell (`nix develop`
from the repository root) provides all of them.

```sh
cd design
npm ci
npm run dev          # the mock, with live reload
npm run check        # types, lint, formatting, tests, build
npm run smoke        # the built mock in a real browser, incl. without WebGL
npm run build        # the mock as one self-contained file: out/mock/index.html
npm run tokens       # out/tokens.canonical.json
npm run stills       # out/stills/*.png and out/stills/index.html
npm run videos       # out/videos/*.mp4 (about 20 minutes with software rendering)
npm run app-icon     # app-icon/ and the Android launcher icon, from app-icon/settings.json
npm run all          # all of the above
```

`npm run stills -- status settings` and `npm run videos -- record` render only
the named scenarios; `--fps 30` makes faster draft videos.

Stills and videos are rendered on a simulated clock, one frame at a time with
software WebGL, so they come out the same on every machine and don't depend on
its speed.

The built mock is one file you can open in any browser or send around. It runs
on a phone too: there the app fills the screen, with the simulation controls
below it.

## Scenarios

[`scenarios.json`](scenarios.json) defines the device (size and safe area), a
fixed time and time zone, sample data (`fixtures`: the measurements, device
profiles, other devices' cameras in `cameraSets`, the recordings), and the
scenarios:

- **Stills** set up a state, optionally run actions, and take a picture after
  `at` ms (default 2000, when everything has settled).
- **Videos** set up a state and run timed actions for `duration` ms.

A state names only what differs from the defaults (camera, motion and location
allowed, network access granted; IMU, GPS, magnetometer and barometer on, the
IMU on the camera's clock; JPEG images; a phone with an ultra-wide, a main and
a front camera; automatic camera, frame rate and power grid, the ultra-wide
able to do every rate, a 50 Hz grid guessed; exposure fixed at one flicker
period; not recording; no page open; the sample recordings; no paired
laptops; the native app on a phone that can do everything).
`profile` picks a device from `fixtures.profiles`: its cameras, what they
and its IMU can do (a lens that stays stabilised, Chrome or Firefox on a phone, a laptop's
webcam). `web` makes it the web version: `firstStart` shows the first-time
card, `keepFix` is what the user can do about storage the browser may clear
(`allow`, `install`), `unsupported` is Safari (`safari`, or `webkit` on iPhone
and iPad), and `notDownloaded` is how many of the newest sample recordings
haven't been downloaded yet.

The Android app plays a scenario's `profile` but not `web`: it has no web
version, so web scenarios play as the app on that device.
Actions tap controls by name (`recordings`, `close`, `toggle:gps`,
`camera:0`, `fps:15`, `exposure:2`, `grid:60`, `select:1`, …), go `back`, change `permissions`, change
the rates the camera in use can do (`frameRates`), swap the device's cameras
for a set of `cameraSets` (`cameras`), or fill the storage (`storageFull`). [`src/scenarios/index.ts`](src/scenarios/index.ts) has the
full list.

## Sources

- [`scenes/`](scenes): the photos standing in for the camera, and how they were
  made.
- [`icons/`](icons): where the icons come from, and their licence.
