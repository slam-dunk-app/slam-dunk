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
| Card            | A solid dark card below the status drop that announces a problem. Also the offer to pair with a laptop (see Laptops), and on the web the first-time card and the offer to download a recording (see On the web).                                             |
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
   "factory", or "none" if the phone reports no lens values either.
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
   manual camera choice that can't record, a manual frame rate that isn't
   possible (the camera can't do it, or the exposure time doesn't fit it),
   less than two minutes of storage
   left, and on the web storage the browser may clear where there is a way
   to keep it). The status dot turns amber and a **warning card** announces
   the problem once. It goes away after `motion.card.autoDismiss`, or earlier
   when dismissed.
3. **Fails during recording** (storage full, camera lost, writing failed,
   the user left the app, an exposure that couldn't be fixed). The recording
   stops cleanly and keeps everything recorded so far (an exposure that
   couldn't be fixed leaves nothing worth keeping; see Exposure). An **error card** says what
   happened and how much was saved, e.g. "Recording stopped: storage full.
   42 s saved." It stays until dismissed.

Limitations, for contrast: no motion sensors, IMU timestamps that can't be
put on the camera's clock, a lens whose stabilisation can't be turned off,
a camera whose distortion correction or edge enhancement can't be turned off, a white balance
that can't be locked, no manual exposure or focus, no rolling-shutter readout, and everything else a browser can't do.
They appear on the status page only.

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
**recordings**. Two more are **submenus**: **calibration** opens from the
settings page, and **new calibration** from that one. None can be opened while
recording or calibrating.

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
- **A submenu has a back button** in place of the close button: the drop flows
  from the top right to the top left, over the status drop's place, and its
  cross turns into an arrow (`icons/back.svg`). The backdrop stays frosted, the
  new content fades in and focus moves to its title. Back, with the button or
  the platform's, leads one level up, always to the page the submenu belongs
  to, however it was opened.
- **Close** with the close button, or with the platform's back: Android's back
  gesture or button, the browser's back, or Escape. Back only closes a page;
  with no page open it does what it always does on that platform.
- **A fix can lead to another page** (Change, on a camera or frame rate that
  can't be used, opens settings). The open page gives way to it in one move: its
  content disappears at once, its close button flies back to its drop's
  place, and the new page's drop flows to the top right and becomes the close
  button (for a submenu, to the top left as the back button). The backdrop stays frosted, the new content fades in, and focus
  moves to its title. Pages don't stack: closing the new page leads to the
  main screen, and from a submenu to the page it belongs to.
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
- **Buttons:** the one fix of a problem is a white pill (`color.action`), and
  so is the main action of a calibration page (Calibrate, Start, Save).
  Secondary actions (Share, Delete) are glass pills (`color.surface.control`);
  Delete is red text (`color.text.danger`).

### Status

1. **Active problems, pinned on top** until they are solved, even after their
   card has gone. Each one is a card with a badge, a title, a detail and its
   one fix, if there is one (Grant access, Retry, Allow, Change).
2. **One row each for camera, IMU, GPS, magnetometer, barometer and
   storage.** The magnetometer and barometer rows only where the device has
   them, like their switches. Each row shows only the measured numbers that
   tell whether the data will be good:

| Row                     | Healthy                                           | Detail                                     |
| ----------------------- | ------------------------------------------------- | ------------------------------------------ |
| Camera                  | check mark and "Healthy" (`color.status.healthy`) | camera, resolution, frame rate as measured |
| IMU                     | same                                              | rate, and that it's on the camera's clock  |
| GPS                     | same                                              | accuracy and how often                     |
| Magnetometer, barometer | same                                              | rate, and that it's on the camera's clock  |
| Storage                 | "≈ N min left"                                    | free space                                 |

A sensor turned off in settings is greyed out (`opacity.disabledRow`) and
says "Off", whatever its permission. A missing permission is an amber dot
and "No access"; for the camera it's red. A device without motion sensors
says "None", an IMU whose clock can't be matched "Can't sync", both with
"Camera only" and without a dot: they are limitations. Like the IMU, the
magnetometer and barometer are recorded only on the camera's clock; where
that fails they say "Can't sync", "Not recorded", also without a dot.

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

| Under   | Line                      | Values                                                                                                    |
| ------- | ------------------------- | --------------------------------------------------------------------------------------------------------- |
| Camera  | Manual exposure           | ✓ Exposure time and ISO · ✕ Auto-exposure only                                                            |
| Camera  | Focus locked              | ✓ At infinity · ✓ At the distance ("At 1.5 m") · ✓ Fixed-focus lens · ✕ Automatic · ? Can't be controlled |
| Camera  | Stabilisation off         | ✓ Off · ✕ Always on · ? May be on                                                                         |
| Camera  | Distortion correction off | ✓ Off · ✕ Always on · ? May be on                                                                         |
| Camera  | Edge enhancement off      | ✓ Off · ✕ Always on · ? May be on                                                                         |
| Camera  | White balance locked      | ✓ At start · ✕ Automatic · ? May change                                                                   |
| Camera  | Frame timing              | ✓ Start of exposure · ✕ Arrival time                                                                      |
| Camera  | Rolling-shutter readout   | ✓ the readout time ("12.4 ms") · ✕ Not reported                                                           |
| IMU     | Raw sensors               | ✓ Uncalibrated · ✕ Bias-corrected · ✕ Bias-corrected, rounded                                             |
| IMU     | Sample timing             | ✓ Per sample · ✕ Arrival time                                                                             |
| Storage | Kept until downloaded     | ✓ Kept by the browser · ✕ Browser may clear it (web only)                                                 |

How each is found:

| Line                      | Android (Camera2, sensors)                                                                                                                                                                                         | Web                                                                                                                                                                                          |
| ------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Manual exposure           | ✓ with manual sensor control (exposure time and ISO).                                                                                                                                                              | ✓ if the camera track's capabilities offer manual exposure mode, exposure time and ISO, and its settings show they took effect. Firefox has none: ✕.                                         |
| Focus locked              | ✓ if focus can be set by hand (locked at infinity, or on a main camera at its hyperfocal distance, see Settings), or the minimum focus distance is 0 (a fixed-focus lens).                                         | ✓ if the track offers manual focus mode and a focus distance. ✕ if it offers only continuous or single-shot autofocus. ? if it says nothing about focus (Firefox, many webcams).             |
| Stabilisation off         | ✓ once the capture results show both video and optical stabilisation off; ✕ if optical stabilisation can't be turned off, or a result shows either on; ? until then.                                               | Always ?: no browser reports it, and Chrome on Android turns it on wherever the camera supports it.                                                                                          |
| Distortion correction off | ✓ once the capture results show distortion correction off; ✕ if the camera lists correction modes but not off, or a result shows it on; ? if it lists none (it may still correct inside), or until results arrive. | Always ?: no browser reports it.                                                                                                                                                             |
| Edge enhancement off      | ✓ once the capture results show edge enhancement (sharpening) off; ✕ if the camera lists edge modes but not off, or a result shows it on; ? if it lists none (it may still sharpen), or until results arrive.      | Always ?: no browser reports it.                                                                                                                                                             |
| White balance locked      | ✓ if the camera can lock its white balance: it follows the light until recording starts, then is locked as it is, settled or not. ✕ if it can't be locked.                                                         | ? for now: the web port decides how (a track may offer a manual white balance mode).                                                                                                         |
| Frame timing              | ✓ always: Android's frame timestamp is the start of exposure.                                                                                                                                                      | ✓ where frames come with the camera's own timestamp (Chrome on Android, through a track processor); ✕ where only the time a frame arrived is known. Until the timestamp design, provisional. |
| Rolling-shutter readout   | ✓ if each frame reports its rolling-shutter skew.                                                                                                                                                                  | Always ✕.                                                                                                                                                                                    |
| Raw sensors               | ✓ if the uncalibrated gyroscope and accelerometer exist.                                                                                                                                                           | Always ✕. "rounded" when the samples all lie on a 0.1 grid (Chromium rounds them).                                                                                                           |
| Sample timing             | ✓ always: every sensor event carries its own timestamp.                                                                                                                                                            | ✓ with the Generic Sensor API (each reading has a timestamp); ✕ with only `devicemotion` events (Firefox). Provisional, like frame timing.                                                   |
| Kept until downloaded     | Not shown: the app's files are always kept.                                                                                                                                                                        | Whether the browser granted persistent storage.                                                                                                                                              |

The lines are those of the camera in use: another camera may lock its focus
elsewhere or keep its stabilisation on.

Not lines: the camera (in the camera row's detail), the IMU rate (in the IMU row's detail), lens calibration
(until the app calibrates), resolution and frame rate (in the detail).

### Settings

**Calibration** comes first, so that it's easy to find: a row with what
recordings carry below its name (the chosen calibration and its error, or
"Factory calibration") and a chevron (`icons/chevron.svg`, `size.icon.action`)
at its right end. It opens the calibration page. If the phone reports no
intrinsics and no calibration is chosen, the line says "None yet – SLAM needs
one" in `color.status.warning`.

The camera, then the frame rate and the exposure (which depend on the
camera and on each other), then the power grid (which the exposure times
follow), then compression, then IMU,
GPS, magnetometer and barometer, each on or off and on by default, then the
laptops the phone is paired with (see Laptops). The magnetometer and the
barometer show only where the device has them: many phones have no
barometer, and browsers offer neither. Neither needs a permission, so
neither can raise a problem: they're extras the pipeline doesn't rely on. The camera is always recorded, so it has no on/off
switch. Resolution isn't a setting (yet): one fixed, good default means fewer
setup assumptions than options would.

**How a setting reads.** Each setting is named for what it sets. A detail
under the name says what the setting is, where that isn't plain (the frame
rate, the power grid, what each sensor measures). Where the app can choose
for the user, an **Auto** switch sits beside the name; while it's on, the
control below shows what the app chose but is greyed out
(`opacity.disabledRow`) and takes no taps. A line under a control says what
the choice in use does, where the name of the choice can't (exposure,
compression). Notes about a choice that can't be used come last.

A setting with a control below it (camera, frame rate, exposure, power grid,
compression) is one block without dividers inside, laid out the same way
whatever it holds, so the name sits at the same height in every block:

1. **The head**, `space.row.paddingVertical` above and below: the name
   (`typography.rowTitle`) on a line `size.switch.height` high, with
   **Auto** (`typography.detail`, `color.text.secondary`) and its switch on
   the right where the setting has one; the detail under it at the full
   width (`typography.detail`, `color.text.tertiary`). "Auto" and the switch
   are one tap target, at least `size.touchTarget` high, and a screen reader
   calls it "Automatic camera", "Automatic frame rate", "Automatic power
   grid".
2. **The control**, `space.segmented.above` below the head.
3. **The lines** under the control, `space.segmented.below` apart
   (`typography.detail`, `color.text.tertiary`, or `color.status.warning` for
   a warning).

The block ends `space.segmented.end` above the next divider. The sensors are
plain switch rows: the name and its detail, the switch on the right, the
whole row its tap target.

#### Compression

How the images are stored, as a segmented control built like the frame
rate's with two segments: **JPEG** (the default) and **Lossless**. The line
under it says what the one in use does: "Much smaller files, with a slight
loss of detail." or "Exact pixels, in much larger files." It names no
numbers.

JPEG, of quality 90, takes about a sixth of the storage, and at that quality
it moves the features odometry tracks by a few hundredths of a pixel, far
less than their own noise. Lossless keeps the pixels exactly as the camera
delivered them, for when that matters more than storage. The storage row's
minutes left follow the choice: each has its own estimate, learned from the
recordings made with it.

The defaults: the camera and the frame rate chosen automatically (see below),
at the sensor's aspect ratio with about 720 rows, focus fixed at infinity (on
a main camera, at its hyperfocal distance where the phone reports one, so
things from a metre or two on stay sharp), stabilisation off, and an exposure
time of one flicker period of the local grid (10 ms on 50 Hz, 8.3 ms on
60 Hz), fixed for each recording (see Exposure and Power grid). The status page names
the camera, so a recording made with another camera than intended doesn't go
unnoticed.

