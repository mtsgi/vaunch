import type { IconMaskShape, LauncherApp } from "../plugins/launcher";

export const SETTINGS_SCHEMA_VERSION = 4;
export const SETTINGS_MIRROR_STORAGE_KEY = "vaunch.settings.mirror.v1";

export type FavoritesAlign = "top" | "center" | "bottom";
export type ThemePreference = "system" | "light" | "dark";
export type ItemSizePreset = "small" | "medium" | "large";
export type HomeBackgroundMode = "solid" | "wallpaper";
export type WallpaperTextColorMode = "auto" | "white" | "black";
export type WallpaperOverlayMode = "auto" | "manual";
export type HomeLaunchTargetMode = "auto" | "app" | "disabled";
export type { IconMaskShape };

export const DEFAULT_ACCENT_COLOR = "#42B883";
export const DEFAULT_WALLPAPER_OVERLAY_OPACITY = 30;

export interface FavoriteEntry {
  /** Android ComponentName (flattenToString 形式)。一意識別子。 */
  componentName: string;
  /** 利用不可・アンインストール時に管理画面へ表示するフォールバック名（ログ出力禁止）。 */
  label?: string;
  /** 利用不可時に WebAPK の WEB タグを補助表示するためのフラグ。 */
  isWebApk?: boolean;
}

export type HomeLaunchTarget =
  | { mode: "auto" }
  | { mode: "disabled" }
  | {
      mode: "app";
      /** Android ComponentName (flattenToString 形式)。一意識別子。 */
      componentName: string;
      /** 利用不可・アンインストール時に設定画面へ表示するフォールバック名（ログ出力禁止）。 */
      label?: string;
      /** 利用不可時に WebAPK の WEB タグを補助表示するためのフラグ。 */
      isWebApk?: boolean;
    };

export interface HomeSettingsV1 {
  favorites: FavoriteEntry[];
  favoritesAlign: FavoritesAlign;
}

export interface HomeSettingsV4 extends HomeSettingsV1 {
  clockLaunchTarget: HomeLaunchTarget;
  dateLaunchTarget: HomeLaunchTarget;
}

export interface AppearanceSettingsV2 {
  theme: ThemePreference;
  homeItemSize: ItemSizePreset;
  drawerItemSize: ItemSizePreset;
  iconShape: IconMaskShape;
  /** 正規化済み 6 桁 HEX（#RRGGBB・大文字）。描画時にテーマ別コントラスト補正を行う。 */
  accentColor: string;
}

export interface BackgroundSettingsV3 {
  mode: HomeBackgroundMode;
  wallpaperTextColor: WallpaperTextColorMode;
  wallpaperOverlayMode: WallpaperOverlayMode;
  /** 手動オーバーレイ濃さ（0〜100 の整数）。自動モード・単色モード切替時も保持する。 */
  wallpaperOverlayOpacity: number;
}

export type WallpaperDisplaySettings = Pick<
  BackgroundSettingsV3,
  "wallpaperTextColor" | "wallpaperOverlayMode" | "wallpaperOverlayOpacity"
>;

export interface VaunchSettingsV1 {
  schemaVersion: 1;
  home: HomeSettingsV1;
}

export interface VaunchSettingsV2 {
  schemaVersion: 2;
  home: HomeSettingsV1;
  appearance: AppearanceSettingsV2;
}

export interface VaunchSettingsV3 {
  schemaVersion: 3;
  home: HomeSettingsV1;
  appearance: AppearanceSettingsV2;
  background: BackgroundSettingsV3;
}

export interface VaunchSettingsV4 {
  schemaVersion: 4;
  home: HomeSettingsV4;
  appearance: AppearanceSettingsV2;
  background: BackgroundSettingsV3;
}

export type VaunchSettings = VaunchSettingsV4;

export type SettingsParseStatus = "ok" | "empty" | "sanitized" | "corrupt" | "unsupported_version";

export interface SettingsParseResult {
  status: SettingsParseStatus;
  settings: VaunchSettings;
  detectedVersion: number | null;
  sanitizedFields: string[];
}

export type MirrorLoadStatus = SettingsParseStatus | "storage_error";

export interface MirrorLoadResult {
  status: MirrorLoadStatus;
  settings: VaunchSettings;
  detectedVersion: number | null;
}

export interface ResolvedFavoriteItem {
  entry: FavoriteEntry;
  app: LauncherApp | null;
  available: boolean;
  displayLabel: string;
  packageName: string;
  isWebApk: boolean;
}

