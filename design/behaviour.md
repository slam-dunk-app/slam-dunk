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

| Element         | What it is                                                                                                                                                                                                                    |
| --------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Camera feed     | Fills the screen and shows exactly what is recorded (same crop and aspect ratio). In colour, although the recording is grayscale.                                                                                             |
| Record button   | Glass drop (`size.drop.shutter`) with a red disc (`size.shutterDisc.idle`).                                                                                                                                                   |
| Recordings drop | Bottom left (`size.drop.side`). Opens the recordings page.                                                                                                                                                                    |
| Settings drop   | Bottom right (`size.drop.side`). Opens the settings page.                                                                                                                                                                     |
| Status drop     | Top left (`size.drop.status`, a little smaller). Shows a sensor-signal symbol, plus a dot in its corner when there is a problem: amber when recording will be worse, red when recording is impossible. Opens the status page. |
| Card            | A solid dark card below the status drop that announces a problem.                                                                                                                                                             |
| Camera message  | In place of the feed when recording is impossible.                                                                                                                                                                            |

There is nothing else: no mode switcher, zoom, flash or filters. Tap-to-focus
and pinch-to-zoom do nothing, because focus and zoom must stay fixed for a
usable dataset. If lens switching is ever added, it's a setting, since it
changes the calibration.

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

There are three kinds:

1. **Can't record** (no camera access, camera in use by another app, storage
   full). The record button is dimmed to `opacity.disabledShutter` and does
   nothing, and the status dot is red. For the camera, the feed gives way to
   the camera message: an icon, a title, one sentence and one action. A full
   storage gets an error card instead, since the feed still works.
