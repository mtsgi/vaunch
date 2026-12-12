package com.mtsgi.vaunch

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * アイコンのマスク形状。
 * #7 では描画基盤およびキャッシュキーで全形状へ対応し（既定値 SYSTEM）、
 * 設定 UI・永続化は #9（外観カスタマイズ）で追加する。
 */
enum class IconMaskShape(val id: String) {
    SYSTEM("system"),
    ROUNDED("rounded"),
    CIRCLE("circle"),
    ;

    companion object {
        fun fromId(raw: String?): IconMaskShape {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT)
            return entries.firstOrNull { it.id == normalized } ?: SYSTEM
        }
    }
}

data class PackageVersionStamp(
    val versionCode: Long,
    val lastUpdateTime: Long,
)

sealed class PackageVersionLookup {
    data class Found(val stamp: PackageVersionStamp) : PackageVersionLookup()
    data object NotFound : PackageVersionLookup()
    data object Error : PackageVersionLookup()
}

sealed class IconRenderOutcome {
    data class Success(val webpBytes: ByteArray) : IconRenderOutcome()
    data object NotFound : IconRenderOutcome()
    data object Unavailable : IconRenderOutcome()
    data object Error : IconRenderOutcome()
}

enum class IconResolveStatus(val wireValue: String) {
    OK("ok"),
    NOT_FOUND("not_found"),
    UNAVAILABLE("unavailable"),
    ERROR("error"),
    STALE("stale"),
}

enum class IconResolveSource {
    MEMORY_HIT,
    DISK_HIT,
    RENDERED,
    NONE,
}

data class IconResolveResult(
    val status: IconResolveStatus,
    val url: String? = null,
    val source: IconResolveSource = IconResolveSource.NONE,
)

data class IconCacheStats(
    val memoryBytes: Long,
    val memoryEntries: Int,
    val diskBytes: Long,
    val diskEntries: Int,
)

data class IconCacheClearResult(
    val clearedFiles: Int,
    val clearedBytes: Long,
    val newEpoch: Long,
)

data class IconCachePruneResult(
    val prunedFiles: Int,
    val prunedBytes: Long,
    val remainingFiles: Int,
    val remainingBytes: Long,
    val skippedDueToEpochChange: Boolean = false,
)

data class IconCacheTrimResult(
    val evictedBytes: Long,
    val remainingBytes: Long,
    val remainingEntries: Int,
)

object IconCacheKeyBuilder {
    const val TARGET_PX = 128
    const val FORMAT_TAG = "webp90"
    const val RENDER_VERSION = "v1"
    const val VIRTUAL_ROUTE_PREFIX = "/_vaunch_icon_/"
    const val FILE_EXTENSION = ".webp"

    private const val CONTENT_HASH_HEX_LEN = 32
    private const val IDENTITY_HASH_HEX_LEN = 16

    fun extractPackageName(componentName: String): String? {
        val trimmed = componentName.trim()
        val slash = trimmed.indexOf('/')
        if (slash <= 0 || slash >= trimmed.length - 1) {
            return null
        }
        val pkg = trimmed.substring(0, slash)
        return pkg.takeIf { it.isNotBlank() }
    }

    fun computeContentHash(
        componentName: String,
        versionCode: Long,
        lastUpdateTime: Long,
        maskShape: IconMaskShape,
    ): String {
        val payload = "$componentName|$versionCode|$lastUpdateTime|${maskShape.id}|$TARGET_PX|$FORMAT_TAG|$RENDER_VERSION"
        return sha256Hex(payload, CONTENT_HASH_HEX_LEN)
    }

    fun computeComponentHash(componentName: String): String {
        return sha256Hex(componentName, IDENTITY_HASH_HEX_LEN)
    }

    fun computePackageHash(packageName: String): String {
        return sha256Hex(packageName, IDENTITY_HASH_HEX_LEN)
    }

    fun buildVirtualUrl(contentHash: String, cacheEpoch: Long, entryRevision: Long): String {
        return "$VIRTUAL_ROUTE_PREFIX$contentHash$FILE_EXTENSION?g=$cacheEpoch&r=$entryRevision"
    }

    fun isValidContentHash(hash: String): Boolean {
        if (hash.length != CONTENT_HASH_HEX_LEN) {
            return false
        }
        for (ch in hash) {
            if (!((ch in '0'..'9') || (ch in 'a'..'f'))) {
                return false
            }
        }
        return true
    }

    fun isValidIdentityHash(hash: String): Boolean {
        if (hash.length != IDENTITY_HASH_HEX_LEN) {
            return false
        }
        for (ch in hash) {
            if (!((ch in '0'..'9') || (ch in 'a'..'f'))) {
                return false
            }
        }
        return true
    }

    private fun sha256Hex(raw: String, hexLength: Int): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(hexLength)
        for (byte in digest) {
            val v = byte.toInt() and 0xff
            sb.append(HEX_CHARS[v ushr 4])
            if (sb.length >= hexLength) break
            sb.append(HEX_CHARS[v and 0x0f])
            if (sb.length >= hexLength) break
        }
        return sb.toString()
    }

    private val HEX_CHARS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
    )
}

data class IconRouteOrigin(
    val scheme: String,
    val host: String,
    val effectivePort: Int,
)

sealed class IconRouteMatchResult {
    data class Matched(
        val hash: String,
        val requestedEpoch: Long,
        val requestedRevision: Long,
    ) : IconRouteMatchResult()

    data object InvalidIconRoute : IconRouteMatchResult()
    data object NotIconRoute : IconRouteMatchResult()
}

/**
 * 独自アイコン配信ルート (/_vaunch_icon_/<hash32>.webp?g=<epoch>&r=<rev>) の厳密な Origin・メソッド・パス・世代クエリ検証。
 * 意図しないローカルファイルアクセスや別オリジン・パストラバーサル・世代トークン欠落を完全に遮断する。
 */
object IconRouteMatcher {
    private val STRICT_ICON_PATH_REGEX = Regex("^/_vaunch_icon_/([0-9a-f]{32})\\.webp$")
    private val STRICT_VERSION_QUERY_REGEX = Regex("^g=([1-9][0-9]{0,18})&r=([1-9][0-9]{0,18})$")

    fun parseOrigin(rawUrl: String?): IconRouteOrigin? {
        if (rawUrl.isNullOrBlank()) {
            return null
        }
        return try {
            val uri = URI(rawUrl.trim())
            val scheme = uri.scheme?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: return null
            val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() } ?: return null
            if (uri.userInfo != null) {
                return null
            }
            val port = effectivePort(scheme, uri.port)
            IconRouteOrigin(scheme = scheme, host = host, effectivePort = port)
        } catch (_: Exception) {
            null
        }
    }

    fun effectivePort(scheme: String?, explicitPort: Int): Int {
        if (explicitPort >= 0) {
            return explicitPort
        }
        return when (scheme?.lowercase(Locale.ROOT)) {
            "https" -> 443
            "http" -> 80
            else -> -1
        }
    }

    fun match(
        expectedOrigin: IconRouteOrigin?,
        method: String?,
        isForMainFrame: Boolean,
        requestScheme: String?,
        requestHost: String?,
        requestPort: Int,
        requestUserInfo: String?,
        encodedPath: String?,
        encodedQuery: String?,
    ): IconRouteMatchResult {
        if (expectedOrigin == null || encodedPath == null) {
            return IconRouteMatchResult.NotIconRoute
        }
        if (requestUserInfo != null) {
            return IconRouteMatchResult.NotIconRoute
        }
        val scheme = requestScheme?.lowercase(Locale.ROOT) ?: return IconRouteMatchResult.NotIconRoute
        val host = requestHost?.lowercase(Locale.ROOT) ?: return IconRouteMatchResult.NotIconRoute
        if (scheme != expectedOrigin.scheme || host != expectedOrigin.host) {
            return IconRouteMatchResult.NotIconRoute
        }
        if (effectivePort(scheme, requestPort) != expectedOrigin.effectivePort) {
            return IconRouteMatchResult.NotIconRoute
        }

        if (!encodedPath.startsWith(IconCacheKeyBuilder.VIRTUAL_ROUTE_PREFIX)) {
            return IconRouteMatchResult.NotIconRoute
        }

        // アプリ同一 Origin の /_vaunch_icon_/ 配下は常に独自ルート側で処理し、
        // 不正メソッド・メインフレーム遷移・パストラバーサル・不正世代クエリは 404 で遮断して Capacitor 側へ流さない。
        if (isForMainFrame || !method.equals("GET", ignoreCase = true)) {
            return IconRouteMatchResult.InvalidIconRoute
        }

        val pathMatch = STRICT_ICON_PATH_REGEX.matchEntire(encodedPath)
            ?: return IconRouteMatchResult.InvalidIconRoute
        val hash = pathMatch.groupValues[1]
        if (!IconCacheKeyBuilder.isValidContentHash(hash)) {
            return IconRouteMatchResult.InvalidIconRoute
        }

        val queryMatch = encodedQuery?.let { STRICT_VERSION_QUERY_REGEX.matchEntire(it) }
            ?: return IconRouteMatchResult.InvalidIconRoute
        val requestedEpoch = queryMatch.groupValues[1].toLongOrNull()
            ?: return IconRouteMatchResult.InvalidIconRoute
        val requestedRevision = queryMatch.groupValues[2].toLongOrNull()
            ?: return IconRouteMatchResult.InvalidIconRoute

        return IconRouteMatchResult.Matched(
            hash = hash,
            requestedEpoch = requestedEpoch,
            requestedRevision = requestedRevision,
        )
    }
}

