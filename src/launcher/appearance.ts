import {
  createDefaultBackgroundSettings,
  DEFAULT_ACCENT_COLOR,
  normalizeStoredHexColor,
  normalizeStoredOverlayOpacity,
  type AppearanceSettingsV2,
  type BackgroundSettingsV3,
  type HomeBackgroundMode,
  type IconMaskShape,
  type ItemSizePreset,
  type ThemePreference,
  type WallpaperOverlayMode,
  type WallpaperTextColorMode,
} from "./settings";

export interface RgbColor {
  r: number;
  g: number;
  b: number;
}

export interface AccentColorPreset {
  id: string;
  label: string;
  hex: string;
}

export interface ItemSizeTokens {
  labelSize: string;
  iconSize: string;
  rowMinHeight: string;
}

export interface ResolvedThemeAccent {
  sourceHex: string;
  appliedHex: string;
  softRgba: string;
  onAccentHex: string;
  adjusted: boolean;
  contrastWithBg: number;
  contrastWithSurface: number;
  contrastWithOnAccent: number;
  minTextContrast: number;
  minNonTextContrast: number;
}

export interface NativeBootAppearance {
  theme: ThemePreference;
  accentColor: string | null;
  surface?: "solid" | "wallpaper";
  wallpaperSupported?: boolean | null;
  background?: BackgroundSettingsV3 | null;
}

export interface AccentColorInputValidation {
  ok: boolean;
  normalizedHex: string | null;
  error: string | null;
}

export const LIGHT_BG_HEX = "#F8F9FA";
export const LIGHT_SURFACE_HEX = "#E9ECEF";
export const LIGHT_SURFACE_HOVER_HEX = "#DEE2E6";
export const DARK_BG_HEX = "#0F1115";
export const DARK_SURFACE_HEX = "#20242A";
export const DARK_SURFACE_HOVER_HEX = "#2A3038";
export const LIGHT_ON_ACCENT_HEX = "#FFFFFF";
export const DARK_ON_ACCENT_HEX = "#0F1115";

export const LIGHT_BG_RGB: RgbColor = { r: 0xf8, g: 0xf9, b: 0xfa };
export const LIGHT_SURFACE_RGB: RgbColor = { r: 0xe9, g: 0xec, b: 0xef };
export const LIGHT_SURFACE_HOVER_RGB: RgbColor = { r: 0xde, g: 0xe2, b: 0xe6 };
export const DARK_BG_RGB: RgbColor = { r: 0x0f, g: 0x11, b: 0x15 };
export const DARK_SURFACE_RGB: RgbColor = { r: 0x20, g: 0x24, b: 0x2a };
export const DARK_SURFACE_HOVER_RGB: RgbColor = { r: 0x2a, g: 0x30, b: 0x38 };
export const WHITE_RGB: RgbColor = { r: 0xff, g: 0xff, b: 0xff };
export const DARK_ON_ACCENT_RGB: RgbColor = { r: 0x0f, g: 0x11, b: 0x15 };

/** WCAG 2.1 AA 通常テキスト基準 */
export const MIN_ACCENT_CONTRAST_RATIO = 4.5;

/** WCAG 2.1 AA 非テキスト UI 識別基準 */
export const MIN_NON_TEXT_CONTRAST_RATIO = 3.0;

export const LIGHT_ACCENT_SOFT_ALPHA = 0.1;
export const DARK_ACCENT_SOFT_ALPHA = 0.14;

const HEX_WITHOUT_HASH_RE = /^[0-9a-fA-F]{6}$/;
const EIGHT_DIGIT_HEX_RE = /^#?[0-9a-fA-F]{8}$/;

/**
 * 前景色 (RGB) を指定アルファ (0..1) で不透明背景色 (RGB) へ合成する。
 * Android 側 SystemUiCore.compositeOverAlpha と同一の丸め規則を用いる。
 */
export function compositeRgbOver(fg: RgbColor, alpha: number, bg: RgbColor): RgbColor {
  const a = Math.max(0, Math.min(1, alpha));
  return {
    r: Math.max(0, Math.min(255, Math.round(fg.r * a + bg.r * (1 - a)))),
    g: Math.max(0, Math.min(255, Math.round(fg.g * a + bg.g * (1 - a)))),
    b: Math.max(0, Math.min(255, Math.round(fg.b * a + bg.b * (1 - a)))),
  };
}

