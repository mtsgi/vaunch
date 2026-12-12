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

    private fun extractHashFromUrl(url: String?): String {
        assertNotNull("Expected non-null icon URL", url)
        val path = url!!.substringBefore('?')
        assertTrue(path.startsWith(IconCacheKeyBuilder.VIRTUAL_ROUTE_PREFIX))
        assertTrue(path.endsWith(IconCacheKeyBuilder.FILE_EXTENSION))
        return path
            .removePrefix(IconCacheKeyBuilder.VIRTUAL_ROUTE_PREFIX)
            .removeSuffix(IconCacheKeyBuilder.FILE_EXTENSION)
    }

    @Test
    fun routeMatcher_strictlyValidatesSchemeHostPortUserInfoMethodMainFrameAndPath() {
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
        )
        assertEquals(IconRouteMatchResult.Matched(validHash), matched)

        // 明示 443 ポートも同一 Origin として許可
        assertEquals(
            IconRouteMatchResult.Matched(validHash),
            IconRouteMatcher.match(origin, "GET", false, "https", "localhost", 443, null, validPath),
        )

        // 異なる scheme / host / port / userInfo は独自ルートとして扱わない
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", false, "http", "localhost", -1, null, validPath),
        )
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", false, "https", "evil.example", -1, null, validPath),
        )
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", false, "https", "localhost", 8443, null, validPath),
        )
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", false, "https", "localhost", -1, "user", validPath),
        )

        // 通常アセットは Capacitor 標準処理へ委譲
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", false, "https", "localhost", -1, null, "/assets/index.js"),
        )
        assertEquals(
            IconRouteMatchResult.NotIconRoute,
            IconRouteMatcher.match(origin, "GET", true, "https", "localhost", -1, null, "/"),
        )

        // /_vaunch_icon_/ 配下の不正リクエスト（パストラバーサル・大文字・拡張子偽装・POST・メインフレーム）は遮断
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
                IconRouteMatcher.match(origin, "GET", false, "https", "localhost", -1, null, badPath),
            )
        }
        assertEquals(
            IconRouteMatchResult.InvalidIconRoute,
            IconRouteMatcher.match(origin, "POST", false, "https", "localhost", -1, null, validPath),
        )
        assertEquals(
            IconRouteMatchResult.InvalidIconRoute,
            IconRouteMatcher.match(origin, "GET", true, "https", "localhost", -1, null, validPath),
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
            assertTrue(fresh.url!!.contains("?g=2&r="))
            val hash = extractHashFromUrl(fresh.url)
            assertNotNull(coordinator.openVerifiedIconBytes(hash))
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
        val hash1 = extractHashFromUrl(first.url)
        val bytes1 = coordinator.openVerifiedIconBytes(hash1)
        assertNotNull(bytes1)

        // 通常解決は L1 ヒットで同一 URL
        val cached = coordinator.resolveComponent("com.example.same/.Main", forceRegenerate = false)
        assertEquals(IconResolveSource.MEMORY_HIT, cached.source)
        assertEquals(first.url, cached.url)

        // 強制再生成は同一 hash でもリビジョン r を進めて URL を更新し、新しいバイト列を配信する
        val forced = coordinator.resolveComponent("com.example.same/.Main", forceRegenerate = true)
        assertEquals(IconResolveStatus.OK, forced.status)
        assertEquals(IconResolveSource.RENDERED, forced.source)
        assertEquals(hash1, extractHashFromUrl(forced.url))
        assertNotEquals("Forced regeneration must produce a distinct cache-busting URL", first.url, forced.url)
        assertEquals(2, renderSeq.get())

        val bytes2 = coordinator.openVerifiedIconBytes(hash1)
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
        assertNull(coordinator.openVerifiedIconBytes(hash))

        // 2. 正常書込後に強制再生成でリネーム失敗しても、既存完成ファイルを直接上書き・破壊しない
        shouldFailRename.set(false)
        val ok = coordinator.resolveComponent("com.example.fail/.Main")
        assertEquals(IconResolveStatus.OK, ok.status)
        assertArrayEquals(initialBytes, coordinator.openVerifiedIconBytes(hash))

        renderPhase.set(2)
        shouldFailRename.set(true)
        val failedOverwrite = coordinator.resolveComponent("com.example.fail/.Main", forceRegenerate = true)
        assertEquals(IconResolveStatus.ERROR, failedOverwrite.status)
        // 元の完成ファイルは破壊されていない
        assertArrayEquals(initialBytes, coordinator.openVerifiedIconBytes(hash))
        assertTrue(dir.listFiles()?.none { it.name.startsWith(".tmp-") } == true)

        // 3. ディスク上のファイルが外部要因で途中切断・破損された場合、配信時に検知して null を返し掃除する
        coordinator.evictAllMemory()
        File(dir, "$hash.webp").writeBytes(byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x50, 0x00, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50, 0x01))
        assertNull(coordinator.openVerifiedIconBytes(hash))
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
        assertArrayEquals(validBytes, coordinator.openVerifiedIconBytes(validHash))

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
        val keepV2Hash = extractHashFromUrl(keepV2.url)
        assertNotEquals(keepV1Hash, keepV2Hash)
        assertFalse("Old version file should be replaced on update", File(dir, "$keepV1Hash.webp").exists())
        assertTrue(File(dir, "$keepV2Hash.webp").exists())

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
            encodedPath = keepV2.url!!.substringBefore('?'),
        )
        assertEquals(IconRouteMatchResult.Matched(keepV2Hash), matchedAfterRecovery)
        val servedBytes = session2.openVerifiedIconBytes(keepV2Hash)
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
        assertNull(coordinator.openVerifiedIconBytes(extractHashFromUrl(urls.first())))
        assertNotNull(coordinator.openVerifiedIconBytes(extractHashFromUrl(urls.last())))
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
            val kept = coordinator.resolveComponent("com.example.newapp/.Main")
            assertEquals(IconResolveStatus.OK, kept.status)

            val skipped = coordinator.pruneForActiveComponents(
                activeComponents = listOf("com.example.remaining/.Main"),
                expectedClearSeq = seqBeforeClear,
            )
            assertTrue(skipped.skippedDueToEpochChange)
            assertEquals(1, coordinator.stats().diskEntries)
        } finally {
            executor.shutdownNow()
        }
    }
}