const VALID_FAVORITES_ALIGNS = new Set<FavoritesAlign>(["top", "center", "bottom"]);
const VALID_THEME_PREFERENCES = new Set<ThemePreference>(["system", "light", "dark"]);
const VALID_ITEM_SIZE_PRESETS = new Set<ItemSizePreset>(["small", "medium", "large"]);
const VALID_ICON_SHAPES = new Set<IconMaskShape>(["system", "rounded", "circle"]);
const VALID_HOME_BACKGROUND_MODES = new Set<HomeBackgroundMode>(["solid", "wallpaper"]);
const VALID_WALLPAPER_TEXT_COLORS = new Set<WallpaperTextColorMode>(["auto", "white", "black"]);
const VALID_WALLPAPER_OVERLAY_MODES = new Set<WallpaperOverlayMode>(["auto", "manual"]);
const STRICT_HEX_COLOR_RE = /^#[0-9a-fA-F]{6}$/;

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/**
 * 永続化・内部表現向けの厳密な 6 桁 HEX（#RRGGBB）を検証・大文字正規化する。
 */
export function normalizeStoredHexColor(raw: unknown): string | null {
  if (typeof raw !== "string") {
    return null;
  }
  const trimmed = raw.trim();
  if (!STRICT_HEX_COLOR_RE.test(trimmed)) {
    return null;
  }
  return trimmed.toUpperCase();
}

export function normalizeStoredOverlayOpacity(raw: unknown): number | null {
  if (typeof raw !== "number" || !Number.isInteger(raw) || raw < 0 || raw > 100) {
    return null;
  }
  return raw;
}

export function createDefaultHomeLaunchTarget(): HomeLaunchTarget {
  return { mode: "auto" };
}

export function createDefaultAppearanceSettings(): AppearanceSettingsV2 {
  return {
    theme: "system",
    homeItemSize: "medium",
    drawerItemSize: "medium",
    iconShape: "system",
    accentColor: DEFAULT_ACCENT_COLOR,
  };
}

export function createDefaultBackgroundSettings(): BackgroundSettingsV3 {
  return {
    mode: "solid",
    wallpaperTextColor: "auto",
    wallpaperOverlayMode: "auto",
    wallpaperOverlayOpacity: DEFAULT_WALLPAPER_OVERLAY_OPACITY,
  };
}

export function createDefaultSettings(): VaunchSettings {
  return {
    schemaVersion: SETTINGS_SCHEMA_VERSION,
    home: {
      favorites: [],
      favoritesAlign: "bottom",
      clockLaunchTarget: createDefaultHomeLaunchTarget(),
      dateLaunchTarget: createDefaultHomeLaunchTarget(),
    },
    appearance: createDefaultAppearanceSettings(),
    background: createDefaultBackgroundSettings(),
  };
}

export function cloneFavoriteEntry(entry: FavoriteEntry): FavoriteEntry {
  const cloned: FavoriteEntry = {
    componentName: entry.componentName,
  };
  if (entry.label !== undefined) {
    cloned.label = entry.label;
  }
  if (entry.isWebApk !== undefined) {
    cloned.isWebApk = entry.isWebApk;
  }
  return cloned;
}

export function cloneHomeLaunchTarget(target: HomeLaunchTarget): HomeLaunchTarget {
  if (target.mode === "auto") {
    return { mode: "auto" };
  }
  if (target.mode === "disabled") {
    return { mode: "disabled" };
  }
  const cloned: HomeLaunchTarget = {
    mode: "app",
    componentName: target.componentName,
  };
  if (target.label !== undefined) {
    cloned.label = target.label;
  }
  if (target.isWebApk !== undefined) {
    cloned.isWebApk = target.isWebApk;
  }
  return cloned;
}

export function cloneAppearanceSettings(appearance: AppearanceSettingsV2): AppearanceSettingsV2 {
  return {
    theme: appearance.theme,
    homeItemSize: appearance.homeItemSize,
    drawerItemSize: appearance.drawerItemSize,
    iconShape: appearance.iconShape,
    accentColor: appearance.accentColor,
  };
}

export function cloneBackgroundSettings(background: BackgroundSettingsV3): BackgroundSettingsV3 {
  return {
    mode: background.mode,
    wallpaperTextColor: background.wallpaperTextColor,
    wallpaperOverlayMode: background.wallpaperOverlayMode,
    wallpaperOverlayOpacity: background.wallpaperOverlayOpacity,
  };
}