export const LIGHT_ERROR_SURFACE_RGB: RgbColor = compositeRgbOver(
  { r: 185, g: 28, b: 28 },
  0.08,
  LIGHT_BG_RGB,
);
export const LIGHT_WARNING_SURFACE_RGB: RgbColor = compositeRgbOver(
  { r: 180, g: 83, b: 9 },
  0.1,
  LIGHT_BG_RGB,
);
export const DARK_ERROR_SURFACE_RGB: RgbColor = compositeRgbOver(
  { r: 248, g: 113, b: 113 },
  0.14,
  DARK_BG_RGB,
);
export const DARK_WARNING_SURFACE_RGB: RgbColor = compositeRgbOver(
  { r: 245, g: 158, b: 11 },
  0.16,
  DARK_BG_RGB,
);

const LIGHT_TEXT_SURFACES: readonly RgbColor[] = [
  LIGHT_BG_RGB,
  LIGHT_SURFACE_RGB,
  LIGHT_ERROR_SURFACE_RGB,
  LIGHT_WARNING_SURFACE_RGB,
];
const LIGHT_NON_TEXT_SURFACES: readonly RgbColor[] = [LIGHT_SURFACE_HOVER_RGB];

const DARK_TEXT_SURFACES: readonly RgbColor[] = [
  DARK_BG_RGB,
  DARK_SURFACE_RGB,
  DARK_ERROR_SURFACE_RGB,
  DARK_WARNING_SURFACE_RGB,
];
const DARK_NON_TEXT_SURFACES: readonly RgbColor[] = [DARK_SURFACE_HOVER_RGB];

export const ACCENT_COLOR_PRESETS: readonly AccentColorPreset[] = [
  { id: "emerald", label: "エメラルド（既定）", hex: DEFAULT_ACCENT_COLOR },
  { id: "teal", label: "ティール", hex: "#0D9488" },
  { id: "blue", label: "ブルー", hex: "#3B82F6" },
  { id: "indigo", label: "インディゴ", hex: "#6366F1" },
  { id: "violet", label: "バイオレット", hex: "#8B5CF6" },
  { id: "rose", label: "ローズ", hex: "#E11D48" },
  { id: "amber", label: "アンバー", hex: "#D97706" },
  { id: "slate", label: "スレート", hex: "#64748B" },
];

export const HOME_ITEM_SIZE_TOKENS: Readonly<Record<ItemSizePreset, ItemSizeTokens>> = {
  small: {
    labelSize: "1.125rem",
    iconSize: "20px",
    rowMinHeight: "48px",
  },
  medium: {
    labelSize: "1.375rem",
    iconSize: "24px",
    rowMinHeight: "56px",
  },
  large: {
    labelSize: "1.625rem",
    iconSize: "28px",
    rowMinHeight: "64px",
  },
};

export const DRAWER_ITEM_SIZE_TOKENS: Readonly<Record<ItemSizePreset, ItemSizeTokens>> = {
  small: {
    labelSize: "0.875rem",
    iconSize: "18px",
    rowMinHeight: "48px",
  },
  medium: {
    labelSize: "1rem",
    iconSize: "22px",
    rowMinHeight: "52px",
  },
  large: {
    labelSize: "1.125rem",
    iconSize: "26px",
    rowMinHeight: "60px",
  },
};

export const ICON_SHAPE_RADIUS_TOKENS: Readonly<Record<IconMaskShape, { sm: string; lg: string }>> =
  {
    system: { sm: "6px", lg: "8px" },
    rounded: { sm: "22%", lg: "22%" },
    circle: { sm: "50%", lg: "50%" },
  };

export const THEME_LABELS: Readonly<Record<ThemePreference, string>> = {
  system: "システム連動",
  light: "ライト",
  dark: "ダーク",
};

export const ITEM_SIZE_LABELS: Readonly<Record<ItemSizePreset, string>> = {
  small: "小",
  medium: "中",
  large: "大",
};

export const ICON_SHAPE_LABELS: Readonly<Record<IconMaskShape, string>> = {
  system: "端末標準",
  rounded: "角丸",
  circle: "円形",
};

export function resolveEffectiveDark(theme: ThemePreference, systemIsDark: boolean): boolean {
  if (theme === "dark") {
    return true;
  }
  if (theme === "light") {
    return false;
  }
  return systemIsDark;
}

/**
 * 入力途中でも明らかに 6 桁 HEX（#RRGGBB / RRGGBB）の上限長を超えているか判定する。
 * maxlength で暗黙に切り詰めず、8 桁 HEX の貼り付け等を即座に検知するために用いる。
 */
