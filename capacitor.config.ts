import type { CapacitorConfig } from "@capacitor/cli";

const config: CapacitorConfig = {
  appId: "com.mtsgi.vaunch",
  appName: "Vaunch",
  webDir: "dist",
  android: {
    allowMixedContent: false,
  },
  plugins: {
    SystemBars: {
      style: "DEFAULT",
      insetsHandling: "disable",
    },
  },
};

export default config;
