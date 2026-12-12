# Recording app: behaviour

How the recording app looks and behaves on every platform. The numbers live in
[`tokens.json`](tokens.json) and are named here in `code` (for example
`size.drop.shutter`). The glass is described in [`glass.md`](glass.md). The mock
in `src/` implements all of this; where this text and the mock disagree, this
text wins and the mock has a bug.

## Principle

The main screen works like the phone's own camera app: the camera feed fills
the screen and the record button is the main control. Everything else is a
small way into another page, or appears only when the user has to act.

All controls on the main screen are **drops of liquid glass** floating over the
feed. They move and change size on springs, and when they come close they
merge like liquid. Problems are the exception: they are solid dark cards,
because a problem shouldn't look light and transparent.

## Main screen

### Elements

| Element         | What it is                                                                                                                                                                                                                                                   |
| --------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| Camera feed     | Fills the screen and shows exactly what is recorded (same crop and aspect ratio). In colour, although the recording is grayscale.                                                                                                                            |
| Record button   | Glass drop (`size.drop.shutter`) with a red disc (`size.shutterDisc.idle`).                                                                                                                                                                                  |
| Recordings drop | Bottom left (`size.drop.side`). Opens the recordings page.                                                                                                                                                                                                   |
| Settings drop   | Bottom right (`size.drop.side`). Opens the settings page.                                                                                                                                                                                                    |
| Status drop     | Top left (`size.drop.status`, a little smaller). Shows a sensor-signal symbol, plus a dot in its corner when there is a problem: amber when the user can do something to make the recording better, red when recording is impossible. Opens the status page. |
| Card            | A solid dark card below the status drop that announces a problem. On the web also the first-time card and the offer to download a recording (see On the web).                                                                                                |
| Camera message  | In place of the feed when recording is impossible.                                                                                                                                                                                                           |

There is nothing else: no mode switcher, zoom, flash or filters. Tap-to-focus
and pinch-to-zoom do nothing, because focus and zoom must stay fixed for a
usable dataset. The camera is chosen in settings, not here, since it changes
the calibration.

### Layout

All positions follow from the screen size and its safe area (the part free of
notches, rounded corners and system bars). The system status bar is hidden,
as in camera apps.

- **Status drop:** `space.edge.top` below the top of the safe area and
  `space.edge.side` from its left edge.
- **Record button:** centred horizontally, `space.edge.bottom` above the
  bottom of the safe area.
- **Recordings and settings drops:** level with the record button,
  `space.edge.bottomSide` from the left and right edges.
- **Close button** (a drop that opened a page): mirrors the status drop, at the
  top right.
- **Card:** `space.card.belowStatus` below the status drop, `space.card.side`
  from both sides.

The screen stays in portrait. When the phone is turned, only the icons rotate,
as in camera apps. (The mock doesn't do this yet.)

## Motion

- **Every drop moves and resizes on the spring `motion.spring.drop`**, so all
  changes of layout flow rather than cut. Springs follow a moving target
  without jumping.
- **Drops melt away** by shrinking to `size.drop.hidden`, which is below zero
  so they vanish before the spring settles. Their icon fades out between
  `opacity.dropIconVisible` and `opacity.dropIconHidden` of the drop's resting
  size, and fades back in the same way.
- A drop accepts taps only while its icon is at least half visible.
- **Reduced motion** (the system setting): springs jump straight to their
  target, the backdrop changes at once, and cards and switch knobs don't
  slide. Fades stay, as they don't move anything. The recording dot stops
  blinking.

## Recording

1. **Tap the record button.** The settings and recordings drops flow into it
   (they shrink to `size.drop.merged` while moving to its centre), the status
   drop melts away, and the button stretches into a pill
   (`size.recordingPill`).
2. While it stretches, the red disc shrinks into a rounded stop square
   (`size.shutterDisc.stop`, radius `size.shutterDisc.stopRadius`) that slides
   to the pill's right end (`size.shutterDisc.stopInset`). The timer fades in on
   the left (`size.timer.inset`) during the second half of the stretch: a red
   dot that blinks with `motion.blink.period` and the elapsed time as `mm:ss`
   in tabular figures.
   Just above the pill (`space.edge.bottom` above it), centred in small print
   (`typography.detail`, `color.text.secondary`), is which calibration the
   recording carries: "Calibration: " and the chosen calibration's name,
   "phone's own values", or "none" if the phone reports no lens values either.
3. **Tap again to stop.** The pill shrinks back and the drops drip back out.
   The recording appears at the top of the recordings page.

Free storage goes down while recording. With less than two minutes left a
warning card says so; when it's full, the recording stops on its own and
keeps what fits. A recording never takes more than the space that was free
when it started.

Nothing else can be opened while recording: the drops that open pages are
gone. Problems during a recording arrive as cards. There are no dialogs during
a recording.

## Problems

**The rule: amber means the user can do something now that makes the
recording better.** The fix may be in the app (Change), in the system's
settings (Allow, Turn on), or the user's own (free up space). Red means the
app can't record, whether that can be fixed or not. Everything else that
makes a recording worse is a **limitation** of the device or browser, which
nobody can change: it is shown as a neutral capability line on the status
page (see Capabilities) and never turns anything amber. A warning nobody can
act on would come back on every start, and amber would stop meaning anything.

There are three kinds of problem:

1. **Can't record** (no camera access, camera in use by another app, no
   camera at all, a camera that can do none of the frame rates, storage
   full). The record button is dimmed to `opacity.disabledShutter` and does
   nothing, and the status dot is red. For the camera, the feed gives way to
   the camera message: an icon, a title, one sentence and one action. A full
   storage gets an error card instead, since the feed still works.
2. **Will record worse, and the user can fix it** (motion sensors or
   location not allowed while turned on, location turned off system-wide, a
   manual camera choice that can't record, a manual frame rate the camera
   can't do, less than two minutes of storage
   left, and on the web storage the browser may clear where there is a way
   to keep it). The status dot turns amber and a **warning card** announces
   the problem once. It goes away after `motion.card.autoDismiss`, or earlier
   when dismissed.
3. **Fails during recording** (storage full, camera lost, writing failed,
   the user left the app). The recording stops
   cleanly and keeps everything recorded so far. An **error card** says what
   happened and how much was saved, e.g. "Recording stopped: storage full.
   42 s saved." It stays until dismissed.

