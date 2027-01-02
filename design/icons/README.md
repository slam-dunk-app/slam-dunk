# Icons

Outline icons on a 24-unit grid, drawn in the current colour with round caps
and joins. The `stroke-width` in each file is the default for drops
(`size.icon.dropStroke`); other places set their own line width from the tokens
(`size.icon.*`).

| File                                              | Used for                           |
| ------------------------------------------------- | ---------------------------------- |
| `status.svg`                                      | Status drop                        |
| `recordings.svg`                                  | Recordings drop                    |
| `settings.svg`                                    | Settings drop                      |
| `close.svg`                                       | Close, dismiss, missing capability |
| `alert.svg`                                       | Badge on warning and error cards   |
| `check.svg`                                       | Healthy sensor, capability there   |
| `help.svg`                                        | Capability not known               |
| `globe.svg`                                       | Unsupported browser (web)          |
| `camera.svg`, `imu.svg`, `gps.svg`, `storage.svg` | Status rows                        |
| `magnetometer.svg`, `barometer.svg`               | Status rows                        |
| `camera-off.svg`                                  | Camera message                     |
| `folder.svg`, `share.svg`, `delete.svg`           | Recordings page                    |
| `back.svg`                                        | Back button of a submenu           |
| `chevron.svg`                                     | Opens a submenu; turned, details   |
| `download.svg`                                    | Recordings page (web)              |
| `laptop.svg`                                      | Pairing card, laptops in settings  |

`settings`, `camera`, `camera-off`, `status`, `gps`, `storage`, `close`,
`globe`, `magnetometer` and `barometer` are based on [Lucide](https://lucide.dev)
icons (`settings`, `camera`, `camera-off`, `activity`, `map-pin`, `hard-drive`,
`x`, `globe`, `magnet`, `gauge`), used under the ISC
licence in [`LICENSE-lucide`](LICENSE-lucide). The others are our own.

Android turns these files into path data at build time
([`DesignPlugin.kt`](../../android/build-logic/src/main/kotlin/DesignPlugin.kt));
iOS asset catalogs and the web are to use them as they are.
