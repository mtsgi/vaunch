import { describe, expect, it } from "vite-plus/test";
import { classifyMetadataError, type LauncherApp } from "../plugins/launcher";
import {
  classifyAppGroup,
  createSingleFlightRunner,
  filterApps,
  formatMetadataEntries,
  getAppFallbackMonogram,
  groupApps,
  isLikelyWebApkPackage,
  normalizeSearchText,
  rankAppSearchMatch,
  shouldLaunchOnEnter,
  sortApps,
} from "./logic";

function makeApp(overrides: Partial<LauncherApp>): LauncherApp {
  return {
    packageName: "com.example.app",
    componentName: "com.example.app/.MainActivity",
    label: "Example",
    icon: null,
    isWebApk: false,
    ...overrides,
  };
}

describe("isLikelyWebApkPackage", () => {
  it("identifies Chromium WebAPK package names case-insensitively", () => {
    expect(isLikelyWebApkPackage("org.chromium.webapk.a1b2c3d4")).toBe(true);
    expect(isLikelyWebApkPackage("ORG.CHROMIUM.WEBAPK.XYZ")).toBe(true);
    expect(isLikelyWebApkPackage("  org.chromium.webapk.offtone  ")).toBe(true);
  });

  it("returns false for standard Android packages", () => {
    expect(isLikelyWebApkPackage("com.android.settings")).toBe(false);
    expect(isLikelyWebApkPackage("com.mtsgi.vaunch")).toBe(false);
    expect(isLikelyWebApkPackage("org.chromium.chrome")).toBe(false);
  });
});

describe("sortApps", () => {
  it("sorts apps by Japanese-aware label order and tie-breaks by componentName", () => {
    const input = [
      makeApp({ label: "設定", componentName: "com.android.settings/.Settings" }),
      makeApp({ label: "Chrome", componentName: "com.android.chrome/.Main" }),
      makeApp({ label: "カメラ", componentName: "com.google.camera/.Main" }),
      makeApp({ label: "chrome", componentName: "com.beta.chrome/.Main" }),
      makeApp({ label: "あいう", componentName: "com.example.aiu/.Main" }),
    ];

    const sorted = sortApps(input);
    expect(sorted.map((a) => `${a.label}:${a.componentName}`)).toEqual([
      "Chrome:com.android.chrome/.Main",
      "chrome:com.beta.chrome/.Main",
      "あいう:com.example.aiu/.Main",
      "カメラ:com.google.camera/.Main",
      "設定:com.android.settings/.Settings",
    ]);
  });

  it("does not mutate the input array", () => {
    const input = [
      makeApp({ label: "Zeta", componentName: "z/.Main" }),
      makeApp({ label: "Alpha", componentName: "a/.Main" }),
    ];
    const sorted = sortApps(input);
    expect(input[0].label).toBe("Zeta");
    expect(sorted[0].label).toBe("Alpha");
  });
});

describe("filterApps, rankAppSearchMatch & normalizeSearchText", () => {
  const apps = [
    makeApp({
      label: "設定",
      packageName: "com.android.settings",
      componentName: "com.android.settings/.Settings",
    }),
    makeApp({
      label: "Ｏｆｆｔｏｎｅ",
      packageName: "org.chromium.webapk.offtone123",
      componentName: "org.chromium.webapk.offtone123/.Main",
      isWebApk: true,
    }),
    makeApp({
      label: "Google マップ",
      packageName: "com.google.android.apps.maps",
      componentName: "com.google.android.apps.maps/.MapsActivity",
    }),
  ];

  it("normalizes NFKC width and case", () => {
    expect(normalizeSearchText("  ＡＢＣ１２３  ")).toBe("abc123");
  });

  it("returns all apps when query is empty or whitespace", () => {
    expect(filterApps(apps, "")).toHaveLength(3);
    expect(filterApps(apps, "   ")).toHaveLength(3);
  });

  it("matches labels with NFKC normalization and case-insensitivity", () => {
    expect(filterApps(apps, "offtone").map((a) => a.packageName)).toEqual([
      "org.chromium.webapk.offtone123",
    ]);
    expect(filterApps(apps, "マップ").map((a) => a.packageName)).toEqual([
      "com.google.android.apps.maps",
    ]);
  });

  it("matches packageName substrings", () => {
    expect(filterApps(apps, "webapk").map((a) => a.packageName)).toEqual([
      "org.chromium.webapk.offtone123",
    ]);
    expect(filterApps(apps, "settings").map((a) => a.packageName)).toEqual([
      "com.android.settings",
    ]);
  });

  it("ranks exact > prefix > substring > package match and tie-breaks by label order", () => {
    const candidates = [
      makeApp({
        label: "Browser Helper",
        packageName: "com.example.mail.helper",
        componentName: "com.example.mail.helper/.Main",
      }),
      makeApp({
        label: "Gmail",
        packageName: "com.google.android.gm",
        componentName: "com.google.android.gm/.Main",
      }),
      makeApp({
        label: "MailBox",
        packageName: "com.example.mailbox",
        componentName: "com.example.mailbox/.Main",
      }),
      makeApp({
        label: "Mail",
        packageName: "com.example.mail",
        componentName: "com.example.mail/.Main",
      }),
      makeApp({
        label: "Mail Viewer",
        packageName: "com.example.mailviewer",
        componentName: "com.example.mailviewer/.Main",
      }),
      makeApp({
        label: "Proton Mail",
        packageName: "ch.protonmail.android",
        componentName: "ch.protonmail.android/.Main",
      }),
    ];

    expect(rankAppSearchMatch(candidates[3], "mail")).toBe(0);
    expect(rankAppSearchMatch(candidates[2], "mail")).toBe(1);
    expect(rankAppSearchMatch(candidates[1], "mail")).toBe(2);
    expect(rankAppSearchMatch(candidates[0], "mail")).toBe(3);

    expect(filterApps(candidates, "mail").map((a) => a.label)).toEqual([
      "Mail", // exact (0)
      "Mail Viewer", // prefix (1), label sort
      "MailBox", // prefix (1), label sort
      "Gmail", // substring (2), label sort
      "Proton Mail", // substring (2), label sort
      "Browser Helper", // package (3)
    ]);
  });
});

