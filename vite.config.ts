import { defineConfig } from "@vizejs/vite-plugin/vite-plus";
import pkg from "./package.json" with { type: "json" };

export default defineConfig({
  base: "./",
  define: {
    __APP_VERSION__: JSON.stringify(pkg.version),
  },
  build: {
    outDir: "dist",
  },
  lint: {
    ignorePatterns: ["dist/**", "android/**"],
  },
  fmt: {
    ignorePatterns: ["dist/**", "android/**"],
  },
  test: {
    include: ["src/**/*.test.ts"],
  },
}).withVue({
  compiler: {
    vapor: true,
  },
});