export function cloneSettings(settings: VaunchSettings): VaunchSettings {
  return {
    schemaVersion: settings.schemaVersion,
    home: {
      favorites: settings.home.favorites.map(cloneFavoriteEntry),
      favoritesAlign: settings.home.favoritesAlign,
      clockLaunchTarget: cloneHomeLaunchTarget(settings.home.clockLaunchTarget),
      dateLaunchTarget: cloneHomeLaunchTarget(settings.home.dateLaunchTarget),
    },
    appearance: cloneAppearanceSettings(settings.appearance),
    background: cloneBackgroundSettings(settings.background),
  };
}

export function areHomeLaunchTargetsEquivalent(a: HomeLaunchTarget, b: HomeLaunchTarget): boolean {
  if (a.mode !== b.mode) {
    return false;
  }
  if (a.mode === "app" && b.mode === "app") {
    return a.componentName === b.componentName && a.label === b.label && a.isWebApk === b.isWebApk;
  }
  return true;
}

export function areAppearanceSettingsEquivalent(
  a: AppearanceSettingsV2,
  b: AppearanceSettingsV2,
): boolean {
  return (
    a.theme === b.theme &&
    a.homeItemSize === b.homeItemSize &&
    a.drawerItemSize === b.drawerItemSize &&
    a.iconShape === b.iconShape &&
    a.accentColor === b.accentColor
  );
}

export function isDefaultAppearanceSettings(appearance: AppearanceSettingsV2): boolean {
  return areAppearanceSettingsEquivalent(appearance, createDefaultAppearanceSettings());
}

export function areWallpaperDisplaySettingsEquivalent(
  a: WallpaperDisplaySettings,
  b: WallpaperDisplaySettings,
): boolean {
  return (
    a.wallpaperTextColor === b.wallpaperTextColor &&
    a.wallpaperOverlayMode === b.wallpaperOverlayMode &&
    a.wallpaperOverlayOpacity === b.wallpaperOverlayOpacity
  );
}

export function areBackgroundSettingsEquivalent(
  a: BackgroundSettingsV3,
  b: BackgroundSettingsV3,
): boolean {
  return a.mode === b.mode && areWallpaperDisplaySettingsEquivalent(a, b);
}

export function areSettingsEquivalent(a: VaunchSettings, b: VaunchSettings): boolean {
  if (a.schemaVersion !== b.schemaVersion) {
    return false;
  }
  if (a.home.favoritesAlign !== b.home.favoritesAlign) {
    return false;
  }
  if (!areHomeLaunchTargetsEquivalent(a.home.clockLaunchTarget, b.home.clockLaunchTarget)) {
    return false;
  }
  if (!areHomeLaunchTargetsEquivalent(a.home.dateLaunchTarget, b.home.dateLaunchTarget)) {
    return false;
  }
  if (!areAppearanceSettingsEquivalent(a.appearance, b.appearance)) {
    return false;
  }
  if (!areBackgroundSettingsEquivalent(a.background, b.background)) {
    return false;
  }
  const left = a.home.favorites;
  const right = b.home.favorites;
  if (left.length !== right.length) {
    return false;
  }
  for (let i = 0; i < left.length; i += 1) {
    const l = left[i];
    const r = right[i];
    if (l.componentName !== r.componentName || l.label !== r.label || l.isWebApk !== r.isWebApk) {
      return false;
    }
  }
  return true;
}

export function serializeSettings(settings: VaunchSettings): string {
  return JSON.stringify(settings);
}

/**
 * 段階的マイグレーション（v1 -> v2 -> v3 -> v4）用エントリポイント。
 */
