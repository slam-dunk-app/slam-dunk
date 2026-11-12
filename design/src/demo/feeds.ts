/** The photos that stand in for the camera feed. See scenes/README.md. */

import bright from "../../scenes/bright.jpg";
import dark from "../../scenes/dark.jpg";

export const FEEDS = { bright, dark } as const;
export type FeedId = keyof typeof FEEDS;