describe("groupApps & classifyAppGroup", () => {
  it("classifies Latin A-Z (including NFKC full-width), Japanese, and Other deterministically", () => {
    expect(classifyAppGroup("Chrome")).toEqual({ key: "C", label: "C" });
    expect(classifyAppGroup("ｏｆｆｔｏｎｅ")).toEqual({ key: "O", label: "O" });
    expect(classifyAppGroup("あいう")).toEqual({ key: "ja", label: "日本語" });
    expect(classifyAppGroup("カメラ")).toEqual({ key: "ja", label: "日本語" });
    expect(classifyAppGroup("設定")).toEqual({ key: "ja", label: "日本語" });
    expect(classifyAppGroup("1Password")).toEqual({ key: "other", label: "その他" });
    expect(classifyAppGroup("!Tool")).toEqual({ key: "other", label: "その他" });
    expect(classifyAppGroup("   ")).toEqual({ key: "other", label: "その他" });
  });

  it("groups apps into A-Z, Japanese, Other omitting empty buckets with stable intra-group order", () => {
    const input = [
      makeApp({ label: "設定", componentName: "com.android.settings/.Settings" }),
      makeApp({ label: "1Password", componentName: "com.onepassword/.Main" }),
      makeApp({ label: "YouTube", componentName: "com.google.youtube/.Main" }),
      makeApp({ label: "カメラ", componentName: "com.google.camera/.Main" }),
      makeApp({ label: "Chrome", componentName: "com.android.chrome/.Main" }),
      makeApp({ label: "Calendar", componentName: "com.google.calendar/.Main" }),
      makeApp({ label: "あいう", componentName: "com.example.aiu/.Main" }),
      makeApp({ label: "＃ツール", componentName: "com.example.hash/.Main" }),
    ];

    const groups = groupApps(input);
    expect(
      groups.map((g) => ({ key: g.key, label: g.label, apps: g.apps.map((a) => a.label) })),
    ).toEqual([
      { key: "C", label: "C", apps: ["Calendar", "Chrome"] },
      { key: "Y", label: "Y", apps: ["YouTube"] },
      { key: "ja", label: "日本語", apps: ["あいう", "カメラ", "設定"] },
      { key: "other", label: "その他", apps: ["＃ツール", "1Password"] },
    ]);
  });
});

