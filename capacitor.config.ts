import type { CapacitorConfig } from "@capacitor/cli";

const config: CapacitorConfig = {
  appId: "com.mtsgi.vaunch",
  appName: "Vaunch",
  webDir: "dist",
  loggingBehavior: "none",
  android: {
    allowMixedContent: false,
    loggingBehavior: "none",
  },
  plugins: {
    SystemBars: {
      style: "DEFAULT",
      insetsHandling: "disable",
    },
  },
};

export default config;