export function isHexInputOverlong(raw: string): boolean {
  const trimmed = raw.trim();
  if (trimmed.length === 0) {
    return false;
  }
  return trimmed.startsWith("#") ? trimmed.length > 7 : trimmed.length > 6;
}

/**
 * HEX テキスト入力欄用の検証・正規化。
 * - 先頭 # 省略の 6 桁（例: 42b883）は #42B883 へ正規化して許容する。
 * - 空文字・3 桁短縮・8 桁アルファ・非 16 進文字は不正として保存を拒否する。
 */
export function parseAccentColorInput(raw: string): AccentColorInputValidation {
  const trimmed = raw.trim();
  if (trimmed.length === 0) {
    return {
      ok: false,
      normalizedHex: null,
      error: "HEX カラーコード（例: #42B883）を入力してください。",
    };
  }
  const strict = normalizeStoredHexColor(trimmed);
  if (strict !== null) {
    return { ok: true, normalizedHex: strict, error: null };
  }
  if (HEX_WITHOUT_HASH_RE.test(trimmed)) {
    return { ok: true, normalizedHex: `#${trimmed.toUpperCase()}`, error: null };
  }
  if (EIGHT_DIGIT_HEX_RE.test(trimmed)) {
    return {
      ok: false,
      normalizedHex: null,
      error:
        "透明度付き 8 桁 HEX は未対応です。#RRGGBB 形式の 6 桁 16 進数で入力してください（例: #42B883）。",
    };
  }
  return {
    ok: false,
    normalizedHex: null,
    error: "#RRGGBB 形式の 6 桁 16 進数で入力してください（例: #42B883）。",
  };
}

export function hexToRgb(hex: string): RgbColor | null {
  const normalized = normalizeStoredHexColor(hex);
  if (!normalized) {
    return null;
  }
  const value = Number.parseInt(normalized.slice(1), 16);
  return {
    r: (value >> 16) & 0xff,
    g: (value >> 8) & 0xff,
    b: value & 0xff,
  };
}

export function rgbToHex(rgb: RgbColor): string {
  const toHex = (channel: number): string =>
    Math.max(0, Math.min(255, Math.round(channel)))
      .toString(16)
      .padStart(2, "0")
      .toUpperCase();
  return `#${toHex(rgb.r)}${toHex(rgb.g)}${toHex(rgb.b)}`;
}

function channelToLinear(channel: number): number {
  const c = Math.max(0, Math.min(255, channel)) / 255;
  return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
}