#### Camera

Every camera of the phone can be chosen, front ones included: the defaults
are good, and anything else is there for whoever wants it. The setting is a
block like the frame rate's (see "How a setting reads"):

1. **Camera**, with its **Auto** switch, on by default. No detail.
2. **The camera list** below it: the frame rate's segmented control on its
   side, one camera per row (`size.segmented.row`), the same track, thumb,
   outline and spacing (`space.segmented.*`). Each row has the camera's name
   (`typography.segment`) on the left and a detail on the right
   (`typography.detail`, `color.text.secondary`): its field of view and the
   fastest rate it can do, "108° · up to 60 fps", so the effect on the frame
   rate shows before it's picked. The track's ends are round like the
   thumb's. The thumb slides to a newly picked camera with
   `motion.segmented.thumb`.
3. **A note below**, only when there's something to say.

**One camera, or none:** nothing to choose, so no switch and no list. A plain
row says what there is: "Camera" with the detail "Front camera · the only
one" (a laptop's webcam), or "None on this device". The setting stays so
that it can be found. A manual choice that isn't on this device still gets
the list, to show it.

**Without camera access** (denied), the Auto switch stays, since it's a setting
like any other, but a note takes the list's place: "The cameras show here
once the app may use the camera." A browser names its cameras only once it
may use them, and with no feed there is nothing to compare; the fix is on
the status page and the feed.

