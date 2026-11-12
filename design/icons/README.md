# Icons

Outline icons on a 24-unit grid, drawn in the current colour with round caps
and joins. The `stroke-width` in each file is the default for drops
(`size.icon.dropStroke`); other places set their own line width from the tokens
(`size.icon.*`).

| File                                              | Used for                         |
| ------------------------------------------------- | -------------------------------- |
| `status.svg`                                      | Status drop                      |
| `recordings.svg`                                  | Recordings drop                  |
| `settings.svg`                                    | Settings drop                    |
| `close.svg`                                       | Close button, dismiss on cards   |
| `alert.svg`                                       | Badge on warning and error cards |
| `check.svg`                                       | Healthy sensor                   |
| `camera.svg`, `imu.svg`, `gps.svg`, `storage.svg` | Status rows                      |
| `camera-off.svg`                                  | Camera message                   |
| `folder.svg`, `share.svg`, `delete.svg`           | Recordings page                  |

`settings`, `camera`, `camera-off`, `status`, `gps`, `storage` and `close` are
based on [Lucide](https://lucide.dev) icons (`settings`, `camera`,
`camera-off`, `activity`, `map-pin`, `hard-drive`, `x`), used under the ISC
licence in [`LICENSE-lucide`](LICENSE-lucide). The others are our own.

Android converts these files to vector drawables at build time; iOS asset
catalogs and the web use them as they are.
