// Colours shared by the 3D view, the camera view and the timeline, so the
// same thing has the same colour everywhere. Status colours are the
// recording app's (design/tokens.json: color.status.*).

export const palette = {
  background: "#0b0b0d",
  grid: "#2a2a2e",
  gridMajor: "#3a3a40",
  trajectory: "#0a84ff",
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
