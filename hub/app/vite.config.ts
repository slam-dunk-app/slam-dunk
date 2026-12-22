import { defineConfig } from "vite";

// `npm run build` makes dist/, which the hub serves. `npm run dev` serves the
// app with hot reload and passes /api on to a hub running on port 8080.
export default defineConfig({
  base: "./",
  server: {
    proxy: { "/api": `http://127.0.0.1:${process.env.SLAM_DUNK_HUB_PORT ?? 8080}` },
  },
  // three.js alone is about 700 kB; the app is served locally.
  build: { chunkSizeWarningLimit: 1500 },
});
