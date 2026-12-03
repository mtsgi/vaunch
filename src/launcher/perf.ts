import { isAndroidNative, Launcher } from "../plugins/launcher";

export type PerfFieldValue = string | number | boolean | null | undefined;
export type PerfFields = Record<string, PerfFieldValue>;

function generateShortId(): string {
  const cryptoApi = typeof globalThis !== "undefined" ? globalThis.crypto : undefined;
  if (cryptoApi && typeof cryptoApi.getRandomValues === "function") {
    const bytes = new Uint8Array(3);
    cryptoApi.getRandomValues(bytes);
    return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
  }
  return Math.floor(Math.random() * 0xffffff)
    .toString(16)
    .padStart(6, "0");
}

export const JS_BOOT_ID = `j-${generateShortId()}`;

let vueMountCounter = 0;

export function nextVueMountId(): number {
  vueMountCounter += 1;
  return vueMountCounter;
}

export function getNavigationType(): string {
  if (typeof performance === "undefined" || typeof performance.getEntriesByType !== "function") {
    return "unknown";
  }
  const entries = performance.getEntriesByType("navigation");
  const first = entries[0] as { type?: unknown } | undefined;
  return typeof first?.type === "string" && first.type.length > 0 ? first.type : "unknown";
}

export function formatPerfConsoleLine(
  event: string,
  jsBootId: string,
  vueMountId?: number,
  fields?: PerfFields,
): string {
  const parts = [`[VaunchPerf] js.${event}`, `jsBoot=${jsBootId}`];
  if (vueMountId !== undefined) {
    parts.push(`vueMount=${vueMountId}`);
  }
  if (fields) {
    for (const [key, value] of Object.entries(fields)) {
      if (value !== null && value !== undefined) {
        parts.push(`${key}=${String(value)}`);
      }
    }
  }
  return parts.join(" ");
}

/**
 * VaunchPerf ログを console と Android ネイティブ Logcat (tag=VaunchPerf) の両方へ記録する。
 * アプリ名・パッケージ名・URL などの機微情報は含めないこと。
 */
export function emitPerf(event: string, fields?: PerfFields, vueMountId?: number): void {
  console.info(formatPerfConsoleLine(event, JS_BOOT_ID, vueMountId, fields));

  if (isAndroidNative()) {
    void Launcher.logPerfEvent({
      event,
      jsBootId: JS_BOOT_ID,
      vueMountId,
      fields,
    }).catch(() => {
      // 診断ログ送信の失敗で本体動作を妨げない
    });
  }
}

export function scheduleAfterPaint(callback: () => void): () => void {
  if (typeof requestAnimationFrame !== "function") {
    const timer = setTimeout(callback, 0);
    return () => clearTimeout(timer);
  }
  let cancelled = false;
  let frame2 = 0;
  const frame1 = requestAnimationFrame(() => {
    if (cancelled) {
      return;
    }
    frame2 = requestAnimationFrame(() => {
      if (!cancelled) {
        callback();
      }
    });
  });
  return () => {
    cancelled = true;
    cancelAnimationFrame(frame1);
    if (frame2 !== 0) {
      cancelAnimationFrame(frame2);
    }
  };
}