Limitations, for contrast: no motion sensors, IMU timestamps that can't be
put on the camera's clock, a lens whose stabilisation can't be turned off,
no manual exposure or focus, no rolling-shutter readout, and everything else
a browser can't do. They appear on the status page only.

The dataset format allows IMU data only on the same clock as the camera. The
recorder puts the IMU's timestamps on the camera's clock wherever the platform
makes that possible. Where it can't, it records no IMU data rather than data
on a clock of its own, and the IMU row says so: "Can't sync", "Camera only".

Rules for cards:

- A card announces a problem when it appears, not one that was already there.
  Another problem of the same sensor counts as new (a manual frame rate, then
  a chosen camera that's gone), and so does one that got worse (storage low,
  then full).
- One card at a time; a newer one replaces the older, but nothing replaces a
  card that waits to be dismissed (an error card, the web's first-time card).
- No card appears while a page is open: the status page already lists every
  active problem. Opening a page dismisses the card.
- Cards slide in from `motion.card.offset` higher at `motion.card.scale` size
  (`motion.card.moveIn`) while fading in (`motion.card.fadeIn`), and leave the
  same way (`motion.card.moveOut`, `motion.card.fadeOut`).

## Pages

There are three pages opened by their drops: **status**, **settings** and
**recordings**. A fourth, **calibration**, opens from the settings page. None
can be opened while recording or calibrating.

### Opening and closing

- **The drop you tap flows to the top right and becomes the close button**,
  whichever page it opens. Its icon turns into a cross. All other drops melt
  away.
- **The feed frosts and darkens** behind the page: it blurs to
  `backdrop.blur` and darkens by `backdrop.dim`, following its target with the
  time constant `motion.backdrop.timeConstant`.
- **The content fades in** with `motion.page.contentIn`, which starts a moment
  after the drops so the frost is already there.
- The camera message, if shown, fades out (`motion.feedMessage.fade`).
- **Close** with the close button, or with the platform's back: Android's back
  gesture or button, the browser's back, or Escape. Back only closes a page;
  with no page open it does what it always does on that platform.
- **A fix can lead to another page** (Change, on a camera or frame rate that
  can't be used, opens settings). The open page gives way to it in one move: its
  content disappears at once, its close button flies back to its drop's
  place, and the new page's drop flows to the top right and becomes the close
  button. The backdrop stays frosted, the new content fades in, and focus
  moves to its title. Pages don't stack: closing the new page leads to the
  main screen.
- On close, the content disappears at once, the drops fly back and the
  backdrop clears. The page counts as closing for `motion.page.closeDuration`;
  during that time a drop can already open another page.
- Pages scroll when their content is longer than the screen. Content starts
  `space.page.belowClose` below the close button and keeps `space.page.side`
  from the sides.

### Look

Content sits directly on the frosted feed, without boxes: a large title
(`typography.pageTitle`), then rows separated by thin lines
(`color.divider`). Text has a soft shadow (`shadow.text`) so it holds on
bright scenes. The only solid elements are pinned problems, which look like
cards.

- **Rows:** an icon column (`size.row.iconColumn`), a title
  (`typography.rowTitle`) with a detail line below (`typography.detail`,
  `color.text.tertiary`), and, on the status page, a status word on the right
  (`typography.statusWord`).
- **Switches** are our own, not the platform's: on is a solid white track with
  a dark knob; off is an outlined glass track with a light knob, so it still
  reads as a switch. The knob slides with `motion.switch.knob` and grows a
  little; the colours change with `motion.switch.color`.
- **Buttons:** the one fix of a problem is a white pill (`color.action`).
  Secondary actions (Share, Delete) are glass pills (`color.surface.control`);
  Delete is red text (`color.text.danger`).

### Status

1. **Active problems, pinned on top** until they are solved, even after their
   card has gone. Each one is a card with a badge, a title, a detail and its
   one fix, if there is one (Grant access, Retry, Allow, Change).
2. **One row each for camera, IMU, GPS and storage.** Each row shows only the
   measured numbers that tell whether the data will be good:

| Row     | Healthy                                           | Detail                                     |
| ------- | ------------------------------------------------- | ------------------------------------------ |
| Camera  | check mark and "Healthy" (`color.status.healthy`) | camera, resolution, frame rate as measured |
| IMU     | same                                              | rate, and that it's on the camera's clock  |
| GPS     | same                                              | accuracy and how often                     |
| Storage | "≈ N min left"                                    | free space                                 |

A sensor turned off in settings is greyed out (`opacity.disabledRow`) and
says "Off", whatever its permission. A missing permission is an amber dot
and "No access"; for the camera it's red. A device without motion sensors
says "None", an IMU whose clock can't be matched "Can't sync", both with
"Camera only" and without a dot: they are limitations.

"Healthy" means the sensor works as well as this device allows, whatever its
capability lines say.

3. **Capability lines** under the camera, IMU and (on the web) storage rows:
   see below.

The same report, capabilities included, goes into the dataset's
`recording.yaml`, so every dataset carries its own diagnosis.

#### Capabilities

Under a status row, one line per capability, in the row's text column
(indented by `size.row.iconColumn` and `space.page.rowGap`): a symbol, the
name and, on the right, the value (`typography.detail`). Each line is at least
`size.row.capabilityHeight` high, and the last one ends
`space.page.capabilitiesBottom` above the next divider. The symbol
(`size.icon.capability`, line `size.icon.capabilityStroke`) sits
`space.page.capabilityGap` before the name:

- **check** (`color.status.healthy`): the capability is there. The name is
  in `color.text.secondary`.
- **cross**: it isn't.
- **question mark**: the platform can't say.

Cross and question mark, the names next to them and all values are in
`color.text.tertiary`. Capabilities are never amber or red and never change
the status dot: a missing one is a limitation, not a problem (see Problems).
Every line is always shown, checks included, and the list is the same on
every platform, so recordings from different devices compare line by line.
Lines appear only for what is recorded: none under a camera that can't
record, none under an IMU that is off, has no access, is missing or can't
sync.

| Under   | Line                    | Values                                                                                                    |
| ------- | ----------------------- | --------------------------------------------------------------------------------------------------------- |
| Camera  | Manual exposure         | ✓ Set by the app · ✕ Automatic                                                                            |
| Camera  | Focus locked            | ✓ At infinity · ✓ At the distance ("At 1.5 m") · ✓ Fixed-focus lens · ✕ Automatic · ? Can't be controlled |
| Camera  | Stabilisation off       | ✓ Off · ✕ Always on · ? May be on                                                                         |
| Camera  | Frame timing            | ✓ Start of exposure · ✕ Arrival time                                                                      |
| Camera  | Rolling-shutter readout | ✓ the readout time ("12.4 ms") · ✕ Not reported                                                           |
| IMU     | Raw sensors             | ✓ Uncalibrated · ✕ Bias-corrected · ✕ Bias-corrected, rounded                                             |
| IMU     | Sample timing           | ✓ Per sample · ✕ Arrival time                                                                             |
| Storage | Kept until downloaded   | ✓ Kept by the browser · ✕ Browser may clear it (web only)                                                 |

How each is found:

| Line                    | Android (Camera2, sensors)                                                                                                                                                 | Web                                                                                                                                                                                          |
| ----------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Manual exposure         | ✓ with manual sensor control (exposure time and ISO).                                                                                                                      | ✓ if the camera track's capabilities offer manual exposure mode, exposure time and ISO, and its settings show they took effect. Firefox has none: ✕.                                         |
| Focus locked            | ✓ if focus can be set by hand (locked at infinity, or on a main camera at its hyperfocal distance, see Settings), or the minimum focus distance is 0 (a fixed-focus lens). | ✓ if the track offers manual focus mode and a focus distance. ✕ if it offers only continuous or single-shot autofocus. ? if it says nothing about focus (Firefox, many webcams).             |
| Stabilisation off       | ✓ once the capture results show both video and optical stabilisation off; ✕ if optical stabilisation can't be turned off, or a result shows either on; ? until then.       | Always ?: no browser reports it, and Chrome on Android turns it on wherever the camera supports it.                                                                                          |
| Frame timing            | ✓ always: Android's frame timestamp is the start of exposure.                                                                                                              | ✓ where frames come with the camera's own timestamp (Chrome on Android, through a track processor); ✕ where only the time a frame arrived is known. Until the timestamp design, provisional. |
| Rolling-shutter readout | ✓ if each frame reports its rolling-shutter skew.                                                                                                                          | Always ✕.                                                                                                                                                                                    |
| Raw sensors             | ✓ if the uncalibrated gyroscope and accelerometer exist.                                                                                                                   | Always ✕. "rounded" when the samples all lie on a 0.1 grid (Chromium rounds them).                                                                                                           |
| Sample timing           | ✓ always: every sensor event carries its own timestamp.                                                                                                                    | ✓ with the Generic Sensor API (each reading has a timestamp); ✕ with only `devicemotion` events (Firefox). Provisional, like frame timing.                                                   |
| Kept until downloaded   | Not shown: the app's files are always kept.                                                                                                                                | Whether the browser granted persistent storage.                                                                                                                                              |

The lines are those of the camera in use: another camera may lock its focus
elsewhere or keep its stabilisation on.

Not lines: the camera (in the camera row's detail), the IMU rate (in the IMU row's detail), lens calibration
(until the app calibrates), resolution and frame rate (in the detail), and
what no platform can detect (edge enhancement, distortion correction).

### Settings

The camera, then the frame rate (which depends on the camera), then IMU and
GPS, each on or off. The camera is always recorded, so it has no on/off
switch. Resolution isn't a setting (yet): one fixed, good default means fewer
setup assumptions than options would.

The defaults: the camera and the frame rate chosen automatically (see below),
at the sensor's aspect ratio with about 720 rows, focus fixed at infinity (on
a main camera, at its hyperfocal distance where the phone reports one, so
things from a metre or two on stay sharp), stabilisation off, and an exposure
time of at most 10 ms (brighter images come from a higher ISO, not a longer
exposure, which would blur them when the phone moves). The status page names
the camera, so a recording made with another camera than intended doesn't go
unnoticed.

#### Camera

Every camera of the phone can be chosen, front ones included: the defaults
are good, and anything else is there for whoever wants it. The setting works
like the frame rate's, two controls in one block:

1. **Automatic camera**, a switch row, on by default. Its detail: "The widest
   back camera".
2. **The camera list** below it: the frame rate's segmented control on its
   side, one camera per row (`size.segmented.row`), the same track, thumb,
   outline and spacing (`space.segmented.*`). Each row has the camera's name
   (`typography.segment`) on the left and a detail on the right
   (`typography.detail`, `color.text.secondary`): its field of view and the
   fastest rate it can do, "108° · up to 60 fps", so the effect on the frame
   rate shows before it's picked. The track's ends are round like the
   thumb's. The thumb slides to a newly picked camera with
   `motion.segmented.thumb`.
3. **A note below**, only when there's something to say
   (`typography.detail`, `color.text.tertiary`, or `color.status.warning` for
   a warning).

**One camera, or none:** nothing to choose, so no switch and no list. A plain
row says what there is: "Camera" with the detail "Front camera · the only
one" (a laptop's webcam), or "None on this device". The setting stays so
that it can be found. A manual choice that isn't on this device still gets
the list, to show it.

**Without camera access** (denied), the switch stays, since it's a setting
like any other, but a note takes the list's place: "The cameras show here
once the app may use the camera." A browser names its cameras only once it
may use them, and with no feed there is nothing to compare; the fix is on
the status page and the feed.

While Automatic is on, the list shows the camera in use but is greyed out and
takes no taps. Turning Automatic off keeps that camera, now as a manual
choice; turning it back on picks automatically again, as for the frame rate.

**Automatic picks the widest back camera that can record**: the ultra-wide
where there is one and the platform lets apps use it, otherwise the main
camera. A wide view gives odometry the most to track. Where no back camera
can record, the widest front camera (a laptop has only that). Where none can,
the widest camera, which then can't record ("Camera not supported").

**Order:** back cameras before front ones, each from the widest to the
narrowest.

**Names** come from the field of view relative to the camera the system's
camera app opens with on that side (its 1×), not from what the platform calls
it, so all platforms name a camera the same way:

| Field of view                     | Back camera | Front camera, the only one | Front camera, one of several |
| --------------------------------- | ----------- | -------------------------- | ---------------------------- |
| more than 1.2 × the 1×'s          | Ultra-wide  | Front                      | Front ultra-wide             |
| the 1× and others up to 1.5× zoom | Main        | Front                      | Front main                   |
| from 1.5× zoom on                 | Telephoto   | Front                      | Front telephoto              |

Zoom is the ratio of the tangents of the half fields of view, as in camera
apps (`0.5×`, `3×`). Two cameras with the same name get their zoom: "Telephoto
3×", "Telephoto 5×"; two with the same zoom too are numbered.

**A telephoto** (a zoom lens, usually 2× to 5×) is offered like the others,
but its detail says "27° · narrow view" in place of the rates, and while it's
in use the note says "A narrow view gives tracking little to hold on to." It
also tends to keep its stabilisation on, which shows in its capability
line.

**A front camera** records as it is: the preview isn't mirrored, unlike in
camera apps, since it shows exactly what is recorded and the recording must
not be mirrored. Nothing says so: the preview simply is the recording.

**A camera that can't record** (none of the frame rates) is dimmed
(`opacity.unavailableSegment`) and takes no taps; its detail says "None of the
frame rates".

**A manual choice that can't be used.** It comes back from a backup on
another phone, or the chosen camera fails its frame rate check. As for the
frame rate, the choice is kept, never changed by the app, and the camera
Automatic would pick records instead:

- The chosen camera keeps its row, outlined, at the unavailable dimness. A
  camera the phone doesn't have at all gets a row at the end of the list,
  with the name it had when it was chosen and "Not on this device".
- The note, in `color.status.warning`, says what happens: "The telephoto 3×
  isn't on this device. Recording with the ultra-wide." (or "can't record at
  any of the frame rates").
- It's a warning: pinned on the status page with **Change**, which leads to
  the settings page, the status dot amber, and a card when it comes up
  outside the settings page: "Telephoto 3× not available – recording with
  the ultra-wide".
- When the camera can record again, it is used again, with nothing to
  repair. Tapping another camera, or turning Automatic on, replaces the
  choice.

A choice is remembered by the platform's id for the camera, which is stable on
one phone, and its name, to name it where it's gone (see below).

**A new camera takes effect at once**: the camera restarts with it, so the
feed may pause for a moment. Everything that depends on the camera follows
it: the frame rates it can do (Automatic frame rate picks again; a manual
rate it can't do is handled as below), focus, stabilisation, resolution and
calibration. A recording keeps the camera it started with.

**Focus** is fixed: at infinity on a camera that can't focus closer anyway
(most ultra-wides) or where the platform doesn't say more; on others at the
hyperfocal distance where the platform reports a calibrated one, so that
everything from a metre or two on stays sharp.

**Recordings name the camera** in `recording.yaml` (`camera.id`, e.g. "back
ultra-wide (0/3)"), since a calibration applies to one camera only.

Per platform:

- **Android:** every camera Camera2 lists, and the physical cameras behind a
  logical multi-camera (where phones hide their ultra-wide and telephoto). A
  logical multi-camera itself is never offered: it switches between its
  lenses on its own as the zoom changes, which would change the calibration
  in the middle of a recording. Only where none of its lenses can be used is
  it offered, rather than no camera at all. A lens that has an id of its own
  too is listed once, by that id. The 1× of a side is its first logical
  camera, or the lens behind it closest to its view. Field of view from the
  focal length and the sensor's active array.
- **iOS:** the built-in ultra-wide, wide and telephoto cameras of each side,
  never the virtual dual or triple cameras, for the same reason. The 1× is the
  wide camera. Field of view from the format's field of view.
- **Web:** the cameras the browser lists, with their facing (a laptop's
  webcam faces the user). Browsers don't report a field of view, so cameras
  are named by facing ("Back camera", "Front camera", numbered where there
  are several), their detail shows only the fastest rate, and Automatic
  takes the first back camera in the browser's order.

A choice is matched by id and name together: ids repeat across phones
(Android's "0"), so a choice restored on another phone counts only where the
camera with that id there has the same name.

#### Frame rate

The rates are **10, 25, 30, 50 and 60 fps**. Nothing in between and no typed
value: odd rates are better made afterwards by dropping frames from a
recording (10, 12, 15, 20 and 30 from 60; 10 and 25 from 50).

The setting is two controls in one block, without a divider between them:

1. **Automatic frame rate**, a switch row like IMU and GPS, on by default. Its
   detail says what it does, not how it guessed: "Best rate for this camera
   and the local lights".
2. **A segmented control** `space.segmented.above` below it, the width of the
   rows, with one segment per rate (`size.segmented.height`,
   `typography.segment`, tabular figures). The track is glass
   (`color.segmented.track`); the rate in use is a solid thumb
   (`color.segmented.thumb`, `size.segmented.inset` inside the track) with
   dark figures (`color.segmented.thumbText`), like a switch that is on. The
   thumb slides to a newly picked rate with `motion.segmented.thumb`.
3. **A line below**, `space.segmented.below` under the control
   (`typography.detail`, `color.text.tertiary`), with what a minute of
   recording takes at the rate in use: "About 1.4 GB per minute". It shows
   what the choice costs as it's made. The block ends `space.segmented.end`
   above the next divider.

While Automatic is on, the segmented control shows the rate the app picked but
is greyed out (`opacity.disabledRow`) and takes no taps. Turning Automatic off
brings it to full strength (`motion.switch.color`), starting on the rate that
was in use, so nothing changes until a rate is tapped. Turning it back on
picks automatically again.

A new rate takes effect at once: the camera restarts with it, so the feed may
pause for a moment.

The app never shows why it picked a rate (the country it guessed, the power
grid): a wrong guess would make the app look broken, and the rate itself is
what matters.

**Rates the camera can't do** are dimmed further (`opacity.unavailableSegment`)
and take no taps, whether the control is greyed out or not.

**A manual choice the camera can't do.** It can happen: the choice comes back
from a backup on another phone, a rate turns out not to work (below), or,
another camera is picked. The choice is kept, never changed by the app,
and the camera records at the nearest rate it can do (the fallback order
below):

- The chosen segment keeps an outline (`size.segmented.outline`,
  `color.segmented.outline`) at the unavailable dimness: chosen, but not
  possible. The thumb sits on the rate actually in use.
- A note above the size line says so, in `color.status.warning`: "60 fps isn't
  available on this camera. Recording at 50 fps."
- When the camera can do the choice again, the note goes and the choice is
  used, with nothing to repair. Tapping any available rate, or turning
  Automatic on, replaces the choice.
- It's also a warning (see Problems): pinned on the status page, the status
  dot amber, and a card when it comes up outside the settings page (from a
  backup, a rate that failed its check). Picked on the settings page, it gets
  no card, as no card appears while a page is open. The camera row stays
  healthy: the camera works, just not at the rate chosen.
- Its fix on the status page is **Change**, which leads straight to the
  settings page (see Opening and closing).

**Fallback order.** The rates fall into tiers: high (50, 60), middle (25, 30)
and low (10). From the rate that is wanted, the others are tried by

1. tier distance (the same tier first),
2. the higher tier, where two tiers are equally far,
3. within a tier, the rate of the same power-grid family as the wanted rate
   (25 and 50 for 50 Hz, 30 and 60 for 60 Hz). 10 belongs to neither; for 10,
   the local grid decides.

**Automatic wants 50 on a 50 Hz grid and 60 on a 60 Hz grid** and falls back
the same way. More frames help tracking most, so the tier comes first; the
grid breaks ties because a rate that divides the lights' flicker (100 or
120 Hz) keeps any banding still from frame to frame instead of rolling
through the image.

| Wanted                | Tried in this order |
| --------------------- | ------------------- |
| 60                    | 60, 50, 30, 25, 10  |
| 50                    | 50, 60, 25, 30, 10  |
| 30                    | 30, 25, 60, 50, 10  |
| 25                    | 25, 30, 50, 60, 10  |
| 10, 50 Hz grid        | 10, 25, 30, 50, 60  |
| 10, 60 Hz grid        | 10, 30, 25, 60, 50  |
| Automatic, 50 Hz grid | as 50               |
| Automatic, 60 Hz grid | as 60               |

**The local grid** is guessed from the country, first found of: the mobile
network the phone is on, the SIM's home country, the region of the phone's
language setting. With none, 50 Hz, as in most of the world. On 60 Hz are
North and Central America and much of the Caribbean; Brazil, Colombia,
Venezuela, Peru, Ecuador, Guyana and Suriname; South Korea, Taiwan, the
Philippines, Saudi Arabia and Japan (whose east is in fact on 50 Hz; one guess
for the whole country); Liberia and the US territories in the Pacific.
The guess is made again each time the app starts, so
Automatic follows the user abroad.

**Which rates a camera can do** comes from what the platform reports for it,
and is then checked: the preview runs before every recording, and when it
delivers clearly fewer frames than asked (below 95 % over 3 s), that rate
counts as unavailable for this camera from then on, until the app is updated.
The next rate in the fallback order takes over. The status page shows the
rate measured, not the one asked for.

A recording keeps the rate it started with: the camera can't change it
without restarting. A change that comes up meanwhile (the grid, the camera's
rates) takes effect when the recording stops.

A camera that can do none of the rates can't record: the record button is
dimmed, the status dot is red, and an error card says "Camera not supported –
can't record".

Per platform:

- **Android:** with manual sensor control, every rate whose frame duration
  lies between the recording stream's minimum frame duration (and the
  preview's) and the sensor's maximum. Without it, only the fixed ranges the
  camera lists for its auto-exposure, plus rates made from them by keeping
  every n-th frame (10 from 30, 25 from 50). Country: network country, then
  SIM country, then locale.
- **iOS:** the capture format's supported frame rate ranges. Country: the
  locale's region (iOS doesn't tell apps the network's country).
- **Web:** the camera track's frame rate capabilities. Country: the region of
  the browser's language.

`recording.yaml` records the rate in use (and the rate measured), not why it
was chosen.

Not offered: rates above 60 fps. Phones reach 120 and 240 fps only through a
high-speed mode that feeds a video encoder, not the raw frames the recording
needs, often only on the main camera and at few sizes. Exposure would be
shorter than 8 ms, so indoor frames would be noisier, and between frames the
IMU already fills in the motion.

Below the switches, under the heading **Camera calibration**
(`typography.statusWord`, `color.text.secondary`), which calibration
recordings carry ([docs/calibration.md](../docs/calibration.md)):

- **One row for the phone's own values**, then one per saved calibration that
  fits the camera, newest first, with its name and, below, when it was made,
  its error, and whether it knows how the camera sits to the IMU ("Today,
  12:41 · 0.21 px · with IMU"). Tapping a row chooses it; the
  chosen row has the check mark (`color.status.healthy`). Below a chosen
  calibration, in small print (`typography.detail`, `color.text.tertiary`),
  is what it found, a line each: the lens model, focal length, optical
  centre, distortion, the number of views it was calibrated with and tested
  on, and its fit to the former; and, if it knows the IMU, which of
  the IMU's axes the camera's lie along and how far off them (camera and IMU
  are mounted square to the phone, so anything but a fraction of a degree
  means the calibration is wrong), how far its rotation is from the one the
  phone reports, if it reports one, where the camera is from the IMU, the
  time offset, and the board's squares as measured. What a calibration
  doesn't know of the IMU, recordings take from the phone. The row of the
  phone's own values is greyed out (`opacity.disabledRow`) if the phone
  reports no intrinsics, and says "This phone reports none" or, if it reports
  other values, "This phone reports no intrinsics"; chosen, it then means
  recordings carry no calibration. Chosen, it shows below it what the phone
  reports, in the same small print as a saved calibration, and names what it
  doesn't ("Intrinsics: not reported"): its lens values; which of the IMU's
  axes the camera's lie along and how far off them; and where the camera is
  from the IMU, if the phone says.
- **A saved calibration has a trash** at its right end. It doesn't delete: it
  opens a question below the row, "Delete this calibration? Recordings made
  with it keep their values.", with two glass pills, **Delete** (red) and
  **Keep**. A calibration takes minutes to make again and its file is what is
  passed on to other phones, so here deleting asks first instead of offering
  an undo. Deleting the chosen calibration falls back to the phone's own
  values.
- **Two glass pills** below the rows: **Calibrate** opens the
  calibration page; **Import** opens the system's file picker and takes in a
  calibration file, which is then listed and chosen. A file that isn't a
  calibration of this camera closes the page for a warning card.

A camera whose phone reports no values, with no calibration chosen, is a
problem (a warning: the app still records).

### Calibration

Opened by Calibrate on the settings page. The settings drop stays its
close button; the content fades over as when a page opens.

**Before:** six numbered steps (`typography.rowTitle`), each one thing to do,
in the order it is done, the last but one for the IMU option only. Below
them, if the IMU can be used (it is on, there, allowed, and on the camera's
clock), a text field **Square size (mm)**, styled as the name field after,
with the size of the board's squares as measured on the print (35 until
measured; printers scale a little, and the IMU needs the board's true size to
tell the distance between it and the camera). It is kept for the next
calibration, and shows red (`color.text.danger`) while it doesn't hold a size
(a number above 0, with a point or a comma). Then glass pills: **Print
board** hands the board to the system's print dialog; **Camera** closes the
page and begins a calibration of the camera alone; **Camera and IMU**, there
only if the IMU can be used, does the same, and then the phone is moved about
to find how the camera sits to the IMU. While the field doesn't hold a size,
Camera and IMU does nothing. With both options, Print board has a row of its
own: three pills don't fit one.

**While calibrating** the main screen looks like a recording, with these
differences:

- **The feed shows the camera's whole image**, as large as fits, with the
  dark of a missing feed above and below it, instead of filling the screen
  with a cut of it: the board must be seen wherever the camera sees it.

- **The pill counts views** ("12 / 30") where a recording shows its time. The
  record button ends the views: with at least 15 the calibration goes on, with
  fewer it is dropped. Back gives it up, as does leaving the app or losing
  the camera. At 30 views they end by themselves.
- **Then, with Camera and IMU, the phone is moved about** for 60 seconds, if
  the IMU can still be used: the pill counts the seconds down ("00:14"), and
  no more views are taken. For the first 3 seconds it is held still: that
  tells the IMU's bias and which way gravity points. The record button ends
  this early; either way the calibration is then worked out. With Camera, or
  without a usable IMU, it is worked out right after the views.
- **A hint** (`typography.rowTitle`, centred, `space.edge.top` below the top
  of the safe area) says what to do next: "Point the camera at the board",
  "Hold still", "Now another place or angle"; while the phone is moved about
  "Hold still" for the first seconds, then "Keep moving: turn and shift the
  phone", or "Board lost: slow down, keep it in view" when the camera has
  lost it; and "Working it out…" at the end.
- **A dot** (`size.coverageDot`) lies over the feed on every corner of the
  board in the views taken (`color.text.primary`) and in the current frame
  (`color.status.healthy`), so the parts of the image the board hasn't been
  in yet stand out.

**After:** the calibration page opens again with the result: a headline
("Good calibration" below 0.5 px of error, "Usable calibration" below 1 px,
otherwise "Poor calibration – better try again"), the error (measured on the
views kept out of the calibration, every sixth), the error of
the phone's own values on the same views if it reports any, and what was
found, in the same lines as on the settings page. If the phone was moved
about and that told nothing of the IMU, a last line says why, and what to do
differently. After moving about, a glass pill **Move again** (with the IMU
icon) sits above Save and Discard: it does only the moving about again, with
the views as they are, held still at first as before. Given up (back), the
result so far comes back; done,
its result replaces the IMU's part only if it found more. Below, a text
field with the name, filled in with what was calibrated and when ("Camera and
IMU, 17 Nov 16:11"), so that saved calibrations tell apart, and two glass pills:
**Save** lists and chooses the calibration and goes back to the settings
page; **Discard** (red) closes the page, as the close button and back do. If
the views allow no calibration, a warning card says so instead.

### Recordings

- A header with the number and total size of the recordings, and **Show
  folder** on the right, which opens the folder with all recordings.
- One row per recording, newest first: a grayscale thumbnail
  (`size.thumbnail`, the recording is grayscale too), when it was recorded
  ("Today, 14:32", "Yesterday, 18:51", "10 Nov, 09:17") and its length and
  size.
- **Rows come in one after another** when the page opens: each rises by
  `motion.recordings.rowInOffset` and fades in (`motion.recordings.rowIn`),
  `motion.recordings.stagger` after the one above it.
- **Pressing a row** lights it up: a rounded highlight (`color.surface.pressed`,
  `radius.row`) that reaches `space.row.highlightOutset` past the row's
  content on both sides and stays `space.row.highlightInset` clear of the
  dividers, so it never touches them. The row shrinks a little
  (`motion.press.scale`, on `motion.spring.row`) while it's held. Buttons
  shrink the same way.
- **Tap a row** to open it: the highlight stays and grows downwards on
  `motion.spring.row` to hold three equal glass pills, **Share**, **Folder**
  and **Delete**, which fade and grow in one after another
  (`motion.recordings.stagger`). Tap it again to close it. Only one row is open
  at a time; opening another closes the first.
- **Share** sends the recording as one zip file holding its dataset folder.
  The zip doesn't compress (the bag inside is compressed already) and is made
  while the receiving app reads it, so the share sheet comes up at once and no
  copy is stored.
- **Folder** opens this recording's folder in the file manager.
- **Swipe a row left to delete it**, as in Mail, Messages or Files: the
  trailing swipe is where platforms put destructive actions.
  - The row follows the finger exactly and lights up like a pressed row, so
    it reads as a card sliding away. A swipe right only gives a little
    (`gesture.resistance`), to show there's nothing there.
  - Behind it, `space.row.swipeGap` clear of its edge, a red pill grows from
    the right (`color.status.error` at `gesture.idleOpacity`, `radius.row`),
    with the trash icon growing in its middle. Once the pill is wide enough,
    the icon rests near its right end and doesn't move any more.
  - Past `gesture.deleteThreshold` of the row's width, letting go deletes.
    The pill turns solid, the trash icon grows to `gesture.armedIconScale` on
    `motion.spring.pop`, and the phone gives a light tick. Going back below
    the threshold undoes all three.
  - On release, a spring (`motion.spring.row`) takes the row from where it is
    at the finger's speed: back home, or, past the threshold or after a flick
    left (faster than `gesture.flickVelocity`, at least
    `gesture.flickMinimum` of the width), out past the left edge. A row that
    goes out is deleted at once: it closes its gap and fades while it slides,
    so nothing red lingers. A finger can catch a row mid-spring.
  - Delete in the open row doesn't slide: the row stays where it is.
  - A deleted row, swiped or not, fades and shrinks a little (the card's
    `motion.card.fadeOut` and `motion.card.scale`) while the rows below close
    its gap on `motion.spring.row`.
- **Undo.** A deleted recording isn't gone yet: a card at the bottom of the
  page says "Recording deleted" with **Undo** for
  `motion.recordings.undoWindow`. Undo puts the row back where it was, the
  reverse of how a deleted row goes: it opens its gap, fades in and grows from
  a little smaller, whether it was swiped away or deleted with the button. The
  files are removed when the time is up, when another recording is deleted,
  or when the page closes. Until then they wait somewhere hidden, so a
  deletion holds even if the app is killed: it's finished on the next start.
  The card looks like the warning card (`color.surface.card`, `radius.card`),
  sits `space.card.side` from the sides and `space.edge.bottom` above the
  bottom of the safe area, and slides in from below (the card motion,
  mirrored).
- Reduced motion: rows don't rise or slide; the highlight, the pills and the
  undo card fade.
- No replay: frames are stored raw, not as a video. No health badges.
- Empty: "No recordings yet."

Where files go, per platform:

- **Android:** a shared folder, `Documents/VAMR Recorder`, not app-private
  storage, so Show folder can open it in the file manager and a computer sees
  it over USB. (On Android 10, which doesn't let apps write there without a
  storage permission, the app's own folder under `Android/data` instead.)
- **iOS:** the app's documents with file sharing on, so the Files app shows
  them.
- **Web:** files leave the browser only as downloads. Show folder and Folder
  go, and Share becomes Download, of the same zip: an open row has two pills,
  Download and Delete. Until a recording has been downloaded once, its detail
  ends in "Not downloaded". A browser can't tell whether the user kept the
  file, so a download counts once the browser has started it.

## On the web

The web version is the same app in a browser, with nothing to install. It
runs in Chromium-based browsers (Chrome, Edge, Brave, Opera, Samsung Internet,
…) and Firefox-based ones, on phones, tablets and computers. What a browser
or device can't do, the app finds out by trying (feature detection, never by
the browser's name), uses where it's there, and shows as capability lines
where it isn't. It never names another browser that would do better.

- **First-time card.** On the first start in a browser, the card below the
  status drop says "Browser version: recordings are lower quality than with
  the Android app." with **Got it** (a white pill, `color.action`) in place
  of the cross. It's amber, but it isn't a problem: the status dot stays as
  it is. It stays until Got it, which is remembered in this browser;
  opening a page only puts it away until the next start. Nothing replaces
  it meanwhile; problems that come up are still pinned and turn the dot.
- **Storage the browser may clear.** Recordings are written into the
  browser's own storage first and leave it as downloads. Unless the browser
  grants persistent storage, it may delete them when the disk runs low.
  - The storage row's line "Kept until downloaded" says which it is.
  - Where the user can get it granted, it's also a warning (see Problems):
    "Recordings may be cleared" with **Allow** (where the browser asks the
    user, as Firefox does) or **Install** (installing the page as an app,
    where that makes the browser keep its storage, as in Chrome). Where
    there's no way, it's only the line.
  - Allow and Install solve it only once the browser actually grants
    persistent storage; if it says no, the warning stays.
  - It never stops a recording from starting.
  - While the storage isn't kept, stopping a recording shows a warning card
    "Recording saved – download it to keep it" with **Download** in place of
    the cross. It goes like any warning card.
- **Screen on.** While the app is open, it keeps the screen on (a screen wake
  lock), and asks again whenever the page becomes visible. A page that goes
  to the background loses camera and sensors: that's "the user left the
  app", and a recording stops cleanly.
- **Safari.** Safari isn't supported yet. Instead of the app there is only
  its message, on the dark background of the camera message, without drops
  or anything else of the app: the globe icon, a title, one sentence and,
  on a computer, **Copy link**, to open the page in another browser:
  "Safari isn't supported yet · This version of the app runs in Chrome, Edge
  and Firefox." On iPhone and iPad every browser is Safari underneath, so
  there it says "This browser isn't supported yet · This version of the app
  doesn't run on iPhone and iPad yet." and recommends nothing. This is the
  one place where the app goes by the browser's name: the reason is that
  it's untested, not a missing feature.

## Text

All text, as the mock uses it (`src/core/content.ts`).

| Where                              | Text                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| ---------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Status drop label                  | Status: all fine / Status: recording degraded / Status: cannot record                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| Camera message, denied             | **Camera access needed** · Allow camera access to record. · _Grant access_                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| Camera message, in use             | **Camera in use** · Another app is using the camera. · _Retry_                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| Pinned: camera denied              | **Camera access needed** · Needed to record. · _Grant access_                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| Pinned: camera in use              | **Camera in use** · Another app is using it. · _Retry_                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| Pinned / card: unsupported         | **Camera not supported** · It can't record at any of the frame rates. — card: "Camera not supported – can't record"                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| Camera message / pinned: no camera | **No camera** · This device has none the app can use.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| Pinned / card: camera choice       | **Telephoto 3× not available** · Recording with the ultra-wide. · _Change_ — card: "Telephoto 3× not available – recording with the ultra-wide"                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| Pinned / card: motion              | **Motion sensors not allowed** · Recording camera only. · _Allow_ — card: "Motion sensors not allowed – recording camera only"                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| Pinned / card: location            | **Location not allowed** · Recording without GPS. · _Allow_ — card: "Location not allowed – recording without GPS"                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| Pinned / card: location off        | **Location is off** · Recording without GPS. · _Turn on_ — card: "Location is off – recording without GPS"                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| Pinned / card: frame rate          | **N fps not available** · This camera records at N fps. · _Change_ — card: "N fps not available – recording at N fps"                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| Pinned / card: storage low         | **Storage almost full** · About N min of recording left. — card: "N min of storage left"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| Pinned / card: kept (web)          | **Recordings may be cleared** · The browser may delete them before they're downloaded. · _Allow_ / _Install_ — card: "The browser may clear recordings – keep them"                                                                                                                                                                                                                                                                                                                                                                                                                 |
| Pinned / card: storage full        | **Storage full** · Free up space to record. — card: "Storage full – free up space to record"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| Error cards                        | Recording stopped: storage full. N s saved. / Recording stopped: camera lost. N s saved. / Recording stopped: app closed. N s saved. / Recording stopped: can't write to storage. N s saved.                                                                                                                                                                                                                                                                                                                                                                                        |
| Status rows                        | Healthy · No access · In use · Unsupported · None of the frame rates · Missing · None on this device · None · Can't sync · Location off · Searching · Full · Off · Turned off in settings · Can't record without it · Camera only · No position · No fix yet · ≈ N min left · N GB free                                                                                                                                                                                                                                                                                             |
| Capabilities                       | Manual exposure · Focus locked · Stabilisation off · Frame timing · Rolling-shutter readout · Raw sensors · Sample timing · Kept until downloaded; values as in Capabilities                                                                                                                                                                                                                                                                                                                                                                                                        |
| Web cards                          | Browser version: recordings are lower quality than with the Android app. · _Got it_ / Recording saved – download it to keep it · _Download_                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| Safari                             | **Safari isn't supported yet** · This version of the app runs in Chrome, Edge and Firefox. · _Copy link_ / **This browser isn't supported yet** · This version of the app doesn't run on iPhone and iPad yet.                                                                                                                                                                                                                                                                                                                                                                       |
| Settings, camera                   | Automatic camera · The widest back camera / Ultra-wide · Main · Telephoto · Front · Front ultra-wide · Front main · Back camera · Front camera / 108° · up to 60 fps / 27° · narrow view / None of the frame rates / Not on this device / The telephoto 3× isn't on this device. Recording with the ultra-wide. / The main camera can't record at any of the frame rates. Recording with the ultra-wide. / A narrow view gives tracking little to hold on to. / Camera · Front camera · the only one / None on this device / The cameras show here once the app may use the camera. |
| Settings                           | IMU · Gyroscope and accelerometer / GPS · Position, about once a second / Automatic frame rate · Best rate for this camera and the local lights / About N GB per minute / N fps isn't available on this camera. Recording at N fps.                                                                                                                                                                                                                                                                                                                                                 |
| Settings: calibration              | Camera calibration / Phone's own values · As the phone reports them · This phone reports none · This phone reports no intrinsics · Intrinsics: not reported · Distortion: not reported · Camera to IMU: not reported · Camera axes along the IMU's: x = -y, y = -x, z = -z (N° off) · Camera from IMU: N, N, N cm · Camera from IMU: not reported / Calibrate / Import / Delete this calibration? Recordings made with it keep their values. · _Delete_ · _Keep_                                                                                                                    |
| Calibration page                   | New calibration / the six steps (see `content.ts`) / Square size (mm) / Print board / Camera / Camera and IMU / Good calibration · Usable calibration · Poor calibration – better try again / Accuracy: N px on the test views (below 0.5 is good) / With the phone's own values: N px / Camera to IMU: not found. … (three reasons, see `content.ts`) / Move again / Name / Save / Discard                                                                                                                                                                                         |
| A calibration's values             | Lens model: standard (radtan) · fisheye (equidistant) / Focal length: N × N px / Optical centre: N, N px / Distortion: N, N, N, N / Views: N to calibrate, N to test / Fit to the views calibrated with: N px / Camera axes along the IMU's: x = -y, y = -x, z = -z (N° off) / Against the phone's rotation: N° apart / Camera from IMU: N, N, N cm · distance not found – shift the phone further, to and fro / Time offset: N ms / Board squares: N mm                                                                                                                            |
| While calibrating                  | N / 30 / 00:14 / Point the camera at the board / Hold still / Now another place or angle / Keep moving: turn and shift the phone / Board lost: slow down, keep it in view / Working it out… / label of the record button: Finish calibration                                                                                                                                                                                                                                                                                                                                        |
| While recording                    | Calibration: <name> · Calibration: phone's own values · Calibration: none                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| Pinned / card: calibration         | **Camera not calibrated** · SLAM needs a calibration. Make one in Settings. — card: "Camera not calibrated – see Settings"                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| Warning cards                      | Calibration failed – try again with more varied views / That file isn't a calibration of this camera                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| Recordings                         | N recordings · N GB / Show folder / Share / Folder / Delete / Download / Not downloaded / No recordings yet. / Recording deleted · _Undo_                                                                                                                                                                                                                                                                                                                                                                                                                                           |

Sizes use decimal units (MB, GB), as phones show storage. Times are local and
24-hour.

## Accessibility

- Every drop has a label; the status drop's label says the overall state. The
  close button is labelled "Close".
- A page is a modal dialog labelled by its title. Opening it moves focus to
  the title; closing it returns focus to the drop that opened it. While a page
  is open, only the page and its close button can be reached.
- Switches are switches (role and checked state), labelled by their row.
- The cameras are a radio group labelled "Camera", each camera a radio named
  with its detail ("Ultra-wide, 108° · up to 60 fps"), checked on the camera
  in use. While Automatic is on the group is disabled. A camera that can't
  record is disabled; a chosen one says "chosen, not available".
- The frame rates are a radio group labelled "Frame rate", each rate a radio
  ("50 frames per second"), checked on the rate in use. While Automatic is on
  the group is disabled. An unavailable rate is disabled; the chosen one says
  "chosen, not available on this camera".
- A recording row offers Delete as an accessibility action, so it can be
  deleted without the swipe.
- Cards are announced politely as status messages.
- Every control takes taps from at least `size.touchTarget` around its centre,
  even where it's drawn smaller (switches, pills, links).
- Keyboard focus shows a ring (`size.focusRing`).
- Reduced motion is honoured (see Motion).

## Not designed yet

- **Feature dots:** corner features drawn over the live feed, to show whether
  the scene has enough texture for SLAM.
- **Laptop connection indicator,** once upload and streaming exist.
- **Haptics**, apart from the tick when a swipe would delete.
- **Choosing the resolution** in settings. Until then, the fixed default
  above. The handling of an unavailable choice is meant to carry over.
- **Several cameras at once** (stereo, or front and back together).