function migrateRawObjectToCurrent(
  rawObj: Record<string, unknown>,
  sourceVersion: number,
): Record<string, unknown> {
  let current = rawObj;
  let version = sourceVersion;
  while (version < SETTINGS_SCHEMA_VERSION) {
    if (version === 1) {
      // v1 -> v2: 外観設定セクションを初期値で補完し、既存の home 設定をそのまま引き継ぐ
      current = {
        ...current,
        schemaVersion: 2,
        appearance: createDefaultAppearanceSettings(),
      };
      version = 2;
      continue;
    }
    if (version === 2) {
      // v2 -> v3: 背景設定セクションを初期値（単色・文字色自動・オーバーレイ自動）で補完し、
      // 既存の home / appearance 設定をそのまま引き継ぐ
      current = {
        ...current,
        schemaVersion: 3,
        background: createDefaultBackgroundSettings(),
      };
      version = 3;
      continue;
    }
    if (version === 3) {
      // v3 -> v4: 時計・日付のタップ動作を初期値（双方とも auto）で補完し、
      // 既存のお気に入り・外観・壁紙設定をそのまま引き継ぐ
      const nextHome = isPlainObject(current.home)
        ? {
            ...current.home,
            clockLaunchTarget: createDefaultHomeLaunchTarget(),
            dateLaunchTarget: createDefaultHomeLaunchTarget(),
          }
        : current.home;
      current = {
        ...current,
        schemaVersion: 4,
        home: nextHome,
      };
      version = 4;
      continue;
    }
    version += 1;
    current = {
      ...current,
      schemaVersion: version,
    };
  }
  return current;
}

function sanitizeHomeLaunchTarget(
  raw: unknown,
  fieldPath: string,
  sanitizedFields: Set<string>,
): HomeLaunchTarget {
  if (!isPlainObject(raw) || typeof raw.mode !== "string") {
    sanitizedFields.add(fieldPath);
    return createDefaultHomeLaunchTarget();
  }
  if (raw.mode === "auto") {
    return { mode: "auto" };
  }
  if (raw.mode === "disabled") {
    return { mode: "disabled" };
  }
  if (raw.mode === "app") {
    if (typeof raw.componentName !== "string") {
      sanitizedFields.add(fieldPath);
      return createDefaultHomeLaunchTarget();
    }
    const componentName = raw.componentName.trim();
    if (componentName.length === 0) {
      sanitizedFields.add(fieldPath);
      return createDefaultHomeLaunchTarget();
    }
    const target: HomeLaunchTarget = {
      mode: "app",
      componentName,
    };
    if (raw.label !== undefined) {
      if (typeof raw.label === "string" && raw.label.trim().length > 0) {
        target.label = raw.label.trim();
      } else {
        sanitizedFields.add(fieldPath);
      }
    }
    if (raw.isWebApk !== undefined) {
      if (typeof raw.isWebApk === "boolean") {
        target.isWebApk = raw.isWebApk;
      } else {
        sanitizedFields.add(fieldPath);
      }
    }
    return target;
  }

  sanitizedFields.add(fieldPath);
  return createDefaultHomeLaunchTarget();
}

/**
 * 永続化された JSON 文字列をパース・移行・フィールド単位サニタイズする。
 * - JSON 破損・ルート型不正・不正 schemaVersion: status="corrupt" で初期値フォールバック
 * - 未知の未来 schemaVersion (> CURRENT): status="unsupported_version" で初期値フォールバック
 *   （呼び出し側は元の永続化データを自動上書きせず保護すること）
 * - 一部フィールド不正・重複 componentName: 該当箇所のみ正規化して status="sanitized" で救済
 */