While Auto is on, the camera is chosen automatically: the list shows the camera
in use but is greyed out and takes no taps. Turning Auto off keeps that camera, now as a manual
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
  repair. Tapping another camera, or turning Auto on, replaces the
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

The rates are **10, 15, 30 and 60 fps**. Nothing in between and no typed
value: other rates are better made afterwards by dropping frames from a
recording (12 and 20 from 60).

The setting is a block (see "How a setting reads"):

1. **Frame rate**, with its **Auto** switch, on by default. Its detail:
   "Images recorded per second."
2. **A segmented control** below it, the width of the rows, with one segment
   per rate (`size.segmented.height`,
   `typography.segment`, tabular figures). The track is glass
   (`color.segmented.track`); the rate in use is a solid thumb
   (`color.segmented.thumb`, `size.segmented.inset` inside the track) with
   dark figures (`color.segmented.thumbText`), like a switch that is on. The
   thumb slides to a newly picked rate with `motion.segmented.thumb`.
3. **A note below**, only when there's something to say (see below).

While Auto is on, the segmented control shows the rate the app picked but
is greyed out and takes no taps. Turning Auto off brings it to full strength (`motion.switch.color`), starting on the rate that
was in use, so nothing changes until a rate is tapped. Turning it back on
picks automatically again.

**Automatic takes the fastest rate possible:** the fastest the camera can do
at the recording size, with the exposure in use (see Exposure, "Who decides"),
that the exposure time fits (see Exposure, "Frame rate and exposure time").
More frames help tracking most. Flicker is the exposure time's business, not
the rate's (see Exposure, "Flicker").

A new rate takes effect at once: the camera restarts with it, so the feed may
pause for a moment.

**Rates that aren't possible** are dimmed further (`opacity.unavailableSegment`)
and take no taps, whether the control is greyed out or not: rates the camera
can't do, and rates the exposure time doesn't fit. A rate ruled out only by the
exposure time says why in a note under the control (`typography.detail`,
`color.text.tertiary`), as long as nothing more urgent takes its place: "60
fps needs an exposure of 10 ms." (8.3 ms on a 60 Hz grid).

**A manual choice that isn't possible.** It can happen: the choice comes back
from a backup on another phone (also with an exposure time it doesn't fit), a
rate turns out not to work (below), or another camera is picked. The choice
is kept, never changed by the app, and the camera records at the nearest
possible rate (the fallback order below):

- The chosen segment keeps an outline (`size.segmented.outline`,
  `color.segmented.outline`) at the unavailable dimness: chosen, but not
  possible. The thumb sits on the rate actually in use.
- A note `space.segmented.below` under the control says so
  (`typography.detail`, `color.status.warning`): "60 fps isn't
  available on this camera. Recording at 30 fps.", or, where it's the
  exposure time, "60 fps needs an exposure of 10 ms. Recording at 30 fps."
- When the choice is possible again, the note goes and the choice is
  used, with nothing to repair. Tapping any possible rate, or turning
  Auto on, replaces the choice.
- It's also a warning (see Problems): pinned on the status page, the status
  dot amber, and a card when it comes up outside the settings page (from a
  backup, a rate that failed its check). Picked on the settings page, it gets
  no card, as no card appears while a page is open. The camera row stays
  healthy: the camera works, just not at the rate chosen.
- Its fix on the status page is **Change**, which leads straight to the
  settings page (see Opening and closing).

**Fallback order.** From the rate chosen, the lower rates are tried first,
fastest first, then the higher ones, slowest first: fewer frames than asked
for rather than more storage than expected.

| Chosen | Tried in this order |
| ------ | ------------------- |
| 60     | 60, 30, 15, 10      |
| 30     | 30, 15, 10, 60      |
| 15     | 15, 10, 30, 60      |
| 10     | 10, 15, 30, 60      |

**Which rates a camera can do** comes from what the platform reports for it,
and is then checked: the preview runs before every recording, and when it
delivers clearly fewer frames than asked (below 95 % over 3 s), that rate
counts as unavailable for this camera from then on, until the app is updated.
The next rate in the fallback order (for Automatic, the next slower one) takes
over. The status page shows the rate measured, not the one asked for.

A recording keeps the rate it started with: the camera can't change it
without restarting. A change that comes up meanwhile (the camera's rates)
takes effect when the recording stops.

A camera that can do none of the rates can't record: the record button is
dimmed, the status dot is red, and an error card says "Camera not supported –
can't record".

Per platform:

- **Android:** with manual sensor control and an exposure time set (see
  Exposure), every rate whose frame duration lies between the recording
  stream's minimum frame duration (and the preview's) and the sensor's
  maximum. With the camera's own auto-exposure (Adaptive, Locked,
  or no manual control), only the fixed ranges the camera lists for it, plus
  rates made from them by keeping every n-th frame (10 and 15 from 30).
- **iOS:** the capture format's supported frame rate ranges.
- **Web:** the camera track's frame rate capabilities.

`recording.yaml` records the rate in use (and the rate measured), not why it
was chosen.

Not offered: rates above 60 fps. Phones reach 120 and 240 fps only through a
high-speed mode that feeds a video encoder, not the raw frames the recording
needs, often only on the main camera and at few sizes. Exposure would be
shorter than 8 ms, so indoor frames would be noisier, and between frames the
IMU already fills in the motion.

#### Exposure

How bright the frames are, how much they blur when the phone moves, whether
the lights' flicker shows as bands, and who decides: the phone's own
auto-exposure, or the app with an exposure time set here. The preview always
runs as the recording will (without the fixing at its start), so what the main
screen shows is what gets recorded.

The setting is a block (see "How a setting reads") without an Auto switch:
two of its choices are the phone's own auto-exposure, side by side with the
others rather than above them.

