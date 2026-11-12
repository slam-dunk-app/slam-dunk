import { defineConfig } from "vitest/config";

export default defineConfig({
  // Relative asset paths, so the built mock works from any directory or URL.
  base: "./",
  build: {
    outDir: "out/mock",
    emptyOutDir: true,
    target: "es2023",
    assetsInlineLimit: 0,
  },
  test: {
    include: ["src/**/*.test.ts", "tools/**/*.test.ts"],
    environment: "node",
    env: { TZ: "Europe/Zurich" },
  },
});
