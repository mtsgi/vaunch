package com.mtsgi.vaunch

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class IconCacheCoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * RIFF / WEBP マジックおよび RIFF チャンク長が整合したテスト用最小 WebP バイト列を生成する。
     */
    private fun createValidWebpBytes(payloadSize: Int = 64, tag: Byte = 1): ByteArray {
        val safePayload = payloadSize.coerceAtLeast(8)
        val totalSize = 12 + safePayload
        val riffChunkSize = totalSize - 8
        val bytes = ByteArray(totalSize)
        // "RIFF"
        bytes[0] = 0x52
        bytes[1] = 0x49
        bytes[2] = 0x46
        bytes[3] = 0x46
        // little-endian chunk size
        bytes[4] = (riffChunkSize and 0xff).toByte()
        bytes[5] = ((riffChunkSize ushr 8) and 0xff).toByte()
        bytes[6] = ((riffChunkSize ushr 16) and 0xff).toByte()
        bytes[7] = ((riffChunkSize ushr 24) and 0xff).toByte()
        // "WEBP"
        bytes[8] = 0x57
        bytes[9] = 0x45
        bytes[10] = 0x42
        bytes[11] = 0x50
        for (i in 12 until totalSize) {
            bytes[i] = ((i + tag.toInt()) and 0xff).toByte()
        }
        return bytes
    }

    private data class ParsedIconUrl(
        val hash: String,
        val epoch: Long,
        val revision: Long,
        val path: String,
        val query: String,
    )

    private fun parseIconUrl(url: String?): ParsedIconUrl {
        assertNotNull("Expected non-null icon URL", url)
        val raw = url!!
        val path = raw.substringBefore('?')
        val query = raw.substringAfter('?', "")
        assertTrue(path.startsWith(IconCacheKeyBuilder.VIRTUAL_ROUTE_PREFIX))
        assertTrue(path.endsWith(IconCacheKeyBuilder.FILE_EXTENSION))
        val hash = path
            .removePrefix(IconCacheKeyBuilder.VIRTUAL_ROUTE_PREFIX)
            .removeSuffix(IconCacheKeyBuilder.FILE_EXTENSION)
        val match = Regex("^g=([1-9][0-9]{0,18})&r=([1-9][0-9]{0,18})$").matchEntire(query)
        assertNotNull("Expected valid g/r query in $raw", match)
        return ParsedIconUrl(
            hash = hash,
            epoch = match!!.groupValues[1].toLong(),
            revision = match.groupValues[2].toLong(),
            path = path,
            query = query,
        )
    }

    private fun extractHashFromUrl(url: String?): String = parseIconUrl(url).hash

    @Test
    fun routeMatcher_strictlyValidatesSchemeHostPortUserInfoMethodMainFramePathAndQuery() {
        val origin = IconRouteMatcher.parseOrigin("https://localhost")
        assertNotNull(origin)
        assertEquals("https", origin!!.scheme)
        assertEquals("localhost", origin.host)
        assertEquals(443, origin.effectivePort)

        val validHash = IconCacheKeyBuilder.computeContentHash(
            "com.example.app/.Main",
            1L,
            1000L,
            IconMaskShape.SYSTEM,
        )
        val validPath = "/_vaunch_icon_/$validHash.webp"
        val validQuery = "g=2&r=5"

        // 正常ルート
        val matched = IconRouteMatcher.match(
            expectedOrigin = origin,
            method = "GET",
            isForMainFrame = false,
            requestScheme = "https",
            requestHost = "localhost",
            requestPort = -1,
            requestUserInfo = null,
            encodedPath = validPath,
            encodedQuery = validQuery,
        )
        assertEquals(IconRouteMatchResult.Matched(validHash, 2L, 5L), matched)

        // 明示 443 ポートも同一 Origin として許可
        assertEquals(
            IconRouteMatchResult.Matched(validHash, 2L, 5L),
            IconRouteMatcher.match(origin, "GET", false, "https", "localhost", 443, null, validPath, validQuery),
        )

        // 異なる scheme / host / port / userInfo は独自ルートとして扱わない
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", false, "http", "localhost", -1, null, validPath, validQuery),
        )
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", false, "https", "evil.example", -1, null, validPath, validQuery),
        )
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", false, "https", "localhost", 8443, null, validPath, validQuery),
        )
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", false, "https", "localhost", -1, "user", validPath, validQuery),
        )

        // 通常アセットは Capacitor 標準処理へ委譲
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", false, "https", "localhost", -1, null, "/assets/index.js", null),
        )
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", true, "https", "localhost", -1, null, "/", null),
        )

        // /_vaunch_icon_/ 配下の不正リクエスト（パストラバーサル・大文字・拡張子偽装・POST・メインフレーム・不正クエリ）は遮断
        val invalidPaths = listOf(
            "/_vaunch_icon_/../index.html",
            "/_vaunch_icon_/%2e%2e/index.html",
            "/_vaunch_icon_/nested/$validHash.webp",
            "/_vaunch_icon_/${validHash.uppercase()}.webp",
            "/_vaunch_icon_/$validHash.png",
            "/_vaunch_icon_/com.example.app.webp",
            "/_vaunch_icon_/index.v1",
            "/_vaunch_icon_/.tmp-$validHash-1.part",
        )
        for (badPath in invalidPaths) {
            assertEquals(
                "Expected InvalidIconRoute for $badPath",
                IconRouteMatchResult.InvalidIconRoute,
                IconRouteMatcher.match(origin, "GET", false, "https", "localhost", -1, null, badPath, validQuery),
            )
        }
        val invalidQueries = listOf<String?>(
            null,
            "",
            "g=1",
            "r=1",
            "g=0&r=1",
            "g=1&r=0",
            "g=-1&r=1",
            "r=1&g=1",
            "g=1&r=1&extra=1",
            "g=abc&r=1",
            "g=99999999999999999999&r=1",
        )
        for (badQuery in invalidQueries) {
            assertEquals(
                "Expected InvalidIconRoute for query=$badQuery",
                IconRouteMatchResult.InvalidIconRoute,
                IconRouteMatcher.match(origin, "GET", false, "https", "localhost", -1, null, validPath, badQuery),
            )
        }
        assertEquals(
            IconRouteMatchResult.InvalidIconRoute,
            IconRouteMatcher.match(origin, "POST", false, "https", "localhost", -1, null, validPath, validQuery),
        )
        assertEquals(
            IconRouteMatchResult.InvalidIconRoute,
            IconRouteMatcher.match(origin, "GET", true, "https", "localhost", -1, null, validPath, validQuery),
        )
    }

    @Test
    fun clearAll_preventsInFlightResolveFromResurrectingDeletedCacheAndBumpsEpoch() {
        val dir = tempFolder.newFolder("clear_race")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val renderEntered = CountDownLatch(1)
        val allowRenderFinish = CountDownLatch(1)
        val renderCount = AtomicInteger(0)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(1L, 1000L)) },
            iconRenderer = { _, _ ->
                val attempt = renderCount.incrementAndGet()
                if (attempt == 1) {
                    renderEntered.countDown()
                    assertTrue(allowRenderFinish.await(5, TimeUnit.SECONDS))
                }
                IconRenderOutcome.Success(createValidWebpBytes(128, tag = attempt.toByte()))
            },
        )

        val executor = Executors.newSingleThreadExecutor()
        try {
            val staleResultRef = AtomicReference<IconResolveResult>()
            val workerDone = CountDownLatch(1)
            executor.execute {
                try {
                    staleResultRef.set(coordinator.resolveComponent("com.example.a/.Main"))
                } finally {
                    workerDone.countDown()
                }
            }

            assertTrue(renderEntered.await(5, TimeUnit.SECONDS))

            // 取得処理の進行中に clearAll() を実行
            val cleared = coordinator.clearAll()
            assertEquals(2L, cleared.newEpoch)

            // 進行中だった古い取得処理を再開・完了させる
            allowRenderFinish.countDown()
            assertTrue(workerDone.await(5, TimeUnit.SECONDS))

            // 古い取得処理は STALE となり、削除済みキャッシュを復活させない
            assertEquals(IconResolveStatus.STALE, staleResultRef.get().status)
            assertNull(staleResultRef.get().url)
            val statsAfterStale = coordinator.stats()
            assertEquals(0, statsAfterStale.memoryEntries)
            assertEquals(0, statsAfterStale.diskEntries)
            assertTrue(
                "No stray .webp or .tmp files should remain after aborted commit",
                dir.listFiles()?.none { it.name.endsWith(".webp") || it.name.startsWith(".tmp-") } == true,
            )

            // キャッシュ削除後の再取得は新エポック (g=2) の URL で正常に保存・配信される
            val fresh = coordinator.resolveComponent("com.example.a/.Main")
            assertEquals(IconResolveStatus.OK, fresh.status)
            assertEquals(IconResolveSource.RENDERED, fresh.source)
            val parsedFresh = parseIconUrl(fresh.url)
            assertEquals(2L, parsedFresh.epoch)
            assertNotNull(coordinator.openVerifiedIconBytes(parsedFresh.hash, parsedFresh.epoch, parsedFresh.revision))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun invalidatePackagesAndVersionCache_rejectStaleInFlightWrites() {
        val dir = tempFolder.newFolder("invalidate_race")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val currentVersion = AtomicLong(1L)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = {
                PackageVersionLookup.Found(PackageVersionStamp(currentVersion.get(), currentVersion.get() * 1000L))
            },
            iconRenderer = { _, _ ->
                if (currentVersion.get() == 1L) {
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
                IconRenderOutcome.Success(createValidWebpBytes(96, tag = currentVersion.get().toByte()))
            },
        )

        val executor = Executors.newSingleThreadExecutor()
        try {
            val staleRef = AtomicReference<IconResolveResult>()
            val done = CountDownLatch(1)
            executor.execute {
                try {
                    staleRef.set(coordinator.resolveComponent("com.example.upd/.Main"))
                } finally {
                    done.countDown()
                }
            }

            assertTrue(entered.await(5, TimeUnit.SECONDS))
            // 取得進行中にパッケージ更新＋無効化が走る
            currentVersion.set(2L)
            coordinator.invalidatePackages(listOf("com.example.upd"))

            release.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))

            // 古い v1 レンダリングは破棄され書き戻されない
            assertEquals(IconResolveStatus.STALE, staleRef.get().status)
            assertEquals(0, coordinator.stats().diskEntries)

            // 後続取得では v2 が生成・保持される
            val v2 = coordinator.resolveComponent("com.example.upd/.Main")
            assertEquals(IconResolveStatus.OK, v2.status)
            assertEquals(1, coordinator.stats().diskEntries)
            val expectedV2Hash = IconCacheKeyBuilder.computeContentHash(
                "com.example.upd/.Main",
                2L,
                2000L,
                IconMaskShape.SYSTEM,
            )
            assertEquals(expectedV2Hash, extractHashFromUrl(v2.url))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun forceRegenerate_updatesUrlRevisionAndReplacesPayload() {
        val dir = tempFolder.newFolder("force_regen")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val renderSeq = AtomicInteger(0)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(10L, 5000L)) },
            iconRenderer = { _, _ ->
                val seq = renderSeq.incrementAndGet()
                IconRenderOutcome.Success(createValidWebpBytes(80 + seq * 8, tag = seq.toByte()))
            },
        )

        val first = coordinator.resolveComponent("com.example.same/.Main", forceRegenerate = false)
        assertEquals(IconResolveStatus.OK, first.status)
        assertEquals(IconResolveSource.RENDERED, first.source)
        val parsed1 = parseIconUrl(first.url)
        val bytes1 = coordinator.openVerifiedIconBytes(parsed1.hash, parsed1.epoch, parsed1.revision)
        assertNotNull(bytes1)

        // 通常解決は L1 ヒットで同一 URL
        val cached = coordinator.resolveComponent("com.example.same/.Main", forceRegenerate = false)
        assertEquals(IconResolveSource.MEMORY_HIT, cached.source)
        assertEquals(first.url, cached.url)

        // 強制再生成は同一 hash でもリビジョン r を進めて URL を更新し、新しいバイト列を配信する
        val forced = coordinator.resolveComponent("com.example.same/.Main", forceRegenerate = true)
        assertEquals(IconResolveStatus.OK, forced.status)
        assertEquals(IconResolveSource.RENDERED, forced.source)
        val parsed2 = parseIconUrl(forced.url)
        assertEquals(parsed1.hash, parsed2.hash)
        assertNotEquals("Forced regeneration must produce a distinct cache-busting URL", first.url, forced.url)
        assertEquals(2, renderSeq.get())

        // 旧リビジョン URL では配信拒否され、新リビジョン URL のみ新しいバイト列を配信する
        assertNull(coordinator.openVerifiedIconBytes(parsed1.hash, parsed1.epoch, parsed1.revision))
        val bytes2 = coordinator.openVerifiedIconBytes(parsed2.hash, parsed2.epoch, parsed2.revision)
        assertNotNull(bytes2)
        assertNotEquals(bytes1!!.size, bytes2!!.size)
    }

    @Test
    fun renameFailure_neverOverwritesTargetAndNeverServesIncompleteFile() {
        val dir = tempFolder.newFolder("rename_fail")
        val shouldFailRename = AtomicBoolean(true)
        val controlledMover = object : AtomicFileMover {
            override fun moveAtomically(source: File, destination: File): Boolean {
                if (shouldFailRename.get() && destination.name.endsWith(".webp")) {
                    return false
                }
                return DefaultAtomicFileMover.moveAtomically(source, destination)
            }
        }
        val diskStore = IconDiskCacheStore(directory = dir, mover = controlledMover)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val initialBytes = createValidWebpBytes(100, tag = 1)
        val updatedBytes = createValidWebpBytes(140, tag = 2)
        val renderPhase = AtomicInteger(1)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(1L, 1000L)) },
            iconRenderer = { _, _ ->
                if (renderPhase.get() == 1) {
                    IconRenderOutcome.Success(initialBytes)
                } else {
                    IconRenderOutcome.Success(updatedBytes)
                }
            },
        )

        // 1. 新規書込時のリネーム失敗: ターゲット未作成・.tmp 掃除・L1/L2 非登録・配信 null
        val failed = coordinator.resolveComponent("com.example.fail/.Main")
        assertEquals(IconResolveStatus.ERROR, failed.status)
        assertNull(failed.url)
        val hash = IconCacheKeyBuilder.computeContentHash("com.example.fail/.Main", 1L, 1000L, IconMaskShape.SYSTEM)
        assertFalse(File(dir, "$hash.webp").exists())
        assertTrue(dir.listFiles()?.none { it.name.startsWith(".tmp-") } == true)
        assertNull(coordinator.openVerifiedIconBytes(hash, 1L, 1L))

        // 2. 正常書込後に強制再生成でリネーム失敗しても、既存完成ファイルを直接上書き・破壊しない
        shouldFailRename.set(false)
        val ok = coordinator.resolveComponent("com.example.fail/.Main")
        assertEquals(IconResolveStatus.OK, ok.status)
        val parsedOk = parseIconUrl(ok.url)
        assertArrayEquals(
            initialBytes,
            coordinator.openVerifiedIconBytes(parsedOk.hash, parsedOk.epoch, parsedOk.revision),
        )

        renderPhase.set(2)
        shouldFailRename.set(true)
        val failedOverwrite = coordinator.resolveComponent("com.example.fail/.Main", forceRegenerate = true)
        assertEquals(IconResolveStatus.ERROR, failedOverwrite.status)
        // 元の完成ファイルは破壊されていない
        assertArrayEquals(
            initialBytes,
            coordinator.openVerifiedIconBytes(parsedOk.hash, parsedOk.epoch, parsedOk.revision),
        )
        assertTrue(dir.listFiles()?.none { it.name.startsWith(".tmp-") } == true)

        // 3. ディスク上のファイルが外部要因で途中切断・破損された場合、配信時に検知して null を返し掃除する
        coordinator.evictAllMemory()
        File(dir, "$hash.webp").writeBytes(byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x50, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50, 0x01))
        assertNull(coordinator.openVerifiedIconBytes(parsedOk.hash, parsedOk.epoch, parsedOk.revision))
        assertFalse(File(dir, "$hash.webp").exists())
        assertEquals(0, coordinator.stats().diskEntries)
    }

    @Test
    fun corruptPersistentIndex_recoversSafelyAndCleansTempFiles() {
        val dir = tempFolder.newFolder("corrupt_index")
        val validHash = IconCacheKeyBuilder.computeContentHash("com.example.a/.Main", 1L, 1000L, IconMaskShape.SYSTEM)
        val validBytes = createValidWebpBytes(96, tag = 7)
        File(dir, "$validHash.webp").writeBytes(validBytes)
        // ゴミファイルと前回クラッシュ残存 .tmp ファイル、および破損した index.v1 を配置
        File(dir, ".tmp-leftover-1.part").writeBytes(byteArrayOf(1, 2, 3))
        File(dir, "unexpected.dat").writeBytes(byteArrayOf(4, 5, 6))
        File(dir, IconDiskCacheStore.INDEX_FILE_NAME).writeText("CORRUPT_HEADER\tbroken\nnot_enough_cols\n")

        val diskStore = IconDiskCacheStore(directory = dir, clockMs = { 50_000L })
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(1L, 1000L)) },
            iconRenderer = { _, _ -> IconRenderOutcome.Success(createValidWebpBytes(112, tag = 9)) },
            clockMs = { 50_000L },
        )

        // 破損インデックスから例外なく復旧し、残存 .tmp とゴミファイルが掃除され、既存有効 .webp は読める
        val stats = coordinator.stats()
        assertEquals(1, stats.diskEntries)
        assertTrue(diskStore.recoveredFromCorruptionCount >= 1)
        assertTrue(diskStore.globalCacheEpoch >= 2L)
        assertFalse(File(dir, ".tmp-leftover-1.part").exists())
        assertFalse(File(dir, "unexpected.dat").exists())
        val recoveredEntry = diskStore.getEntry(validHash)
        assertNotNull(recoveredEntry)
        assertArrayEquals(
            validBytes,
            coordinator.openVerifiedIconBytes(validHash, diskStore.globalCacheEpoch, recoveredEntry!!.entryRevision),
        )

        // その後、正常なアプリ一覧の孤立掃除で出所不明の復旧エントリが安全に整理される
        val pruned = coordinator.pruneForActiveComponents(listOf("com.example.other/.Main"))
        assertEquals(1, pruned.prunedFiles)
        assertEquals(0, coordinator.stats().diskEntries)
    }

    @Test
    fun appUpdateAndUninstall_maintainsCacheConsistencyAcrossRestartAndWebViewRecovery() {
        val dir = tempFolder.newFolder("update_uninstall")
        val nowMs = AtomicLong(10_000L)
        val installedVersions = mutableMapOf(
            "com.example.keep" to PackageVersionStamp(1L, 1000L),
            "com.example.remove" to PackageVersionStamp(1L, 1000L),
        )

        fun createCoordinator(): IconCacheCoordinator {
            val diskStore = IconDiskCacheStore(directory = dir, clockMs = { nowMs.get() })
            val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
            return IconCacheCoordinator(
                diskStore = diskStore,
                memoryCache = memCache,
                versionProvider = { pkg ->
                    val stamp = installedVersions[pkg]
                    if (stamp != null) PackageVersionLookup.Found(stamp) else PackageVersionLookup.NotFound
                },
                iconRenderer = { comp, _ ->
                    val pkg = IconCacheKeyBuilder.extractPackageName(comp)!!
                    val ver = installedVersions[pkg]?.versionCode ?: 0L
                    IconRenderOutcome.Success(createValidWebpBytes(64 + ver.toInt() * 16, tag = ver.toByte()))
                },
                clockMs = { nowMs.get() },
            )
        }

        // セッション 1: 2 アプリをキャッシュ
        val session1 = createCoordinator()
        val keepV1 = session1.resolveComponent("com.example.keep/.Main")
        val removeV1 = session1.resolveComponent("com.example.remove/.Main")
        assertEquals(IconResolveStatus.OK, keepV1.status)
        assertEquals(IconResolveStatus.OK, removeV1.status)
        val keepV1Hash = extractHashFromUrl(keepV1.url)
        val removeV1Hash = extractHashFromUrl(removeV1.url)
        assertEquals(2, session1.stats().diskEntries)

        // アプリ更新 (keep v1 -> v2) とアンインストール (remove 削除) が発生し、プロセス再起動を模擬 (session2)
        installedVersions["com.example.keep"] = PackageVersionStamp(2L, 2000L)
        installedVersions.remove("com.example.remove")
        nowMs.addAndGet(5_000L)

        val session2 = createCoordinator()
        // 永続インデックスから再起動直後に 2 件を把握（全件スキャンなし）
        assertEquals(2, session2.stats().diskEntries)

        // keep を解決すると新バージョンハッシュが生成され、同一コンポーネントの旧 v1 ファイルが自動削除される
        val keepV2 = session2.resolveComponent("com.example.keep/.Main")
        assertEquals(IconResolveStatus.OK, keepV2.status)
        assertEquals(IconResolveSource.RENDERED, keepV2.source)
        val parsedKeepV2 = parseIconUrl(keepV2.url)
        assertNotEquals(keepV1Hash, parsedKeepV2.hash)
        assertFalse("Old version file should be replaced on update", File(dir, "$keepV1Hash.webp").exists())
        assertTrue(File(dir, "${parsedKeepV2.hash}.webp").exists())

        // 正常な getApps() 後の孤立掃除でアンインストール済みアプリ remove のディスクキャッシュが削除される
        val pruneResult = session2.pruneForActiveComponents(listOf("com.example.keep/.Main"))
        assertEquals(1, pruneResult.prunedFiles)
        assertFalse(File(dir, "$removeV1Hash.webp").exists())
        assertEquals(1, session2.stats().diskEntries)

        // WebView レンダラー復旧 (Activity recreate -> 新ルートクライアント生成) を模擬:
        // プロセス内の session2 (およびディスク) から直ちに検証済み WebP バイト列を配信できる
        val originAfterRecovery = IconRouteMatcher.parseOrigin("https://localhost")
        val matchedAfterRecovery = IconRouteMatcher.match(
            expectedOrigin = originAfterRecovery,
            method = "GET",
            isForMainFrame = false,
            requestScheme = "https",
            requestHost = "localhost",
            requestPort = -1,
            requestUserInfo = null,
            encodedPath = parsedKeepV2.path,
            encodedQuery = parsedKeepV2.query,
        )
        assertEquals(
            IconRouteMatchResult.Matched(parsedKeepV2.hash, parsedKeepV2.epoch, parsedKeepV2.revision),
            matchedAfterRecovery,
        )
        val servedBytes = session2.openVerifiedIconBytes(
            parsedKeepV2.hash,
            parsedKeepV2.epoch,
            parsedKeepV2.revision,
        )
        assertNotNull(servedBytes)
        assertTrue(WebpValidator.isValidWebp(servedBytes))
    }

    @Test
    fun lruEviction_sweepsDownToLowWatermarkWhenExceedingByteOrEntryCap() {
        val dir = tempFolder.newFolder("lru_evict")
        val nowMs = AtomicLong(1_000L)
        val diskStore = IconDiskCacheStore(
            directory = dir,
            maxBytes = 1000L,
            maxEntries = 5,
            lowWatermarkRatio = 0.80,
            clockMs = { nowMs.get() },
        )
        val memCache = ByteArrayLruCache(maxSizeBytes = 300)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(1L, 1000L)) },
            iconRenderer = { _, _ -> IconRenderOutcome.Success(createValidWebpBytes(148)) }, // 160 bytes each
            clockMs = { nowMs.get() },
        )

        val urls = mutableListOf<String>()
        for (i in 1..6) {
            nowMs.addAndGet(1000L)
            val res = coordinator.resolveComponent("com.example.app$i/.Main")
            assertEquals(IconResolveStatus.OK, res.status)
            urls.add(res.url!!)
        }

        // maxEntries=5 を超えた時点で 80% ウォーターマーク (4 件) まで古いエントリから削除される
        val stats = coordinator.stats()
        assertTrue("Expected disk entries <= 4 after sweep, got ${stats.diskEntries}", stats.diskEntries <= 4)
        assertTrue("Expected memory cache bounded <= 300 bytes, got ${stats.memoryBytes}", stats.memoryBytes <= 300L)
        // 最も古い app1 は追い出され、最新の app6 は残る
        val oldest = parseIconUrl(urls.first())
        val newest = parseIconUrl(urls.last())
        assertNull(coordinator.openVerifiedIconBytes(oldest.hash, oldest.epoch, oldest.revision))
        assertNotNull(coordinator.openVerifiedIconBytes(newest.hash, newest.epoch, newest.revision))
    }

    @Test
    fun pruneForActiveComponents_preventsResurrectionOfUninstalledAppAndSkipsOnClearSeqChange() {
        val dir = tempFolder.newFolder("prune_race")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(1L, 1000L)) },
            iconRenderer = { comp, _ ->
                if (comp == "com.example.uninstalled/.Main") {
                    entered.countDown()
                    assertTrue(release.await(5, TimeUnit.SECONDS))
                }
                IconRenderOutcome.Success(createValidWebpBytes(96))
            },
        )

        val executor = Executors.newSingleThreadExecutor()
        try {
            val staleRef = AtomicReference<IconResolveResult>()
            val done = CountDownLatch(1)
            executor.execute {
                try {
                    staleRef.set(coordinator.resolveComponent("com.example.uninstalled/.Main"))
                } finally {
                    done.countDown()
                }
            }

            assertTrue(entered.await(5, TimeUnit.SECONDS))

            // 取得進行中にアンインストールを反映した正常一覧の孤立掃除が走る
            coordinator.pruneForActiveComponents(listOf("com.example.remaining/.Main"))

            release.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))

            // 削除済みアプリの古い取得結果は書き戻されず、一時ファイルも残らない
            assertEquals(IconResolveStatus.STALE, staleRef.get().status)
            assertEquals(0, coordinator.stats().diskEntries)
            assertTrue(dir.listFiles()?.none { it.name.startsWith(".tmp-") } == true)

            // clearSeq 変化時は古い getApps 由来の prune が安全にスキップされる
            val seqBeforeClear = coordinator.currentClearSeq()
            coordinator.clearAll()
            val kept = coordinator.resolveComponent("com.example.remaining/.Main")
            assertEquals(IconResolveStatus.OK, kept.status)

            val skipped = coordinator.pruneForActiveComponents(
                activeComponents = emptyList(),
                expectedClearSeq = seqBeforeClear,
            )
            assertTrue(skipped.skippedDueToEpochChange)
            assertEquals(1, coordinator.stats().diskEntries)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun resolveBatch_clearAllMidBatch_marksAllItemsStaleWithoutRenderingRemainingOrResurrectingCache() {
        val dir = tempFolder.newFolder("mid_batch_clear")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val firstEntered = CountDownLatch(1)
        val allowFirstFinish = CountDownLatch(1)
        val renderedComponents = mutableListOf<String>()

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(1L, 1000L)) },
            iconRenderer = { comp, _ ->
                synchronized(renderedComponents) {
                    renderedComponents.add(comp)
                }
                if (comp == "com.example.one/.Main") {
                    firstEntered.countDown()
                    assertTrue(allowFirstFinish.await(5, TimeUnit.SECONDS))
                }
                IconRenderOutcome.Success(createValidWebpBytes(96))
            },
        )

        val targets = listOf(
            "com.example.one/.Main",
            "com.example.two/.Main",
            "com.example.three/.Main",
        )
        val batchSnapshot = coordinator.captureBatchSnapshot(targets)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val batchResultRef = AtomicReference<Map<String, IconResolveResult>>()
            val done = CountDownLatch(1)
            executor.execute {
                try {
                    batchResultRef.set(
                        coordinator.resolveBatch(
                            componentNames = targets,
                            batchSnapshot = batchSnapshot,
                        ),
                    )
                } finally {
                    done.countDown()
                }
            }

            assertTrue(firstEntered.await(5, TimeUnit.SECONDS))
            // 1 件目の描画中に clearAll() を実行
            val cleared = coordinator.clearAll()
            assertEquals(2L, cleared.newEpoch)

            allowFirstFinish.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))

            val results = batchResultRef.get()
            assertEquals(3, results.size)
            for (comp in targets) {
                assertEquals("Expected STALE for $comp", IconResolveStatus.STALE, results[comp]?.status)
                assertNull(results[comp]?.url)
            }
            // 2 件目・3 件目はバッチ世代不一致で即時打ち切られ、レンダリング自体も呼ばれない
            synchronized(renderedComponents) {
                assertEquals(listOf("com.example.one/.Main"), renderedComponents)
            }
            val stats = coordinator.stats()
            assertEquals(0, stats.memoryEntries)
            assertEquals(0, stats.diskEntries)
            assertTrue(dir.listFiles()?.none { it.name.endsWith(".webp") || it.name.startsWith(".tmp-") } == true)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun resolveBatch_clearWhileQueuedInWorkerPool_marksEntireQueuedBatchStaleWithZeroRenders() {
        val dir = tempFolder.newFolder("queued_batch_clear")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val blockerEntered = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        val queuedRenderCount = AtomicInteger(0)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(1L, 1000L)) },
            iconRenderer = { comp, _ ->
                if (comp == "com.example.blocker/.Main") {
                    blockerEntered.countDown()
                    assertTrue(releaseBlocker.await(5, TimeUnit.SECONDS))
                } else {
                    queuedRenderCount.incrementAndGet()
                }
                IconRenderOutcome.Success(createValidWebpBytes(96))
            },
        )

        // 1 スレッドプールで先行バッチが占有中、後続バッチをキュー待機させた状態でクリアを実行する
        val singleWorker = Executors.newSingleThreadExecutor()
        try {
            val blockerTargets = listOf("com.example.blocker/.Main")
            val blockerSnapshot = coordinator.captureBatchSnapshot(blockerTargets)
            val blockerDone = CountDownLatch(1)
            val blockerResultRef = AtomicReference<Map<String, IconResolveResult>>()
            singleWorker.execute {
                try {
                    blockerResultRef.set(coordinator.resolveBatch(blockerTargets, batchSnapshot = blockerSnapshot))
                } finally {
                    blockerDone.countDown()
                }
            }
            assertTrue(blockerEntered.await(5, TimeUnit.SECONDS))

            // 受付時点で世代スナップショットを取得してキュー待機に入るバッチ
            val queuedTargets = listOf("com.example.queued1/.Main", "com.example.queued2/.Main")
            val queuedSnapshot = coordinator.captureBatchSnapshot(queuedTargets)
            val queuedDone = CountDownLatch(1)
            val queuedResultRef = AtomicReference<Map<String, IconResolveResult>>()
            singleWorker.execute {
                try {
                    queuedResultRef.set(coordinator.resolveBatch(queuedTargets, batchSnapshot = queuedSnapshot))
                } finally {
                    queuedDone.countDown()
                }
            }

            // IconCacheManager.clearAllAsync と同様に、受付時点で beginClear() し、ワーカーへ completeClear() を投入する
            coordinator.beginClear()
            val clearDone = CountDownLatch(1)
            val clearResultRef = AtomicReference<IconCacheClearResult>()
            singleWorker.execute {
                try {
                    clearResultRef.set(coordinator.completeClear())
                } finally {
                    clearDone.countDown()
                }
            }

            // 先行ブロッカーを解放すると、待機中バッチも完全 STALE 化され、その後に completeClear が完了する
            releaseBlocker.countDown()
            assertTrue(blockerDone.await(5, TimeUnit.SECONDS))
            assertTrue(queuedDone.await(5, TimeUnit.SECONDS))
            assertTrue(clearDone.await(5, TimeUnit.SECONDS))

            assertEquals(IconResolveStatus.STALE, blockerResultRef.get()["com.example.blocker/.Main"]?.status)
            for (comp in queuedTargets) {
                assertEquals(IconResolveStatus.STALE, queuedResultRef.get()[comp]?.status)
            }
            assertEquals("Queued batch must not render any icons after clear", 0, queuedRenderCount.get())
            assertEquals(2L, clearResultRef.get().newEpoch)
            assertEquals(0, coordinator.stats().memoryEntries)
            assertEquals(0, coordinator.stats().diskEntries)
        } finally {
            singleWorker.shutdownNow()
        }
    }

    @Test
    fun appListUpdateDuringBatchAndDelayedDisappearedApp_preventsResurrectionAndBlocksDelivery() {
        val dir = tempFolder.newFolder("list_update_race")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val removedRenderEntered = CountDownLatch(1)
        val allowRemovedRenderFinish = CountDownLatch(1)
        val currentVersion = AtomicLong(1L)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = {
                PackageVersionLookup.Found(PackageVersionStamp(currentVersion.get(), currentVersion.get() * 1000L))
            },
            iconRenderer = { comp, _ ->
                if (comp == "com.example.removed/.Main" && currentVersion.get() == 1L) {
                    removedRenderEntered.countDown()
                    assertTrue(allowRemovedRenderFinish.await(5, TimeUnit.SECONDS))
                }
                IconRenderOutcome.Success(createValidWebpBytes(80 + currentVersion.get().toInt() * 16, tag = currentVersion.get().toByte()))
            },
        )

        // 初期状態: keep と existingRemoved の 2 アプリが存在し、existingRemoved はキャッシュ済み
        coordinator.recordAuthoritativeAppList(
            listOf("com.example.keep/.Main", "com.example.removed/.Main", "com.example.existingRemoved/.Main"),
        )
        val existingRemovedRes = coordinator.resolveComponent("com.example.existingRemoved/.Main")
        assertEquals(IconResolveStatus.OK, existingRemovedRes.status)
        val parsedExistingRemoved = parseIconUrl(existingRemovedRes.url)

        // アプリ一覧更新と同時に [removed, keep] のバッチ取得が走る
        val batchTargets = listOf("com.example.removed/.Main", "com.example.keep/.Main")
        val batchSnapshot = coordinator.captureBatchSnapshot(batchTargets)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val batchResultRef = AtomicReference<Map<String, IconResolveResult>>()
            val done = CountDownLatch(1)
            executor.execute {
                try {
                    batchResultRef.set(coordinator.resolveBatch(batchTargets, batchSnapshot = batchSnapshot))
                } finally {
                    done.countDown()
                }
            }

            assertTrue(removedRenderEntered.await(5, TimeUnit.SECONDS))

            // 取得途中でアプリ一覧更新が完了し、removed と existingRemoved が消失（ディスク掃除はまだ非同期実行前）
            val recordedEpoch = coordinator.recordAuthoritativeAppList(listOf("com.example.keep/.Main"))
            assertNotNull(recordedEpoch)

            // 非同期ディスク掃除の完了前であっても、消失済み existingRemoved の配信要求は即座に拒否される
            assertNull(
                coordinator.openVerifiedIconBytes(
                    parsedExistingRemoved.hash,
                    parsedExistingRemoved.epoch,
                    parsedExistingRemoved.revision,
                ),
            )

            // 非同期ディスク孤立掃除を実行
            val pruned = coordinator.pruneDiskOrphans(
                activeComponents = listOf("com.example.keep/.Main"),
                expectedActiveListEpoch = recordedEpoch,
            )
            assertEquals(1, pruned.prunedFiles)
            assertFalse(File(dir, "${parsedExistingRemoved.hash}.webp").exists())

            // 進行中バッチを再開: removed は STALE として破棄され、一覧に残る keep のみ正常に解決される
            allowRemovedRenderFinish.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))

            val batchResults = batchResultRef.get()
            assertEquals(IconResolveStatus.STALE, batchResults["com.example.removed/.Main"]?.status)
            assertEquals(IconResolveStatus.OK, batchResults["com.example.keep/.Main"]?.status)
            assertEquals(1, coordinator.stats().diskEntries)

            // 孤立削除後のさらなる遅延取得（アンインストール前の古いスナップショット利用）でも復活しない
            val delayedRemoved = coordinator.resolveComponent(
                componentName = "com.example.removed/.Main",
                batchSnapshot = batchSnapshot,
            )
            assertEquals(IconResolveStatus.STALE, delayedRemoved.status)
            assertEquals(1, coordinator.stats().diskEntries)

            // 仮に removed が再インストール (v2) されて一覧に復帰しても、
            // 消失前スナップショット (batchSnapshot) からの古い取得は復活させない
            currentVersion.set(2L)
            coordinator.recordAuthoritativeAppList(listOf("com.example.keep/.Main", "com.example.removed/.Main"))
            val abaStale = coordinator.resolveComponent(
                componentName = "com.example.removed/.Main",
                batchSnapshot = batchSnapshot,
            )
            assertEquals(IconResolveStatus.STALE, abaStale.status)
            // 一覧復帰後の新スナップショットなら v2 が正常に解決される
            val reinstalledV2 = coordinator.resolveComponent("com.example.removed/.Main")
            assertEquals(IconResolveStatus.OK, reinstalledV2.status)
            assertEquals(2, coordinator.stats().diskEntries)

            // バージョン無効化 (invalidateVersionCache) をまたいだ古いバッチスナップショットも即時 STALE になる
            val preRefreshSnapshot = coordinator.captureBatchSnapshot(listOf("com.example.keep/.Main"))
            coordinator.invalidateVersionCache()
            val staleAfterVersionInvalidate = coordinator.resolveBatch(
                listOf("com.example.keep/.Main"),
                batchSnapshot = preRefreshSnapshot,
            )
            assertEquals(IconResolveStatus.STALE, staleAfterVersionInvalidate["com.example.keep/.Main"]?.status)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun staleEpochAndRevisionUrls_areRejectedAtDeliveryTime() {
        val dir = tempFolder.newFolder("stale_url_delivery")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val renderSeq = AtomicInteger(0)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(1L, 1000L)) },
            iconRenderer = { _, _ ->
                val seq = renderSeq.incrementAndGet()
                IconRenderOutcome.Success(createValidWebpBytes(72 + seq * 12, tag = seq.toByte()))
            },
        )

        // 1. 初期生成: g=1, r=1
        val initial = coordinator.resolveComponent("com.example.icon/.Main")
        assertEquals(IconResolveStatus.OK, initial.status)
        val v1 = parseIconUrl(initial.url)
        assertEquals(1L, v1.epoch)
        val bytesV1 = coordinator.openVerifiedIconBytes(v1.hash, v1.epoch, v1.revision)
        assertNotNull(bytesV1)

        // 2. 強制再生成: 同一 hash・同一 epoch (g=1) だが revision が進み r=2 になる
        val regenerated = coordinator.resolveComponent("com.example.icon/.Main", forceRegenerate = true)
        assertEquals(IconResolveStatus.OK, regenerated.status)
        val v2 = parseIconUrl(regenerated.url)
        assertEquals(v1.hash, v2.hash)
        assertEquals(v1.epoch, v2.epoch)
        assertTrue(v2.revision > v1.revision)

        // 古い revision (r=1) の URL アクセスは null (WebView 側で 404 no-store) を返す
        assertNull(coordinator.openVerifiedIconBytes(v1.hash, v1.epoch, v1.revision))
        // 未来の未発行 revision も拒否
        assertNull(coordinator.openVerifiedIconBytes(v2.hash, v2.epoch, v2.revision + 1L))
        // 現在の revision (r=2) は新しいバイト列を返す
        val bytesV2 = coordinator.openVerifiedIconBytes(v2.hash, v2.epoch, v2.revision)
        assertNotNull(bytesV2)
        assertNotEquals(bytesV1!!.size, bytesV2!!.size)

        // 3. clearAll() + 再生成: 同一 hash だが globalCacheEpoch が g=2 に進む
        val cleared = coordinator.clearAll()
        assertEquals(2L, cleared.newEpoch)
        val afterClear = coordinator.resolveComponent("com.example.icon/.Main")
        assertEquals(IconResolveStatus.OK, afterClear.status)
        val v3 = parseIconUrl(afterClear.url)
        assertEquals(v1.hash, v3.hash)
        assertEquals(2L, v3.epoch)
        assertTrue(v3.revision > v2.revision)

        // 古い epoch (g=1) は新旧いずれの revision でも拒否される
        assertNull(coordinator.openVerifiedIconBytes(v3.hash, v1.epoch, v2.revision))
        assertNull(coordinator.openVerifiedIconBytes(v3.hash, v1.epoch, v3.revision))
        // 新 epoch (g=2) でも古い revision (r=2) は拒否される
        assertNull(coordinator.openVerifiedIconBytes(v3.hash, v3.epoch, v2.revision))
        // 現在の (g=2, r=v3.revision) のみ配信成功する（L1 ヒット・L2 読み戻しの両経路で確認）
        val bytesV3Mem = coordinator.openVerifiedIconBytes(v3.hash, v3.epoch, v3.revision)
        assertNotNull(bytesV3Mem)
        coordinator.evictAllMemory()
        val bytesV3Disk = coordinator.openVerifiedIconBytes(v3.hash, v3.epoch, v3.revision)
        assertArrayEquals(bytesV3Mem, bytesV3Disk)
    }

    @Test
    fun twoPhaseInvalidate_blocksOldL2ReuseAndDeliveryBeforeDiskDeleteCompletesWhilePreservingUnrelated() {
        val dir = tempFolder.newFolder("two_phase_pending_disk")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val targetRenderSeq = AtomicInteger(0)
        val otherRenderSeq = AtomicInteger(0)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            // 同一 versionStamp (同じ contentHash) でも無効化後に旧 L2 を再利用させないことを検証
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(1L, 1_000L)) },
            iconRenderer = { comp, _ ->
                if (comp == "com.example.target/.Main") {
                    val seq = targetRenderSeq.incrementAndGet()
                    IconRenderOutcome.Success(createValidWebpBytes(80 + seq * 16, tag = seq.toByte()))
                } else {
                    val seq = otherRenderSeq.incrementAndGet()
                    IconRenderOutcome.Success(createValidWebpBytes(92, tag = (100 + seq).toByte()))
                }
            },
        )

        val oldTarget = coordinator.resolveComponent("com.example.target/.Main")
        val other = coordinator.resolveComponent("com.example.other/.Main")
        assertEquals(IconResolveStatus.OK, oldTarget.status)
        assertEquals(IconResolveStatus.OK, other.status)
        val oldTargetUrl = parseIconUrl(oldTarget.url)
        val otherUrl = parseIconUrl(other.url)
        assertTrue(File(dir, "${oldTargetUrl.hash}.webp").exists())

        // Phase 1 のみ実行（Phase 2 の L2 ディスク削除はまだ待機中）
        val token = coordinator.beginInvalidatePackages(listOf("com.example.target"))
        assertFalse(token.isEmpty())
        assertTrue("Old L2 file still exists on disk until phase 2 runs", File(dir, "${oldTargetUrl.hash}.webp").exists())

        // L2 削除完了前であっても、旧 URL の配信は 404 (null) で遮断される
        assertNull(coordinator.openVerifiedIconBytes(oldTargetUrl.hash, oldTargetUrl.epoch, oldTargetUrl.revision))

        // 無関係なアプリ (com.example.other) は L1 キャッシュのまま即ヒットし配信も継続する
        val otherHit = coordinator.resolveComponent("com.example.other/.Main")
        assertEquals(IconResolveSource.MEMORY_HIT, otherHit.source)
        assertNotNull(coordinator.openVerifiedIconBytes(otherUrl.hash, otherUrl.epoch, otherUrl.revision))

        // L2 削除完了前に対象アプリを再解決しても、旧 L2 ファイルを再利用せず必ず再生成する
        val freshTarget = coordinator.resolveComponent("com.example.target/.Main")
        assertEquals(IconResolveStatus.OK, freshTarget.status)
        assertEquals(IconResolveSource.RENDERED, freshTarget.source)
        assertEquals(2, targetRenderSeq.get())
        val freshTargetUrl = parseIconUrl(freshTarget.url)
        assertTrue(freshTargetUrl.revision > oldTargetUrl.revision)

        // 新規生成されたアイコンが正常配信される
        val freshBytes = coordinator.openVerifiedIconBytes(freshTargetUrl.hash, freshTargetUrl.epoch, freshTargetUrl.revision)
        assertArrayEquals(createValidWebpBytes(80 + 2 * 16, tag = 2), freshBytes)
    }

    @Test
    fun delayedL2DeleteAfterFreshRender_preservesLatestGenerationIcon() {
        val dir = tempFolder.newFolder("delayed_l2_delete")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val version = AtomicLong(1L)
        val renderSeq = AtomicInteger(0)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(version.get(), version.get() * 1_000L)) },
            iconRenderer = { _, _ ->
                val seq = renderSeq.incrementAndGet()
                IconRenderOutcome.Success(createValidWebpBytes(76 + seq * 20, tag = seq.toByte()))
            },
        )

        // v1 をキャッシュ（2 形状で 2 ファイル作成し、片方だけ先に最新化されるケースも検証）
        val v1System = coordinator.resolveComponent("com.example.app/.Main", maskShape = IconMaskShape.SYSTEM)
        val v1Circle = coordinator.resolveComponent("com.example.app/.Main", maskShape = IconMaskShape.CIRCLE)
        val v1CircleUrl = parseIconUrl(v1Circle.url)
        assertEquals(2, coordinator.stats().diskEntries)

        // Phase 1: パッケージ無効化開始
        val token = coordinator.beginInvalidatePackages(listOf("com.example.app"))

        // Phase 2 が遅延している間に v2 の SYSTEM アイコン生成が完了する
        version.set(2L)
        val v2System = coordinator.resolveComponent("com.example.app/.Main", maskShape = IconMaskShape.SYSTEM)
        assertEquals(IconResolveStatus.OK, v2System.status)
        assertEquals(IconResolveSource.RENDERED, v2System.source)
        val v2SystemUrl = parseIconUrl(v2System.url)

        // 遅延していた Phase 2 (completeInvalidatePackagesDisk) が後から実行される
        val removed = coordinator.completeInvalidatePackagesDisk(token)
        // 旧世代 (v1 CIRCLE) は削除され、最新世代 (v2 SYSTEM) は保護される
        assertEquals(1, removed)
        assertFalse(File(dir, "${v1CircleUrl.hash}.webp").exists())
        assertTrue(File(dir, "${v2SystemUrl.hash}.webp").exists())
        assertEquals(1, coordinator.stats().diskEntries)

        // 最新アイコンが L1・L2 双方から正常配信でき、v1 は拒否される
        assertNotNull(coordinator.openVerifiedIconBytes(v2SystemUrl.hash, v2SystemUrl.epoch, v2SystemUrl.revision))
        coordinator.evictAllMemory()
        assertNotNull(coordinator.openVerifiedIconBytes(v2SystemUrl.hash, v2SystemUrl.epoch, v2SystemUrl.revision))
        val v1SystemUrl = parseIconUrl(v1System.url)
        assertNull(coordinator.openVerifiedIconBytes(v1SystemUrl.hash, v1SystemUrl.epoch, v1SystemUrl.revision))
    }

    @Test
    fun continuousSamePackageUpdatesAndClearAllConflict_keepLatestAndAvoidStaleDeletes() {
        val dir = tempFolder.newFolder("continuous_updates_clear")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        val version = AtomicLong(1L)
        val renderSeq = AtomicInteger(0)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(version.get(), version.get() * 1_000L)) },
            iconRenderer = { _, _ ->
                val seq = renderSeq.incrementAndGet()
                IconRenderOutcome.Success(createValidWebpBytes(80 + seq * 12, tag = seq.toByte()))
            },
        )

        coordinator.resolveComponent("com.example.rapid/.Main")
        val staleGen0Snapshot = coordinator.captureBatchSnapshot(listOf("com.example.rapid/.Main"))

        // 同一パッケージの連続更新 (gen=1 -> gen=2)
        val token1 = coordinator.beginInvalidatePackages(listOf("com.example.rapid"))
        val staleGen1Snapshot = coordinator.captureBatchSnapshot(listOf("com.example.rapid/.Main"))
        val token2 = coordinator.beginInvalidatePackages(listOf("com.example.rapid"))

        // 旧世代スナップショットはいずれも STALE
        assertEquals(
            IconResolveStatus.STALE,
            coordinator.resolveComponent("com.example.rapid/.Main", batchSnapshot = staleGen0Snapshot).status,
        )
        assertEquals(
            IconResolveStatus.STALE,
            coordinator.resolveComponent("com.example.rapid/.Main", batchSnapshot = staleGen1Snapshot).status,
        )

        // gen=2 の最新アイコンを生成
        version.set(3L)
        val latest = coordinator.resolveComponent("com.example.rapid/.Main")
        assertEquals(IconResolveStatus.OK, latest.status)
        val latestUrl = parseIconUrl(latest.url)

        // 遅延していた token1 / token2 の L2 削除が順序逆転で走っても最新 gen=2 キャッシュを消さない
        coordinator.completeInvalidatePackagesDisk(token2)
        coordinator.completeInvalidatePackagesDisk(token1)
        assertTrue(File(dir, "${latestUrl.hash}.webp").exists())
        assertNotNull(coordinator.openVerifiedIconBytes(latestUrl.hash, latestUrl.epoch, latestUrl.revision))

        // さらに clearAll() との競合: 無効化トークン取得後に clearAll() して再生成した場合、
        // 古い clearSeq のトークンが新キャッシュを誤削除しない
        val tokenBeforeClear = coordinator.beginInvalidatePackages(listOf("com.example.rapid"))
        coordinator.clearAll()
        val afterClear = coordinator.resolveComponent("com.example.rapid/.Main")
        assertEquals(IconResolveStatus.OK, afterClear.status)
        val afterClearUrl = parseIconUrl(afterClear.url)
        assertEquals(0, coordinator.completeInvalidatePackagesDisk(tokenBeforeClear))
        assertTrue(File(dir, "${afterClearUrl.hash}.webp").exists())
        assertNotNull(coordinator.openVerifiedIconBytes(afterClearUrl.hash, afterClearUrl.epoch, afterClearUrl.revision))
    }

    @Test
    fun staleAppListResult_cannotRollbackAuthoritativeListOrPruneNewApps() {
        val dir = tempFolder.newFolder("stale_list_no_rollback")
        val diskStore = IconDiskCacheStore(directory = dir)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(1L, 1_000L)) },
            iconRenderer = { _, _ -> IconRenderOutcome.Success(createValidWebpBytes(96)) },
        )

        // 新しい一覧結果 (changeSeq=2, queryOrderSeq=2): appA と appB が存在
        val newerEpoch = coordinator.recordAuthoritativeAppList(
            activeComponents = listOf("com.example.a/.Main", "com.example.b/.Main"),
            snapshotChangeSeq = 2L,
            snapshotQueryOrderSeq = 2L,
            currentChangeSeq = 2L,
        )
        assertNotNull(newerEpoch)

        val iconA = coordinator.resolveComponent("com.example.a/.Main")
        val iconB = coordinator.resolveComponent("com.example.b/.Main")
        assertEquals(IconResolveStatus.OK, iconA.status)
        assertEquals(IconResolveStatus.OK, iconB.status)
        val urlB = parseIconUrl(iconB.url)

        // 古い一覧結果 (changeSeq=1, queryOrderSeq=1, appB 未反映) が遅れて到着 -> 拒否され巻き戻らない
        val staleEpoch = coordinator.recordAuthoritativeAppList(
            activeComponents = listOf("com.example.a/.Main"),
            snapshotChangeSeq = 1L,
            snapshotQueryOrderSeq = 1L,
            currentChangeSeq = 2L,
        )
        assertNull(staleEpoch)

        // 同一 changeSeq=2 でも古い queryOrderSeq=1 は拒否される
        val staleOrderEpoch = coordinator.recordAuthoritativeAppList(
            activeComponents = listOf("com.example.a/.Main"),
            snapshotChangeSeq = 2L,
            snapshotQueryOrderSeq = 1L,
            currentChangeSeq = 2L,
        )
        assertNull(staleOrderEpoch)

        // 取得後に currentChangeSeq=3 へ進んだスナップショット (snapshotChangeSeq=2 < 3) も拒否される
        val overtakenEpoch = coordinator.recordAuthoritativeAppList(
            activeComponents = listOf("com.example.a/.Main"),
            snapshotChangeSeq = 2L,
            snapshotQueryOrderSeq = 3L,
            currentChangeSeq = 3L,
        )
        assertNull(overtakenEpoch)

        // 非同期 pruneDiskOrphans も currentChangeSeq が進んでいればスキップし、appB を削除しない
        val skippedPrune = coordinator.pruneDiskOrphans(
            activeComponents = listOf("com.example.a/.Main"),
            expectedActiveListEpoch = newerEpoch,
            snapshotChangeSeq = 2L,
            currentChangeSeq = 3L,
        )
        assertTrue(skippedPrune.skippedDueToEpochChange)
        assertEquals(0, skippedPrune.prunedFiles)
        assertTrue(File(dir, "${urlB.hash}.webp").exists())
        assertNotNull(coordinator.openVerifiedIconBytes(urlB.hash, urlB.epoch, urlB.revision))
    }

    @Test
    fun twoPhaseInvalidate_coexistsSafelyWithLruEviction() {
        val dir = tempFolder.newFolder("two_phase_lru")
        // maxEntries=2 で LRU 追い出しが発生しやすい設定
        val diskStore = IconDiskCacheStore(directory = dir, maxBytes = 1024 * 1024, maxEntries = 2, lowWatermarkRatio = 1.0)
        val memCache = ByteArrayLruCache(maxSizeBytes = 1024 * 1024)
        var nowMs = 1_000L
        val renderSeq = AtomicInteger(0)

        val coordinator = IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memCache,
            versionProvider = { PackageVersionLookup.Found(PackageVersionStamp(1L, 1_000L)) },
            iconRenderer = { _, _ ->
                val seq = renderSeq.incrementAndGet()
                IconRenderOutcome.Success(createValidWebpBytes(80 + seq * 8, tag = seq.toByte()))
            },
            clockMs = { nowMs },
        )

        val res1 = coordinator.resolveComponent("com.example.one/.Main")
        nowMs += 1_000L
        val res2 = coordinator.resolveComponent("com.example.two/.Main")
        val url2 = parseIconUrl(res2.url)

        // one の 2 段階無効化を開始し、L2 削除前に three を追加して one が LRU 追い出しされる
        val token = coordinator.beginInvalidatePackages(listOf("com.example.one"))
        nowMs += 1_000L
        val res3 = coordinator.resolveComponent("com.example.three/.Main")
        val url3 = parseIconUrl(res3.url)

        // 既に LRU で追い出された one に対する遅延 L2 削除が安全に 0 件で完了し、two / three を壊さない
        assertEquals(0, coordinator.completeInvalidatePackagesDisk(token))
        assertNotNull(coordinator.openVerifiedIconBytes(url2.hash, url2.epoch, url2.revision))
        assertNotNull(coordinator.openVerifiedIconBytes(url3.hash, url3.epoch, url3.revision))
        val url1 = parseIconUrl(res1.url)
        assertNull(coordinator.openVerifiedIconBytes(url1.hash, url1.epoch, url1.revision))
    }
}