1. **Exposure**, no detail.
2. **A segmented control** below it, built like the frame rate's, with four
   segments: **Adaptive**, **Locked**, then one and two periods of the
   lights' flicker on the power grid in use (see Power grid), named in ms:
   **10 ms** and **20 ms** on a 50 Hz grid, **8.3 ms** and **16.7 ms** on a
   60 Hz grid. One period by default.
3. **A line** saying what the choice in use does:

   | Choice   | Line                                                                 |
   | -------- | -------------------------------------------------------------------- |
   | Adaptive | Adjusts exposure automatically during recording.                     |
   | Locked   | Selects a fixed exposure automatically at the start of a recording.  |
   | A time   | Fixed exposure time of 10 ms. (the time of the segment, 8.3 ms etc.) |

4. **A note below** it, only when there's something to say (see below).

The setting stores the number of periods, not the time: with another grid,
the same segment means the other grid's time. The times are exact periods
(1/100 s, 1/120 s and twice those); the segments round them to a tenth of a ms.

| Choice                     | During a recording                                                                                       |
| -------------------------- | -------------------------------------------------------------------------------------------------------- |
| Adaptive                   | The phone's auto-exposure keeps adjusting: for recordings through changing light.                        |
| Locked                     | The phone's auto-exposure picks it when recording starts; then it's fixed.                               |
| 10 · 20 ms (8.3 · 16.7 ms) | That exposure time; the ISO is picked when recording starts to match the light, then everything's fixed. |

Fixed exposure keeps a scene equally bright from frame to frame, which
feature tracking relies on. A short exposure time keeps frames sharp when the
phone moves; the higher ISO it needs makes them noisier, which tracking copes
with better than blur. One period is the shortest time without banding; two
periods halve the noise in dim places, for slow movement. With a time, only
light so bright that even the lowest ISO can't make up for it shortens it
(and then bands can show), and only light too dim for the highest ISO darkens
the frames.

**Flicker.** Lights on the grid flicker at twice its frequency, 100 or 120 Hz.
An exposure of a whole number of flicker periods takes in the same amount of
light in every row of the rolling shutter, so no bands show, at any frame
rate. The phone's auto-exposure avoids banding itself, by choosing such times
(its anti-banding).

**Who decides, and the frame rate.** With Adaptive and Locked,
the phone's auto-exposure runs the camera, and it can only run at the frame
rates it lists for itself (plus every n-th frame of one, as for cameras
without manual control; see Frame rate). With a time, the app sets exposure
and frame duration itself, so every rate the camera can do is possible. The
frame rate control treats the others as rates the camera can't do; its
note then says why: "15 fps needs an exposure time set. Recording at 10
fps."

**Frame rate and exposure time.** A time must leave room in each frame for the
sensor to read out: it fits a frame at a rate if it is at most 90 % of the
frame (15 ms at 60 fps, 30 ms at 30 fps). Two periods (20 or 16.7 ms) don't fit
a frame at 60 fps; one period fits every rate. Where both are set by hand,
each rules out the other's conflicting choice:

- At a manual 60 fps, the two-period segment is dimmed like a time the camera
  can't do and takes no taps, and a note under the exposure control
  (`typography.detail`, `color.text.tertiary`) says why: "20 ms needs 30 fps
  or less." (16.7 ms on a 60 Hz grid).
- At two periods, 60 fps is dimmed on the frame rate control, with its note
  (see Frame rate): "60 fps needs an exposure of 10 ms."

With Automatic frame rate, every time can be picked: the rate follows, to the
fastest the time fits (30 fps at two periods). Should both choices come back
together and conflict (a backup), the exposure time wins: it's used, and the
frame rate is the choice that isn't possible, outlined, with its warning (see
Frame rate). Where a time fits none of the rates the camera can do, the camera
shortens it to fit rather than not record.

A change takes effect at once in the preview; one that changes the frame rate
restarts the camera, like a new rate. During a recording, it waits for the
next one.

**Without manual exposure** (see Capabilities), only the phone's
auto-exposure is possible: Adaptive and Locked. The times are
dimmed like a frame rate the camera can't do. A time chosen before (a backup
from another phone, another camera) keeps its outline, the thumb sits on
Locked, and a note under the line says so, as the frame rate's: "10 ms
needs manual exposure, which this camera doesn't have. Using Locked
instead." Unlike the frame rate, it's not a warning elsewhere: the
recording works, just less sharp.

Per platform:

- **Android:** Adaptive and Locked run the camera's
  auto-exposure (with its anti-flicker); Locked locks it when recording
  starts. A time turns auto-exposure off and sets exposure time, frame
  duration and ISO. The app picks the ISO: it steers the middle of
  the image to a middle grey, changing the ISO only once the frames show the
  last change. When recording starts, it stops.
- **iOS** and the **web:** to come.