export function parseAndMigrateSettings(raw: string | null): SettingsParseResult {
  if (raw === null || raw.trim().length === 0) {
    return {
      status: "empty",
      settings: createDefaultSettings(),
      detectedVersion: null,
      sanitizedFields: [],
    };
  }

  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    return {
      status: "corrupt",
      settings: createDefaultSettings(),
      detectedVersion: null,
      sanitizedFields: [],
    };
  }

  if (!isPlainObject(parsed)) {
    return {
      status: "corrupt",
      settings: createDefaultSettings(),
      detectedVersion: null,
      sanitizedFields: [],
    };
  }

  const rawVersion = parsed.schemaVersion;
  if (typeof rawVersion !== "number" || !Number.isInteger(rawVersion) || rawVersion < 1) {
    return {
      status: "corrupt",
      settings: createDefaultSettings(),
      detectedVersion: null,
      sanitizedFields: [],
    };
  }

  if (rawVersion > SETTINGS_SCHEMA_VERSION) {
    return {
      status: "unsupported_version",
      settings: createDefaultSettings(),
      detectedVersion: rawVersion,
      sanitizedFields: [],
    };
  }

  const migrated = migrateRawObjectToCurrent(parsed, rawVersion);
  const sanitizedFields = new Set<string>();
  const defaults = createDefaultSettings();

  let favoritesAlign: FavoritesAlign = defaults.home.favoritesAlign;
  const favorites: FavoriteEntry[] = [];
  let clockLaunchTarget: HomeLaunchTarget = defaults.home.clockLaunchTarget;
  let dateLaunchTarget: HomeLaunchTarget = defaults.home.dateLaunchTarget;

  if (!isPlainObject(migrated.home)) {
    sanitizedFields.add("home");
  } else {
    const rawHome = migrated.home;
    if (
      typeof rawHome.favoritesAlign === "string" &&
      VALID_FAVORITES_ALIGNS.has(rawHome.favoritesAlign as FavoritesAlign)
    ) {
      favoritesAlign = rawHome.favoritesAlign as FavoritesAlign;
    } else {
      sanitizedFields.add("home.favoritesAlign");
    }

    if (!Array.isArray(rawHome.favorites)) {
      sanitizedFields.add("home.favorites");
    } else {
      const seenComponents = new Set<string>();
      for (const item of rawHome.favorites) {
        if (!isPlainObject(item) || typeof item.componentName !== "string") {
          sanitizedFields.add("home.favorites");
          continue;
        }
        const componentName = item.componentName.trim();
        if (componentName.length === 0 || seenComponents.has(componentName)) {
          sanitizedFields.add("home.favorites");
          continue;
        }
        seenComponents.add(componentName);

        const entry: FavoriteEntry = { componentName };
        if (item.label !== undefined) {
          if (typeof item.label === "string" && item.label.trim().length > 0) {
            entry.label = item.label.trim();
          } else {
            sanitizedFields.add("home.favorites");
          }
        }
        if (item.isWebApk !== undefined) {
          if (typeof item.isWebApk === "boolean") {
            entry.isWebApk = item.isWebApk;
          } else {
            sanitizedFields.add("home.favorites");
          }
        }
        favorites.push(entry);
      }
    }

    clockLaunchTarget = sanitizeHomeLaunchTarget(
      rawHome.clockLaunchTarget,
      "home.clockLaunchTarget",
      sanitizedFields,
    );
    dateLaunchTarget = sanitizeHomeLaunchTarget(
      rawHome.dateLaunchTarget,
      "home.dateLaunchTarget",
      sanitizedFields,
    );
  }

  const appearance: AppearanceSettingsV2 = createDefaultAppearanceSettings();
  if (!isPlainObject(migrated.appearance)) {
    sanitizedFields.add("appearance");
  } else {
    const rawAppearance = migrated.appearance;
    if (
      typeof rawAppearance.theme === "string" &&
      VALID_THEME_PREFERENCES.has(rawAppearance.theme as ThemePreference)
    ) {
      appearance.theme = rawAppearance.theme as ThemePreference;
    } else {
      sanitizedFields.add("appearance.theme");
    }

    if (
      typeof rawAppearance.homeItemSize === "string" &&
      VALID_ITEM_SIZE_PRESETS.has(rawAppearance.homeItemSize as ItemSizePreset)
    ) {
      appearance.homeItemSize = rawAppearance.homeItemSize as ItemSizePreset;
    } else {
      sanitizedFields.add("appearance.homeItemSize");
    }

    if (
      typeof rawAppearance.drawerItemSize === "string" &&
      VALID_ITEM_SIZE_PRESETS.has(rawAppearance.drawerItemSize as ItemSizePreset)
    ) {
      appearance.drawerItemSize = rawAppearance.drawerItemSize as ItemSizePreset;
    } else {
      sanitizedFields.add("appearance.drawerItemSize");
    }

    if (
      typeof rawAppearance.iconShape === "string" &&
      VALID_ICON_SHAPES.has(rawAppearance.iconShape as IconMaskShape)
    ) {
      appearance.iconShape = rawAppearance.iconShape as IconMaskShape;
    } else {
      sanitizedFields.add("appearance.iconShape");
    }

    const normalizedAccent = normalizeStoredHexColor(rawAppearance.accentColor);
    if (normalizedAccent !== null) {
      appearance.accentColor = normalizedAccent;
    } else {
      sanitizedFields.add("appearance.accentColor");
    }
  }

  const background: BackgroundSettingsV3 = createDefaultBackgroundSettings();
  if (!isPlainObject(migrated.background)) {
    sanitizedFields.add("background");
  } else {
    const rawBackground = migrated.background;
    if (
      typeof rawBackground.mode === "string" &&
      VALID_HOME_BACKGROUND_MODES.has(rawBackground.mode as HomeBackgroundMode)
    ) {
      background.mode = rawBackground.mode as HomeBackgroundMode;
    } else {
      sanitizedFields.add("background.mode");
    }

    if (
      typeof rawBackground.wallpaperTextColor === "string" &&
      VALID_WALLPAPER_TEXT_COLORS.has(rawBackground.wallpaperTextColor as WallpaperTextColorMode)
    ) {
      background.wallpaperTextColor = rawBackground.wallpaperTextColor as WallpaperTextColorMode;
    } else {
      sanitizedFields.add("background.wallpaperTextColor");
    }

    if (
      typeof rawBackground.wallpaperOverlayMode === "string" &&
      VALID_WALLPAPER_OVERLAY_MODES.has(rawBackground.wallpaperOverlayMode as WallpaperOverlayMode)
    ) {
      background.wallpaperOverlayMode = rawBackground.wallpaperOverlayMode as WallpaperOverlayMode;
    } else {
      sanitizedFields.add("background.wallpaperOverlayMode");
    }

    const normalizedOpacity = normalizeStoredOverlayOpacity(rawBackground.wallpaperOverlayOpacity);
    if (normalizedOpacity !== null) {
      background.wallpaperOverlayOpacity = normalizedOpacity;
    } else {
      sanitizedFields.add("background.wallpaperOverlayOpacity");
    }
  }

  const fieldList = Array.from(sanitizedFields);
  return {
    status: fieldList.length > 0 ? "sanitized" : "ok",
    settings: {
      schemaVersion: SETTINGS_SCHEMA_VERSION,
      home: {
        favorites,
        favoritesAlign,
        clockLaunchTarget,
        dateLaunchTarget,
      },
      appearance,
      background,
    },
    detectedVersion: rawVersion,
    sanitizedFields: fieldList,
  };
}

