const WEEKDAYS_JA = ["日", "月", "火", "水", "木", "金", "土"] as const;

export interface FormattedClock {
  timeText: string;
  dateText: string;
  isoDateTime: string;
}

/**
 * 24 時間表記・秒なしの時刻文字列（例: "09:42"）を返す。
 */
export function formatClockTime(date: Date): string {
  const hours = String(date.getHours()).padStart(2, "0");
  const minutes = String(date.getMinutes()).padStart(2, "0");
  return `${hours}:${minutes}`;
}

/**
 * 曜日付きの日付文字列（日本語ロケール基準: 例 "12月3日 (木)"）を返す。
 */
export function formatClockDate(date: Date): string {
  const month = date.getMonth() + 1;
  const day = date.getDate();
  const weekday = WEEKDAYS_JA[date.getDay()] ?? "";
  return `${month}月${day}日 (${weekday})`;
}

export function formatClock(date: Date): FormattedClock {
  const year = date.getFullYear();
  const month = String(date.getMonth() + 1).padStart(2, "0");
  const day = String(date.getDate()).padStart(2, "0");
  const timeText = formatClockTime(date);
  return {
    timeText,
    dateText: formatClockDate(date),
    isoDateTime: `${year}-${month}-${day}T${timeText}`,
  };
}

/**
 * 次の分の 00 秒 000 ms までの待機ミリ秒を返す（最小 50ms の安全マージン込み）。
 * 毎秒ポーリングを避け、分境界のみ更新するために使用する。
 */
export function getMsUntilNextMinute(date: Date): number {
  const elapsedInMinute = date.getSeconds() * 1000 + date.getMilliseconds();
  const remaining = 60_000 - elapsedInMinute;
  return Math.max(50, remaining + 20);
}
