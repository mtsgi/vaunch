import { describe, expect, it } from "vite-plus/test";
import type { LauncherApp } from "../plugins/launcher";
import {
  createAppLaunchCoordinator,
  formatHomeTargetAriaLabel,
  formatHomeTargetLaunchError,
  formatHomeTargetSummary,
  reconcileTargetPickerDraft,
  resolveHomeLaunchTarget,
} from "./homeTargets";

function makeApp(overrides: Partial<LauncherApp> = {}): LauncherApp {
  return {
    packageName: "com.example.clock",
    componentName: "com.example.clock/.MainActivity",
    label: "Clock",
    icon: null,
    isWebApk: false,
    ...overrides,
  };
}

describe("resolveHomeLaunchTarget & formatting", () => {
  it("resolves auto, disabled, available, unknown (before authoritative app list), and unavailable states cleanly", () => {
    const clockApp = makeApp();
    const mapWithClock = new Map([[clockApp.componentName, clockApp]]);
    const emptyMap = new Map<string, LauncherApp>();

    const autoRes = resolveHomeLaunchTarget({ mode: "auto" }, emptyMap, true);
    expect(autoRes.status).toBe("auto");
    expect(formatHomeTargetSummary("clock", autoRes)).toBe("自動（時計アプリ）");
    expect(formatHomeTargetSummary("date", autoRes)).toBe("自動（カレンダーアプリ）");
    expect(formatHomeTargetAriaLabel("clock", "09:42", autoRes)).toBe("09:42、時計アプリを起動");

    const disabledRes = resolveHomeLaunchTarget({ mode: "disabled" }, emptyMap, true);
    expect(disabledRes.status).toBe("disabled");
    expect(formatHomeTargetSummary("date", disabledRes)).toBe("無効");

    // Manual app available (including WebAPK)
    const webApk = makeApp({
      packageName: "org.chromium.webapk.cal123",
      componentName: "org.chromium.webapk.cal123/.WebApkActivity",
      label: "Web Calendar",
      isWebApk: true,
    });
    const availRes = resolveHomeLaunchTarget(
      { mode: "app", componentName: webApk.componentName, label: "Old Label", isWebApk: true },
      new Map([[webApk.componentName, webApk]]),
      false,
    );
    expect(availRes.status).toBe("available");
    expect(availRes.displayLabel).toBe("Web Calendar");
    expect(availRes.isWebApk).toBe(true);
    expect(formatHomeTargetSummary("date", availRes)).toBe("Web Calendar");
    expect(formatHomeTargetAriaLabel("date", "12月23日 (水)", availRes)).toBe(
      "12月23日 (水)、Web Calendarを起動",
    );

    // Cache miss / initial getApps failure -> hasAuthoritativeAppList=false MUST NOT mark unavailable
    const unknownRes = resolveHomeLaunchTarget(
      { mode: "app", componentName: "com.missing.clock/.Main", label: "My Clock" },
      emptyMap,
      false,
    );
    expect(unknownRes.status).toBe("unknown");
    expect(unknownRes.displayLabel).toBe("My Clock");
    expect(formatHomeTargetSummary("clock", unknownRes)).toBe("My Clock");

    // After authoritative getApps succeeds and component is still missing -> unavailable
    const unavailableRes = resolveHomeLaunchTarget(
      { mode: "app", componentName: "com.missing.clock/.Main", label: "My Clock" },
      mapWithClock,
      true,
    );
    expect(unavailableRes.status).toBe("unavailable");
    expect(formatHomeTargetSummary("clock", unavailableRes)).toBe(
      "My Clock（利用不可・自動にフォールバック中）",
    );
    expect(formatHomeTargetAriaLabel("clock", "09:42", unavailableRes)).toBe(
      "09:42、時計アプリを自動選択で起動",
    );

    // Reinstalled with same componentName -> automatically restores to available
    const restoredApp = makeApp({
      packageName: "com.missing.clock",
      componentName: "com.missing.clock/.Main",
      label: "My Clock Restored",
    });
    const restoredRes = resolveHomeLaunchTarget(
      { mode: "app", componentName: "com.missing.clock/.Main", label: "My Clock" },
      new Map([[restoredApp.componentName, restoredApp]]),
      true,
    );
    expect(restoredRes.status).toBe("available");
    expect(restoredRes.displayLabel).toBe("My Clock Restored");
  });

  it("formats launch errors appropriately and suppresses ACTIVITY_NOT_FOREGROUND and LAUNCH_CANCELLED", () => {
    expect(
      formatHomeTargetLaunchError(
        "clock",
        { code: "ACTIVITY_NOT_FOREGROUND", message: "Not focused" },
        { androidPlatform: true },
      ),
    ).toBeNull();
    expect(
      formatHomeTargetLaunchError(
        "date",
        { code: "LAUNCH_CANCELLED", message: "Cancelled" },
        { androidPlatform: true },
      ),
    ).toBeNull();

    const noCandidate = formatHomeTargetLaunchError(
      "date",
      { code: "NO_CANDIDATE", message: "None" },
      { androidPlatform: true },
    );
    expect(noCandidate).toEqual({
      message:
        "起動できるカレンダーアプリが見つかりませんでした。設定から起動するアプリを手動で指定できます。",
      shouldRefreshApps: false,
    });

    const notFound = formatHomeTargetLaunchError(
      "clock",
      { code: "APP_NOT_FOUND", message: "Missing" },
      { androidPlatform: true, manualLabel: "Custom Clock" },
    );
    expect(notFound).toEqual({
      message: "「Custom Clock」を起動できませんでした。設定から起動するアプリを変更できます。",
      shouldRefreshApps: true,
    });

    const checkFailed = formatHomeTargetLaunchError(
      "clock",
      { code: "TARGET_CHECK_FAILED", message: "Failed to verify target app availability." },
      { androidPlatform: true, manualLabel: "Custom Clock" },
    );
    expect(checkFailed?.shouldRefreshApps).toBe(false);
    expect(checkFailed?.message).toContain("「Custom Clock」を起動できませんでした");

    const webErr = formatHomeTargetLaunchError(
      "clock",
      { code: "UNAVAILABLE", message: "Android only" },
      { androidPlatform: false },
    );
    expect(webErr?.shouldRefreshApps).toBe(false);
    expect(webErr?.message).toContain("Android 実機");
  });
});