export function loadSettingsMirror(storage: Storage | null): MirrorLoadResult {
  if (!storage) {
    return {
      status: "storage_error",
      settings: createDefaultSettings(),
      detectedVersion: null,
    };
  }

  let raw: string | null;
  try {
    raw = storage.getItem(SETTINGS_MIRROR_STORAGE_KEY);
  } catch {
    return {
      status: "storage_error",
      settings: createDefaultSettings(),
      detectedVersion: null,
    };
  }

  const parsed = parseAndMigrateSettings(raw);
  return {
    status: parsed.status,
    settings: parsed.settings,
    detectedVersion: parsed.detectedVersion,
  };
}

export function saveSettingsMirror(
  storage: Storage | null,
  settings: VaunchSettings,
): { ok: boolean; error?: unknown } {
  if (!storage) {
    return { ok: false };
  }
  try {
    storage.setItem(SETTINGS_MIRROR_STORAGE_KEY, serializeSettings(settings));
    return { ok: true };
  } catch (error) {
    return { ok: false, error };
  }
}

export function extractPackageNameFromComponent(componentName: string): string {
  const slashIndex = componentName.indexOf("/");
  if (slashIndex > 0) {
    return componentName.slice(0, slashIndex);
  }
  return componentName;
}

export function isFavoriteComponent(settings: VaunchSettings, componentName: string): boolean {
  return settings.home.favorites.some((entry) => entry.componentName === componentName);
}

export function createFavoriteEntryFromApp(app: LauncherApp): FavoriteEntry {
  const entry: FavoriteEntry = {
    componentName: app.componentName,
    label: app.label,
  };
  if (app.isWebApk) {
    entry.isWebApk = true;
  }
  return entry;
}

export function addFavorite(settings: VaunchSettings, entry: FavoriteEntry): VaunchSettings {
  const componentName = entry.componentName.trim();
  if (componentName.length === 0) {
    return settings;
  }
  if (settings.home.favorites.some((item) => item.componentName === componentName)) {
    return settings;
  }
  const normalized: FavoriteEntry = { componentName };
  if (typeof entry.label === "string" && entry.label.trim().length > 0) {
    normalized.label = entry.label.trim();
  }
  if (typeof entry.isWebApk === "boolean") {
    normalized.isWebApk = entry.isWebApk;
  }
  return {
    ...settings,
    home: {
      ...settings.home,
      favorites: [...settings.home.favorites, normalized],
    },
  };
}

export function removeFavorite(settings: VaunchSettings, componentName: string): VaunchSettings {
  const nextFavorites = settings.home.favorites.filter(
    (entry) => entry.componentName !== componentName,
  );
  if (nextFavorites.length === settings.home.favorites.length) {
    return settings;
  }
  return {
    ...settings,
    home: {
      ...settings.home,
      favorites: nextFavorites,
    },
  };
}

