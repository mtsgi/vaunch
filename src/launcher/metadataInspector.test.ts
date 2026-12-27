import { describe, expect, it } from "vite-plus/test";
import type { AppMetadataResult, LauncherApp, TypedMetadataEntry } from "../plugins/launcher";
import {
  buildIntegratedJsonDocument,
  buildTypeFilterOptions,
  filterMetadataEntries,
  formatEntryJsonForCopy,
  formatInstallSourcePrimary,
  formatIntegratedJson,
  formatPackageAvailabilityNotice,
  formatTimestampForDisplay,
  formatValueNodeForCopy,
  formatValueNodeForDisplay,
  getAvailableMetadataTabs,
  getOmittedMetadataCount,
  isAllMetadataEntriesOmitted,
  normalizeMetadataInspection,
  parseWebApkColorSwatch,
  prepareIntegratedJsonForClipboard,
  reconcileMetadataTab,
  resolveWebApkExtraEntries,
} from "./metadataInspector";

function makeApp(overrides: Partial<LauncherApp> = {}): LauncherApp {
  return {
    packageName: "com.example.app",
    componentName: "com.example.app/.MainActivity",
    label: "Example App",
    icon: null,
    isWebApk: false,
    isSystemApp: false,
    targetSdkVersion: 36,
    ...overrides,
  };
}

function makeRichDetail(overrides: Partial<AppMetadataResult> = {}): AppMetadataResult {
  const longText = "A".repeat(220);
  const entries: TypedMetadataEntry[] = [
    {
      key: "__proto__",
      value: { kind: "long", androidType: "Long", value: "9223372036854775807" },
    },
    {
      key: "app.long_text",
      value: { kind: "string", androidType: "String", value: longText },
    },
    {
      key: "app.truncated_text",
      value: {
        kind: "string",
        androidType: "String",
        value: "B".repeat(100),
        truncated: true,
        truncationReason: "max_string_length",
        originalLength: 20000,
        returnedLength: 100,
      },
    },
    {
      key: "app.res_xml",
      value: {
        kind: "integer",
        androidType: "Integer",
        value: 2131951616,
        resourceRef: {
          id: 2131951616,
          hexId: "0x7f120000",
          name: "com.example.app:xml/shortcuts",
          typeName: "xml",
          packageName: "com.example.app",
          verifiedBy: "manifest_resource_attr",
        },
      },
    },
    {
      key: "app.nan_float",
      value: {
        kind: "float",
        androidType: "Float",
        numberState: "nan",
        value: null,
        raw: "NaN",
      },
    },
    {
      key: "app.real_null",
      value: { kind: "null", androidType: "null", value: null },
    },
    {
      key: "app.nested_bundle",
      value: {
        kind: "bundle",
        androidType: "Bundle",
        totalCount: 2,
        omittedCount: 0,
        entries: [
          { key: "innerFlag", value: { kind: "boolean", androidType: "Boolean", value: true } },
          {
            key: "innerSecret",
            value: { kind: "string", androidType: "String", value: "NeedleInBundle" },
          },
        ],
      },
    },
    {
      key: "app.unknown_obj",
      value: {
        kind: "unsupported",
        androidType: "CustomParcelable",
        value: null,
        reason: "unsupported_type",
      },
    },
    {
      key: "app.unreadable_key",
      value: {
        kind: "unavailable",
        androidType: "unknown",
        value: null,
        reason: "unreadable",
      },
    },
  ];

  return {
    schemaVersion: 2,
    packageName: "com.example.app",
    componentName: "com.example.app/.MainActivity",
    inspectedAtIso: "2026-12-26T06:31:00.000Z",
    basicInfo: {
      label: "Example App",
      packageName: "com.example.app",
      componentName: "com.example.app/.MainActivity",
      isSystemApp: false,
      isUpdatedSystemApp: false,
      isWebApk: false,
      versionName: { status: "ok", value: "1.2.3" },
      versionCode: { status: "ok", value: "9007199254740993", sourceApi: "longVersionCode" },
      targetSdkVersion: { status: "ok", value: 36 },
      minSdkVersion: { status: "ok", value: 24 },
      firstInstallTime: {
        status: "ok",
        epochMs: 1709210096789,
        iso: "2024-02-29T12:34:56.789Z",
      },
      lastUpdateTime: {
        status: "unavailable",
        epochMs: null,
        iso: null,
        unavailableReason: "missing",
      },
      installSource: {
        status: "ok",
        installingPackageName: "com.android.vending",
        installingPackageLabel: "Google Play ストア",
        initiatingPackageName: "com.android.vending",
        originatingPackageName: null,
        updateOwnerPackageName: "com.android.vending",
        packageSource: "store",
        packageSourceCode: 2,
        sourceApi: "getInstallSourceInfo",
      },
    },
    metadataCollection: {
      status: "ok",
      totalCount: entries.length,
      returnedCount: entries.length,
      omittedCount: 0,
      truncated: true,
      truncationReasons: ["max_string_length"],
      limits: {
        maxTopLevelEntries: 500,
        maxStringLength: 16384,
        maxCollectionItems: 100,
        maxByteArrayBytes: 256,
        maxNestedBundleEntries: 100,
        maxNestingDepth: 6,
        maxPayloadBytes: 262144,
      },
      entries,
    },
    webApk: null,
    metadataStatus: "ok",
    ...overrides,
  };
}

