# Phone transfer

How recordings get from the phone to the laptop without cables, uploads or a
server in between. The laptop runs the [hub](../hub/README.md); the phone runs
the recording app.

## The idea

**The laptop joins the phone's hotspot, and the hub connects to the phone.**

- On its own hotspot, the phone is the laptop's gateway, so the hub knows
  where to find it without any address exchange. `scripts/hub.sh` reports the
  laptop's gateways to the hub (the container can't see them).
- The hub connects out to the phone, never the other way round. Firewalls
  block incoming connections, not outgoing ones, so the laptop's firewall
  never needs a rule.
- Android doesn't filter incoming connections to apps, but since Android 17 an
  app needs the `ACCESS_LOCAL_NETWORK` runtime permission to talk to the local
  network. Without it, the hub's packets are silently dropped.
- Shared Wi-Fi networks are not supported on purpose: many block connections
  between devices (client isolation), so whether it works would depend on the
  network. The hotspot works everywhere the phone does.

Measured on a Pixel 9a (Android 17) and a ThinkPad T470: 63-70 MB/s, so a
1 GB recording takes about 15 s.

## Pairing

The hub's page shows a QR code. It holds a link:

```
https://slam-dunk-app.github.io/pair#v=2&hub=<hub id>&name=<laptop name>&key=<pairing key>
```

Scanned with the phone's camera app, the link opens SLAM Dunk where it's
installed: the site vouches for the app (Android App Links,
`/.well-known/assetlinks.json` with the app's package and signing
certificates). Where it isn't, the browser opens the page, which offers the
download and, in case the link didn't reach an installed app, "Open in SLAM
Dunk" (`slamdunk://pair?<the same fields>`). The fields are after the `#`, which a
browser never sends, so the key doesn't leave the phone. The app's own scanner
reads the same code, and also takes `slamdunk://pair?…`.

- `hub`: the hub's id, 16 hex digits, fixed for a library.
- `name`: the laptop's name, to show on the phone.
- `key`: 32 random bytes, base64url without padding. A new one after each
  pairing, so a photo of an old code pairs nothing.

The app scans it and stores `{hub, name, key}`, replacing an earlier key for
the same hub. The first request the hub signs with that key completes the
pairing on both sides at once: the hub keeps the key for that phone and shows
a new code for the next one, and the app shows the laptop as paired. Until
then the app waits; it can't reach the laptop itself. One phone can be paired
with several laptops, and one laptop with several phones.

A phone is unpaired on either side, and the other side follows:

- The hub tells the phone with `DELETE /v1/pairing`, if the phone is
  connected at the time.
- The app can't call the hub, so it keeps the removed laptop's key for 30
  days. While it does, it answers that laptop's signed requests with **410**
  (a `/v1/wait` in progress at once),
  with a proof made with that key. The hub then forgets the phone and shows
  its code again. It believes a 410 only with a valid proof, so nobody else
  on the network can unpair it.

## Security

Pairing keeps strangers out: every request and response is signed with the
pairing key (HMAC), so only a paired laptop can list or fetch recordings, and
the laptop notices if anything was changed on the way. A captured request
can't be replayed.

The data itself isn't encrypted. Anyone who can join the phone's hotspot can
read a recording while it's being sent, though not fetch one. The hotspot's
password is what keeps them off. Encrypting the transfer, keyed from the
pairing key, is planned.

## Requests

The app serves HTTP/1.1 on **port 47800**, on all interfaces.

Every request except `/v1/hello` is signed with the pairing key, which never
goes over the network:

| Header | |
|---|---|
| `X-SlamDunk-Hub` | the hub's id |
| `X-SlamDunk-Time` | Unix time in seconds |
| `X-SlamDunk-Nonce` | 32 random hex digits |
| `X-SlamDunk-Auth` | `hex(HMAC-SHA256(key, method + "\n" + target + "\n" + hub + "\n" + time + "\n" + nonce + "\n" + hex(SHA-256(body))))` |