describe("createAppLaunchCoordinator", () => {
  it("prevents concurrent launches across clock, date, and regular app launches and enforces post-success cooldown", () => {
    let nowMs = 1_000;
    const coord = createAppLaunchCoordinator({ cooldownMs: 600, now: () => nowMs });

    const clockToken = coord.tryBegin({ kind: "clock", navSeq: 1, activeLayer: "home" });
    expect(clockToken).not.toBeNull();
    expect(coord.isInFlight()).toBe(true);

    // Concurrent date tap or favorite/drawer launch is rejected while clock launch is in-flight
    expect(coord.tryBegin({ kind: "date", navSeq: 1, activeLayer: "home" })).toBeNull();
    expect(coord.tryBegin({ kind: "app", navSeq: 1, activeLayer: "home" })).toBeNull();

    // Activity resume while in-flight MUST NOT unlock double-launch
    coord.onActivityResume();
    expect(coord.isInFlight()).toBe(true);
    expect(coord.tryBegin({ kind: "clock", navSeq: 1, activeLayer: "home" })).toBeNull();

    // Finish succeeds -> starts cooldown
    expect(coord.finish(clockToken!, true)).toBe(true);
    expect(coord.isInFlight()).toBe(false);
    expect(coord.isBusy()).toBe(true);
    expect(coord.tryBegin({ kind: "clock", navSeq: 1, activeLayer: "home" })).toBeNull();
    expect(coord.tryBegin({ kind: "app", navSeq: 1, activeLayer: "drawer" })).toBeNull();

    // Activity resume clears cooldown (after launch already finished)
    coord.onActivityResume();
    expect(coord.isBusy()).toBe(false);
    const appToken = coord.tryBegin({ kind: "app", navSeq: 2, activeLayer: "drawer" });
    expect(appToken).not.toBeNull();

    // Failure clears immediately without cooldown
    expect(coord.finish(appToken!, false)).toBe(true);
    expect(coord.isBusy()).toBe(false);
    const retryToken = coord.tryBegin({ kind: "date", navSeq: 2, activeLayer: "home" });
    expect(retryToken).not.toBeNull();
    coord.finish(retryToken!, true);

    // Natural cooldown expiry
    nowMs += 600;
    expect(coord.isBusy()).toBe(false);
    expect(coord.tryBegin({ kind: "date", navSeq: 2, activeLayer: "home" })).not.toBeNull();
  });

  it("cancels in-flight home target once while keeping single-flight lock until finish, and blocks delayed outcome even when navSeq is unchanged", () => {
    const coord = createAppLaunchCoordinator({ cooldownMs: 600 });
    const clockToken = coord.tryBegin({ kind: "clock", navSeq: 4, activeLayer: "home" })!;

    // First cancel returns requestId; subsequent cancel is idempotent (null)
    expect(coord.cancelInFlightHomeTarget()).toBe(clockToken.id);
    expect(coord.cancelInFlightHomeTarget()).toBeNull();

    // Single-flight lock remains active until native call finishes, even after onActivityResume()
    expect(coord.isInFlight()).toBe(true);
    coord.onActivityResume();
    expect(coord.tryBegin({ kind: "date", navSeq: 4, activeLayer: "home" })).toBeNull();

    // Even if navSeq and activeLayer stayed identical (e.g. explicit HOME while already on home),
    // cancelled token must NOT apply outcome or enter post-success cooldown
    expect(coord.finish(clockToken, true)).toBe(true);
    expect(coord.isBusy()).toBe(false);
    expect(
      coord.shouldApplyOutcome(clockToken, { isUnmounted: false, navSeq: 4, activeLayer: "home" }),
    ).toBe(false);

    // Regular app launches are not cancelled by cancelInFlightHomeTarget()
    const appToken = coord.tryBegin({ kind: "app", navSeq: 5, activeLayer: "drawer" })!;
    expect(coord.cancelInFlightHomeTarget()).toBeNull();
    expect(
      coord.shouldApplyOutcome(appToken, { isUnmounted: false, navSeq: 5, activeLayer: "drawer" }),
    ).toBe(true);
  });

  it("blocks delayed outcome application when userNavigationSeq, activeLayer, or mount state changed", () => {
    const coord = createAppLaunchCoordinator();
    const token = coord.tryBegin({ kind: "clock", navSeq: 4, activeLayer: "home" })!;

    expect(
      coord.shouldApplyOutcome(token, { isUnmounted: false, navSeq: 4, activeLayer: "home" }),
    ).toBe(true);
    // User navigated to drawer before async response arrived
    expect(
      coord.shouldApplyOutcome(token, { isUnmounted: false, navSeq: 5, activeLayer: "drawer" }),
    ).toBe(false);
    // Component unmounted
    expect(
      coord.shouldApplyOutcome(token, { isUnmounted: true, navSeq: 4, activeLayer: "home" }),
    ).toBe(false);
  });
});