export function relativeLuminanceRgb(rgb: RgbColor): number {
  const r = channelToLinear(rgb.r);
  const g = channelToLinear(rgb.g);
  const b = channelToLinear(rgb.b);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

export function contrastRatioRgb(a: RgbColor, b: RgbColor): number {
  const l1 = relativeLuminanceRgb(a);
  const l2 = relativeLuminanceRgb(b);
  const lighter = Math.max(l1, l2);
  const darker = Math.min(l1, l2);
  return (lighter + 0.05) / (darker + 0.05);
}

function rgbToHsl(rgb: RgbColor): { h: number; s: number; l: number } {
  const r = rgb.r / 255;
  const g = rgb.g / 255;
  const b = rgb.b / 255;
  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const l = (max + min) / 2;

  if (max === min) {
    return { h: 0, s: 0, l };
  }

  const d = max - min;
  const s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
  let h: number;
  switch (max) {
    case r:
      h = (g - b) / d + (g < b ? 6 : 0);
      break;
    case g:
      h = (b - r) / d + 2;
      break;
    default:
      h = (r - g) / d + 4;
      break;
  }
  return { h: h / 6, s, l };
}

function hueToChannel(p: number, q: number, tInput: number): number {
  let t = tInput;
  if (t < 0) t += 1;
  if (t > 1) t -= 1;
  if (t < 1 / 6) return p + (q - p) * 6 * t;
  if (t < 1 / 2) return q;
  if (t < 2 / 3) return p + (q - p) * (2 / 3 - t) * 6;
  return p;
}

function hslToRgb(h: number, s: number, l: number): RgbColor {
  const clampedL = Math.max(0, Math.min(1, l));
  const clampedS = Math.max(0, Math.min(1, s));
  if (clampedS === 0) {
    const v = Math.round(clampedL * 255);
    return { r: v, g: v, b: v };
  }
  const q = clampedL < 0.5 ? clampedL * (1 + clampedS) : clampedL + clampedS - clampedL * clampedS;
  const p = 2 * clampedL - q;
  return {
    r: Math.round(hueToChannel(p, q, h + 1 / 3) * 255),
    g: Math.round(hueToChannel(p, q, h) * 255),
    b: Math.round(hueToChannel(p, q, h - 1 / 3) * 255),
  };
}

function chooseOnAccentRgb(accentRgb: RgbColor): { rgb: RgbColor; hex: string; contrast: number } {
  const whiteContrast = contrastRatioRgb(WHITE_RGB, accentRgb);
  const darkContrast = contrastRatioRgb(DARK_ON_ACCENT_RGB, accentRgb);
  if (whiteContrast >= darkContrast) {
    return { rgb: WHITE_RGB, hex: LIGHT_ON_ACCENT_HEX, contrast: whiteContrast };
  }
  return { rgb: DARK_ON_ACCENT_RGB, hex: DARK_ON_ACCENT_HEX, contrast: darkContrast };
}

function evaluateAccentSurfaceContrasts(
  candidateRgb: RgbColor,
  isDark: boolean,
): { minTextContrast: number; minNonTextContrast: number } {
  const textSurfaces = isDark ? DARK_TEXT_SURFACES : LIGHT_TEXT_SURFACES;
  const nonTextSurfaces = isDark ? DARK_NON_TEXT_SURFACES : LIGHT_NON_TEXT_SURFACES;
  const softAlpha = isDark ? DARK_ACCENT_SOFT_ALPHA : LIGHT_ACCENT_SOFT_ALPHA;

  let minTextContrast = Number.POSITIVE_INFINITY;
  for (const surface of textSurfaces) {
    const direct = contrastRatioRgb(candidateRgb, surface);
    if (direct < minTextContrast) {
      minTextContrast = direct;
    }
    const pressedSurface = compositeRgbOver(candidateRgb, softAlpha, surface);
    const pressed = contrastRatioRgb(candidateRgb, pressedSurface);
    if (pressed < minTextContrast) {
      minTextContrast = pressed;
    }
  }

  let minNonTextContrast = minTextContrast;
  for (const surface of nonTextSurfaces) {
    const ratio = contrastRatioRgb(candidateRgb, surface);
    if (ratio < minNonTextContrast) {
      minNonTextContrast = ratio;
    }
  }

  return { minTextContrast, minNonTextContrast };
}

function meetsThemeAccentContrast(candidateRgb: RgbColor, isDark: boolean): boolean {
  const { minTextContrast, minNonTextContrast } = evaluateAccentSurfaceContrasts(
    candidateRgb,
    isDark,
  );
  if (minTextContrast < MIN_ACCENT_CONTRAST_RATIO) {
    return false;
  }
  if (minNonTextContrast < MIN_NON_TEXT_CONTRAST_RATIO) {
    return false;
  }
  const onAccent = chooseOnAccentRgb(candidateRgb);
  return onAccent.contrast >= MIN_ACCENT_CONTRAST_RATIO;
}

/**
 * 指定されたアクセントカラー（#RRGGBB）をテーマ（ライト／ダーク）向けに解決し、
 * 通常背景・サーフェス背景・押下合成背景で 4.5:1 以上、非テキスト UI で 3:1 以上を満たす
 * 単一 --accent と --accent-soft / --accent-text を導出する。
 * Android 側 SystemUiCore.resolveAccentPalette と同一の HSL 明度二分探索アルゴリズムを採用する。
 */
export function resolveThemeAccent(rawSourceHex: string, isDark: boolean): ResolvedThemeAccent {
  const sourceHex = normalizeStoredHexColor(rawSourceHex) ?? DEFAULT_ACCENT_COLOR;
  const sourceRgb = hexToRgb(sourceHex) ?? hexToRgb(DEFAULT_ACCENT_COLOR)!;

  let appliedRgb = sourceRgb;
  if (!meetsThemeAccentContrast(sourceRgb, isDark)) {
    const { h, s, l } = rgbToHsl(sourceRgb);
    if (isDark) {
      let low = l;
      let high = 1;
      let bestRgb: RgbColor = WHITE_RGB;
      for (let i = 0; i < 18; i += 1) {
        const mid = (low + high) / 2;
        const candidate = hslToRgb(h, s, mid);
        if (meetsThemeAccentContrast(candidate, true)) {
          bestRgb = candidate;
          high = mid;
        } else {
          low = mid;
        }
      }
      appliedRgb = bestRgb;
    } else {
      let low = 0;
      let high = l;
      let bestRgb: RgbColor = { r: 0, g: 0, b: 0 };
      for (let i = 0; i < 18; i += 1) {
        const mid = (low + high) / 2;
        const candidate = hslToRgb(h, s, mid);
        if (meetsThemeAccentContrast(candidate, false)) {
          bestRgb = candidate;
          low = mid;
        } else {
          high = mid;
        }
      }
      appliedRgb = bestRgb;
    }
  }

  const appliedHex = rgbToHex(appliedRgb);
  const onAccent = chooseOnAccentRgb(appliedRgb);
  const bgRgb = isDark ? DARK_BG_RGB : LIGHT_BG_RGB;
  const surfaceRgb = isDark ? DARK_SURFACE_RGB : LIGHT_SURFACE_RGB;
  const alpha = isDark ? DARK_ACCENT_SOFT_ALPHA : LIGHT_ACCENT_SOFT_ALPHA;
  const surfaceStats = evaluateAccentSurfaceContrasts(appliedRgb, isDark);

  return {
    sourceHex,
    appliedHex,
    softRgba: `rgba(${appliedRgb.r}, ${appliedRgb.g}, ${appliedRgb.b}, ${alpha})`,
    onAccentHex: onAccent.hex,
    adjusted: appliedHex !== sourceHex,
    contrastWithBg: contrastRatioRgb(appliedRgb, bgRgb),
    contrastWithSurface: contrastRatioRgb(appliedRgb, surfaceRgb),
    contrastWithOnAccent: onAccent.contrast,
    minTextContrast: surfaceStats.minTextContrast,
    minNonTextContrast: surfaceStats.minNonTextContrast,
  };
}

export function formatAppearanceSummary(appearance: AppearanceSettingsV2): string {
  const themeLabel = THEME_LABELS[appearance.theme];
  const homeLabel = ITEM_SIZE_LABELS[appearance.homeItemSize];
  const drawerLabel = ITEM_SIZE_LABELS[appearance.drawerItemSize];
  const shapeLabel = ICON_SHAPE_LABELS[appearance.iconShape];
  return `${themeLabel}・ホーム${homeLabel} / 一覧${drawerLabel}・${shapeLabel}`;
}

export interface ApplyAppearanceResult {
  effectiveDark: boolean;
  accent: ResolvedThemeAccent;
}

interface VaunchBootAppearanceWindow extends Window {
  __VAUNCH_NATIVE_BOOT_APPEARANCE__?: unknown;
  __VAUNCH_APPEARANCE_HYDRATED__?: boolean;
}

function parseBootBackgroundSeed(raw: unknown): BackgroundSettingsV3 | null {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    return null;
  }
  const candidate = raw as Record<string, unknown>;
  const defaults = createDefaultBackgroundSettings();
  const mode: HomeBackgroundMode =
    candidate.mode === "solid" || candidate.mode === "wallpaper" ? candidate.mode : defaults.mode;
  const wallpaperTextColor: WallpaperTextColorMode =
    candidate.wallpaperTextColor === "auto" ||
    candidate.wallpaperTextColor === "white" ||
    candidate.wallpaperTextColor === "black"
      ? candidate.wallpaperTextColor
      : defaults.wallpaperTextColor;
  const wallpaperOverlayMode: WallpaperOverlayMode =
    candidate.wallpaperOverlayMode === "auto" || candidate.wallpaperOverlayMode === "manual"
      ? candidate.wallpaperOverlayMode
      : defaults.wallpaperOverlayMode;
  const wallpaperOverlayOpacity =
    normalizeStoredOverlayOpacity(candidate.wallpaperOverlayOpacity) ??
    defaults.wallpaperOverlayOpacity;
  return {
    mode,
    wallpaperTextColor,
    wallpaperOverlayMode,
    wallpaperOverlayOpacity,
  };
}

