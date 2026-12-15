package com.mtsgi.vaunch

import android.content.Context
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 設定永続化バックエンドの抽象化（JVM 単体テストと Android SharedPreferences 実装を分離）。
 */
interface SettingsKeyValueBackend {
    fun getString(key: String): String?
    fun putStringCommit(key: String, value: String): Boolean
}

class SettingsWriteException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

private class SharedPreferencesSettingsBackend(context: Context) : SettingsKeyValueBackend {
    private val prefs = context.applicationContext.getSharedPreferences(
        SettingsStore.PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    override fun getString(key: String): String? {
        return prefs.getString(key, null)
    }

    override fun putStringCommit(key: String, value: String): Boolean {
        // 書き込み失敗（容量不足・I/O エラー等）を確実に検知するため、
        // 単一バックグラウンドスレッド上で同期 commit() の戻り値を確認する。
        return prefs.edit().putString(key, value).commit()
    }
}

/**
 * Vaunch 共通設定のネイティブ正本ストア。
 * - 単一スレッド Executor で読み書きを FIFO 直列化し、並列 I/O による順序逆転を防ぐ。
 * - 将来の #9（テーマ）・#10（壁紙）で MainActivity.onCreate() からも同じ SharedPreferences を参照可能。
 */
class SettingsStore(
    private val backend: SettingsKeyValueBackend,
    private val executor: ExecutorService,
) {
    fun loadRawSync(): String? {
        return backend.getString(KEY_SETTINGS_JSON)
    }

    fun saveRawSync(raw: String): Int {
        if (raw.isBlank()) {
            throw IllegalArgumentException("Settings payload must not be blank.")
        }
        val bytes = raw.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_SETTINGS_BYTES) {
            throw IllegalArgumentException("Settings payload exceeds maximum size ($MAX_SETTINGS_BYTES bytes).")
        }
        val committed = backend.putStringCommit(KEY_SETTINGS_JSON, raw)
        if (!committed) {
            throw SettingsWriteException("SharedPreferences commit() returned false.")
        }
        return bytes
    }

    fun loadRawAsync(
        onSuccess: (String?) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        try {
            executor.execute {
                try {
                    onSuccess(loadRawSync())
                } catch (t: Throwable) {
                    onError(t)
                }
            }
        } catch (t: Throwable) {
            onError(t)
        }
    }

    fun saveRawAsync(
        raw: String,
        onSuccess: (Int) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        try {
            executor.execute {
                try {
                    onSuccess(saveRawSync(raw))
                } catch (t: Throwable) {
                    onError(t)
                }
            }
        } catch (t: Throwable) {
            onError(t)
        }
    }

    companion object {
        const val PREFS_NAME = "vaunch_settings"
        const val KEY_SETTINGS_JSON = "settings_json"
        const val MAX_SETTINGS_BYTES = 512 * 1024
    }
}

/**
 * プロセス内で共有する SettingsStore シングルトン。
 */
object SettingsRepository {
    private val lock = Any()
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "vaunch-settings-io").apply { isDaemon = true }
    }

    @Volatile
    private var instance: SettingsStore? = null

    fun getStore(context: Context): SettingsStore {
        val existing = instance
        if (existing != null) {
            return existing
        }
        return synchronized(lock) {
            instance ?: SettingsStore(
                backend = SharedPreferencesSettingsBackend(context.applicationContext),
                executor = ioExecutor,
            ).also { instance = it }
        }
    }

    /**
     * Application.onCreate() などの早い段階で SharedPreferences の非同期ディスク読込を開始し、
     * MainActivity.onCreate() の同期読込待ちを最小化する。
     */
    fun warmup(context: Context) {
        val appContext = context.applicationContext
        try {
            ioExecutor.execute {
                try {
                    getStore(appContext).loadRawSync()
                } catch (_: Throwable) {
                    // ウォームアップ失敗は起動を阻害しない
                }
            }
        } catch (_: Throwable) {
            // Executor 受付不可時も起動を阻害しない
        }
    }
}
