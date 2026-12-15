import { describe, expect, it, vi } from "vite-plus/test";
import {
  createNativeAppearanceSyncController,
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

    expect(calls).toEqual([target]);
    expect(controller.getSnapshot().confirmedKey).toBeNull();
    expect(controller.getSnapshot().inFlight).toBe(true);
    expect(controller.getSnapshot().desiredKey).toBe(serializeNativeAppearanceKey(target));

    first.resolve();
    await pending;

    expect(controller.getSnapshot().confirmedKey).toBe("dark|#42B883");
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
    expect(calls).toEqual([{ theme: "dark", accentColor: "#42B883" }]);
    expect(controller.getSnapshot().confirmedKey).toBeNull();

    deferreds[0].resolve();
    await flushMicrotasks();

    expect(calls).toEqual([
      { theme: "dark", accentColor: "#42B883" },
      { theme: "system", accentColor: "#E11D48" },
    ]);
    expect(controller.getSnapshot().confirmedKey).toBe("dark|#42B883");

    deferreds[1].resolve();
    await p1;

    expect(controller.getSnapshot().confirmedKey).toBe("system|#E11D48");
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
    expect(calls).toEqual([
      { theme: "dark", accentColor: "#42B883" },
      { theme: "light", accentColor: "#0D9488" },
    ]);

    deferreds[1].resolve();
    await p1;

    expect(controller.getSnapshot().confirmedKey).toBe("light|#0D9488");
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
    expect(onRecovered).toHaveBeenCalledWith(target);
    expect(controller.getSnapshot().confirmedKey).toBe("dark|#3B82F6");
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
    expect(ctrlA.getSnapshot().confirmedKey).toBe("light|#42B883");

    const editA = ctrlA.requestSync(edited);
    // User clicks revert before native finishes applying edited
    void ctrlA.requestSync(persisted);
    deferredsA[1].resolve();
    await flushMicrotasks();
    expect(callsA).toEqual([persisted, edited, persisted]);

    deferredsA[2].resolve();
    await editA;
    expect(ctrlA.getSnapshot().confirmedKey).toBe("light|#42B883");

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
    // Native state is uncertain after failure, so persisted MUST still be explicitly re-applied
    expect(callsB).toEqual([persisted, edited, persisted]);

    deferredsB[2].resolve();
    await editB;
    expect(ctrlB.getSnapshot().confirmedKey).toBe("light|#42B883");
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
    expect(callsC).toEqual([persisted, edited, persisted]);
    expect(ctrlC.getSnapshot().confirmedKey).toBe("light|#42B883");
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
    expect(calls).toEqual([
      { theme: "dark", accentColor: "#3B82F6" },
      { theme: "system", accentColor: "#42B883" },
    ]);
    expect(controller.getSnapshot().confirmedKey).toBe("system|#42B883");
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

    expect(disposedCalls).toEqual([{ theme: "dark", accentColor: "#42B883" }]);
    expect(ctrl2.getSnapshot().confirmedKey).toBeNull();
    expect(onError2).not.toHaveBeenCalled();
  });

  it("gates native appearance sync before authoritative hydration unless theme or accent explicitly changed or reverted", () => {
    const initial: NativeAppearanceTarget = { theme: "dark", accentColor: "#3B82F6" };
    const initialKey = serializeNativeAppearanceKey(initial);

    // pending / load_failed with unchanged appearance (e.g. initial load failure or unrelated early op) -> do NOT sync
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

    // Explicit early theme or accent change during pending / load_failed -> MUST sync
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
        currentTarget: { theme: "dark", accentColor: "#0D9488" },
        initialTargetKey: initialKey,
        hasSyncedNativeBefore: false,
      }),
    ).toBe(true);

    // Reverting back to initialTargetKey after an explicit early appearance change -> MUST sync back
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
