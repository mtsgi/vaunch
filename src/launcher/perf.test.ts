import { describe, expect, it } from "vite-plus/test";
import { formatPerfConsoleLine, JS_BOOT_ID, nextVueMountId } from "./perf";

describe("VaunchPerf JS diagnostics helpers", () => {
  it("generates a stable per-boot ID and monotonically increasing mount IDs", () => {
    expect(JS_BOOT_ID).toMatch(/^j-[0-9a-f]{6}$/);
    const first = nextVueMountId();
    const second = nextVueMountId();
    expect(second).toBe(first + 1);
  });

  it("formats structured console lines and omits nullish fields", () => {
    const line = formatPerfConsoleLine("vue.mounted", "j-123abc", 2, {
      cacheState: "hit",
      cachedCount: 113,
      ignoredNull: null,
      ignoredUndef: undefined,
    });

    expect(line).toBe(
      "[VaunchPerf] js.vue.mounted jsBoot=j-123abc vueMount=2 cacheState=hit cachedCount=113",
    );
  });
});
