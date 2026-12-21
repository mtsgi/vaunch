import { describe, expect, it, vi } from "vite-plus/test";
import type { ApplyNativeAppearanceResult } from "../plugins/launcher";
import {
  createNativeAppearanceSyncController,
  isNativeAppearanceSyncTimeoutError,
  serializeNativeAppearanceKey,
  shouldSyncNativeAppearance,
  type NativeAppearanceTarget,
} from "./nativeAppearanceSync";

interface Deferred<T> {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (reason?: unknown) => void;
}

function createDeferred<T = void>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

async function flushMicrotasks(rounds = 4): Promise<void> {
  for (let i = 0; i < rounds; i += 1) {
    await Promise.resolve();
  }
}

describe("createNativeAppearanceSyncController", () => {
  it("updates confirmedKey only after apply resolves, never before", async () => {
    const first = createDeferred<void>();
    const calls: NativeAppearanceTarget[] = [];
    const controller = createNativeAppearanceSyncController({
      apply: (target) => {
        calls.push(target);
        return first.promise;
      },
    });

    const target: NativeAppearanceTarget = { theme: "dark", accentColor: "#42B883" };
    const pending = controller.requestSync(target);

    expect(calls).toHaveLength(1);
    expect(calls[0]).toMatchObject(target);
    expect(controller.getSnapshot().confirmedKey).toBeNull();
    expect(controller.getSnapshot().inFlight).toBe(true);
    expect(controller.getSnapshot().desiredKey).toBe(serializeNativeAppearanceKey(target));

    first.resolve();
    await pending;

    expect(controller.getSnapshot().confirmedKey).toBe(serializeNativeAppearanceKey(target));
    expect(controller.getSnapshot().inFlight).toBe(false);
    expect(controller.getSnapshot().needsRetry).toBe(false);
    expect(controller.getSnapshot().nativeStateUncertain).toBe(false);
  });

  it("coalesces rapid toggles in a single-flight loop and converges to the latest target", async () => {
    const deferreds: Array<Deferred<void>> = [];
    const calls: NativeAppearanceTarget[] = [];
    const controller = createNativeAppearanceSyncController({
      apply: (target) => {
        calls.push(target);
        const d = createDeferred<void>();
        deferreds.push(d);
        return d.promise;
      },
    });

    const p1 = controller.requestSync({ theme: "dark", accentColor: "#42B883" });
    void controller.requestSync({ theme: "light", accentColor: "#3B82F6" });
    void controller.requestSync({ theme: "system", accentColor: "#E11D48" });

    // Only the first request is dispatched while in-flight; intermediate light is coalesced
    expect(calls).toHaveLength(1);
    expect(calls[0]).toMatchObject({ theme: "dark", accentColor: "#42B883" });
    expect(controller.getSnapshot().confirmedKey).toBeNull();

    deferreds[0].resolve();
    await flushMicrotasks();

    expect(calls).toHaveLength(2);
    expect(calls[1]).toMatchObject({ theme: "system", accentColor: "#E11D48" });
    expect(controller.getSnapshot().confirmedKey).toBe(
      serializeNativeAppearanceKey({ theme: "dark", accentColor: "#42B883" }),
    );

    deferreds[1].resolve();
    await p1;

    expect(controller.getSnapshot().confirmedKey).toBe(
      serializeNativeAppearanceKey({ theme: "system", accentColor: "#E11D48" }),
    );
    expect(controller.getSnapshot().inFlight).toBe(false);
    expect(controller.getSnapshot().needsRetry).toBe(false);
  });

  it("continues converging to a newer desired state when a slower in-flight call fails", async () => {
    const deferreds: Array<Deferred<void>> = [];
    const calls: NativeAppearanceTarget[] = [];
    const onError = vi.fn();
    const controller = createNativeAppearanceSyncController({
      apply: (target) => {
        calls.push(target);
        const d = createDeferred<void>();
        deferreds.push(d);
        return d.promise;
      },
      onError,
    });

    const p1 = controller.requestSync({ theme: "dark", accentColor: "#42B883" });
    void controller.requestSync({ theme: "light", accentColor: "#0D9488" });

    // Older in-flight request fails after newer target was already queued
    deferreds[0].reject(new Error("ACTIVITY_UNAVAILABLE"));
    await flushMicrotasks();

    expect(onError).not.toHaveBeenCalled();
    expect(calls).toHaveLength(2);
    expect(calls[0]).toMatchObject({ theme: "dark", accentColor: "#42B883" });
    expect(calls[1]).toMatchObject({ theme: "light", accentColor: "#0D9488" });

    deferreds[1].resolve();
    await p1;

    expect(controller.getSnapshot().confirmedKey).toBe(
      serializeNativeAppearanceKey({ theme: "light", accentColor: "#0D9488" }),
    );
    expect(controller.getSnapshot().needsRetry).toBe(false);
    expect(controller.getSnapshot().nativeStateUncertain).toBe(false);
  });

  it("retains unsynced retry state on transient failure and recovers on retryIfNeeded (foreground return)", async () => {
    let attempt = 0;
    const onError = vi.fn();
    const onRecovered = vi.fn();
    const controller = createNativeAppearanceSyncController({
      apply: async () => {
        attempt += 1;
        if (attempt === 1) {
          throw new Error("ACTIVITY_UNAVAILABLE");
        }
      },
      onError,
      onRecovered,
    });

    const target: NativeAppearanceTarget = { theme: "dark", accentColor: "#3B82F6" };
    await controller.requestSync(target);

    expect(attempt).toBe(1);
    expect(onError).toHaveBeenCalledTimes(1);
    expect(onRecovered).not.toHaveBeenCalled();
    expect(controller.getSnapshot().confirmedKey).toBeNull();
    expect(controller.getSnapshot().needsRetry).toBe(true);
    expect(controller.getSnapshot().nativeStateUncertain).toBe(true);

    // Identical passive requestSync does not spam retries before foreground return
    await controller.requestSync(target);
    expect(attempt).toBe(1);

    // Foreground return triggers retryIfNeeded and recovers cleanly
    await controller.retryIfNeeded();
    expect(attempt).toBe(2);
    expect(onRecovered).toHaveBeenCalledTimes(1);
    expect(onRecovered).toHaveBeenCalledWith(expect.objectContaining(target));
    expect(controller.getSnapshot().confirmedKey).toBe(serializeNativeAppearanceKey(target));
    expect(controller.getSnapshot().needsRetry).toBe(false);
    expect(controller.getSnapshot().nativeStateUncertain).toBe(false);

    // Subsequent foreground return is a no-op once confirmed
    await controller.retryIfNeeded();
    expect(attempt).toBe(2);
  });

  it("converges back to persisted settings on revert even during in-flight success, in-flight failure, or after failure", async () => {
    const persisted: NativeAppearanceTarget = { theme: "light", accentColor: "#42B883" };
    const edited: NativeAppearanceTarget = { theme: "dark", accentColor: "#E11D48" };

    // Case A: revert while intermediate edit is in-flight and later resolves
    const deferredsA: Array<Deferred<void>> = [];
    const callsA: NativeAppearanceTarget[] = [];
    const ctrlA = createNativeAppearanceSyncController({
      apply: (target) => {
        callsA.push(target);
        const d = createDeferred<void>();
        deferredsA.push(d);
        return d.promise;
      },
    });

    const initA = ctrlA.requestSync(persisted);
    deferredsA[0].resolve();
    await initA;
    expect(ctrlA.getSnapshot().confirmedKey).toBe(serializeNativeAppearanceKey(persisted));

    const editA = ctrlA.requestSync(edited);
    void ctrlA.requestSync(persisted);
    deferredsA[1].resolve();
    await flushMicrotasks();
    expect(callsA.map((c) => `${c.theme}|${c.accentColor}`)).toEqual([
      "light|#42B883",
      "dark|#E11D48",
      "light|#42B883",
    ]);

    deferredsA[2].resolve();
    await editA;
    expect(ctrlA.getSnapshot().confirmedKey).toBe(serializeNativeAppearanceKey(persisted));

    // Case B: revert while intermediate edit is in-flight and later rejects
    const deferredsB: Array<Deferred<void>> = [];
    const callsB: NativeAppearanceTarget[] = [];
    const ctrlB = createNativeAppearanceSyncController({
      apply: (target) => {
        callsB.push(target);
        const d = createDeferred<void>();
        deferredsB.push(d);
        return d.promise;
      },
    });

    const initB = ctrlB.requestSync(persisted);
    deferredsB[0].resolve();
    await initB;

    const editB = ctrlB.requestSync(edited);
    void ctrlB.requestSync(persisted);
    deferredsB[1].reject(new Error("APPEARANCE_APPLY_FAILED"));
    await flushMicrotasks();
    expect(callsB.map((c) => `${c.theme}|${c.accentColor}`)).toEqual([
      "light|#42B883",
      "dark|#E11D48",
      "light|#42B883",
    ]);

    deferredsB[2].resolve();
    await editB;
    expect(ctrlB.getSnapshot().confirmedKey).toBe(serializeNativeAppearanceKey(persisted));
    expect(ctrlB.getSnapshot().needsRetry).toBe(false);

    // Case C: intermediate edit fails completely, then user reverts
    let stepC = 0;
    const callsC: NativeAppearanceTarget[] = [];
    const ctrlC = createNativeAppearanceSyncController({
      apply: async (target) => {
        callsC.push(target);
        stepC += 1;
        if (stepC === 2) {
          throw new Error("ACTIVITY_UNAVAILABLE");
        }
      },
    });

    await ctrlC.requestSync(persisted);
    await ctrlC.requestSync(edited);
    expect(ctrlC.getSnapshot().needsRetry).toBe(true);
    await ctrlC.requestSync(persisted);
    expect(callsC.map((c) => `${c.theme}|${c.accentColor}`)).toEqual([
      "light|#42B883",
      "dark|#E11D48",
      "light|#42B883",
    ]);
    expect(ctrlC.getSnapshot().confirmedKey).toBe(serializeNativeAppearanceKey(persisted));
    expect(ctrlC.getSnapshot().needsRetry).toBe(false);
  });

  it("handles re-entrant requestSync inside onError and ignores late results after dispose", async () => {
    const calls: NativeAppearanceTarget[] = [];
    let attempt = 0;
    const controller = createNativeAppearanceSyncController({
      apply: async (target) => {
        calls.push(target);
        attempt += 1;
        if (attempt === 1) {
          throw new Error("TRANSIENT");
        }
      },
      onError: () => {
        void controller.requestSync({ theme: "system", accentColor: "#42B883" });
      },
    });

    await controller.requestSync({ theme: "dark", accentColor: "#3B82F6" });
    expect(calls.map((c) => `${c.theme}|${c.accentColor}`)).toEqual([
      "dark|#3B82F6",
      "system|#42B883",
    ]);
    expect(controller.getSnapshot().confirmedKey).toBe(
      serializeNativeAppearanceKey({ theme: "system", accentColor: "#42B883" }),
    );
    expect(controller.getSnapshot().needsRetry).toBe(false);

    // Dispose while in-flight suppresses confirmedKey mutation and follow-up calls
    const pending = createDeferred<void>();
    const onError2 = vi.fn();
    const disposedCalls: NativeAppearanceTarget[] = [];
    const ctrl2 = createNativeAppearanceSyncController({
      apply: (target) => {
        disposedCalls.push(target);
        return pending.promise;
      },
      onError: onError2,
    });

    const p = ctrl2.requestSync({ theme: "dark", accentColor: "#42B883" });
    void ctrl2.requestSync({ theme: "light", accentColor: "#3B82F6" });
    ctrl2.dispose();
    pending.resolve();
    await p;

    expect(disposedCalls).toHaveLength(1);
    expect(disposedCalls[0]).toMatchObject({ theme: "dark", accentColor: "#42B883" });
    expect(ctrl2.getSnapshot().confirmedKey).toBeNull();
    expect(onError2).not.toHaveBeenCalled();
  });

  it("includes every wallpaper/surface/bar/bootBackground field in sync key, clones targets safely, and gates onApplied to the latest revision", async () => {
    const base: NativeAppearanceTarget = {
      theme: "dark",
      accentColor: "#42B883",
      surfaceMode: "wallpaper",
      showWallpaperFlag: true,
      windowFormatTranslucent: true,
      lightStatusBarIcons: false,
      lightNavigationBarIcons: false,
      enforceNavigationBarContrast: true,
      bootBackground: {
        mode: "wallpaper",
        wallpaperTextColor: "auto",
        wallpaperOverlayMode: "auto",
        wallpaperOverlayOpacity: 30,
      },
    };

    const baseKey = serializeNativeAppearanceKey(base);
    expect(serializeNativeAppearanceKey({ ...base, surfaceMode: "solid" })).not.toBe(baseKey);
    expect(serializeNativeAppearanceKey({ ...base, showWallpaperFlag: false })).not.toBe(baseKey);
    expect(serializeNativeAppearanceKey({ ...base, windowFormatTranslucent: false })).not.toBe(
      baseKey,
    );
    expect(serializeNativeAppearanceKey({ ...base, lightStatusBarIcons: true })).not.toBe(baseKey);
    expect(serializeNativeAppearanceKey({ ...base, lightNavigationBarIcons: true })).not.toBe(
      baseKey,
    );
    expect(serializeNativeAppearanceKey({ ...base, enforceNavigationBarContrast: false })).not.toBe(
      baseKey,
    );
    expect(serializeNativeAppearanceKey({ ...base, bootBackground: null })).not.toBe(baseKey);
    expect(
      serializeNativeAppearanceKey({
        ...base,
        bootBackground: { ...base.bootBackground!, mode: "solid" },
      }),
    ).not.toBe(baseKey);
    expect(
      serializeNativeAppearanceKey({
        ...base,
        bootBackground: { ...base.bootBackground!, wallpaperTextColor: "black" },
      }),
    ).not.toBe(baseKey);
    expect(
      serializeNativeAppearanceKey({
        ...base,
        bootBackground: { ...base.bootBackground!, wallpaperOverlayMode: "manual" },
      }),
    ).not.toBe(baseKey);
    expect(
      serializeNativeAppearanceKey({
        ...base,
        bootBackground: { ...base.bootBackground!, wallpaperOverlayOpacity: 65 },
      }),
    ).not.toBe(baseKey);

    // Mutating caller object (including nested bootBackground) after requestSync must not mutate queued target
    const deferreds: Array<Deferred<ApplyNativeAppearanceResult>> = [];
    const appliedCalls: Array<{
      result: ApplyNativeAppearanceResult;
      target: NativeAppearanceTarget;
    }> = [];
    const seenTargets: NativeAppearanceTarget[] = [];

    const controller = createNativeAppearanceSyncController({
      apply: (target) => {
        seenTargets.push(target);
        const d = createDeferred<ApplyNativeAppearanceResult>();
        deferreds.push(d);
        return d.promise;
      },
      onApplied: (result, target) => {
        appliedCalls.push({ result, target });
      },
    });

    const mutableBg = { ...base.bootBackground! };
    const mutableFirst: NativeAppearanceTarget = { ...base, bootBackground: mutableBg };
    const p = controller.requestSync(mutableFirst);
    mutableFirst.surfaceMode = "solid";
    mutableFirst.lightStatusBarIcons = true;
    mutableBg.wallpaperTextColor = "black";
    mutableBg.wallpaperOverlayOpacity = 99;

    // Queue a newer target before first finishes -> stale first result must NOT trigger onApplied
    void controller.requestSync({ ...base, lightStatusBarIcons: true });
    deferreds[0].resolve({
      effectiveSurfaceMode: "solid",
      wallpaperSupported: false,
      unavailableReason: "window_error",
    });
    await flushMicrotasks();

    expect(seenTargets[0].surfaceMode).toBe("wallpaper");
    expect(seenTargets[0].lightStatusBarIcons).toBe(false);
    expect(seenTargets[0].bootBackground).toEqual({
      mode: "wallpaper",
      wallpaperTextColor: "auto",
      wallpaperOverlayMode: "auto",
      wallpaperOverlayOpacity: 30,
    });
    expect(appliedCalls).toHaveLength(0);

    deferreds[1].resolve({
      effectiveSurfaceMode: "solid",
      wallpaperSupported: false,
      unavailableReason: "window_error",
    });
    await p;

    expect(appliedCalls).toHaveLength(1);
    expect(appliedCalls[0].result.effectiveSurfaceMode).toBe("solid");
    expect(appliedCalls[0].target.lightStatusBarIcons).toBe(true);
  });

  it("times out hung applyNativeAppearance calls, ignores late stale resolutions, and reports recovery only for the latest target", async () => {
    vi.useFakeTimers();
    try {
      const deferreds: Array<Deferred<ApplyNativeAppearanceResult>> = [];
      const errors: Array<{ error: unknown; target: NativeAppearanceTarget }> = [];
      const applied: Array<{
        result: ApplyNativeAppearanceResult;
        target: NativeAppearanceTarget;
      }> = [];
      const recovered: NativeAppearanceTarget[] = [];

      const controller = createNativeAppearanceSyncController({
        timeoutMs: 500,
        apply: () => {
          const d = createDeferred<ApplyNativeAppearanceResult>();
          deferreds.push(d);
          return d.promise;
        },
        onApplied: (result, target) => applied.push({ result, target }),
        onError: (error, target) => errors.push({ error, target }),
        onRecovered: (target) => recovered.push(target),
      });

      const syncPromise = controller.requestSync({
        theme: "light",
        accentColor: "#42B883",
        surfaceMode: "wallpaper",
        showWallpaperFlag: true,
        windowFormatTranslucent: true,
      });

      await vi.advanceTimersByTimeAsync(500);
      await syncPromise;

      expect(errors).toHaveLength(1);
      expect(isNativeAppearanceSyncTimeoutError(errors[0].error)).toBe(true);
      expect(controller.getSnapshot().needsRetry).toBe(true);
      expect(controller.getSnapshot().confirmedKey).toBeNull();

      // Late resolution of the timed-out native call MUST be ignored completely
      deferreds[0].resolve({
        effectiveSurfaceMode: "wallpaper",
        wallpaperSupported: true,
        unavailableReason: null,
      });
      await flushMicrotasks();
      expect(applied).toHaveLength(0);
      expect(recovered).toHaveLength(0);
      expect(controller.getSnapshot().confirmedKey).toBeNull();

      // Fallback/newer target succeeds -> recovery reflects ONLY the latest target
      const solidSync = controller.requestSync({
        theme: "light",
        accentColor: "#42B883",
        surfaceMode: "solid",
        showWallpaperFlag: false,
        windowFormatTranslucent: false,
      });
      await flushMicrotasks();
      deferreds[1].resolve({
        effectiveSurfaceMode: "solid",
        wallpaperSupported: true,
        unavailableReason: null,
      });
      await solidSync;

      expect(recovered).toHaveLength(1);
      expect(recovered[0].surfaceMode).toBe("solid");
      expect(applied).toHaveLength(1);
      expect(applied[0].target.surfaceMode).toBe("solid");
      expect(controller.getSnapshot().needsRetry).toBe(false);
    } finally {
      vi.useRealTimers();
    }
  });

  it("gates native appearance sync before authoritative hydration unless theme, accent, or surface/bar fields changed", () => {
    const initial: NativeAppearanceTarget = { theme: "dark", accentColor: "#3B82F6" };
    const initialKey = serializeNativeAppearanceKey(initial);

    expect(
      shouldSyncNativeAppearance({
        hydrationPhase: "pending",
        currentTarget: initial,
        initialTargetKey: initialKey,
        hasSyncedNativeBefore: false,
      }),
    ).toBe(false);
    expect(
      shouldSyncNativeAppearance({
        hydrationPhase: "load_failed",
        currentTarget: initial,
        initialTargetKey: initialKey,
        hasSyncedNativeBefore: false,
      }),
    ).toBe(false);

    // Explicit early change in theme, accent, or wallpaper surface -> MUST sync
    expect(
      shouldSyncNativeAppearance({
        hydrationPhase: "load_failed",
        currentTarget: { theme: "light", accentColor: "#3B82F6" },
        initialTargetKey: initialKey,
        hasSyncedNativeBefore: false,
      }),
    ).toBe(true);
    expect(
      shouldSyncNativeAppearance({
        hydrationPhase: "pending",
        currentTarget: { ...initial, surfaceMode: "wallpaper", showWallpaperFlag: true },
        initialTargetKey: initialKey,
        hasSyncedNativeBefore: false,
      }),
    ).toBe(true);

    // Reverting back to initialTargetKey after an explicit early change -> MUST sync back
    expect(
      shouldSyncNativeAppearance({
        hydrationPhase: "load_failed",
        currentTarget: initial,
        initialTargetKey: initialKey,
        hasSyncedNativeBefore: true,
      }),
    ).toBe(true);

    // Authoritative phases (ready / unsupported_version) -> always sync
    expect(
      shouldSyncNativeAppearance({
        hydrationPhase: "ready",
        currentTarget: initial,
        initialTargetKey: initialKey,
        hasSyncedNativeBefore: false,
      }),
    ).toBe(true);
    expect(
      shouldSyncNativeAppearance({
        hydrationPhase: "unsupported_version",
        currentTarget: { theme: "system", accentColor: "#42B883" },
        initialTargetKey: serializeNativeAppearanceKey({ theme: "system", accentColor: "#42B883" }),
        hasSyncedNativeBefore: false,
      }),
    ).toBe(true);
  });
});