`target` is the request target exactly as sent (path and query, percent-encoded).
`body` is the request body, empty if there is none.
The phone refuses with **401** and a JSON `{"error": ...}` when the hub is
unknown (or **410**, signed, when the phone removed it, see Pairing), the signature is wrong, the time is more than 300 s off, or the nonce
was seen before (keep nonces for 10 minutes).

Every answer to a signed request carries
`X-SlamDunk-Proof: hex(HMAC-SHA256(key, "phone\n" + nonce + "\n" + status + "\n" + digest))`,
where `status` is the HTTP status code and `digest` is `hex(SHA-256(body))`
of the answer, or `file` for the files themselves. So the hub knows the answer
comes from the paired phone and wasn't changed on the way. A file is covered
by its signed SHA-256 (`/sha256/`), which the hub checks after the download.
The hub drops answers whose proof doesn't match.

## API

Errors are JSON `{"error": "<a sentence for the user>"}`.

| Request | Answer |
|---|---|
| `GET /v1/hello` (not signed) | `{"app": "SLAM Dunk", "protocol": 2, "phone": {"id": "<stable, random>", "name": "Pixel 9a"}}` |
| `POST /v1/connect` `{"hub_name": ..., "board": {"square_mm": 28.3, "measured": true}}` | `{"phone": {...}, "calibrating": true or false, "takes_board": true}`. The phone notes the laptop as connected and updates its name. The hub sends it every 2 s while connected, and every second during a transfer. `calibrating` says whether the user is calibrating the camera, from opening the calibration page until saving or giving up; the hub's page shows the board meanwhile. `board` is there while the page shows the board: the side of its squares, from the screen's size (`measured`) or guessed from a typical laptop's. During a calibration the app enters it as the square size; a guess never replaces what the user entered. `takes_board` says that it does, so nobody is asked to measure: `false` when not calibrating, and with several laptops for all but the first to show a board. Older apps leave `calibrating` and `takes_board` out. |
| `DELETE /v1/pairing` | The phone forgets this laptop. |
| `GET /v1/wait?s=<seconds>` | Answers `{"changed": true}` as soon as something changes on the phone (a recording or calibration starts or stops, a laptop is removed), or `{"changed": false}` after at most `s` seconds (up to 5). The hub waits here between rounds, so it hears of changes at once. |
| `GET /v1/recordings` | `{"recordings": [{"id", "name", "created" (Unix s), "size" (bytes), "received" (by this laptop)}]}`. Only complete recordings, not one being recorded. |
| `GET /v1/recordings/<id>/files` | `{"files": [{"path": "bag/x.mcap", "size": n}]}`, every file of the dataset folder. |
| `GET /v1/recordings/<id>/files/<path>` | The file. Supports `Range: bytes=<from>-` (206 with `Content-Range`; 416 when `from` is the size or more). |
| `GET /v1/recordings/<id>/sha256/<path>` | `{"sha256": "<hex>"}`. The hub waits up to 5 minutes. Files don't change after recording, so the app can cache it. |
| `POST /v1/recordings/<id>/received` | The laptop has it, checked. The phone shows the recording as on that laptop. |

## What the hub does

Every 2 s, for each gateway: `GET /v1/hello`. If the recording app answers
with another `protocol`, the hub shows that the app and the hub need updating
to the same version (protocol 1 named the headers `X-VAMR-*`). Otherwise the
hub signs `POST /v1/connect` with the phone's key, or with the key on show
if that fails (a new phone, or one that scanned again). Then it lists the
recordings and fetches those it hasn't fetched yet, one at a time:

1. Each file into `<file>.part`, continuing with `Range` where a cut-off
   download stopped, also after a restart of the hub.
2. Compares the size and SHA-256 with the phone's, then checks the recording
   as for an upload.
3. `POST .../received`, only if the check passed. A recording that fails it
   is shown on the hub's page with the reason, and stays "not on the laptop"
   on the phone.

A recording is fetched once: deleting it on the laptop doesn't fetch it again.
Recordings made before the phone was paired are only fetched when asked, on the
hub's page, so pairing doesn't copy everything on the phone.

[`hub/test/fake_phone.py`](../hub/test/fake_phone.py) implements the phone's
side for the tests, and is the reference for the app's.
