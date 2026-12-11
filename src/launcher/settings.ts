import type { LauncherApp } from "../plugins/launcher";

export const SETTINGS_SCHEMA_VERSION = 1;
export const SETTINGS_MIRROR_STORAGE_KEY = "vaunch.settings.mirror.v1";

export type FavoritesAlign = "top" | "center" | "bottom";

export interface FavoriteEntry {
  /** Android ComponentName (flattenToString 形式)。一意識別子。 */
  componentName: string;
  /** 利用不可・アンインストール時に管理画面へ表示するフォールバック名（ログ出力禁止）。 */
  label?: string;
  /** 利用不可時に WebAPK の WEB タグを補助表示するためのフラグ。 */
  isWebApk?: boolean;
}

export interface HomeSettingsV1 {
  favorites: FavoriteEntry[];
  favoritesAlign: FavoritesAlign;
}

export interface VaunchSettingsV1 {
  schemaVersion: 1;
  home: HomeSettingsV1;
}

export type VaunchSettings = VaunchSettingsV1;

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

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function createDefaultSettings(): VaunchSettings {
  return {
    schemaVersion: SETTINGS_SCHEMA_VERSION,
    home: {
      favorites: [],
      favoritesAlign: "bottom",
    },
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

export function cloneSettings(settings: VaunchSettings): VaunchSettings {
  return {
    schemaVersion: settings.schemaVersion,
    home: {
      favorites: settings.home.favorites.map(cloneFavoriteEntry),
      favoritesAlign: settings.home.favoritesAlign,
    },
  };
}

export function areSettingsEquivalent(a: VaunchSettings, b: VaunchSettings): boolean {
  if (a.schemaVersion !== b.schemaVersion) {
    return false;
  }
  if (a.home.favoritesAlign !== b.home.favoritesAlign) {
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
 * 将来スキーマ（v1 -> v2 等）の段階的マイグレーション用エントリポイント。
 */
function migrateRawObjectToCurrent(
  rawObj: Record<string, unknown>,
  sourceVersion: number,
): Record<string, unknown> {
  let current = rawObj;
  let version = sourceVersion;
  while (version < SETTINGS_SCHEMA_VERSION) {
    // 現在は v1 のみ。v2 以降を追加する際はここで 1 段階ずつ移行する。
    version += 1;
    current = {
      ...current,
      schemaVersion: version,
    };
  }
  return current;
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
  }

  const fieldList = Array.from(sanitizedFields);
  return {
    status: fieldList.length > 0 ? "sanitized" : "ok",
    settings: {
      schemaVersion: SETTINGS_SCHEMA_VERSION,
      home: {
        favorites,
        favoritesAlign,
      },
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
