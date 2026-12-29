// The hub's web app: the library of recordings (library.ts), or one recording
// in the viewer (viewer.ts), by the page's address:
//
//   ./                              the library
//   ./?recording=<id>               the viewer; also &focus=<backend>,
//                                   &hidden=<backend>,…, &layout=, &autoplay=0
//   ./?run=<id>                     a run, from before a recording had several:
//                                   its recording, with its backend in focus

import { api } from "./api";
import { startLibrary } from "./library";
import { icon } from "./ui";
import { openRecording } from "./viewer";
import mark from "../../../design/app-icon/mark-dark.svg";
import favicon from "../../../design/app-icon/favicon.svg";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

// The app's mark (design/app-icon) as the tab's icon and in the top bar.
document.querySelector<HTMLLinkElement>('link[rel="icon"]')!.href = favicon;
for (const id of ["brand-mark", "empty-mark"]) $<HTMLImageElement>(id).src = mark;
$("board-icon").replaceWith(icon("board"));
$("import-icon").replaceWith(icon("import"));
$("drop-icon").replaceWith(icon("import", "icon drop-icon"));

function open(recordingId: string): void {
  location.search = `?recording=${encodeURIComponent(recordingId)}`;
}

const params = new URLSearchParams(location.search);
const recording = params.get("recording");
const run = params.get("run");
if (recording) {
  openRecording(recording, params);
} else if (run) {
  api
    .run(run)
    .then((r) => location.replace(`?recording=${encodeURIComponent(r.recording_id)}&focus=${encodeURIComponent(r.backend)}`))
    .catch(() => location.replace(location.pathname));
} else {
  startLibrary(open);
}