describe("reconcileTargetPickerDraft", () => {
  it("preserves transient app-selection state only while authoritative setting is unchanged, and clears on revert/hydration/unsupported", () => {
    // User clicked 'アプリ指定' while persisted setting is still 'auto'
    expect(
      reconcileTargetPickerDraft({
        isSelectingApp: true,
        prevTarget: { mode: "auto" },
        nextTarget: { mode: "auto" },
        hydrationPhase: "ready",
      }),
    ).toBe(true);

    // Authoritative hydration or revert changes persisted setting -> draft resets to stay consistent
    expect(
      reconcileTargetPickerDraft({
        isSelectingApp: true,
        prevTarget: { mode: "auto" },
        nextTarget: { mode: "disabled" },
        hydrationPhase: "ready",
      }),
    ).toBe(false);

    // Save failed on app selection and user clicked '元に戻す' -> target reverts from app to auto
    expect(
      reconcileTargetPickerDraft({
        isSelectingApp: true,
        prevTarget: { mode: "app", componentName: "com.a/.Main" },
        nextTarget: { mode: "auto" },
        hydrationPhase: "ready",
      }),
    ).toBe(false);

    // Unsupported future schema blocks writes -> draft cleared
    expect(
      reconcileTargetPickerDraft({
        isSelectingApp: true,
        prevTarget: { mode: "auto" },
        nextTarget: { mode: "auto" },
        hydrationPhase: "unsupported_version",
      }),
    ).toBe(false);
  });
});