/**
 * Android ネイティブ (WebViewCompat DOCUMENT_START_SCRIPT) が起動時に注入した初期外観を読み取る。
 * localStorage ミラーが欠損・破損・ズレている場合でも、正本ハイドレーション完了までネイティブと一致させる。
 */
export function readNativeBootAppearance(): NativeBootAppearance | null {
  if (typeof window === "undefined") {
    return null;
  }
  const raw = (window as VaunchBootAppearanceWindow).__VAUNCH_NATIVE_BOOT_APPEARANCE__;
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    return null;
  }
  const candidate = raw as Record<string, unknown>;
  const theme = candidate.theme;
  if (theme !== "system" && theme !== "light" && theme !== "dark") {
    return null;
  }
  const accentColor =
    typeof candidate.accentColor === "string"
      ? normalizeStoredHexColor(candidate.accentColor)
      : null;
  const surface =
    candidate.surface === "solid" || candidate.surface === "wallpaper"
      ? candidate.surface
      : undefined;
  const wallpaperSupported =
    typeof candidate.wallpaperSupported === "boolean" ? candidate.wallpaperSupported : null;
  const background = parseBootBackgroundSeed(candidate.background);
  return {
    theme,
    accentColor,
    ...(surface !== undefined ? { surface } : {}),
    ...(wallpaperSupported !== null ? { wallpaperSupported } : {}),
    ...(background !== null ? { background } : {}),
  };
}