describe("metadataInspector core logic", () => {
  it("computes tabs for regular apps (3 tabs) vs WebAPK (4 tabs) and reconciles tab fallback", () => {
    expect(getAvailableMetadataTabs(false)).toEqual(["basic", "metadata", "json"]);
    expect(getAvailableMetadataTabs(true)).toEqual(["basic", "metadata", "webapk", "json"]);
    expect(reconcileMetadataTab("webapk", true)).toBe("webapk");
    expect(reconcileMetadataTab("webapk", false)).toBe("basic");
    expect(reconcileMetadataTab("json", false)).toBe("json");
  });

  it("distinguishes UI display collapse from native data truncation and always copies full acquired text", () => {
    const detail = makeRichDetail();
    const entries = detail.metadataCollection!.entries;
    const longEntry = entries.find((e) => e.key === "app.long_text")!;
    const truncEntry = entries.find((e) => e.key === "app.truncated_text")!;

    const longDisplay = formatValueNodeForDisplay(longEntry.value);
    expect(longDisplay.isCollapsible).toBe(true);
    expect(longDisplay.isTruncatedData).toBe(false);
    expect(longDisplay.truncationLabel).toBeNull();
    expect(longDisplay.previewText.length).toBeLessThan(longDisplay.fullText.length);
    // Copy returns full 220-char text regardless of UI collapse
    expect(formatValueNodeForCopy(longEntry.value)).toBe("A".repeat(220));

    const truncDisplay = formatValueNodeForDisplay(truncEntry.value);
    expect(truncDisplay.isTruncatedData).toBe(true);
    expect(truncDisplay.truncationLabel).toContain("20,000");
    expect(truncDisplay.truncationLabel).toContain("100");
  });

  it("supports case-insensitive search across keys, values, nested bundles, and resource refs combined with type filters", () => {
    const detail = makeRichDetail();
    const entries = detail.metadataCollection!.entries;

    // Search inside nested Bundle value
    const bundleMatch = filterMetadataEntries(entries, "needleINbundle", "all");
    expect(bundleMatch.map((e) => e.key)).toEqual(["app.nested_bundle"]);

    // Search by resourceRef name
    const resMatch = filterMetadataEntries(entries, "xml/shortcuts", "resource_ref");
    expect(resMatch.map((e) => e.key)).toEqual(["app.res_xml"]);

    // Integer filter ALSO matches resource_ref (original type Integer preserved)
    const intMatch = filterMetadataEntries(entries, "", "integer");
    expect(intMatch.map((e) => e.key)).toEqual(["app.res_xml"]);

    // Search for non-finite float raw text
    const nanMatch = filterMetadataEntries(entries, "nan", "float");
    expect(nanMatch.map((e) => e.key)).toEqual(["app.nan_float"]);

    // Filter options keep selected filter visible even when count is 0 after reload
    const options = buildTypeFilterOptions(entries, "double");
    const doubleOpt = options.find((o) => o.id === "double");
    expect(doubleOpt).toEqual({ id: "double", label: "Double", count: 0 });
  });

  it("builds safe integrated typed JSON with __proto__ safety, lossless Long, null webApk, and clipboard compact fallback", () => {
    const app = makeApp();
    const detail = makeRichDetail();
    const inspection = normalizeMetadataInspection(app, detail);

    const doc = buildIntegratedJsonDocument(inspection);
    expect(doc.webApk).toBeNull();
    expect((doc.basicInfo as { versionCode: { value: string } }).versionCode.value).toBe(
      "9007199254740993",
    );

    const jsonText = formatIntegratedJson(inspection);
    const parsed = JSON.parse(jsonText);
    expect(parsed.webApk).toBeNull();
    expect(parsed.metadata.entries[0].key).toBe("__proto__");
    expect(parsed.metadata.entries[0].value).toBe("9223372036854775807");

    // Entry JSON copy contains key, kind, androidType, value
    const protoEntryJson = JSON.parse(
      formatEntryJsonForCopy(inspection.metadataCollection.entries[0]),
    );
    expect(protoEntryJson).toEqual({
      key: "__proto__",
      kind: "long",
      androidType: "Long",
      value: "9223372036854775807",
    });

    // Compact fallback triggers when pretty JSON exceeds maxBytes but compact JSON fits
    const prettyBytes = new TextEncoder().encode(formatIntegratedJson(inspection)).length;
    const compactBytes = new TextEncoder().encode(
      formatIntegratedJson(inspection, { compact: true }),
    ).length;
    const prepared = prepareIntegratedJsonForClipboard(inspection, compactBytes + 5);
    expect(prettyBytes).toBeGreaterThan(compactBytes + 5);
    expect(prepared.compactFallback).toBe(true);
    expect(prepared.fitsLimit).toBe(true);

    // Too large even when compact
    const tooSmall = prepareIntegratedJsonForClipboard(inspection, 100);
    expect(tooSmall.compactFallback).toBe(true);
    expect(tooSmall.fitsLimit).toBe(false);
  });

  it("validates WebAPK colors conservatively while preserving raw values and rejecting invalid sentinels", () => {
    expect(parseWebApkColorSwatch("#42B883")).toEqual({
      raw: "#42B883",
      cssColor: "rgb(66, 184, 131)",
      normalizedHex: "#42B883",
      alpha: 1,
    });
    expect(parseWebApkColorSwatch("#0f8")?.normalizedHex).toBe("#00FF88");
    expect(parseWebApkColorSwatch("#8042B883")?.normalizedHex).toBe("#8042B883");

    // Chromium unsigned 32-bit ARGB with trailing L: 0xFF42B883 = 4282562691L
    const chromiumGreen = parseWebApkColorSwatch("4282562691L");
    expect(chromiumGreen?.normalizedHex).toBe("#42B883");
    expect(chromiumGreen?.raw).toBe("4282562691L");

    // Chromium invalid/missing sentinel 2147483648L (0x80000000L) MUST NOT render a swatch
    expect(parseWebApkColorSwatch("2147483648L")).toBeNull();
    expect(parseWebApkColorSwatch("4294967296L")).toBeNull();
    expect(parseWebApkColorSwatch("not-a-color")).toBeNull();
    expect(parseWebApkColorSwatch("")).toBeNull();
  });

  it("resolves WebAPK extraKeys from metadataCollection without wire duplication", () => {
    const webApp = makeApp({
      packageName: "org.chromium.webapk.abc",
      componentName: "org.chromium.webapk.abc/.Main",
      isWebApk: true,
    });
    const detail = makeRichDetail({
      packageName: webApp.packageName,
      webApk: {
        startUrl: "https://example.com/",
        scope: "https://example.com/",
        themeColor: "4282562691L",
        extraKeys: ["org.chromium.webapk.shell_apk.vendorExtra"],
      },
      metadataCollection: {
        status: "ok",
        totalCount: 1,
        returnedCount: 1,
        omittedCount: 0,
        truncated: false,
        truncationReasons: [],
        limits: makeRichDetail().metadataCollection!.limits,
        entries: [
          {
            key: "org.chromium.webapk.shell_apk.vendorExtra",
            value: { kind: "string", androidType: "String", value: "v2" },
          },
        ],
      },
    });
    const normalized = normalizeMetadataInspection(webApp, detail);
    const extra = resolveWebApkExtraEntries(normalized);
    expect(extra).toHaveLength(1);
    expect(extra[0].key).toBe("org.chromium.webapk.shell_apk.vendorExtra");
  });

  it("formats timestamps, install source, and distinct package availability notices truthfully", () => {
    const detail = makeRichDetail();
    expect(formatTimestampForDisplay(detail.basicInfo!.firstInstallTime)).toMatch(/2024/);
    expect(formatTimestampForDisplay(detail.basicInfo!.lastUpdateTime)).toContain("取得不可");
    expect(formatInstallSourcePrimary(detail.basicInfo!.installSource)).toBe(
      "Google Play ストア (com.android.vending)",
    );

    expect(formatPackageAvailabilityNotice("uninstalled", "Demo").title).toContain(
      "アンインストール",
    );
    expect(formatPackageAvailabilityNotice("disabled", "Demo").title).toContain("無効化");
    expect(
      formatPackageAvailabilityNotice("activity_changed", "Demo", "com.demo/.NewMain").description,
    ).toContain("com.demo/.NewMain");
    expect(formatPackageAvailabilityNotice("visibility_restricted", "Demo").title).toContain(
      "アクセス制限",
    );
    expect(formatPackageAvailabilityNotice("removed_or_restricted", "Demo").description).toContain(
      "可視性の制約",
    );
  });

  it("distinguishes all-entries-omitted due to truncation caps from genuinely 0-entry metadata", () => {
    const limits = {
      maxTopLevelEntries: 500,
      maxStringLength: 16384,
      maxCollectionItems: 100,
      maxByteArrayBytes: 256,
      maxNestedBundleEntries: 100,
      maxNestingDepth: 6,
      maxPayloadBytes: 262144,
    };

    const allOmitted = {
      status: "ok" as const,
      totalCount: 15,
      returnedCount: 0,
      omittedCount: 15,
      truncated: true,
      truncationReasons: ["max_payload_budget" as const],
      limits,
      entries: [],
    };
    expect(isAllMetadataEntriesOmitted(allOmitted)).toBe(true);
    expect(getOmittedMetadataCount(allOmitted)).toBe(15);

    const genuinelyEmpty = {
      status: "empty" as const,
      totalCount: 0,
      returnedCount: 0,
      omittedCount: 0,
      truncated: false,
      truncationReasons: [],
      limits,
      entries: [],
    };
    expect(isAllMetadataEntriesOmitted(genuinelyEmpty)).toBe(false);
    expect(getOmittedMetadataCount(genuinelyEmpty)).toBe(0);

    const unavailable = {
      status: "unavailable" as const,
      unavailableReason: "unreadable" as const,
      totalCount: 0,
      returnedCount: 0,
      omittedCount: 0,
      truncated: false,
      truncationReasons: [],
      limits,
      entries: [],
    };
    expect(isAllMetadataEntriesOmitted(unavailable)).toBe(false);
  });
});