2. **Will record, but worse** (motion sensors or location not allowed while
   turned on, location turned off system-wide, no motion sensors at all, IMU
   timestamps that can't be put on the camera's clock, a lens whose
   stabilisation can't be turned off, less than two minutes of storage left). The status dot turns amber and a
   **warning card** announces the problem once. It goes away after
   `motion.card.autoDismiss`, or earlier when dismissed.
3. **Fails during recording** (storage full, camera lost, writing failed,
   the user left the app). The recording stops
   cleanly and keeps everything recorded so far. An **error card** says what
   happened and how much was saved, e.g. "Recording stopped: storage full.
   42 s saved." It stays until dismissed.

The dataset format allows IMU data only on the same clock as the camera. The
recorder puts the IMU's timestamps on the camera's clock wherever the platform
makes that possible. Where it can't, it records no IMU data rather than data
on a clock of its own, and says so: "Recording camera only".

Rules for cards:

- A card announces a problem when it appears, not one that was already there.
- One card at a time; a newer one replaces the older, but nothing replaces an
  error card that waits to be dismissed.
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
   one fix, if there is one (Grant access, Retry, Allow).
2. **One row each for camera, IMU, GPS and storage.** Each row shows only the
   measured numbers that tell whether the data will be good:

| Row     | Healthy                                           | Detail                                                           |
| ------- | ------------------------------------------------- | ---------------------------------------------------------------- |
| Camera  | check mark and "Healthy" (`color.status.healthy`) | lens, resolution, frame rate; "focus free" if focus isn't locked |
| IMU     | same                                              | rate, and that it's on the camera's clock                        |
| GPS     | same                                              | accuracy and how often                                           |
| Storage | "≈ N min left"                                    | free space                                                       |

A sensor turned off in settings is greyed out (`opacity.disabledRow`) and
says "Off", whatever its permission. A missing permission is an amber dot
and "No access"; for the camera it's red.

The same report goes into the dataset's `recording.yaml`, so every dataset
carries its own diagnosis.

### Settings

IMU and GPS, each on or off, with a footnote that the camera is always
recorded. Nothing else: one fixed, good default for resolution, frame rate and
lens means fewer setup assumptions than options would.

The default: the widest back camera the app can use (the ultra-wide where
there is one, otherwise the main camera), at the sensor's aspect ratio with
about 720 rows, 30 fps, focus fixed at infinity, stabilisation off, and an
exposure time of at most 10 ms (brighter images come from a higher ISO, not a
longer exposure, which would blur them when the phone moves). The status page
names the lens, so a recording made with the main camera doesn't go unnoticed.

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
  go, and Share becomes Download, of the same zip.

## Text

All text, as the mock uses it (`src/core/content.ts`).

| Where                        | Text                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| ---------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Status drop label            | Status: all fine / Status: recording degraded / Status: cannot record                                                                                                                                                                                                                                                                                                                                                                                            |
| Camera message, denied       | **Camera access needed** · Allow camera access to record. · _Grant access_                                                                                                                                                                                                                                                                                                                                                                                       |
| Camera message, in use       | **Camera in use** · Another app is using the camera. · _Retry_                                                                                                                                                                                                                                                                                                                                                                                                   |
| Pinned: camera denied        | **Camera access needed** · Needed to record. · _Grant access_                                                                                                                                                                                                                                                                                                                                                                                                    |
| Pinned: camera in use        | **Camera in use** · Another app is using it. · _Retry_                                                                                                                                                                                                                                                                                                                                                                                                           |
| Pinned / card: motion        | **Motion sensors not allowed** · Recording camera only. · _Allow_ — card: "Motion sensors not allowed – recording camera only"                                                                                                                                                                                                                                                                                                                                   |
| Pinned / card: location      | **Location not allowed** · Recording without GPS. · _Allow_ — card: "Location not allowed – recording without GPS"                                                                                                                                                                                                                                                                                                                                               |
| Pinned / card: no IMU        | **No motion sensors** · Recording camera only. — card: "No motion sensors – recording camera only"                                                                                                                                                                                                                                                                                                                                                               |
| Pinned / card: location off  | **Location is off** · Recording without GPS. · _Turn on_ — card: "Location is off – recording without GPS"                                                                                                                                                                                                                                                                                                                                                       |
| Pinned / card: stabilisation | **Stabilisation stays on** · This lens can't turn it off; images may wobble. — card: "Stabilisation stays on – images may wobble"                                                                                                                                                                                                                                                                                                                                |
| Pinned / card: IMU clock     | **IMU clock doesn't match camera** · Recording camera only. — card: "IMU clock doesn't match camera – recording camera only"                                                                                                                                                                                                                                                                                                                                     |
| Pinned / card: storage low   | **Storage almost full** · About N min of recording left. — card: "N min of storage left"                                                                                                                                                                                                                                                                                                                                                                         |
| Pinned / card: storage full  | **Storage full** · Free up space to record. — card: "Storage full – free up space to record"                                                                                                                                                                                                                                                                                                                                                                     |
| Error cards                  | Recording stopped: storage full. N s saved. / Recording stopped: camera lost. N s saved. / Recording stopped: app closed. N s saved. / Recording stopped: can't write to storage. N s saved.                                                                                                                                                                                                                                                                     |
| Status rows                  | Healthy · Stabilised · No access · In use · Missing · Can't sync · Location off · Searching · Full · Off · Turned off in settings · Can't record without it · Camera only · No position · No fix yet · ≈ N min left · N GB free                                                                                                                                                                                                                                  |
| Settings                     | IMU · Gyroscope and accelerometer / GPS · Position, about once a second / The camera is always recorded.                                                                                                                                                                                                                                                                                                                                                         |
| Settings: calibration        | Camera calibration / Phone's own values · As the phone reports them · This phone reports none · This phone reports no intrinsics · Intrinsics: not reported · Distortion: not reported · Camera to IMU: not reported · Camera axes along the IMU's: x = -y, y = -x, z = -z (N° off) · Camera from IMU: N, N, N cm · Camera from IMU: not reported / Calibrate / Import / Delete this calibration? Recordings made with it keep their values. · _Delete_ · _Keep_ |
| Calibration page             | New calibration / the six steps (see `content.ts`) / Square size (mm) / Print board / Camera / Camera and IMU / Good calibration · Usable calibration · Poor calibration – better try again / Accuracy: N px on the test views (below 0.5 is good) / With the phone's own values: N px / Camera to IMU: not found. … (three reasons, see `content.ts`) / Move again / Name / Save / Discard                                                                      |
| A calibration's values       | Lens model: standard (radtan) · fisheye (equidistant) / Focal length: N × N px / Optical centre: N, N px / Distortion: N, N, N, N / Views: N to calibrate, N to test / Fit to the views calibrated with: N px / Camera axes along the IMU's: x = -y, y = -x, z = -z (N° off) / Against the phone's rotation: N° apart / Camera from IMU: N, N, N cm · distance not found – shift the phone further, to and fro / Time offset: N ms / Board squares: N mm         |
| While calibrating            | N / 30 / 00:14 / Point the camera at the board / Hold still / Now another place or angle / Keep moving: turn and shift the phone / Board lost: slow down, keep it in view / Working it out… / label of the record button: Finish calibration                                                                                                                                                                                                                     |
| While recording              | Calibration: <name> · Calibration: phone's own values · Calibration: none                                                                                                                                                                                                                                                                                                                                                                                        |
| Pinned / card: calibration   | **Camera not calibrated** · SLAM needs a calibration. Make one in Settings. — card: "Camera not calibrated – see Settings"                                                                                                                                                                                                                                                                                                                                       |
| Warning cards                | Calibration failed – try again with more varied views / That file isn't a calibration of this camera                                                                                                                                                                                                                                                                                                                                                             |
| Recordings                   | N recordings · N GB / Show folder / Share / Folder / Delete / No recordings yet. / Recording deleted · _Undo_                                                                                                                                                                                                                                                                                                                                                    |

Sizes use decimal units (MB, GB), as phones show storage. Times are local and
24-hour.

## Accessibility

- Every drop has a label; the status drop's label says the overall state. The
  close button is labelled "Close".
- A page is a modal dialog labelled by its title. Opening it moves focus to
  the title; closing it returns focus to the drop that opened it. While a page
  is open, only the page and its close button can be reached.
- Switches are switches (role and checked state), labelled by their row.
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
- **Choosing the lens, resolution and frame rate** in settings. Until then,
  the fixed default above.