/**
 * JS/Vue 側で外観の正本ハイドレーションまたはユーザー操作が完了したことを記録し、
 * DOCUMENT_START_SCRIPT 非対応 WebView の遅延フォールバック注入による上書きを抑止する。
 */
export function markAppearanceHydrated(): void {
  if (typeof window === "undefined") {
    return;
  }
  (window as VaunchBootAppearanceWindow).__VAUNCH_APPEARANCE_HYDRATED__ = true;
}

export function getSystemDarkMediaQuery(): MediaQueryList | null {
  if (typeof window === "undefined" || typeof window.matchMedia !== "function") {
    return null;
  }
  return window.matchMedia("(prefers-color-scheme: dark)");
}

export function applyAppearanceToCurrentDocument(
  appearance: AppearanceSettingsV2,
  systemIsDark: boolean,
  previewAccentHex?: string | null,
): ApplyAppearanceResult {
  return applyAppearanceToDocument(
    typeof document !== "undefined" ? document : null,
    appearance,
    systemIsDark,
    previewAccentHex,
  );
}

/**
 * 現在の外観設定を document.documentElement の属性・CSS 変数・color-scheme へ即時適用する。
 * Vue 再マウントやレイアウト再生成を起こさず CSS トークンのみ差し替える。
 */
export function applyAppearanceToDocument(
  doc: Document | null,
  appearance: AppearanceSettingsV2,
  systemIsDark: boolean,
  previewAccentHex?: string | null,
): ApplyAppearanceResult {
  const effectiveDark = resolveEffectiveDark(appearance.theme, systemIsDark);
  const effectiveSourceHex =
    (previewAccentHex ? normalizeStoredHexColor(previewAccentHex) : null) ?? appearance.accentColor;
  const accent = resolveThemeAccent(effectiveSourceHex, effectiveDark);

  if (!doc || !doc.documentElement) {
    return { effectiveDark, accent };
  }

  const root = doc.documentElement;
  if (appearance.theme === "light" || appearance.theme === "dark") {
    root.dataset.theme = appearance.theme;
    root.style.colorScheme = appearance.theme;
  } else {
    delete root.dataset.theme;
    root.style.colorScheme = "light dark";
  }

  const colorSchemeMeta = doc.querySelector('meta[name="color-scheme"]');
  if (colorSchemeMeta) {
    colorSchemeMeta.setAttribute(
      "content",
      appearance.theme === "system" ? "light dark" : appearance.theme,
    );
  }

  const homeTokens = HOME_ITEM_SIZE_TOKENS[appearance.homeItemSize];
  const drawerTokens = DRAWER_ITEM_SIZE_TOKENS[appearance.drawerItemSize];
  const radiusTokens = ICON_SHAPE_RADIUS_TOKENS[appearance.iconShape];

  root.dataset.homeSize = appearance.homeItemSize;
  root.dataset.drawerSize = appearance.drawerItemSize;
  root.dataset.iconShape = appearance.iconShape;

  root.style.setProperty("--accent", accent.appliedHex);
  root.style.setProperty("--accent-soft", accent.softRgba);
  root.style.setProperty("--accent-text", accent.onAccentHex);

  root.style.setProperty("--home-label-size", homeTokens.labelSize);
  root.style.setProperty("--home-row-min-height", homeTokens.rowMinHeight);
  root.style.setProperty("--icon-size-home", homeTokens.iconSize);

  root.style.setProperty("--drawer-label-size", drawerTokens.labelSize);
  root.style.setProperty("--drawer-row-min-height", drawerTokens.rowMinHeight);
  root.style.setProperty("--icon-size-drawer", drawerTokens.iconSize);

  root.style.setProperty("--icon-radius-sm", radiusTokens.sm);
  root.style.setProperty("--icon-radius-lg", radiusTokens.lg);

  return { effectiveDark, accent };
}