describe("shouldLaunchOnEnter", () => {
  it("allows launch only for non-empty query with results outside IME composition", () => {
    expect(
      shouldLaunchOnEnter({
        key: "Enter",
        query: "chrome",
        resultCount: 2,
        isComposing: false,
        eventIsComposing: false,
        keyCode: 13,
      }),
    ).toBe(true);
  });

  it("blocks launch on non-Enter keys, empty query, or zero results", () => {
    expect(
      shouldLaunchOnEnter({ key: "a", query: "chrome", resultCount: 1, isComposing: false }),
    ).toBe(false);
    expect(
      shouldLaunchOnEnter({ key: "Enter", query: "   ", resultCount: 5, isComposing: false }),
    ).toBe(false);
    expect(
      shouldLaunchOnEnter({ key: "Enter", query: "xyz", resultCount: 0, isComposing: false }),
    ).toBe(false);
  });

  it("blocks launch during Japanese IME composition and immediately after compositionend", () => {
    expect(
      shouldLaunchOnEnter({
        key: "Enter",
        query: "せってい",
        resultCount: 1,
        isComposing: true,
      }),
    ).toBe(false);

    expect(
      shouldLaunchOnEnter({
        key: "Enter",
        query: "設定",
        resultCount: 1,
        isComposing: false,
        eventIsComposing: true,
      }),
    ).toBe(false);

    expect(
      shouldLaunchOnEnter({
        key: "Enter",
        query: "設定",
        resultCount: 1,
        isComposing: false,
        keyCode: 229,
      }),
    ).toBe(false);

    // Within 120ms guard window right after compositionend -> still blocked
    expect(
      shouldLaunchOnEnter({
        key: "Enter",
        query: "設定",
        resultCount: 1,
        isComposing: false,
        nowMs: 1050,
        lastCompositionEndAtMs: 1000,
      }),
    ).toBe(false);

    // Explicit second Enter after guard window -> allowed
    expect(
      shouldLaunchOnEnter({
        key: "Enter",
        query: "設定",
        resultCount: 1,
        isComposing: false,
        nowMs: 1200,
        lastCompositionEndAtMs: 1000,
      }),
    ).toBe(true);
  });
});

describe("getAppFallbackMonogram", () => {
  it("extracts uppercase Latin, Japanese character, or package fallback", () => {
    expect(getAppFallbackMonogram({ label: "chrome", packageName: "com.android.chrome" })).toBe(
      "C",
    );
    expect(getAppFallbackMonogram({ label: "設定", packageName: "com.android.settings" })).toBe(
      "設",
    );
    expect(getAppFallbackMonogram({ label: "  ", packageName: "org.example.app" })).toBe("O");
    expect(getAppFallbackMonogram({ label: "", packageName: "" })).toBe("?");
  });
});

describe("formatMetadataEntries", () => {
  it("returns sorted metadata entries or empty list", () => {
    expect(formatMetadataEntries(undefined)).toEqual([]);
    expect(
      formatMetadataEntries({
        metadata: {
          "z.key": { type: "String", value: "z" },
          "a.key": { type: "Integer", value: "123" },
        },
      }),
    ).toEqual([
      { key: "a.key", type: "Integer", value: "123" },
      { key: "z.key", type: "String", value: "z" },
    ]);
  });

  it("supports LauncherApp with top-level metadata and webApk fallback", () => {
    const regularApp = makeApp({
      metadata: {
        "com.example.flag": { type: "Boolean", value: "true" },
      },
    });
    expect(formatMetadataEntries(regularApp)).toEqual([
      { key: "com.example.flag", type: "Boolean", value: "true" },
    ]);

    const legacyWebApk = makeApp({
      isWebApk: true,
      webApk: {
        metadata: {
          "org.chromium.webapk.shell_apk.startUrl": {
            type: "String",
            value: "https://example.com/",
          },
        },
      },
    });
    expect(formatMetadataEntries(legacyWebApk)).toEqual([
      {
        key: "org.chromium.webapk.shell_apk.startUrl",
        type: "String",
        value: "https://example.com/",
      },
    ]);
  });
});

describe("createSingleFlightRunner", () => {
  it("prevents overlapping executions and resets after completion", async () => {
    let calls = 0;
    let resolveTask: (() => void) | undefined;

    const run = createSingleFlightRunner(async () => {
      calls += 1;
      await new Promise<void>((resolve) => {
        resolveTask = resolve;
      });
      return calls;
    });

    const first = run();
    const second = run();

    expect(await second).toBeNull();
    resolveTask?.();
    expect(await first).toBe(1);

    const third = run();
    resolveTask?.();
    expect(await third).toBe(2);
  });

  it("forwards arguments to the underlying task", async () => {
    const received: boolean[] = [];
    const run = createSingleFlightRunner(async (force: boolean) => {
      received.push(force);
      return force;
    });

    expect(await run(false)).toBe(false);
    expect(await run(true)).toBe(true);
    expect(received).toEqual([false, true]);
  });
});

describe("classifyMetadataError", () => {
  it("distinguishes unavailable package/security errors from general failures", () => {
    expect(classifyMetadataError({ code: "PACKAGE_NOT_FOUND", message: "missing" }).kind).toBe(
      "unavailable",
    );
    expect(classifyMetadataError({ code: "SECURITY_ERROR", message: "denied" }).kind).toBe(
      "unavailable",
    );
    const failed = classifyMetadataError({ code: "METADATA_FAILED", message: "IPC error" });
    expect(failed.kind).toBe("failed");
    expect(failed.message).toBe("IPC error");
    const tooLarge = classifyMetadataError({ code: "PAYLOAD_TOO_LARGE", message: "too big" });
    expect(tooLarge.kind).toBe("failed");
    expect(tooLarge.code).toBe("PAYLOAD_TOO_LARGE");
    expect(tooLarge.message).toContain("256 KB");
  });
});