/**
 * 不完全・破損した WebP バイナリを WebView へ配信しないための RIFF/WEBP ヘッダおよびサイズ検証。
 */
object WebpValidator {
    fun isValidWebp(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size < 12) {
            return false
        }
        // "RIFF"
        if (bytes[0] != 0x52.toByte() || bytes[1] != 0x49.toByte() || bytes[2] != 0x46.toByte() || bytes[3] != 0x46.toByte()) {
            return false
        }
        // "WEBP"
        if (bytes[8] != 0x57.toByte() || bytes[9] != 0x45.toByte() || bytes[10] != 0x42.toByte() || bytes[11] != 0x50.toByte()) {
            return false
        }
        val riffChunkSize = (bytes[4].toLong() and 0xffL) or
            ((bytes[5].toLong() and 0xffL) shl 8) or
            ((bytes[6].toLong() and 0xffL) shl 16) or
            ((bytes[7].toLong() and 0xffL) shl 24)
        return riffChunkSize >= 4L && bytes.size.toLong() >= riffChunkSize + 8L
    }
}

/**
 * 同一ディレクトリ内での原子的リネームの抽象化（JVM 単体テストでリネーム失敗を再現可能にする）。
 */
interface AtomicFileMover {
    fun moveAtomically(source: File, destination: File): Boolean
}

object DefaultAtomicFileMover : AtomicFileMover {
    override fun moveAtomically(source: File, destination: File): Boolean {
        // Android / Linux 同一ファイルシステム上の renameTo() は原子的 rename(2) を実行する。
        // 失敗しても完成ファイルへ直接上書きせず、呼び出し側で一時ファイルを破棄して安全に失敗させる。
        return source.renameTo(destination)
    }
}

/**
 * エンコード済み WebP バイト列を保持するスレッドセーフな L1 LRU メモリキャッシュ。
 */
class ByteArrayLruCache(
    val maxSizeBytes: Int,
) {
    private val map = LinkedHashMap<String, ByteArray>(32, 0.75f, true)
    private var currentBytes: Int = 0

    @Synchronized
    fun get(key: String): ByteArray? = map[key]

    @Synchronized
    fun put(key: String, bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size > maxSizeBytes) {
            remove(key)
            return
        }
        val previous = map.put(key, bytes)
        if (previous != null) {
            currentBytes -= previous.size
        }
        currentBytes += bytes.size
        trimToSizeLocked(maxSizeBytes)
    }

    @Synchronized
    fun remove(key: String) {
        val removed = map.remove(key)
        if (removed != null) {
            currentBytes -= removed.size
        }
    }

    @Synchronized
    fun removeAll(keys: Collection<String>) {
        for (key in keys) {
            remove(key)
        }
    }

    @Synchronized
    fun trimToSize(targetBytes: Int): IconCacheTrimResult {
        val before = currentBytes
        trimToSizeLocked(targetBytes.coerceAtLeast(0))
        val evicted = (before - currentBytes).coerceAtLeast(0).toLong()
        return IconCacheTrimResult(
            evictedBytes = evicted,
            remainingBytes = currentBytes.toLong(),
            remainingEntries = map.size,
        )
    }

    @Synchronized
    fun evictAll(): IconCacheTrimResult {
        val before = currentBytes.toLong()
        map.clear()
        currentBytes = 0
        return IconCacheTrimResult(
            evictedBytes = before,
            remainingBytes = 0L,
            remainingEntries = 0,
        )
    }

    @Synchronized
    fun sizeBytes(): Long = currentBytes.toLong()

    @Synchronized
    fun entryCount(): Int = map.size

    private fun trimToSizeLocked(limitBytes: Int) {
        val iterator = map.entries.iterator()
        while (currentBytes > limitBytes && iterator.hasNext()) {
            val oldest = iterator.next()
            currentBytes -= oldest.value.size
            iterator.remove()
        }
        if (map.isEmpty()) {
            currentBytes = 0
        }
    }
}

data class DiskIndexEntry(
    val hash: String,
    val componentHash: String,
    val packageHash: String,
    val maskShapeId: String,
    val sizeBytes: Long,
    val lastAccessMs: Long,
    val entryRevision: Long,
)

data class VerifiedDiskHit(
    val bytes: ByteArray,
    val entryRevision: Long,
)

sealed class DiskCommitResult {
    data class Committed(
        val entryRevision: Long,
        val replacedHashes: List<String>,
        val evictedHashes: List<String>,
    ) : DiskCommitResult()

    data object RenameFailed : DiskCommitResult()
}

data class DiskStats(
    val fileCount: Int,
    val totalBytes: Long,
)

/**
 * L2 ディスクキャッシュ＋軽量永続インデックス (index.v1)。
 * - パッケージ名やコンポーネント名の生文字列は一切保存しない（SHA-256 ハッシュのみ）。
 * - すべての書き込みは一時ファイルへの書込＋原子的リネームのみで行い、リネーム失敗時は直接上書きしない。
 * - 呼び出し元 (IconCacheCoordinator) のロック下で構造変更を行う前提で設計する。
 */
