import path from "node:path";
import { defineConfig } from "vite";
import tailwindcss from "@tailwindcss/vite";
import vue from "@vitejs/plugin-vue";

export default defineConfig({
  plugins: [vue(), tailwindcss()],
  resolve: {
    alias: {
      "@": path.resolve(import.meta.dirname, "./src"),
    },
  },
  // Dev-only reverse proxy: the browser only talks to the Vite origin, so no CORS is needed.
  server: {
    proxy: {
      "/api": "http://localhost:8080",
      "/kratos": {
        target: "http://localhost:4433",
        rewrite: (p) => p.replace(/^\/kratos/, ""),
      },
    },
  },
});