export function moveFavorite(
  settings: VaunchSettings,
  index: number,
  direction: "up" | "down",
): VaunchSettings {
  const list = settings.home.favorites;
  if (!Number.isInteger(index) || index < 0 || index >= list.length) {
    return settings;
  }
  const targetIndex = direction === "up" ? index - 1 : index + 1;
  if (targetIndex < 0 || targetIndex >= list.length) {
    return settings;
  }
  const next = list.slice();
  const [moved] = next.splice(index, 1);
  next.splice(targetIndex, 0, moved);
  return {
    ...settings,
    home: {
      ...settings.home,
      favorites: next,
    },
  };
}

/**
 * componentName をキーに適用時点の配列から対象位置を解決して並べ替える。
 * 対象が消失している場合や移動境界に達している場合は安全に無操作とする。
 */
export function moveFavoriteByComponent(
  settings: VaunchSettings,
  componentName: string,
  direction: "up" | "down",
): VaunchSettings {
  const index = settings.home.favorites.findIndex((entry) => entry.componentName === componentName);
  if (index < 0) {
    return settings;
  }
  return moveFavorite(settings, index, direction);
}

export function setFavoritesAlign(settings: VaunchSettings, align: FavoritesAlign): VaunchSettings {
  if (!VALID_FAVORITES_ALIGNS.has(align) || settings.home.favoritesAlign === align) {
    return settings;
  }
  return {
    ...settings,
    home: {
      ...settings.home,
      favoritesAlign: align,
    },
  };
}

export function createHomeLaunchTargetFromApp(app: LauncherApp): HomeLaunchTarget {
  const target: HomeLaunchTarget = {
    mode: "app",
    componentName: app.componentName,
    label: app.label,
  };
  if (app.isWebApk) {
    target.isWebApk = true;
  }
  return target;
}

function normalizeHomeLaunchTargetForMutation(target: HomeLaunchTarget): HomeLaunchTarget | null {
  if (target.mode === "auto") {
    return { mode: "auto" };
  }
  if (target.mode === "disabled") {
    return { mode: "disabled" };
  }
  if (target.mode === "app") {
    const componentName = target.componentName.trim();
    if (componentName.length === 0) {
      return null;
    }
    const normalized: HomeLaunchTarget = {
      mode: "app",
      componentName,
    };
    if (typeof target.label === "string" && target.label.trim().length > 0) {
      normalized.label = target.label.trim();
    }
    if (typeof target.isWebApk === "boolean") {
      normalized.isWebApk = target.isWebApk;
    }
    return normalized;
  }
  return null;
}

export function setClockLaunchTarget(
  settings: VaunchSettings,
  target: HomeLaunchTarget,
): VaunchSettings {
  const normalized = normalizeHomeLaunchTargetForMutation(target);
  if (
    normalized === null ||
    areHomeLaunchTargetsEquivalent(settings.home.clockLaunchTarget, normalized)
  ) {
    return settings;
  }
  return {
    ...settings,
    home: {
      ...settings.home,
      clockLaunchTarget: normalized,
    },
  };
}

export function setDateLaunchTarget(
  settings: VaunchSettings,
  target: HomeLaunchTarget,
): VaunchSettings {
  const normalized = normalizeHomeLaunchTargetForMutation(target);
  if (
    normalized === null ||
    areHomeLaunchTargetsEquivalent(settings.home.dateLaunchTarget, normalized)
  ) {
    return settings;
  }
  return {
    ...settings,
    home: {
      ...settings.home,
      dateLaunchTarget: normalized,
    },
  };
}

export function setThemePreference(
  settings: VaunchSettings,
  theme: ThemePreference,
): VaunchSettings {
  if (!VALID_THEME_PREFERENCES.has(theme) || settings.appearance.theme === theme) {
    return settings;
  }
  return {
    ...settings,
    appearance: {
      ...settings.appearance,
      theme,
    },
  };
}

export function setHomeItemSize(settings: VaunchSettings, size: ItemSizePreset): VaunchSettings {
  if (!VALID_ITEM_SIZE_PRESETS.has(size) || settings.appearance.homeItemSize === size) {
    return settings;
  }
  return {
    ...settings,
    appearance: {
      ...settings.appearance,
      homeItemSize: size,
    },
  };
}

