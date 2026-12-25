// Colours shared by the 3D view, the camera view and the timeline, so the
// same thing has the same colour everywhere. Status colours are the
// recording app's (design/tokens.json: color.status.*).

export const palette = {
  background: "#0b0b0d",
  grid: "#2a2a2e",
  gridMajor: "#3a3a40",
  trajectoryAhead: "#ffffff",
  camera: "#ffffff",
  tracked: "#64d2ff", // features tracked in the current frame, and their landmarks
  map: "#8e8e93", // landmarks seen earlier
  highlight: "#ff9f0a",
  healthy: "#30d158",
  warning: "#ffb21e",
  error: "#ff453a",
  idle: "#8e8e93",
};

export const statusColor = {
  initializing: palette.idle,
  tracking: palette.healthy,
  weak: palette.warning,
  lost: palette.error,
} as const;

/**
 * Each backend's colour for its trajectory, pill and timeline row, in the order the hub lists the
 * backends (the first is the default, so OpenVINS keeps the blue the viewer always had). Clear of
 * the colours above: cyan is for features, orange for the highlight, green, amber and red for the
 * status.
 */
const BACKEND_COLORS = ["#0a84ff", "#ff375f", "#bf5af2", "#ffd60a", "#ac8e68", "#5e5ce6"];

/** A backend's colour: by its place in the hub's list, then any other in the order given. */
export function backendColor(id: string, listed: readonly string[], others: readonly string[] = []): string {
  let i = listed.indexOf(id);
  if (i < 0) i = listed.length + Math.max(0, others.indexOf(id));
  return BACKEND_COLORS[i % BACKEND_COLORS.length];
}