class IconDiskCacheStore(
    private val directory: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val lowWatermarkRatio: Double = DEFAULT_LOW_WATERMARK_RATIO,
    private val touchThrottleMs: Long = DEFAULT_TOUCH_THROTTLE_MS,
    private val mover: AtomicFileMover = DefaultAtomicFileMover,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val indexFile = File(directory, INDEX_FILE_NAME)
    private val tempSeq = AtomicLong(0L)

    private var loaded: Boolean = false
    private val entries = LinkedHashMap<String, DiskIndexEntry>()

    var globalCacheEpoch: Long = 1L
        private set

    private var nextEntryRevision: Long = 1L

    var recoveredFromCorruptionCount: Int = 0
        private set

    fun ensureLoaded() {
        if (loaded) {
            return
        }
        loaded = true
        if (!directory.exists()) {
            directory.mkdirs()
        }
        loadOrRecoverIndex()
    }

    fun getEntry(hash: String): DiskIndexEntry? {
        ensureLoaded()
        return entries[hash]
    }

    /**
     * ディスク I/O を伴わずに、ロード済みインデックス内で消失コンポーネントに属するハッシュだけを抽出する。
     */
    fun hashesNotInActiveComponentsIfLoaded(activeComponentHashes: Set<String>): List<String> {
        if (!loaded || entries.isEmpty()) {
            return emptyList()
        }
        val removed = mutableListOf<String>()
        for ((hash, entry) in entries) {
            if (entry.componentHash !in activeComponentHashes) {
                removed.add(hash)
            }
        }
        return removed
    }

    /**
     * ディスク I/O を伴わずに、ロード済みインデックス内で対象パッケージハッシュ群に属するハッシュだけを抽出する。
     */
    fun hashesForPackageHashesIfLoaded(packageHashes: Set<String>): List<String> {
        if (!loaded || entries.isEmpty() || packageHashes.isEmpty()) {
            return emptyList()
        }
        val matched = mutableListOf<String>()
        for ((hash, entry) in entries) {
            if (entry.packageHash in packageHashes) {
                matched.add(hash)
            }
        }
        return matched
    }

    /**
     * ロック外で呼び出し可能な一時ファイル書き込み。
     * WebP ヘッダと書き込みバイト長を検証し、失敗時は一時ファイルを削除して null を返す。
     */
    fun writeTempFile(hash: String, bytes: ByteArray): File? {
        if (!IconCacheKeyBuilder.isValidContentHash(hash) || !WebpValidator.isValidWebp(bytes)) {
            return null
        }
        if (!directory.exists() && !directory.mkdirs() && !directory.exists()) {
            return null
        }
        val tmpFile = File(directory, "$TEMP_PREFIX$hash-${tempSeq.incrementAndGet()}$TEMP_SUFFIX")
        return try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
            if (tmpFile.length() != bytes.size.toLong()) {
                tmpFile.delete()
                null
            } else {
                tmpFile
            }
        } catch (_: IOException) {
            tmpFile.delete()
            null
        } catch (_: SecurityException) {
            tmpFile.delete()
            null
        }
    }

    /**
     * 作成済み一時ファイルを原子的リネームで確定し、永続インデックス更新・旧バージョン置換・LRU スイープを行う。
     * リネーム失敗時は完成ファイルへ直接上書きせず一時ファイルを破棄して RenameFailed を返す。
     */
    fun commitTempFile(
        tmpFile: File,
        hash: String,
        componentHash: String,
        packageHash: String,
        maskShape: IconMaskShape,
        bytesSize: Long,
        nowMs: Long = clockMs(),
    ): DiskCommitResult {
        ensureLoaded()
        if (!IconCacheKeyBuilder.isValidContentHash(hash) || bytesSize <= 0L || !tmpFile.exists()) {
            tmpFile.delete()
            return DiskCommitResult.RenameFailed
        }

        val targetFile = fileForHash(hash)
        val moved = try {
            mover.moveAtomically(tmpFile, targetFile)
        } catch (_: Exception) {
            false
        }
        if (!moved) {
            tmpFile.delete()
            return DiskCommitResult.RenameFailed
        }

        val rev = nextEntryRevision++
        val replacedHashes = mutableListOf<String>()
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            val (existingHash, existingEntry) = iter.next()
            if (
                existingHash != hash &&
                existingEntry.componentHash == componentHash &&
                existingEntry.maskShapeId == maskShape.id
            ) {
                fileForHash(existingHash).delete()
                iter.remove()
                replacedHashes.add(existingHash)
            }
        }

        entries[hash] = DiskIndexEntry(
            hash = hash,
            componentHash = componentHash,
            packageHash = packageHash,
            maskShapeId = maskShape.id,
            sizeBytes = bytesSize,
            lastAccessMs = nowMs.coerceAtLeast(1L),
            entryRevision = rev,
        )

        val evictedHashes = evictLruIfNeeded(protectedHash = hash)
        persistIndexAtomically()
        return DiskCommitResult.Committed(
            entryRevision = rev,
            replacedHashes = replacedHashes,
            evictedHashes = evictedHashes,
        )
    }

    fun recordAccess(hash: String, nowMs: Long = clockMs()) {
        ensureLoaded()
        val entry = entries[hash] ?: return
        val safeNow = nowMs.coerceAtLeast(entry.lastAccessMs)
        val elapsed = safeNow - entry.lastAccessMs
        if (elapsed >= touchThrottleMs) {
            entries[hash] = entry.copy(lastAccessMs = safeNow)
            fileForHash(hash).setLastModified(safeNow)
            persistIndexAtomically()
        } else if (safeNow > entry.lastAccessMs) {
            entries[hash] = entry.copy(lastAccessMs = safeNow)
        }
    }

    /**
     * インデックスに登録済みのファイルのみを読み込み、サイズ一致と WebP マジック検証を通過したバイト列だけを返す。
     * 外部削除やファイル破損を検知した場合は破損ファイルとインデックスを掃除して null を返す。
     */
    fun readVerifiedBytes(hash: String, nowMs: Long = clockMs()): VerifiedDiskHit? {
        ensureLoaded()
        if (!IconCacheKeyBuilder.isValidContentHash(hash)) {
            return null
        }
        val entry = entries[hash] ?: return null
        val file = fileForHash(hash)
        if (!file.isFile) {
            entries.remove(hash)
            persistIndexAtomically()
            return null
        }

        val bytes = try {
            file.readBytes()
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }

        if (bytes == null || bytes.size.toLong() != entry.sizeBytes || !WebpValidator.isValidWebp(bytes)) {
            file.delete()
            entries.remove(hash)
            persistIndexAtomically()
            return null
        }

        recordAccess(hash, nowMs)
        val updatedEntry = entries[hash] ?: entry
        return VerifiedDiskHit(bytes = bytes, entryRevision = updatedEntry.entryRevision)
    }

    fun deleteByPackageHashes(packageHashes: Set<String>): List<String> {
        return deleteByPackageHashesMatching(packageHashes) { _, _ -> true }
    }

    /**
     * 対象パッケージハッシュに属するエントリのうち、shouldDelete(hash, entry) が true のものだけを削除する。
     * 遅延した L2 削除が最新世代キャッシュを誤削除しないための世代フィルタ付き削除に使用する。
     */
    fun deleteByPackageHashesMatching(
        packageHashes: Set<String>,
        shouldDelete: (hash: String, entry: DiskIndexEntry) -> Boolean,
    ): List<String> {
        ensureLoaded()
        if (packageHashes.isEmpty()) {
            return emptyList()
        }
        val removed = mutableListOf<String>()
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            val (hash, entry) = iter.next()
            if (entry.packageHash in packageHashes && shouldDelete(hash, entry)) {
                fileForHash(hash).delete()
                iter.remove()
                removed.add(hash)
            }
        }
        if (removed.isNotEmpty()) {
            persistIndexAtomically()
        }
        return removed
    }

    fun deleteByComponentHash(componentHash: String): List<String> {
        ensureLoaded()
        val removed = mutableListOf<String>()
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            val (hash, entry) = iter.next()
            if (entry.componentHash == componentHash) {
                fileForHash(hash).delete()
                iter.remove()
                removed.add(hash)
            }
        }
        if (removed.isNotEmpty()) {
            persistIndexAtomically()
        }
        return removed
    }

    /**
     * 正常なアプリ一覧取得後にのみ呼び出し、消失アプリ・旧回復エントリ・未インデックス .webp ファイルを掃除する。
     * 進行中ワーカーが書き込み中の .tmp-* ファイルには触れない。
     */
    fun pruneByActiveComponentHashes(activeComponentHashes: Set<String>): Pair<List<String>, IconCachePruneResult> {
        ensureLoaded()
        val removedHashes = mutableListOf<String>()
        var prunedFiles = 0
        var prunedBytes = 0L

        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            val (hash, entry) = iter.next()
            if (entry.componentHash !in activeComponentHashes) {
                val file = fileForHash(hash)
                val size = if (file.isFile) file.length() else entry.sizeBytes
                if (file.delete() || !file.exists()) {
                    prunedFiles += 1
                    prunedBytes += size
                }
                iter.remove()
                removedHashes.add(hash)
            }
        }

        // 未インデックスの孤立 .webp ファイルも掃除する（.tmp-* と index.v1 は除外）
        val filesInDir = directory.listFiles()
        if (filesInDir != null) {
            for (file in filesInDir) {
                if (!file.isFile) continue
                val name = file.name
                if (!name.endsWith(IconCacheKeyBuilder.FILE_EXTENSION)) continue
                val stem = name.removeSuffix(IconCacheKeyBuilder.FILE_EXTENSION)
                if (stem !in entries) {
                    val size = file.length()
                    if (file.delete()) {
                        prunedFiles += 1
                        prunedBytes += size
                    }
                }
            }
        }

        if (removedHashes.isNotEmpty() || prunedFiles > 0) {
            persistIndexAtomically()
        }
        val currentStats = stats()
        return removedHashes to IconCachePruneResult(
            prunedFiles = prunedFiles,
            prunedBytes = prunedBytes,
            remainingFiles = currentStats.fileCount,
            remainingBytes = currentStats.totalBytes,
        )
    }

    /**
     * ディスクキャッシュとインデックスを全削除し、globalCacheEpoch を進めて WebView キャッシュと整合させる。
     * 進行中ワーカーが書き込み中の .tmp-* ファイルは消さない（各ワーカーが世代不一致で自己破棄する）。
     */
    fun clearAll(): IconCacheClearResult {
        ensureLoaded()
        globalCacheEpoch += 1L
        var clearedFiles = 0
        var clearedBytes = 0L

        val knownHashes = entries.keys.toList()
        for (hash in knownHashes) {
            val entry = entries.remove(hash)
            val file = fileForHash(hash)
            val size = if (file.isFile) file.length() else (entry?.sizeBytes ?: 0L)
            if (file.delete()) {
                clearedFiles += 1
                clearedBytes += size
            }
        }

        val filesInDir = directory.listFiles()
        if (filesInDir != null) {
            for (file in filesInDir) {
                if (!file.isFile) continue
                val name = file.name
                if (name == INDEX_FILE_NAME || name.startsWith(TEMP_PREFIX)) continue
                val size = file.length()
                if (file.delete()) {
                    clearedFiles += 1
                    clearedBytes += size
                }
            }
        }

        persistIndexAtomically()
        return IconCacheClearResult(
            clearedFiles = clearedFiles,
            clearedBytes = clearedBytes,
            newEpoch = globalCacheEpoch,
        )
    }

    fun stats(): DiskStats {
        ensureLoaded()
        var totalBytes = 0L
        for (entry in entries.values) {
            totalBytes += entry.sizeBytes
        }
        return DiskStats(fileCount = entries.size, totalBytes = totalBytes)
    }

    private fun fileForHash(hash: String): File {
        return File(directory, "$hash${IconCacheKeyBuilder.FILE_EXTENSION}")
    }

    private fun evictLruIfNeeded(protectedHash: String? = null): List<String> {
        var totalBytes = entries.values.sumOf { it.sizeBytes }
        var totalCount = entries.size
        if (totalBytes <= maxBytes && totalCount <= maxEntries) {
            return emptyList()
        }

        val targetBytes = (maxBytes * lowWatermarkRatio).toLong().coerceAtLeast(1L)
        val targetEntries = (maxEntries * lowWatermarkRatio).toInt().coerceAtLeast(1)
        val ordered = entries.values
            .sortedWith(compareBy<DiskIndexEntry> { it.lastAccessMs }.thenBy { it.entryRevision })

        val evicted = mutableListOf<String>()
        for (candidate in ordered) {
            if (totalBytes <= targetBytes && totalCount <= targetEntries) {
                break
            }
            if (candidate.hash == protectedHash) {
                continue
            }
            fileForHash(candidate.hash).delete()
            entries.remove(candidate.hash)
            totalBytes -= candidate.sizeBytes
            totalCount -= 1
            evicted.add(candidate.hash)
        }
        return evicted
    }

    private fun loadOrRecoverIndex() {
        // 起動直後のロード時点で残存する前回クラッシュ由来の .tmp-* のみを掃除する
        cleanupStaleTempFilesOnStartup()

        if (!indexFile.isFile) {
            // 初回起動または index.v1 欠損: ディレクトリに既存 .webp があれば安全に再構築する
            val existingWebps = listValidWebpFiles()
            if (existingWebps.isNotEmpty()) {
                recoverFromCorruptIndex(existingWebps)
            }
            return
        }

        val lines = try {
            indexFile.readLines(Charsets.UTF_8)
        } catch (_: IOException) {
            recoverFromCorruptIndex(listValidWebpFiles())
            return
        } catch (_: SecurityException) {
            recoverFromCorruptIndex(listValidWebpFiles())
            return
        }

        if (lines.isEmpty()) {
            recoverFromCorruptIndex(listValidWebpFiles())
            return
        }

        val headerParts = lines[0].split('\t')
        if (
            headerParts.size != 4 ||
            headerParts[0] != INDEX_MAGIC ||
            headerParts[1] != INDEX_VERSION_STR
        ) {
            recoverFromCorruptIndex(listValidWebpFiles())
            return
        }
        val parsedEpoch = headerParts[2].toLongOrNull()
        val parsedNextRev = headerParts[3].toLongOrNull()
        if (parsedEpoch == null || parsedEpoch < 1L || parsedNextRev == null || parsedNextRev < 1L) {
            recoverFromCorruptIndex(listValidWebpFiles())
            return
        }

        globalCacheEpoch = parsedEpoch
        nextEntryRevision = parsedNextRev

        var sawCorruptLine = false
        var maxSeenRev = 0L
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isBlank()) continue
            val parts = line.split('\t')
            if (parts.size != 7) {
                sawCorruptLine = true
                continue
            }
            val hash = parts[0]
            val compHash = parts[1]
            val pkgHash = parts[2]
            val maskId = parts[3]
            val sizeBytes = parts[4].toLongOrNull()
            val lastAccessMs = parts[5].toLongOrNull()
            val entryRev = parts[6].toLongOrNull()

            val compValid = compHash == UNKNOWN_SENTINEL || IconCacheKeyBuilder.isValidIdentityHash(compHash)
            val pkgValid = pkgHash == UNKNOWN_SENTINEL || IconCacheKeyBuilder.isValidIdentityHash(pkgHash)
            val maskValid = maskId == UNKNOWN_SENTINEL || IconMaskShape.entries.any { it.id == maskId }

            if (
                !IconCacheKeyBuilder.isValidContentHash(hash) ||
                !compValid ||
                !pkgValid ||
                !maskValid ||
                sizeBytes == null || sizeBytes <= 0L ||
                lastAccessMs == null || lastAccessMs < 0L ||
                entryRev == null || entryRev <= 0L
            ) {
                sawCorruptLine = true
                continue
            }

            entries[hash] = DiskIndexEntry(
                hash = hash,
                componentHash = compHash,
                packageHash = pkgHash,
                maskShapeId = maskId,
                sizeBytes = sizeBytes,
                lastAccessMs = lastAccessMs,
                entryRevision = entryRev,
            )
            if (entryRev > maxSeenRev) {
                maxSeenRev = entryRev
            }
        }

        if (nextEntryRevision <= maxSeenRev) {
            nextEntryRevision = maxSeenRev + 1L
            sawCorruptLine = true
        }

        if (sawCorruptLine) {
            recoveredFromCorruptionCount += 1
            evictLruIfNeeded()
            persistIndexAtomically()
        }
    }

    private fun recoverFromCorruptIndex(existingWebpFiles: List<File>) {
        recoveredFromCorruptionCount += 1
        entries.clear()
        // 破損復旧時はエポックを確実に進めて古い WebView キャッシュとの衝突を防ぐ
        globalCacheEpoch = maxOf(globalCacheEpoch + 1L, clockMs().coerceAtLeast(2L))
        nextEntryRevision = maxOf(nextEntryRevision, 1L)

        for (file in existingWebpFiles) {
            val hash = file.name.removeSuffix(IconCacheKeyBuilder.FILE_EXTENSION)
            val length = file.length()
            if (length <= 0L) {
                file.delete()
                continue
            }
            entries[hash] = DiskIndexEntry(
                hash = hash,
                componentHash = UNKNOWN_SENTINEL,
                packageHash = UNKNOWN_SENTINEL,
                maskShapeId = UNKNOWN_SENTINEL,
                sizeBytes = length,
                lastAccessMs = file.lastModified().coerceAtLeast(1L),
                entryRevision = nextEntryRevision++,
            )
        }
        evictLruIfNeeded()
        persistIndexAtomically()
    }

    private fun cleanupStaleTempFilesOnStartup() {
        val files = directory.listFiles() ?: return
        for (file in files) {
            if (file.isFile && file.name.startsWith(TEMP_PREFIX)) {
                file.delete()
            }
        }
    }

    private fun listValidWebpFiles(): List<File> {
        val files = directory.listFiles() ?: return emptyList()
        val valid = mutableListOf<File>()
        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            if (name == INDEX_FILE_NAME || name.startsWith(TEMP_PREFIX)) continue
            if (name.endsWith(IconCacheKeyBuilder.FILE_EXTENSION)) {
                val stem = name.removeSuffix(IconCacheKeyBuilder.FILE_EXTENSION)
                if (IconCacheKeyBuilder.isValidContentHash(stem)) {
                    valid.add(file)
                    continue
                }
            }
            // 不明なゴミファイルは削除
            file.delete()
        }
        return valid
    }

    private fun persistIndexAtomically(): Boolean {
        if (!directory.exists() && !directory.mkdirs() && !directory.exists()) {
            return false
        }
        val content = buildString(128 + entries.size * 80) {
            append(INDEX_MAGIC)
            append('\t')
            append(INDEX_VERSION_STR)
            append('\t')
            append(globalCacheEpoch)
            append('\t')
            append(nextEntryRevision)
            append('\n')
            for (entry in entries.values) {
                append(entry.hash).append('\t')
                append(entry.componentHash).append('\t')
                append(entry.packageHash).append('\t')
                append(entry.maskShapeId).append('\t')
                append(entry.sizeBytes).append('\t')
                append(entry.lastAccessMs).append('\t')
                append(entry.entryRevision).append('\n')
            }
        }
        val bytes = content.toByteArray(Charsets.UTF_8)
        val tmpIndex = File(directory, "${TEMP_PREFIX}index-${tempSeq.incrementAndGet()}$TEMP_SUFFIX")
        return try {
            FileOutputStream(tmpIndex).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
            if (tmpIndex.length() != bytes.size.toLong()) {
                tmpIndex.delete()
                return false
            }
            val moved = mover.moveAtomically(tmpIndex, indexFile)
            if (!moved) {
                tmpIndex.delete()
            }
            moved
        } catch (_: Exception) {
            tmpIndex.delete()
            false
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 8L * 1024L * 1024L
        const val DEFAULT_MAX_ENTRIES = 500
        const val DEFAULT_LOW_WATERMARK_RATIO = 0.80
        const val DEFAULT_TOUCH_THROTTLE_MS = 60L * 60L * 1000L
        const val INDEX_FILE_NAME = "index.v1"
        private const val INDEX_MAGIC = "VAUNCH_ICON_INDEX"
        private const val INDEX_VERSION_STR = "1"
        private const val UNKNOWN_SENTINEL = "-"
        private const val TEMP_PREFIX = ".tmp-"
        private const val TEMP_SUFFIX = ".part"
    }
}

