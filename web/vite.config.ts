import { defineConfig } from "vite";

/** In development the page runs on Vite's server; calls go on to a brdzai server (BRDZAI_DEV_SERVER, default localhost:8080). */
const server = process.env.BRDZAI_DEV_SERVER ?? "http://localhost:8080";

export default defineConfig({
  server: {
    proxy: Object.fromEntries(["/auth", "/chat", "/actions", "/media", "/health"].map((p) => [p, server])),
  },
});
