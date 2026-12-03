import type { CapacitorConfig } from "@capacitor/cli";

const config: CapacitorConfig = {
  appId: "com.mtsgi.vaunch",
  appName: "Vaunch",
  webDir: "dist",
  android: {
    allowMixedContent: false,
    backgroundColor: "#0f1115",
  },
  plugins: {
    SystemBars: {
      style: "DARK",
      initialViewportFitValueHint: "cover",
    },
  },
};

export default config;