/**
 * バッチ受付時点の世代スナップショット。
 * 複数件バッチの全コンポーネントおよびワーカーキュー待機中のバッチ全体で共有し、
 * clearAll・バージョン無効化・パッケージ無効化・孤立キャッシュ削除より前のバッチが
 * 処理途中や待機後に古いキャッシュを復活させないことを保証する。
 */
data class IconBatchSnapshot(
    val globalCacheEpoch: Long,
    val clearSeq: Long,
    val versionEpoch: Long,
    val activeListEpoch: Long,
    val packageGenerations: Map<String, Long>,
)

/**
 * 2 段階パッケージ無効化 (beginInvalidatePackages -> completeInvalidatePackagesDisk) の調停トークン。
 * 遅延した L2 ディスク削除が、削除完了前に再生成された最新世代キャッシュを誤削除しないよう
 * パッケージハッシュごとの目標世代と clearSeq を保持する。
 */
data class PackageInvalidationToken(
    val targetGenByPackageHash: Map<String, Long>,
    val clearSeq: Long,
) {
    fun isEmpty(): Boolean = targetGenByPackageHash.isEmpty()
}

/**
 * Kotlin 側アイコンキャッシュの世代管理・競合制御・L1/L2 調停コア。
 *
 * - 重い処理（PackageInfo 参照・Drawable 描画・WebP エンコード・一時ファイル書込）はロック外で並列実行。
 * - 最終コミット・削除・無効化・孤立掃除は単一ロック内でバッチ世代スナップショットを検証しつつ直列化し、
 *   キャッシュ削除や無効化・一覧更新より前に受け付けたバッチによるキャッシュ復活・書き戻しを完全に防止する。
 * - パッケージ単位の 2 段階無効化では、L2 削除完了前であっても旧世代エントリの再利用・配信を遮断し、
 *   かつ L2 削除より先に最新世代アイコンが生成された場合は最新ファイルを保護する。
 */