A fixed recording starts with the first frame taken fixed: frames still on
their way from before are left out. Should none come within 3 s (a camera
that doesn't apply the fixing), the recording stops and is deleted, since it
has no images, and an error card says what to do: "Recording stopped:
couldn't fix the exposure. Nothing saved. Try Adaptive exposure." A camera
whose auto-exposure can't be locked (rare) adjusts throughout with Locked,
and the recording says so.

`recording.yaml` records the choice (`exposure: automatic` for Adaptive,
`at_start` for Locked, or the time in ms to a tenth, such as `10` or `8.3`); every frame's exposure time and
ISO are recorded anyway.

#### Power grid

The grid the exposure times are whole flicker periods of. The setting is a
block (see "How a setting reads"):

1. **Power grid**, with its **Auto** switch, on by default. Its detail:
   "Lights flicker with the local electricity grid. Exposure times match it
   to avoid brightness bands."
2. **A segmented control** below it, built like the frame rate's, with two
   segments: **50 Hz** and **60 Hz**. While Auto is on, it is greyed out,
   takes no taps and shows the grid guessed. Turning Auto off brings it to
   full strength on the grid that was in use, so nothing changes until the
   other is tapped. Turning it back on goes by the guess again.

A new grid changes the exposure times (see Exposure) at once, without
restarting the camera; the choice of periods stays.

**The guess**, first found of:

1. **The camera's report.** Cameras can report whether the scene flickers
   at 100 or 120 Hz. A grid counts once 15 frames in a row report it (half a
   second at 30 fps); it then stays, also while the camera reports no
   flicker, until it reports the other. The report is taken as the phone's
   own default, not as a measurement: the Pixel 9a reports 50 Hz with full
   confidence from the first frame, also in the dark, so it's unclear what
   it is based on.
2. **The country.** On 60 Hz are North and Central America and much of the
   Caribbean; Brazil, Colombia, Venezuela, Peru, Ecuador, Guyana and Suriname;
   South Korea, Taiwan, the Philippines, Saudi Arabia and Japan (whose east is
   in fact on 50 Hz; one guess for the whole country);
   Liberia and the US territories in the Pacific. The country is looked up
   again each time the app starts, so Auto follows the user abroad.
3. **50 Hz**, as in most of the world.

A new guess changes the exposure times at once, like a grid set by hand, but
not during a recording: it keeps the grid it started with.

The control shows the grid guessed, so a wrong guess can be seen and set
right; where the guess comes from is never shown, since the camera's report
may not be a measurement.

Per platform:

- **Android:** the camera's report (`CaptureResult.STATISTICS_SCENE_FLICKER`),
  where the camera gives one; the country of the mobile network the phone is
  on. Not the SIM's country, which is the home country, nor the language
  setting, which says little about where the phone is.
- **iOS:** no flicker report for apps; the locale's region (iOS doesn't tell
  apps the network's country).
- **Web:** no flicker report; the region of the browser's language.

`recording.yaml` records the grid in use (`power_grid_hz`), whether it was
guessed or set (`power_grid: automatic` or `set`), and where the guess came
from (`power_grid_guess: camera`, `country` or `default`).

#### Laptops

The last block: one row per paired laptop, oldest pairing first, with the
laptop icon, its name and, as detail, "Connected", "Sending", "Last seen 14:32"
(today), "Last seen 10 Nov" or "Not connected yet". On the right, **Remove**
(red text, `color.text.danger`): the phone forgets the laptop at once, and
the recordings lose their mark for it. The laptop is told the next time it
calls (see Laptops, "Unpairing"). With no laptop paired, one row says
how to pair: "No laptop yet · Point the camera at the code on the hub's page."

Without network access (see Laptops) and with a laptop paired, the block
starts with a pinned card, like a problem on the status page but without
changing the status dot: "**Network access off** · Laptops can't fetch
recordings. · _Allow_", or _Open settings_ once only the app's settings can
allow it. With no laptop paired it isn't shown: nothing needs the access yet,
and a pairing code in view says so on its own card.

### Calibration

A submenu of the settings ([docs/calibration.md](../docs/calibration.md)).
A calibration holds for one camera, so the page has every camera, and the app
keeps a choice for each: switching cameras brings back what was chosen for the
other one, or its factory calibration if nothing was.

- **The camera in use comes first**, in full: its name
  (`typography.sectionTitle`) with "In use" at the right end (left out on a
  device with one camera), then its two pills and its calibrations. If its
  recordings would carry no calibration, "None yet – SLAM needs one" stands
  below the name in `color.status.warning`.
- **The others follow, quieter**, `space.page.sectionGap` below under "Other
  cameras" (`typography.detail`), in the settings' order and only those that
  can record. Each is a row with its name in smaller type
  (`typography.segment`, `color.text.secondary`), what its recordings carry
  (the chosen calibration and its error, "Factory calibration", or "None yet",
  which is no warning here) and a chevron. Tapping it opens the camera in
  place, with its name as large as the first one's and the same pills and
  calibrations; its Calibrate is a glass pill, so the page's one white pill is
  that of the camera in use. One of them is open at a time.
- **Nothing here changes which camera records.** Without access to the camera
  the page may know of none; it then says "The cameras show here once the app
  may use the camera."

A camera's part has, from the top:

- **Two pills**, above the list so that they stay in place however long it
  gets: **Calibrate** opens the new calibration page for this camera (it is
  left out if the camera can't record);
  **Import** opens the system's file picker and takes in a calibration file.
  The file says which camera it is for: the phone's model, the camera (its
  side, its kind and the system's number for it) and the image size. It is
  listed and chosen for that camera, which opens if it isn't in use, whichever
  camera's Import was tapped. A file that matches none of this phone's cameras,
  or isn't a calibration, closes the page for a warning card. One that is
  saved already is chosen, not listed twice. The picker offers JSON files,
  and plain text and files of unknown type too, because some apps lose the
  type of what they pass on.
- **One row per saved calibration** of the camera, newest first, then one for
  the factory calibration, which is what the phone reports. A row has its name
  and, below, when it was made, its error, and whether it knows how the camera
  sits to the IMU ("Today, 12:41 · 0.21 px · with IMU"). Tapping a row chooses
  it. In the icon column each row has a ring (`size.radio.ring`,
  `color.text.tertiary`); the chosen one's is `color.text.primary` and filled
  with a dot (`size.radio.dot`). It isn't a check mark, which elsewhere says
  that something is good. The factory calibration's row is greyed out
  (`opacity.disabledRow`) if the phone reports no intrinsics, and says "This
  phone reports none" or, if it reports other values, "This phone reports no
  lens values"; chosen, it then means recordings carry no calibration, so its
  ring stays empty.
- **A chevron** at a row's right end shows its details below it, or hides them
  again, without choosing it. One row's details show at a time. They are a
  table in small print (`typography.detail`, tabular figures, a divider
  between rows): names on the left (`color.text.tertiary`), then the values.
  A saved calibration's stand under **Measured** (`color.text.primary`), with
  the factory calibration's beside them under **Factory**
  (`color.text.secondary`), to compare. Without a factory calibration there is
  one column and no heads.
  - **Both columns:** the error of both on the same views (if known), focal
    length, optical centre, lens model, distortion (a named coefficient per
    line, because the two lens models' third and fourth differ), which of the
    IMU's axes the camera's lie along, how far off square they are (camera and
    IMU are mounted square to the phone, so anything but a fraction of a
    degree means the calibration is wrong), and where the camera is from the
    IMU.
  - **Measured only:** how far its rotation is from the factory's, the time
    offset, the number of views it was calibrated with and tested on, its
    error on the former, and the board's squares as measured.

  The IMU's rows are there only if the calibration knows the IMU; otherwise
  recordings take those values from the phone. The factory calibration's own
  details are its values in one column, with "not reported" where the phone
  says nothing. A phone that reports nothing has no details.

- **Share** (a glass pill, `icons/share.svg`) is among the details. It hands the
  calibration's file to the system's share sheet, named like the calibration
  ("Pixel 9 Pro, desk.json"; characters a file name can't have become "-"). It
  is the file Import reads. The share sheet lists only apps that take the file,
  so the app adds **Save** to it (`icons/download.svg`), which opens the
  system's dialog for where to put it. The factory calibration has it too if the phone
  reports intrinsics and distortion, named for the phone and the camera
  ("Factory, Google Pixel 9 Pro, Ultra-wide.json"). That file has no error, no
  views and no time offset; imported, it is listed as a saved calibration
  without them, and recordings take the time offset as with the factory
  calibration. It holds only what the phone really reports, never values the
  app assumes.
- **Delete** (a red glass pill) is beside Share for a saved calibration. It asks
  first, in place of both: "Delete this calibration? Recordings made with it keep
  their values.", with two glass pills, **Delete** (red) and **Keep**. A
  calibration takes minutes to make again and its file is what is passed on to
  other phones, so here deleting asks instead of offering an undo. Deleting the
  chosen calibration falls back to the factory calibration.

A camera whose phone reports no values, with no calibration chosen, is a
problem (a warning: the app still records). Its fix, **Calibrate**, opens this
page.

### New calibration

A submenu of the calibration page. Below the title, in small print, which
camera it is for: "For the main camera."

If that isn't the camera in use, the app switches to it while this page, the
calibration and its result last, and back afterwards; the camera setting stays
as it is. The calibration page then opens again with that camera open and in
view. If the camera being calibrated goes, or can't record any more, the
calibration and a result that isn't saved go with it.

The record button waits for a camera that is just opening, as it is after
giving up: the recording starts once the camera has told its clock, well under
a second later, because without it there would be no other sensors in it.

**Before:** a segmented control, **Camera** or **Camera and IMU**, kept for
the next time (Camera and IMU at first), with what it finds below, a line for
the lens ("Lens: focal length, optical centre, distortion") and, with the IMU,
one for that ("Camera to IMU: rotation, distance, time offset"). It is there only if the IMU can be used (it is on, there, allowed,
and on the camera's clock); otherwise the camera alone is calibrated. Then the
steps, numbered, only those the choice needs: a title
(`typography.rowTitle`) and a detail each.

- The first is to show the board on a laptop: "In the hub, click Calibration
  board." While a laptop is connected, its hub opens the board by itself when
  this page opens; the step stays the same. It has a link **Print it instead**,
  which hands the board to the system's print dialog.
- With the IMU, the second has a field for the side of a large black square in
  mm, as measured with a ruler (35 until measured; printers scale a little, and
  the IMU needs the board's true size to tell the distance between it and the
  camera). A connected laptop that knows its screen's size sends the exact size
  of the board it shows: the field takes it, with one decimal ("28.0"), until
  something is typed, and the step is then **Check square size**, "Worked out
  from the laptop's screen. Measure it if it looks wrong." One that doesn't know
  it sends a guess, which never replaces a size that was typed. The size is kept for the next calibration, and shows red
  (`color.text.danger`) while it doesn't hold a size (a number above 0, with a
  point or a comma); Start then does nothing but focus it.

**Start** (white) closes the page and begins.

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
- **A hint** in a dark capsule (`color.surface.card`, `radius.card`,
  `typography.rowTitle`, centred, `space.edge.top` below the top of the safe
  area) says what to do next, short enough for one line: "Point the camera at
  the board", "Hold still", "Now another place or angle"; while the phone is
  moved about "Hold still" for the first seconds, then "Keep turning and
  shifting", or "Board lost – slow down" when the camera has lost it; and
  "Working it out…" at the end.
- **Dots** lie over the feed on every corner of the board: in the current
  frame green (`size.coverageDot.seen`, `color.status.healthy`); in the views
  taken small and faint (`size.coverageDot.taken`, `color.text.primary` at
  `opacity.coverageDot`), so the parts of the image the board hasn't been in
  yet stand out. Those go once no more views are taken.

**After:** the page opens again with the result.

- **The title is the verdict:** "Good calibration" below 0.5 px of error,
  "Usable calibration" below 1 px, otherwise "Poor calibration".
- **The error** below it (`typography.timer`), with a dot in the verdict's
  colour (healthy, warning, error), measured on the views kept out of the
  calibration, every sixth. Below, in small print, how to read it, the error
  of the factory calibration on the same views if there is one, and for a poor
  one the advice to try again with more varied views.
- **What moving about didn't tell** of the IMU, if anything: a title in
  `color.status.warning`, what to do differently, and a glass pill **Move
  again**. It does only the moving about again, with the views as they are,
  held still at first as before. Given up (back), the result so far comes back;
  done, its result replaces the IMU's part only if it found more. If nothing is
  missing, Move again is among the details.
- **A field with the name**, filled in with what was calibrated and when
  ("Camera and IMU, 17 Nov 16:11"), so that saved calibrations tell apart. What
  was typed stays while the page changes around it.
- **Details**, a row with a chevron, shows the same table as on the calibration
  page.
- **Save** (white) lists and chooses the calibration and goes back to the
  calibration page; **Discard** (red glass) goes back without it, as the back
  button does. After a poor one the white pill is **Try again**, which drops
  the result and shows the steps again, beside a glass **Save**.

If the views allow no calibration, a warning card says so instead.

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
- No replay: frames are stored as single images, not as a video. No health
  badges.
- **On a laptop.** A recording a paired laptop has fetched and checked ends
  its detail in "On charge" (the laptop's name; "On 2 laptops" for more). While
  a laptop fetches it: "Sending to charge · 45 %", updated as it goes.
- Empty: "No recordings yet."

Where files go, per platform:

- **Android:** a shared folder, `Documents/SLAM Dunk`, not app-private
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

## Laptops

Recordings go to a laptop running the hub (`hub/`), with no cable and no
upload: the laptop joins the phone's hotspot and fetches them from the app.
How the two talk is in `docs/phone-transfer.md`. Here is what the user sees.

**Pairing.** The hub's page shows a QR code. The user points the phone at it,
on the main screen, as a camera app does with any code. The code is a link,
so the phone's camera app works too: it opens the app where it's installed,
and the page to download it where not (docs/phone-transfer.md).

- A link that opens the app offers its code at once, like one in the feed, but
  over a page (which closes) or a card that waits to be dismissed. It stays for
  `motion.pairing.openedOfferFor`, as no code in view keeps it. Not while
  recording. A laptop already connected gets "Paired with charge" instead.

- The app looks for a pairing code in the feed while the main screen shows the
  feed, nothing is recorded and no page is open. It ignores every other code.
- On a code of a laptop it isn't paired with, or one it is paired with but
  isn't connected to (the laptop was removed there and shows a new code), the
  card offers it: the laptop badge (`color.surface.control` with the laptop
  icon in `color.text.primary`), "Pair with charge?" and **Pair** (a white
  pill, `color.action`) in place of the cross. It's not a problem: the status
  dot stays as it is. It stays while the code is in view, and
  goes like a warning card once it isn't: `motion.card.autoDismiss` after the
  code was last seen, or when a page opens. It doesn't replace a card that
  waits to be dismissed. Once the card has gone, the same code is offered
  again only after it has been out of view for `motion.pairing.reofferAfter`.
- Pairing needs network access: the local network permission, where the
  platform has one (Android 17 and later), and network access at all, which
  the user can turn off for the app as well. Without it, the laptop can't
  reach the phone, so nothing is paired until it's allowed (see below).
- **Pair** first asks the system for access, where it's missing and the
  system can still ask (its dialog). Then the app keeps the laptop's key, but
  the two are paired only once the laptop has reached the phone with it, which
  needs the laptop on the phone's hotspot. That is also when the hub stops
  showing the code, so both say "paired" at the same moment.
- Meanwhile the card says "Waiting for charge…", with the laptop badge and the
  cross. It doesn't go by itself, and the code still in view isn't offered
  again. Once the laptop reaches the phone, the card turns into "Paired with
  charge" with the check badge (`color.status.healthy`), which goes like a
  warning card. Nothing else on the main screen changes.
- If the laptop hasn't reached the phone after `motion.pairing.confirmWithin`,
  the card turns into "Connect charge to this phone's hotspot" and waits to be
  dismissed. The key is kept all the same: whenever the laptop reaches the
  phone, the two are paired, and if this card is still there it turns into
  "Paired with charge". Settings lists the laptop as "Not connected yet" until
  then. Pairing again with a laptop that shows a new code waits the same way.
- If the dialog is refused, the card says "Network access off – needed to
  pair with charge" with **Allow**, which asks again, and no key is kept yet.
- If only the app's settings can allow access (the system won't ask any more,
  or network access as a whole is off), the code's card says so at once,
  instead of offering **Pair**: "Network access off – needed to pair with
  charge" with **Open settings**, so leaving the app is no surprise. Like the
  card offering the code, it stays while the code is in view.
- Once the user tapped **Pair**, **Allow** or **Open settings**, allowing
  access pairs at once: back in the app, the card turns into "Waiting for
  charge…" without another tap, even if the card had gone meanwhile, as long
  as it's within `motion.pairing.allowWithin` and no other laptop's code was
  offered since. It pairs with the very code the user tapped on. Back without
  access, the card stays as it was. Access allowed some other way while the
  code is offered turns the card back into "Pair with charge?".

**Unpairing** works the same from either side.

- **Remove** in settings forgets the laptop on the phone at once. The phone
  can't call the laptop, but a connected laptop always has a request waiting
  at the phone, so the phone answers it at once, signed with the old key; a
  laptop that isn't connected is told the next time it calls. The laptop
  forgets the phone too and shows its code again within a second. The phone keeps the old key for this alone, for
  30 days; a laptop that calls only later finds itself no longer paired, and
  its page says so.
- **Unpair** on the hub's page forgets the phone there and, if it's
  connected, removes the laptop from the phone too; otherwise the phone shows
  it as not connected until it is removed there.

**Sending.** The laptop fetches whatever it hasn't got; the app only answers.

- The app answers while it is open. A recording a laptop has started to fetch
  goes on being sent when the app goes to the background or the screen turns
  off, until it's done: the system shows a notification, "Sending to charge ·
  45 %", for as long as that takes. Then nothing runs in the background.
  Where the system asks for notifications (Android 13 and later), the app
  asks once, right after Pair (after the network question, if there is one):
  laptops are why it shows any. Refused, sending works all the same, just
  without the notification; nothing in the app asks again.
- **Not while recording.** Starting a recording pauses sending at once, so
  reading files never competes with writing them; the laptop waits, and gets
  the rest after the recording stops.
- The main screen shows nothing of it. The recordings page shows which
  recording is being sent and where each one is (see Recordings), settings
  which laptop is connected.
- The app never deletes a recording because a laptop has it.

**Not on the web.** A browser can't answer a laptop, so the web version has
no Laptops block, no pairing card and no marks; recordings leave it as
downloads.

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

| Where                              | Text                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| ---------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Status drop label                  | Status: all fine / Status: recording degraded / Status: cannot record                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| Camera message, denied             | **Camera access needed** · Allow camera access to record. · _Grant access_                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| Camera message, in use             | **Camera in use** · Another app is using the camera. · _Retry_                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| Pinned: camera denied              | **Camera access needed** · Needed to record. · _Grant access_                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| Pinned: camera in use              | **Camera in use** · Another app is using it. · _Retry_                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| Pinned / card: unsupported         | **Camera not supported** · It can't record at any of the frame rates. — card: "Camera not supported – can't record"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| Camera message / pinned: no camera | **No camera** · This device has none the app can use.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| Pinned / card: camera choice       | **Telephoto 3× not available** · Recording with the ultra-wide. · _Change_ — card: "Telephoto 3× not available – recording with the ultra-wide"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| Pinned / card: motion              | **Motion sensors not allowed** · Recording camera only. · _Allow_ — card: "Motion sensors not allowed – recording camera only"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| Pinned / card: location            | **Location not allowed** · Recording without GPS. · _Allow_ — card: "Location not allowed – recording without GPS"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| Pinned / card: location off        | **Location is off** · Recording without GPS. · _Turn on_ — card: "Location is off – recording without GPS"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| Pinned / card: frame rate          | **N fps not available** · This camera records at N fps. · _Change_ — card: "N fps not available – recording at N fps"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| Pinned / card: storage low         | **Storage almost full** · About N min of recording left. — card: "N min of storage left"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| Pinned / card: kept (web)          | **Recordings may be cleared** · The browser may delete them before they're downloaded. · _Allow_ / _Install_ — card: "The browser may clear recordings – keep them"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| Pinned / card: storage full        | **Storage full** · Free up space to record. — card: "Storage full – free up space to record"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| Error cards                        | Recording stopped: storage full. N s saved. / Recording stopped: camera lost. N s saved. / Recording stopped: app closed. N s saved. / Recording stopped: can't write to storage. N s saved. / Recording stopped: couldn't fix the exposure. Nothing saved. Try Adaptive exposure.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| Status rows                        | Healthy · No access · In use · Unsupported · None of the frame rates · Missing · None on this device · None · Can't sync · Location off · Searching · Full · Off · Turned off in settings · Can't record without it · Camera only · Not recorded · No position · No fix yet · ≈ N min left · N GB free                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| Capabilities                       | Manual exposure · Focus locked · Stabilisation off · Distortion correction off · Edge enhancement off · White balance locked · Frame timing · Rolling-shutter readout · Raw sensors · Sample timing · Kept until downloaded; values as in Capabilities                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| Web cards                          | Browser version: recordings are lower quality than with the Android app. · _Got it_ / Recording saved – download it to keep it · _Download_                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| Safari                             | **Safari isn't supported yet** · This version of the app runs in Chrome, Edge and Firefox. · _Copy link_ / **This browser isn't supported yet** · This version of the app doesn't run on iPhone and iPad yet.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| Settings, camera                   | Camera · Auto / Ultra-wide · Main · Telephoto · Front · Front ultra-wide · Front main · Back camera · Front camera / 108° · up to 60 fps / 27° · narrow view / None of the frame rates / Not on this device / The telephoto 3× isn't on this device. Recording with the ultra-wide. / The main camera can't record at any of the frame rates. Recording with the ultra-wide. / A narrow view gives tracking little to hold on to. / Camera · Front camera · the only one / None on this device / The cameras show here once the app may use the camera.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| Settings                           | Auto (read as Automatic camera, Automatic frame rate, Automatic power grid) / Frame rate · Images recorded per second. / 10 · 15 · 30 · 60 / N fps isn't available on this camera. Recording at N fps. / N fps needs an exposure time set. Recording at N fps. / N fps needs an exposure of N ms. (Recording at N fps.) / Exposure / Adaptive · Locked · 10 ms · 20 ms (8.3 ms · 16.7 ms on 60 Hz) / Adjusts exposure automatically during recording. / Selects a fixed exposure automatically at the start of a recording. / Fixed exposure time of N ms. / N ms needs manual exposure, which this camera doesn't have. Using Locked instead. / N ms needs N fps or less. / Power grid · Lights flicker with the local electricity grid. Exposure times match it to avoid brightness bands. / 50 Hz · 60 Hz / Compression / JPEG · Lossless / Much smaller files, with a slight loss of detail. / Exact pixels, in much larger files. / IMU · Rotation and acceleration / GPS · Position / Magnetometer · Magnetic field / Barometer · Air pressure |
| Recordings                         | N recordings · N GB / Show folder / Share / Folder / Delete / Download / Not downloaded / No recordings yet. / Recording deleted · _Undo_ / On charge / On N laptops / Sending to charge · N %                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| Laptops                            | Pair with charge? · _Pair_ / Waiting for charge… / Connect charge to this phone's hotspot / Paired with charge / Network access off – needed to pair with charge · _Allow_ / _Open settings_ / **Network access off** · Laptops can't fetch recordings. · _Allow_ / Laptops / Connected / Sending / Last seen 14:32 / Last seen 10 Nov / Not connected yet / Remove / No laptop yet · Point the camera at the code on the hub's page. / Notification: Sending to charge · N %                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| Settings: calibration              | Calibration / Factory calibration · <name> · N px · None yet – SLAM needs one                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| Calibration page                   | Calibration / In use · Other cameras · None yet · None yet – SLAM needs one · The cameras show here once the app may use the camera. / Factory calibration · Reported by the phone · This phone reports none · This phone reports no lens values / Calibrate · Import · Share · Delete · Keep / Delete this calibration? Recordings made with it keep their values.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| New calibration page               | New calibration / For the main camera. / Lens: focal length, optical centre, distortion · Camera to IMU: rotation, distance, time offset / the steps (see `calibrationSteps` in `content.ts`) / Print it instead · Start                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| Calibration result                 | Good calibration · Usable calibration · Poor calibration / Error on views kept for testing. Below 0.5 px is good. · Factory calibration: N px. · Better try again, with more varied views. / Position to the IMU not found · Distance to the IMU not found, with what to do (see `content.ts`) / Move again · Name · Details · Save · Discard · Try again                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| A calibration's details            | Measured · Factory / Error / Focal length (px) / Optical centre (px) / Lens model: radtan · equidistant / Distortion: k1 … / Camera axes in IMU's: x = -y, … / Off square: N° / Rotation from factory's: N° / Camera from IMU (cm): … · not found / Time offset / Views: N + N to test / Error on the other views / Board squares; not reported                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| While calibrating                  | N / 30 / 00:14 / Point the camera at the board / Hold still / Now another place or angle / Keep turning and shifting / Board lost – slow down / Working it out… / label of the record button: Finish calibration                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| While recording                    | Calibration: <name> · Calibration: factory · Calibration: none                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| Pinned / card: calibration         | **Camera not calibrated** · SLAM needs a calibration. (Calibrate) — card: "Camera not calibrated – see Settings"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| Warning cards                      | Calibration failed – try again with more varied views / That file isn't a calibration for this phone                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |

Sizes use decimal units (MB, GB), as phones show storage. Times are local and
24-hour.

## Accessibility

- Every drop has a label; the status drop's label says the overall state. The
  close button is labelled "Close".
- A page is a modal dialog labelled by its title. Opening it moves focus to
  the title; closing it returns focus to the drop that opened it. While a page
  is open, only the page and its close button can be reached.
- Switches are switches (role and checked state), labelled by their row; an
  Auto switch by what it decides ("Automatic frame rate").
- The cameras are a radio group labelled "Camera", each camera a radio named
  with its detail ("Ultra-wide, 108° · up to 60 fps"), checked on the camera
  in use. While Automatic is on the group is disabled. A camera that can't
  record is disabled; a chosen one says "chosen, not available".
- The frame rates are a radio group labelled "Frame rate", each rate a radio
  ("60 frames per second"), checked on the rate in use. While Automatic is on
  the group is disabled. An unavailable rate is disabled; the chosen one says
  "chosen, not available on this camera".
- The exposure choices are a radio group labelled "Exposure" ("Adaptive, set
  by the phone throughout", "Locked, set by the phone at the start", "10
  milliseconds", "8.3 milliseconds"), the grids one labelled "Power grid"
  ("50 hertz") and the compression one labelled "Compression" ("JPEG",
  "Lossless"), each like the frame rates.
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
- **Streaming** to the laptop while recording, and an indicator for it.
- **Haptics**, apart from the tick when a swipe would delete.
- **Choosing the resolution** in settings. Until then, the fixed default
  above. The handling of an unavailable choice is meant to carry over.
- **Several cameras at once** (stereo, or front and back together).
