/** Entry point: the interactive demo, or capture mode for stills and videos (?capture). */

export {};

if (new URLSearchParams(location.search).has("capture")) {
  await import("./capture.ts");
} else {
  await import("./demo.ts");
}