class IconCacheCoordinator(
    private val diskStore: IconDiskCacheStore,
    private val memoryCache: ByteArrayLruCache,
    private val versionProvider: (packageName: String) -> PackageVersionLookup,
    private val iconRenderer: (componentName: String, maskShape: IconMaskShape) -> IconRenderOutcome,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val stateLock = Any()

    private var versionEpoch: Long = 1L
    private var clearSeq: Long = 0L
    private var activeClears: Int = 0
    private val packageGenerations = HashMap<String, Long>()
    private val minValidPackageGenByPkgHash = HashMap<String, Long>()
    private val entryPackageGenByHash = HashMap<String, Long>()
    private val packageVersionCache = HashMap<String, PackageVersionStamp>()
    private var activeListEpoch: Long = 0L
    private var lastAuthoritativeChangeSeq: Long = -1L
    private var lastAuthoritativeQueryOrderSeq: Long = -1L
    private var lastAuthoritativeComponentHashes: Set<String>? = null
    private val componentAddedAtEpoch = HashMap<String, Long>()

    fun currentGlobalEpoch(): Long {
        synchronized(stateLock) {
            diskStore.ensureLoaded()
            return diskStore.globalCacheEpoch
        }
    }

    fun currentClearSeq(): Long {
        synchronized(stateLock) {
            return clearSeq
        }
    }

    /**
     * バッチ受付時点（ワーカースレッドキュー投入前）の世代情報をキャプチャする。
     */
    fun captureBatchSnapshot(componentNames: Collection<String>): IconBatchSnapshot {
        synchronized(stateLock) {
            diskStore.ensureLoaded()
            val pkgGens = HashMap<String, Long>(componentNames.size)
            for (comp in componentNames) {
                val pkg = IconCacheKeyBuilder.extractPackageName(comp) ?: continue
                if (pkg !in pkgGens) {
                    pkgGens[pkg] = packageGenerations[pkg] ?: 0L
                }
            }
            return IconBatchSnapshot(
                globalCacheEpoch = diskStore.globalCacheEpoch,
                clearSeq = clearSeq,
                versionEpoch = versionEpoch,
                activeListEpoch = activeListEpoch,
                packageGenerations = pkgGens,
            )
        }
    }

    /**
     * 単一のバッチ世代スナップショットを全要素で共有しながらバッチ解決を実行する。
     * バッチ途中に clearAll / 無効化 / 孤立削除が走った場合、後続要素もすべて STALE として打ち切る。
     */
    fun resolveBatch(
        componentNames: List<String>,
        maskShape: IconMaskShape = IconMaskShape.SYSTEM,
        forceRegenerate: Boolean = false,
        batchSnapshot: IconBatchSnapshot = captureBatchSnapshot(componentNames),
    ): LinkedHashMap<String, IconResolveResult> {
        val results = LinkedHashMap<String, IconResolveResult>(componentNames.size)
        for (componentName in componentNames) {
            results[componentName] = resolveComponent(
                componentName = componentName,
                maskShape = maskShape,
                forceRegenerate = forceRegenerate,
                batchSnapshot = batchSnapshot,
            )
        }
        return results
    }

    fun resolveComponent(
        componentName: String,
        maskShape: IconMaskShape = IconMaskShape.SYSTEM,
        forceRegenerate: Boolean = false,
        batchSnapshot: IconBatchSnapshot? = null,
    ): IconResolveResult {
        val packageName = IconCacheKeyBuilder.extractPackageName(componentName)
            ?: return IconResolveResult(IconResolveStatus.UNAVAILABLE)
        val componentHash = IconCacheKeyBuilder.computeComponentHash(componentName)
        val packageHash = IconCacheKeyBuilder.computePackageHash(packageName)

        val snapshot: IconBatchSnapshot
        val cachedStamp: PackageVersionStamp?

        synchronized(stateLock) {
            diskStore.ensureLoaded()
            snapshot = batchSnapshot ?: IconBatchSnapshot(
                globalCacheEpoch = diskStore.globalCacheEpoch,
                clearSeq = clearSeq,
                versionEpoch = versionEpoch,
                activeListEpoch = activeListEpoch,
                packageGenerations = mapOf(packageName to (packageGenerations[packageName] ?: 0L)),
            )
            // バッチ受付後（キュー待機中や先行要素処理中）にクリア・無効化・一覧消失が起きていれば即 STALE
            if (!isBatchStillCurrentForComponentLocked(snapshot, packageName, componentHash)) {
                return IconResolveResult(IconResolveStatus.STALE)
            }
            cachedStamp = if (forceRegenerate) null else packageVersionCache[packageName]
        }

        val stamp: PackageVersionStamp = if (cachedStamp != null) {
            cachedStamp
        } else {
            when (val lookup = versionProvider(packageName)) {
                is PackageVersionLookup.NotFound -> {
                    synchronized(stateLock) {
                        if (!isBatchStillCurrentForComponentLocked(snapshot, packageName, componentHash)) {
                            return IconResolveResult(IconResolveStatus.STALE)
                        }
                        packageVersionCache.remove(packageName)
                        val removed = diskStore.deleteByPackageHashes(setOf(packageHash))
                        memoryCache.removeAll(removed)
                        removeEntryPackageGensLocked(removed)
                    }
                    return IconResolveResult(IconResolveStatus.NOT_FOUND)
                }
                is PackageVersionLookup.Error -> {
                    synchronized(stateLock) {
                        if (!isBatchStillCurrentForComponentLocked(snapshot, packageName, componentHash)) {
                            return IconResolveResult(IconResolveStatus.STALE)
                        }
                    }
                    return IconResolveResult(IconResolveStatus.ERROR)
                }
                is PackageVersionLookup.Found -> {
                    synchronized(stateLock) {
                        if (!isBatchStillCurrentForComponentLocked(snapshot, packageName, componentHash)) {
                            return IconResolveResult(IconResolveStatus.STALE)
                        }
                        packageVersionCache[packageName] = lookup.stamp
                    }
                    lookup.stamp
                }
            }
        }

        val contentHash = IconCacheKeyBuilder.computeContentHash(
            componentName = componentName,
            versionCode = stamp.versionCode,
            lastUpdateTime = stamp.lastUpdateTime,
            maskShape = maskShape,
        )

        if (!forceRegenerate) {
            val nowMs = clockMs()
            synchronized(stateLock) {
                if (!isBatchStillCurrentForComponentLocked(snapshot, packageName, componentHash)) {
                    return IconResolveResult(IconResolveStatus.STALE)
                }
                val indexEntry = diskStore.getEntry(contentHash)
                if (indexEntry != null) {
                    // L2 ディスク削除完了前でも、無効化済み旧世代エントリは再利用せず再生成へフォールバックする
                    if (!isEntryValidForPackageGenLocked(indexEntry.packageHash, contentHash)) {
                        memoryCache.remove(contentHash)
                    } else {
                        val memBytes = memoryCache.get(contentHash)
                        if (memBytes != null && WebpValidator.isValidWebp(memBytes)) {
                            diskStore.recordAccess(contentHash, nowMs)
                            return IconResolveResult(
                                status = IconResolveStatus.OK,
                                url = IconCacheKeyBuilder.buildVirtualUrl(
                                    contentHash = contentHash,
                                    cacheEpoch = diskStore.globalCacheEpoch,
                                    entryRevision = indexEntry.entryRevision,
                                ),
                                source = IconResolveSource.MEMORY_HIT,
                            )
                        }
                        val diskHit = diskStore.readVerifiedBytes(contentHash, nowMs)
                        if (diskHit != null) {
                            memoryCache.put(contentHash, diskHit.bytes)
                            return IconResolveResult(
                                status = IconResolveStatus.OK,
                                url = IconCacheKeyBuilder.buildVirtualUrl(
                                    contentHash = contentHash,
                                    cacheEpoch = diskStore.globalCacheEpoch,
                                    entryRevision = diskHit.entryRevision,
                                ),
                                source = IconResolveSource.DISK_HIT,
                            )
                        }
                        // ディスクファイル欠損・破損時はメモリからも除外して再生成へフォールバック
                        memoryCache.remove(contentHash)
                        entryPackageGenByHash.remove(contentHash)
                    }
                }
            }
        }

        val webpBytes = when (val rendered = iconRenderer(componentName, maskShape)) {
            is IconRenderOutcome.NotFound -> {
                synchronized(stateLock) {
                    if (!isBatchStillCurrentForComponentLocked(snapshot, packageName, componentHash)) {
                        return IconResolveResult(IconResolveStatus.STALE)
                    }
                    val removed = diskStore.deleteByComponentHash(componentHash)
                    memoryCache.removeAll(removed)
                    removeEntryPackageGensLocked(removed)
                }
                return IconResolveResult(IconResolveStatus.NOT_FOUND)
            }
            is IconRenderOutcome.Unavailable -> {
                synchronized(stateLock) {
                    if (!isBatchStillCurrentForComponentLocked(snapshot, packageName, componentHash)) {
                        return IconResolveResult(IconResolveStatus.STALE)
                    }
                }
                return IconResolveResult(IconResolveStatus.UNAVAILABLE)
            }
            is IconRenderOutcome.Error -> {
                synchronized(stateLock) {
                    if (!isBatchStillCurrentForComponentLocked(snapshot, packageName, componentHash)) {
                        return IconResolveResult(IconResolveStatus.STALE)
                    }
                }
                return IconResolveResult(IconResolveStatus.ERROR)
            }
            is IconRenderOutcome.Success -> {
                if (!WebpValidator.isValidWebp(rendered.webpBytes)) {
                    synchronized(stateLock) {
                        if (!isBatchStillCurrentForComponentLocked(snapshot, packageName, componentHash)) {
                            return IconResolveResult(IconResolveStatus.STALE)
                        }
                    }
                    return IconResolveResult(IconResolveStatus.ERROR)
                }
                rendered.webpBytes
            }
        }

        val tmpFile = diskStore.writeTempFile(contentHash, webpBytes)
            ?: return run {
                synchronized(stateLock) {
                    if (!isBatchStillCurrentForComponentLocked(snapshot, packageName, componentHash)) {
                        IconResolveResult(IconResolveStatus.STALE)
                    } else {
                        IconResolveResult(IconResolveStatus.ERROR)
                    }
                }
            }

        var committed = false
        try {
            val nowMs = clockMs()
            synchronized(stateLock) {
                if (!isBatchStillCurrentForComponentLocked(snapshot, packageName, componentHash)) {
                    return IconResolveResult(IconResolveStatus.STALE)
                }
                when (
                    val commitResult = diskStore.commitTempFile(
                        tmpFile = tmpFile,
                        hash = contentHash,
                        componentHash = componentHash,
                        packageHash = packageHash,
                        maskShape = maskShape,
                        bytesSize = webpBytes.size.toLong(),
                        nowMs = nowMs,
                    )
                ) {
                    is DiskCommitResult.RenameFailed -> {
                        return IconResolveResult(IconResolveStatus.ERROR)
                    }
                    is DiskCommitResult.Committed -> {
                        committed = true
                        memoryCache.removeAll(commitResult.replacedHashes)
                        memoryCache.removeAll(commitResult.evictedHashes)
                        removeEntryPackageGensLocked(commitResult.replacedHashes)
                        removeEntryPackageGensLocked(commitResult.evictedHashes)
                        val committedPkgGen = snapshot.packageGenerations[packageName] ?: 0L
                        entryPackageGenByHash[contentHash] = committedPkgGen
                        memoryCache.put(contentHash, webpBytes)
                        return IconResolveResult(
                            status = IconResolveStatus.OK,
                            url = IconCacheKeyBuilder.buildVirtualUrl(
                                contentHash = contentHash,
                                cacheEpoch = diskStore.globalCacheEpoch,
                                entryRevision = commitResult.entryRevision,
                            ),
                            source = IconResolveSource.RENDERED,
                        )
                    }
                }
            }
        } finally {
            if (!committed) {
                tmpFile.delete()
            }
        }
    }

    /**
     * WebView IO スレッドからの配信要求を処理する。
     * URL 内の globalCacheEpoch (g) と entryRevision (r) が現在のキャッシュ状態と完全一致し、
     * 無効化済み世代でなく、かつサイズおよび WebP ヘッダが検証された完全な画像のみを返す。不一致時は null (404 no-store)。
     */
    fun openVerifiedIconBytes(
        hash: String,
        expectedEpoch: Long,
        expectedRevision: Long,
    ): ByteArray? {
        if (!IconCacheKeyBuilder.isValidContentHash(hash) || expectedEpoch < 1L || expectedRevision < 1L) {
            return null
        }
        val nowMs = clockMs()
        synchronized(stateLock) {
            if (activeClears > 0) {
                return null
            }
            diskStore.ensureLoaded()
            if (diskStore.globalCacheEpoch != expectedEpoch) {
                return null
            }
            val entry = diskStore.getEntry(hash) ?: run {
                memoryCache.remove(hash)
                entryPackageGenByHash.remove(hash)
                return null
            }
            if (!isEntryValidForPackageGenLocked(entry.packageHash, hash)) {
                memoryCache.remove(hash)
                return null
            }
            if (entry.entryRevision != expectedRevision) {
                return null
            }
            val active = lastAuthoritativeComponentHashes
            if (active != null && entry.componentHash !in active) {
                return null
            }
            val memBytes = memoryCache.get(hash)
            if (memBytes != null && WebpValidator.isValidWebp(memBytes) && memBytes.size.toLong() == entry.sizeBytes) {
                diskStore.recordAccess(hash, nowMs)
                return memBytes
            }
            val diskHit = diskStore.readVerifiedBytes(hash, nowMs) ?: run {
                memoryCache.remove(hash)
                entryPackageGenByHash.remove(hash)
                return null
            }
            if (diskHit.entryRevision != expectedRevision) {
                return null
            }
            memoryCache.put(hash, diskHit.bytes)
            return diskHit.bytes
        }
    }

    /**
     * 手動更新 (forceRefresh) 時にセッション内バージョンキャッシュを無効化する。
     * ディスクキャッシュ本体は残し、未更新アプリは次回の解決で L1/L2 即ヒットさせる。
     */
    fun invalidateVersionCache() {
        synchronized(stateLock) {
            versionEpoch += 1L
            packageVersionCache.clear()
        }
    }

    /**
     * 2 段階パッケージ無効化の Phase 1（同期・ディスク I/O なし）。
     * - 対象パッケージの世代を進め、進行中/待機中バッチを即座に STALE 化する。
     * - minValidPackageGenByPkgHash を更新し、L2 削除完了前であっても旧 L2 データの再利用・配信を完全に遮断する。
     * - 対象パッケージの versionCache と L1 メモリエントリのみ即座に除去し、無関係なパッケージのキャッシュは維持する。
     */
    fun beginInvalidatePackages(packageNames: Collection<String>): PackageInvalidationToken {
        if (packageNames.isEmpty()) {
            return PackageInvalidationToken(emptyMap(), clearSeq = currentClearSeq())
        }
        synchronized(stateLock) {
            val targetGenByPkgHash = LinkedHashMap<String, Long>(packageNames.size)
            for (raw in packageNames) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) continue
                val nextGen = (packageGenerations[trimmed] ?: 0L) + 1L
                packageGenerations[trimmed] = nextGen
                packageVersionCache.remove(trimmed)
                val pkgHash = IconCacheKeyBuilder.computePackageHash(trimmed)
                minValidPackageGenByPkgHash[pkgHash] = maxOf(minValidPackageGenByPkgHash[pkgHash] ?: 0L, nextGen)
                targetGenByPkgHash[pkgHash] = nextGen
            }
            if (targetGenByPkgHash.isNotEmpty()) {
                val l1Hashes = diskStore.hashesForPackageHashesIfLoaded(targetGenByPkgHash.keys)
                if (l1Hashes.isNotEmpty()) {
                    memoryCache.removeAll(l1Hashes)
                }
            }
            return PackageInvalidationToken(
                targetGenByPackageHash = targetGenByPkgHash,
                clearSeq = clearSeq,
            )
        }
    }

    /**
     * 2 段階パッケージ無効化の Phase 2（非同期ワーカー実行）。
     * - clearAll() 済み（clearSeq 不一致）の場合は安全にスキップする。
     * - targetGen 未満の旧世代ディスクエントリのみ削除し、L2 削除より先に生成された最新世代キャッシュは保護する。
     */
    fun completeInvalidatePackagesDisk(token: PackageInvalidationToken): Int {
        if (token.isEmpty()) {
            return 0
        }
        synchronized(stateLock) {
            if (clearSeq != token.clearSeq) {
                return 0
            }
            diskStore.ensureLoaded()
            val removedHashes = diskStore.deleteByPackageHashesMatching(token.targetGenByPackageHash.keys) { hash, entry ->
                val targetGen = token.targetGenByPackageHash[entry.packageHash] ?: return@deleteByPackageHashesMatching false
                val entryGen = entryPackageGenByHash[hash] ?: 0L
                entryGen < targetGen
            }
            memoryCache.removeAll(removedHashes)
            removeEntryPackageGensLocked(removedHashes)
            return removedHashes.size
        }
    }

    /**
     * #5 (LauncherApps.Callback) およびパッケージ削除・更新イベント向けの同期一括パッケージ単位無効化 API。
     */
    fun invalidatePackages(packageNames: Collection<String>): Int {
        val token = beginInvalidatePackages(packageNames)
        return completeInvalidatePackagesDisk(token)
    }

    /**
     * 正常なアプリ一覧取得直後（JS 返却前）にディスク I/O なしで最新の正規アクティブ一覧を記録する。
     * - 消失アプリの進行中／待機中バッチによる書き戻しを即座に遮断し、新規追加アプリの取得も直ちに許可する。
     * - 一覧取得中に clearAll() が走った場合や、既知の新しい一覧結果より古い snapshotChangeSeq /
     *   snapshotQueryOrderSeq の場合、または取得開始後に最新 currentChangeSeq が進んでいた場合は
     *   null を返して巻き戻りおよび誤った孤立キャッシュ削除を防止する。
     */
    fun recordAuthoritativeAppList(
        activeComponents: Collection<String>,
        expectedClearSeq: Long? = null,
        snapshotChangeSeq: Long? = null,
        snapshotQueryOrderSeq: Long? = null,
        currentChangeSeq: Long? = null,
    ): Long? {
        val activeHashes = HashSet<String>(activeComponents.size)
        val activePackages = HashSet<String>(activeComponents.size)
        for (comp in activeComponents) {
            if (comp.isNotBlank()) {
                activeHashes.add(IconCacheKeyBuilder.computeComponentHash(comp))
                IconCacheKeyBuilder.extractPackageName(comp)?.let { activePackages.add(it) }
            }
        }
        synchronized(stateLock) {
            if (expectedClearSeq != null && clearSeq != expectedClearSeq) {
                return null
            }
            if (currentChangeSeq != null && snapshotChangeSeq != null && snapshotChangeSeq < currentChangeSeq) {
                return null
            }
            if (snapshotChangeSeq != null && lastAuthoritativeChangeSeq >= 0L) {
                if (snapshotChangeSeq < lastAuthoritativeChangeSeq) {
                    return null
                }
                if (
                    snapshotChangeSeq == lastAuthoritativeChangeSeq &&
                    snapshotQueryOrderSeq != null &&
                    lastAuthoritativeQueryOrderSeq >= 0L &&
                    snapshotQueryOrderSeq < lastAuthoritativeQueryOrderSeq
                ) {
                    return null
                }
            } else if (
                snapshotQueryOrderSeq != null &&
                lastAuthoritativeQueryOrderSeq >= 0L &&
                snapshotQueryOrderSeq < lastAuthoritativeQueryOrderSeq
            ) {
                return null
            }

            if (snapshotChangeSeq != null) {
                lastAuthoritativeChangeSeq = snapshotChangeSeq
            }
            if (snapshotQueryOrderSeq != null) {
                lastAuthoritativeQueryOrderSeq = snapshotQueryOrderSeq
            }

            val recordedEpoch = updateAuthoritativeListLocked(activeHashes, activePackages)
            val removedL1Hashes = diskStore.hashesNotInActiveComponentsIfLoaded(activeHashes)
            if (removedL1Hashes.isNotEmpty()) {
                memoryCache.removeAll(removedL1Hashes)
            }
            return recordedEpoch
        }
    }

    /**
     * recordAuthoritativeAppList() に対応する非同期ディスク孤立ファイル掃除。
     * 世代（expectedActiveListEpoch / expectedClearSeq）や changeSeq が変化していた場合は安全にスキップする。
     */
    fun pruneDiskOrphans(
        activeComponents: Collection<String>,
        expectedActiveListEpoch: Long? = null,
        expectedClearSeq: Long? = null,
        snapshotChangeSeq: Long? = null,
        currentChangeSeq: Long? = null,
    ): IconCachePruneResult {
        val activeHashes = HashSet<String>(activeComponents.size)
        for (comp in activeComponents) {
            if (comp.isNotBlank()) {
                activeHashes.add(IconCacheKeyBuilder.computeComponentHash(comp))
            }
        }
        synchronized(stateLock) {
            diskStore.ensureLoaded()
            val clearChanged = expectedClearSeq != null && clearSeq != expectedClearSeq
            val listChanged = expectedActiveListEpoch != null && activeListEpoch != expectedActiveListEpoch
            val changeSeqAdvanced = currentChangeSeq != null && snapshotChangeSeq != null && snapshotChangeSeq < currentChangeSeq
            if (clearChanged || listChanged || changeSeqAdvanced) {
                val currentStats = diskStore.stats()
                return IconCachePruneResult(
                    prunedFiles = 0,
                    prunedBytes = 0L,
                    remainingFiles = currentStats.fileCount,
                    remainingBytes = currentStats.totalBytes,
                    skippedDueToEpochChange = true,
                )
            }
            val (removedHashes, result) = diskStore.pruneByActiveComponentHashes(activeHashes)
            memoryCache.removeAll(removedHashes)
            removeEntryPackageGensLocked(removedHashes)
            return result
        }
    }

    /**
     * 正常なアプリ一覧取得後に、正規アクティブ一覧の更新と孤立ディスクキャッシュ削除を一括実行する。
     */
    fun pruneForActiveComponents(
        activeComponents: Collection<String>,
        expectedGlobalEpoch: Long? = null,
        expectedClearSeq: Long? = null,
    ): IconCachePruneResult {
        val activeHashes = HashSet<String>(activeComponents.size)
        val activePackages = HashSet<String>(activeComponents.size)
        for (comp in activeComponents) {
            if (comp.isNotBlank()) {
                activeHashes.add(IconCacheKeyBuilder.computeComponentHash(comp))
                IconCacheKeyBuilder.extractPackageName(comp)?.let { activePackages.add(it) }
            }
        }
        synchronized(stateLock) {
            diskStore.ensureLoaded()
            val epochChanged = expectedGlobalEpoch != null && diskStore.globalCacheEpoch != expectedGlobalEpoch
            val clearChanged = expectedClearSeq != null && clearSeq != expectedClearSeq
            if (epochChanged || clearChanged) {
                val currentStats = diskStore.stats()
                return IconCachePruneResult(
                    prunedFiles = 0,
                    prunedBytes = 0L,
                    remainingFiles = currentStats.fileCount,
                    remainingBytes = currentStats.totalBytes,
                    skippedDueToEpochChange = true,
                )
            }
            updateAuthoritativeListLocked(activeHashes, activePackages)
            val (removedHashes, result) = diskStore.pruneByActiveComponentHashes(activeHashes)
            memoryCache.removeAll(removedHashes)
            removeEntryPackageGensLocked(removedHashes)
            return result
        }
    }

    /**
     * 非同期クリア受付時点でディスク I/O なしで即座に世代を切り替え、
     * 実行中・キュー待機中のバッチを即座に STALE 化する。
     */
    fun beginClear() {
        synchronized(stateLock) {
            activeClears += 1
            clearSeq += 1L
            versionEpoch += 1L
            packageVersionCache.clear()
            packageGenerations.clear()
            minValidPackageGenByPkgHash.clear()
            entryPackageGenByHash.clear()
            memoryCache.evictAll()
        }
    }

    fun abortBeginClear() {
        synchronized(stateLock) {
            activeClears = (activeClears - 1).coerceAtLeast(0)
        }
    }

    fun completeClear(): IconCacheClearResult {
        synchronized(stateLock) {
            try {
                diskStore.ensureLoaded()
                clearSeq += 1L
                versionEpoch += 1L
                packageVersionCache.clear()
                packageGenerations.clear()
                minValidPackageGenByPkgHash.clear()
                entryPackageGenByHash.clear()
                memoryCache.evictAll()
                return diskStore.clearAll()
            } finally {
                activeClears = (activeClears - 1).coerceAtLeast(0)
            }
        }
    }

    fun clearAll(): IconCacheClearResult {
        synchronized(stateLock) {
            diskStore.ensureLoaded()
            clearSeq += 1L
            versionEpoch += 1L
            packageVersionCache.clear()
            packageGenerations.clear()
            minValidPackageGenByPkgHash.clear()
            entryPackageGenByHash.clear()
            memoryCache.evictAll()
            return diskStore.clearAll()
        }
    }

    fun trimMemoryToHalf(): IconCacheTrimResult {
        synchronized(stateLock) {
            return memoryCache.trimToSize(memoryCache.maxSizeBytes / 2)
        }
    }

    fun evictAllMemory(): IconCacheTrimResult {
        synchronized(stateLock) {
            return memoryCache.evictAll()
        }
    }

    fun stats(): IconCacheStats {
        synchronized(stateLock) {
            diskStore.ensureLoaded()
            val disk = diskStore.stats()
            return IconCacheStats(
                memoryBytes = memoryCache.sizeBytes(),
                memoryEntries = memoryCache.entryCount(),
                diskBytes = disk.totalBytes,
                diskEntries = disk.fileCount,
            )
        }
    }

    private fun isEntryValidForPackageGenLocked(packageHash: String, contentHash: String): Boolean {
        val minGen = minValidPackageGenByPkgHash[packageHash] ?: 0L
        if (minGen <= 0L) {
            return true
        }
        val entryGen = entryPackageGenByHash[contentHash] ?: 0L
        return entryGen >= minGen
    }

    private fun removeEntryPackageGensLocked(hashes: Collection<String>) {
        for (hash in hashes) {
            entryPackageGenByHash.remove(hash)
        }
    }

    private fun updateAuthoritativeListLocked(
        activeHashes: Set<String>,
        activePackages: Set<String>,
    ): Long {
        activeListEpoch += 1L
        val previous = lastAuthoritativeComponentHashes
        if (previous != null) {
            for (hash in activeHashes) {
                if (hash !in previous) {
                    componentAddedAtEpoch[hash] = activeListEpoch
                }
            }
            val addedIter = componentAddedAtEpoch.keys.iterator()
            while (addedIter.hasNext()) {
                if (addedIter.next() !in activeHashes) {
                    addedIter.remove()
                }
            }
        }
        lastAuthoritativeComponentHashes = activeHashes
        val pkgIter = packageVersionCache.keys.iterator()
        while (pkgIter.hasNext()) {
            if (pkgIter.next() !in activePackages) {
                pkgIter.remove()
            }
        }
        return activeListEpoch
    }

    private fun isBatchStillCurrentForComponentLocked(
        snapshot: IconBatchSnapshot,
        packageName: String,
        componentHash: String,
    ): Boolean {
        if (activeClears > 0) {
            return false
        }
        if (diskStore.globalCacheEpoch != snapshot.globalCacheEpoch) {
            return false
        }
        if (clearSeq != snapshot.clearSeq) {
            return false
        }
        if (versionEpoch != snapshot.versionEpoch) {
            return false
        }
        val expectedPkgGen = snapshot.packageGenerations[packageName] ?: 0L
        if ((packageGenerations[packageName] ?: 0L) != expectedPkgGen) {
            return false
        }
        val active = lastAuthoritativeComponentHashes
        if (active != null) {
            if (componentHash !in active) {
                return false
            }
            val addedEpoch = componentAddedAtEpoch[componentHash]
            if (addedEpoch != null && snapshot.activeListEpoch < addedEpoch) {
                return false
            }
        }
        return true
    }
}
