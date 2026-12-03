import { describe, expect, it } from "vite-plus/test";
import { getSafeErrorLogCode } from "../plugins/launcher";
import { formatPerfConsoleLine, JS_BOOT_ID, nextVueMountId, sanitizePerfFieldValue } from "./perf";

describe("VaunchPerf JS diagnostics helpers", () => {
  it("generates a stable per-boot ID and monotonically increasing mount IDs", () => {
    expect(JS_BOOT_ID).toMatch(/^j-[0-9a-f]{6}$/);
    const first = nextVueMountId();
    const second = nextVueMountId();
    expect(second).toBe(first + 1);
  });

  it("formats structured console lines, omits nullish fields, and redacts URLs", () => {
    const line = formatPerfConsoleLine("vue.mounted", "j-123abc", 2, {
      cacheState: "hit",
      cachedCount: 113,
      leakedUrl: "https://private.example.com/app",
      ignoredNull: null,
      ignoredUndef: undefined,
    });

    expect(line).toBe(
      "[VaunchPerf] js.vue.mounted jsBoot=j-123abc vueMount=2 cacheState=hit cachedCount=113 leakedUrl=[redacted]",
    );
    expect(line).not.toContain("private.example.com");
    expect(sanitizePerfFieldValue("content://com.example/secret")).toBe("[redacted]");
    expect(sanitizePerfFieldValue("data:text/plain,abc")).toBe("[redacted]");
  });

  it("extracts only non-sensitive error codes or class names for diagnostic warnings", () => {
    expect(
      getSafeErrorLogCode({
        code: "METADATA_FAILED",
        message: "Package org.chromium.webapk.secret not found at https://secret.example.com",
      }),
    ).toBe("METADATA_FAILED");

    const err = new TypeError("Failed for org.chromium.webapk.secret");
    expect(getSafeErrorLogCode(err)).toBe("TypeError");
    expect(getSafeErrorLogCode("raw sensitive string")).toBe("UNKNOWN");
  });
});
