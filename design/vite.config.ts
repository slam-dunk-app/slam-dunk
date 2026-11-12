import { defineConfig } from "vitest/config";
import { viteSingleFile } from "vite-plugin-singlefile";

export default defineConfig({
  // One self-contained index.html, with scripts, styles and photos inlined: it opens straight
  // from the file system, where browsers block module scripts and taint images for WebGL.
  plugins: [viteSingleFile()],
  base: "./",
  build: {
    outDir: "out/mock",
    emptyOutDir: true,
    target: "es2023",
  },
  test: {
    include: ["src/**/*.test.ts", "tools/**/*.test.ts"],
    environment: "node",
    env: { TZ: "Europe/Zurich" },
  },
});
