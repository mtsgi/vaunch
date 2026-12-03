import { isAndroidNative, Launcher } from "../plugins/launcher";

export type PerfFieldValue = string | number | boolean | null | undefined;
export type PerfFields = Record<string, PerfFieldValue>;

const SENSITIVE_URI_REGEX = /(?:https?|file|content|intent|capacitor|data|javascript):\/\/|data:/i;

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

export function sanitizePerfFieldValue(value: PerfFieldValue): string | number | boolean | null {
  if (value === null || value === undefined) {
    return null;
  }
  if (typeof value === "number" || typeof value === "boolean") {
    return value;
  }
  if (SENSITIVE_URI_REGEX.test(value)) {
    return "[redacted]";
  }
  return value.replace(/\s+/g, "_").slice(0, 64);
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
    for (const [key, rawValue] of Object.entries(fields)) {
      const safeValue = sanitizePerfFieldValue(rawValue);
      if (safeValue !== null) {
        parts.push(`${key}=${String(safeValue)}`);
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
  let sanitizedFields: PerfFields | undefined;
  if (fields) {
    sanitizedFields = {};
    for (const [key, value] of Object.entries(fields)) {
      const safe = sanitizePerfFieldValue(value);
      if (safe !== null) {
        sanitizedFields[key] = safe;
      }
    }
  }

  console.info(formatPerfConsoleLine(event, JS_BOOT_ID, vueMountId, sanitizedFields));

  if (isAndroidNative()) {
    void Launcher.logPerfEvent({
      event,
      jsBootId: JS_BOOT_ID,
      vueMountId,
      fields: sanitizedFields,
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