export function setDrawerItemSize(settings: VaunchSettings, size: ItemSizePreset): VaunchSettings {
  if (!VALID_ITEM_SIZE_PRESETS.has(size) || settings.appearance.drawerItemSize === size) {
    return settings;
  }
  return {
    ...settings,
    appearance: {
      ...settings.appearance,
      drawerItemSize: size,
    },
  };
}

export function setIconShape(settings: VaunchSettings, shape: IconMaskShape): VaunchSettings {
  if (!VALID_ICON_SHAPES.has(shape) || settings.appearance.iconShape === shape) {
    return settings;
  }
  return {
    ...settings,
    appearance: {
      ...settings.appearance,
      iconShape: shape,
    },
  };
}

/**
 * 厳密な 6 桁 HEX（#RRGGBB）のみを受け付けて大文字正規化保存する。不正値は無操作とする。
 */
export function setAccentColor(settings: VaunchSettings, rawHex: string): VaunchSettings {
  const normalized = normalizeStoredHexColor(rawHex);
  if (normalized === null || settings.appearance.accentColor === normalized) {
    return settings;
  }
  return {
    ...settings,
    appearance: {
      ...settings.appearance,
      accentColor: normalized,
    },
  };
}

/**
 * お気に入り設定（home）および背景設定（background）を保持したまま、外観設定（appearance）のみを初期値へ戻す。
 */
export function resetAppearanceSettings(settings: VaunchSettings): VaunchSettings {
  if (isDefaultAppearanceSettings(settings.appearance)) {
    return settings;
  }
  return {
    ...settings,
    appearance: createDefaultAppearanceSettings(),
  };
}

/**
 * ホーム画面の背景モード（単色／Android壁紙）を切り替える。
 * 単色へ切り替えても壁紙用の文字色・オーバーレイ設定値は保持し、外観・お気に入り設定には一切触れない。
 */
export function setHomeBackgroundMode(
  settings: VaunchSettings,
  mode: HomeBackgroundMode,
): VaunchSettings {
  if (!VALID_HOME_BACKGROUND_MODES.has(mode) || settings.background.mode === mode) {
    return settings;
  }
  return {
    ...settings,
    background: {
      ...settings.background,
      mode,
    },
  };
}

/**
 * 壁紙の表示設定（文字色・オーバーレイ方式・手動濃さ）をまとめて更新する。
 * 背景モード（solid / wallpaper）・外観設定・お気に入り設定は一切変更しない。
 */
export function setWallpaperDisplaySettings(
  settings: VaunchSettings,
  display: WallpaperDisplaySettings,
): VaunchSettings {
  if (
    !VALID_WALLPAPER_TEXT_COLORS.has(display.wallpaperTextColor) ||
    !VALID_WALLPAPER_OVERLAY_MODES.has(display.wallpaperOverlayMode)
  ) {
    return settings;
  }
  const normalizedOpacity = normalizeStoredOverlayOpacity(display.wallpaperOverlayOpacity);
  if (normalizedOpacity === null) {
    return settings;
  }
  const nextDisplay: WallpaperDisplaySettings = {
    wallpaperTextColor: display.wallpaperTextColor,
    wallpaperOverlayMode: display.wallpaperOverlayMode,
    wallpaperOverlayOpacity: normalizedOpacity,
  };
  if (areWallpaperDisplaySettingsEquivalent(settings.background, nextDisplay)) {
    return settings;
  }
  return {
    ...settings,
    background: {
      ...settings.background,
      ...nextDisplay,
    },
  };
}

/**
 * お気に入り設定と現在のインストール済みアプリ一覧を突き合わせ、
 * 管理画面向けの解決済みリストを生成する（利用不可項目も元の順序で保持する）。
 */
export function resolveFavoriteItems(
  favorites: readonly FavoriteEntry[],
  appByComponent: ReadonlyMap<string, LauncherApp>,
): ResolvedFavoriteItem[] {
  return favorites.map((entry) => {
    const app = appByComponent.get(entry.componentName) ?? null;
    if (app) {
      return {
        entry,
        app,
        available: true,
        displayLabel: app.label,
        packageName: app.packageName,
        isWebApk: app.isWebApk,
      };
    }
    const fallbackPackage = extractPackageNameFromComponent(entry.componentName);
    return {
      entry,
      app: null,
      available: false,
      displayLabel: entry.label ?? fallbackPackage,
      packageName: fallbackPackage,
      isWebApk: entry.isWebApk === true,
    };
  });
}
