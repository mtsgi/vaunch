import { describe, expect, it } from "vite-plus/test";
import { formatClock, formatClockDate, formatClockTime, getMsUntilNextMinute } from "./clock";

describe("clock utilities", () => {
  it("formats 24-hour time without seconds and zero-padded", () => {
    expect(formatClockTime(new Date(2026, 11, 3, 9, 5, 42))).toBe("09:05");
    expect(formatClockTime(new Date(2026, 11, 3, 0, 0, 0))).toBe("00:00");
    expect(formatClockTime(new Date(2026, 11, 3, 23, 59, 59))).toBe("23:59");
  });

  it("formats Japanese date with weekday", () => {
    // 2026-12-03 is Thursday (木)
    expect(formatClockDate(new Date(2026, 11, 3, 9, 5, 0))).toBe("12月3日 (木)");
    // 2026-01-04 is Sunday (日)
    expect(formatClockDate(new Date(2026, 0, 4, 12, 0, 0))).toBe("1月4日 (日)");
  });

  it("builds full formatted clock payload", () => {
    expect(formatClock(new Date(2026, 11, 3, 9, 5, 0))).toEqual({
      timeText: "09:05",
      dateText: "12月3日 (木)",
      isoDateTime: "2026-12-03T09:05",
    });
  });

  it("computes delay until the next minute boundary", () => {
    expect(getMsUntilNextMinute(new Date(2026, 11, 3, 9, 5, 0, 0))).toBe(60_020);
    expect(getMsUntilNextMinute(new Date(2026, 11, 3, 9, 5, 30, 500))).toBe(29_520);
    expect(getMsUntilNextMinute(new Date(2026, 11, 3, 9, 5, 59, 990))).toBe(50);
  });
});
