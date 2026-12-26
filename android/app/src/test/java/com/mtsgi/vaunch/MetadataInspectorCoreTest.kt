package com.mtsgi.vaunch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private class FakeBundleReader(
    private val map: Map<String, Any?>,
    private val throwOnKeys: Boolean = false,
    private val failingKeys: Set<String> = emptySet(),
) : MetadataInspectorCore.BundleReader {
    override fun identityToken(): Any = this

    override fun sortedKeys(): List<String> {
        if (throwOnKeys) {
            throw RuntimeException("Simulated BadParcelableException")
        }
        return map.keys.sorted()
    }

    override fun getRawValue(key: String): Any? {
        if (key in failingKeys) {
            throw RuntimeException("Simulated per-key BadParcelableException")
        }
        return map[key]
    }
}

private class ToxicUnknownObject {
    override fun toString(): String {
        fail("toString() must never be invoked on unsupported unknown objects")
        return "SHOULD_NEVER_RUN"
    }
}

class MetadataInspectorCoreTest {
    @Test
    fun extractMetadataCollection_preservesAllPrimitiveTypesAndLongPrecisionAndNonFiniteFloats() {
        val bundle = FakeBundleReader(
            mapOf(
                "01_str" to "hello",
                "02_cs" to StringBuilder("charseq"),
                "03_bool" to true,
                "04_byte" to 42.toByte(),
                "05_short" to 1234.toShort(),
                "06_int" to 987654,
                "07_char" to 'Z',
                "08_long_max" to Long.MAX_VALUE,
                "09_long_min" to Long.MIN_VALUE,
                "10_long_js_unsafe" to 9007199254740993L,
                "11_float_finite" to 0.1f,
                "12_float_nan" to Float.NaN,
                "13_float_pos_inf" to Float.POSITIVE_INFINITY,
                "14_float_neg_inf" to Float.NEGATIVE_INFINITY,
                "15_double_finite" to 3.141592653589793,
                "16_double_nan" to Double.NaN,
                "17_double_inf" to Double.POSITIVE_INFINITY,
                "18_null" to null,
            ),
        )

        val col = MetadataInspectorCore.extractMetadataCollection(bundle)
        assertEquals("ok", col.status)
        assertEquals(18, col.totalCount)
        assertEquals(18, col.returnedCount)
        assertFalse(col.truncated)

        val byKey = col.entries.associate { it.key to it.value }

        assertEquals(
            MetadataInspectorCore.ValueNode.StringNode("string", "String", "hello"),
            byKey["01_str"],
        )
        assertEquals("char_sequence", byKey["02_cs"]?.kind)
        assertEquals("charseq", (byKey["02_cs"] as MetadataInspectorCore.ValueNode.StringNode).value)
        assertEquals(true, (byKey["03_bool"] as MetadataInspectorCore.ValueNode.BooleanNode).value)
        assertEquals(42, (byKey["04_byte"] as MetadataInspectorCore.ValueNode.SmallIntNode).value)
        assertEquals("byte", byKey["04_byte"]?.kind)
        assertEquals(1234, (byKey["05_short"] as MetadataInspectorCore.ValueNode.SmallIntNode).value)
        assertEquals("short", byKey["05_short"]?.kind)
        assertEquals(987654, (byKey["06_int"] as MetadataInspectorCore.ValueNode.IntNode).value)
        assertEquals("Z", (byKey["07_char"] as MetadataInspectorCore.ValueNode.CharNode).value)
        assertEquals("9223372036854775807", (byKey["08_long_max"] as MetadataInspectorCore.ValueNode.LongNode).value)
        assertEquals("-9223372036854775808", (byKey["09_long_min"] as MetadataInspectorCore.ValueNode.LongNode).value)
        assertEquals("9007199254740993", (byKey["10_long_js_unsafe"] as MetadataInspectorCore.ValueNode.LongNode).value)

        val fFinite = byKey["11_float_finite"] as MetadataInspectorCore.ValueNode.FloatingNode
        assertEquals("finite", fFinite.numberState)
        assertEquals("0.1", fFinite.raw)
        assertNotNull(fFinite.value)

        val fNan = byKey["12_float_nan"] as MetadataInspectorCore.ValueNode.FloatingNode
        assertEquals("nan", fNan.numberState)
        assertNull(fNan.value)
        assertEquals("NaN", fNan.raw)

        val fPosInf = byKey["13_float_pos_inf"] as MetadataInspectorCore.ValueNode.FloatingNode
        assertEquals("positive_infinity", fPosInf.numberState)
        assertNull(fPosInf.value)

        val fNegInf = byKey["14_float_neg_inf"] as MetadataInspectorCore.ValueNode.FloatingNode
        assertEquals("negative_infinity", fNegInf.numberState)
        assertNull(fNegInf.value)

        val dNan = byKey["16_double_nan"] as MetadataInspectorCore.ValueNode.FloatingNode
        assertEquals("nan", dNan.numberState)
        assertNull(dNan.value)

        assertEquals("null", byKey["18_null"]?.kind)
    }

    @Test
    fun extractMetadataCollection_handlesArraysListsNestedBundlesCyclesUnknownAndUnreadable() {
        val cyclicMap = LinkedHashMap<String, Any?>()
        val cyclicBundle = FakeBundleReader(cyclicMap)
        cyclicMap["self"] = cyclicBundle

        val cyclicList = ArrayList<Any?>()
        cyclicList.add("first")
        cyclicList.add(cyclicList)

        val nested = FakeBundleReader(mapOf("nested_long" to 9007199254740995L, "nested_bool" to false))
        val root = FakeBundleReader(
            map = mapOf(
                "arr_int" to intArrayOf(1, 2, 3),
                "arr_bytes" to byteArrayOf(0x00, 0x0A, 0xFF.toByte()),
                "arr_str" to arrayOf("a", null, "b"),
                "list_cyclic" to cyclicList,
                "bundle_nested" to nested,
                "bundle_cyclic" to cyclicBundle,
                "toxic_unknown" to ToxicUnknownObject(),
                "broken_key" to "ignored",
            ),
            failingKeys = setOf("broken_key"),
        )

        val col = MetadataInspectorCore.extractMetadataCollection(root)
        assertEquals("ok", col.status)
        val byKey = col.entries.associate { it.key to it.value }

        val arrInt = byKey["arr_int"] as MetadataInspectorCore.ValueNode.CollectionNode
        assertEquals("array", arrInt.kind)
        assertEquals("int[]", arrInt.androidType)
        assertEquals(3, arrInt.items.size)

        val byteArr = byKey["arr_bytes"] as MetadataInspectorCore.ValueNode.ByteArrayNode
        assertEquals(listOf(0, 10, 255), byteArr.bytes)
        assertEquals("00 0a ff", byteArr.hexPreview)

        val listNode = byKey["list_cyclic"] as MetadataInspectorCore.ValueNode.CollectionNode
        assertEquals("list", listNode.kind)
        assertEquals("cyclic_reference", (listNode.items[1] as MetadataInspectorCore.ValueNode.UnavailableNode).reason)

        val nestedNode = byKey["bundle_nested"] as MetadataInspectorCore.ValueNode.BundleNode
        assertEquals(2, nestedNode.entries.size)
        assertEquals("9007199254740995", (nestedNode.entries[1].value as MetadataInspectorCore.ValueNode.LongNode).value)

        val cyclicBundleNode = byKey["bundle_cyclic"] as MetadataInspectorCore.ValueNode.BundleNode
        assertEquals("cyclic_reference", (cyclicBundleNode.entries[0].value as MetadataInspectorCore.ValueNode.UnavailableNode).reason)

        val unknownNode = byKey["toxic_unknown"] as MetadataInspectorCore.ValueNode.UnsupportedNode
        assertEquals("unsupported", unknownNode.kind)
        assertEquals("ToxicUnknownObject", unknownNode.androidType)
        assertEquals("unsupported_type", unknownNode.reason)

        val unreadableNode = byKey["broken_key"] as MetadataInspectorCore.ValueNode.UnavailableNode
        assertEquals("unavailable", unreadableNode.kind)
        assertEquals("unreadable", unreadableNode.reason)
    }

    @Test
    fun extractMetadataCollection_handlesWholeBundleUnparcelFailureDistinctFromEmpty() {
        val emptyCol = MetadataInspectorCore.extractMetadataCollection(FakeBundleReader(emptyMap()))
        assertEquals("empty", emptyCol.status)
        assertNull(emptyCol.unavailableReason)

        val unreadableCol = MetadataInspectorCore.extractMetadataCollection(
            FakeBundleReader(emptyMap(), throwOnKeys = true),
        )
        assertEquals("unavailable", unreadableCol.status)
        assertEquals("unreadable", unreadableCol.unavailableReason)
    }

    @Test
    fun resolveVerifiedResourceRef_requiresExactNonAmbiguousManifestMatch() {
        val resId = 0x7f120001
        val otherResId = 0x7f120002
        val manifest = mapOf(
            "verified" to MetadataInspectorCore.ManifestResourceDecl(resourceId = resId, ambiguous = false),
            "ambiguous_dup" to MetadataInspectorCore.ManifestResourceDecl(resourceId = resId, ambiguous = true),
            "split_mismatch" to MetadataInspectorCore.ManifestResourceDecl(resourceId = otherResId, ambiguous = false),
        )
        val resolver: (Int) -> MetadataInspectorCore.ResolvedResourceName? = { id ->
            if (id == resId) {
                MetadataInspectorCore.ResolvedResourceName("com.example:xml/cfg", "xml", "com.example")
            } else {
                null
            }
        }

        // Exact manifest match -> annotated
        val verified = MetadataInspectorCore.resolveVerifiedResourceRef("verified", resId, manifest, resolver)
        assertNotNull(verified)
        assertEquals(resId, verified?.id)
        assertEquals("0x7f120001", verified?.hexId)
        assertEquals("com.example:xml/cfg", verified?.name)
        assertEquals("manifest_resource_attr", verified?.verifiedBy)

        // Coincidental integer without manifest declaration -> NOT annotated
        assertNull(MetadataInspectorCore.resolveVerifiedResourceRef("plain_int", resId, manifest, resolver))

        // Duplicate/ambiguous manifest declaration -> NOT annotated
        assertNull(MetadataInspectorCore.resolveVerifiedResourceRef("ambiguous_dup", resId, manifest, resolver))

        // Split APK mismatch (manifest id != bundle int value) -> NOT annotated
        assertNull(MetadataInspectorCore.resolveVerifiedResourceRef("split_mismatch", resId, manifest, resolver))
    }

    @Test
    fun truncationCaps_enforceStringSurrogateSafetyCollectionDepthAndFinalUtf8ByteBudget() {
        // Surrogate pair safety: "a" + "😀" (length 3: index 0='a', 1=high, 2=low) truncated to 2 must yield "a"
        assertEquals("a", MetadataInspectorCore.truncateUtf16Safe("a\uD83D\uDE00b", 2))
        assertEquals("a\uD83D\uDE00", MetadataInspectorCore.truncateUtf16Safe("a\uD83D\uDE00b", 3))

        // Deep nesting + item caps + string cap
        val deep3 = FakeBundleReader(mapOf("leaf" to "x"))
        val deep2 = FakeBundleReader(mapOf("d3" to deep3))
        val deep1 = FakeBundleReader(mapOf("d2" to deep2))
        val config = MetadataInspectorCore.ExtractionConfig(
            maxTopLevelEntries = 4,
            maxStringLength = 10,
            maxCollectionItems = 2,
            maxByteArrayBytes = 3,
            maxNestedBundleEntries = 1,
            maxNestingDepth = 2,
            maxPayloadBytes = 2048,
        )
        val root = FakeBundleReader(
            mapOf(
                "k1_long" to "0123456789ABCDEF",
                "k2_arr" to intArrayOf(10, 20, 30, 40),
                "k3_bytes" to byteArrayOf(1, 2, 3, 4, 5),
                "k4_deep" to deep1,
                "k5_omitted" to "should_omit",
            ),
        )
        val col = MetadataInspectorCore.extractMetadataCollection(root, config = config)
        assertTrue(col.truncated)
        assertEquals(5, col.totalCount)
        assertEquals(4, col.returnedCount)
        assertEquals(1, col.omittedCount)
        assertTrue(col.truncationReasons.contains("max_entries"))
        assertTrue(col.truncationReasons.contains("max_string_length"))
        assertTrue(col.truncationReasons.contains("max_items"))
        assertTrue(col.truncationReasons.contains("max_bytes"))
        assertTrue(col.truncationReasons.contains("max_depth"))

        val byKey = col.entries.associate { it.key to it.value }
        val strNode = byKey["k1_long"] as MetadataInspectorCore.ValueNode.StringNode
        assertTrue(strNode.truncated)
        assertEquals(16, strNode.originalLength)
        assertEquals(10, strNode.returnedLength)

        val arrNode = byKey["k2_arr"] as MetadataInspectorCore.ValueNode.CollectionNode
        assertTrue(arrNode.truncated)
        assertEquals(4, arrNode.totalLength)
        assertEquals(2, arrNode.omittedCount)

        val byteNode = byKey["k3_bytes"] as MetadataInspectorCore.ValueNode.ByteArrayNode
        assertTrue(byteNode.truncated)
        assertEquals(5, byteNode.totalLength)
        assertEquals(2, byteNode.omittedCount)

        // Exact UTF-8 serialized byte budget enforcement with heavy escaping & multi-byte UTF-8
        val tightConfig = MetadataInspectorCore.ExtractionConfig(
            maxPayloadBytes = 1400,
        )
        val escapedPayload = "\"\\\n\u0001日本語テスト".repeat(20)
        val heavyEntries = (1..25).associate { idx ->
            "key_${idx.toString().padStart(2, '0')}" to escapedPayload
        }
        val heavyCol = MetadataInspectorCore.extractMetadataCollection(
            FakeBundleReader(heavyEntries),
            config = tightConfig,
        )
        val model = makeSampleInspectionModel(heavyCol, isWebApk = false)
        val serialized = MetadataInspectorCore.buildSerializedInspection(model)
        assertTrue(
            "Final UTF-8 bytes (${serialized.utf8Bytes}) must stay <= ${tightConfig.maxPayloadBytes}",
            serialized.utf8Bytes <= tightConfig.maxPayloadBytes,
        )
        assertTrue(serialized.model.metadataCollection.truncated)
        assertTrue(serialized.model.metadataCollection.truncationReasons.contains("max_payload_budget"))
        assertEquals(
            serialized.model.metadataCollection.totalCount - serialized.model.metadataCollection.returnedCount,
            serialized.model.metadataCollection.omittedCount,
        )
    }

    @Test
    fun serializeInspectionToJson_handlesSpecialKeysAndNonFiniteNumbersSafely() {
        val bundle = FakeBundleReader(
            mapOf(
                "__proto__" to "proto_val",
                "constructor" to Float.NaN,
                "" to "empty_key_val",
                "quote\"slash\\ctrl\u0007" to Long.MAX_VALUE,
            ),
        )
        val col = MetadataInspectorCore.extractMetadataCollection(bundle)
        val model = makeSampleInspectionModel(col, isWebApk = false)
        val json = MetadataInspectorCore.serializeInspectionToJson(model)

        assertTrue(json.contains("\"key\":\"__proto__\""))
        assertTrue(json.contains("\"key\":\"constructor\""))
        assertTrue(json.contains("\"key\":\"\""))
        assertTrue(json.contains("quote\\\"slash\\\\ctrl\\u0007"))
        assertTrue(json.contains("\"value\":\"9223372036854775807\""))
        assertTrue(json.contains("\"numberState\":\"nan\",\"value\":null,\"raw\":\"NaN\""))
        assertTrue(json.contains("\"webApk\":null"))
        assertFalse(json.contains(":NaN"))
        assertFalse(json.contains(":Infinity"))
    }

    @Test
    fun extractWebApkDetail_extractsKnownFieldsHostLabelFallbackAndExtraKeysWithoutDuplication() {
        val bundle = FakeBundleReader(
            mapOf(
                MetadataInspectorCore.META_KEY_START_URL to "https://example.com/app/",
                MetadataInspectorCore.META_KEY_SCOPE to "https://example.com/",
                MetadataInspectorCore.META_KEY_THEME_COLOR to "4282562691L",
                MetadataInspectorCore.META_KEY_BACKGROUND_COLOR to "4294967295L",
                MetadataInspectorCore.META_KEY_MANIFEST_URL to "https://example.com/manifest.webmanifest",
                MetadataInspectorCore.META_KEY_DISPLAY_MODE to "standalone",
                MetadataInspectorCore.META_KEY_ORIENTATION to "portrait",
                MetadataInspectorCore.META_KEY_RUNTIME_HOST to "com.android.chrome",
                MetadataInspectorCore.META_KEY_SHELL_APK_VERSION to 165,
                MetadataInspectorCore.META_KEY_IS_NEW_STYLE to true,
                "org.chromium.webapk.shell_apk.customVendorFlag" to "enabled",
                "com.other.non_webapk" to "keep_in_raw_only",
            ),
        )
        val col = MetadataInspectorCore.extractMetadataCollection(bundle)
        val webApk = MetadataInspectorCore.extractWebApkDetail(
            entries = col.entries,
            runtimeHostLabelProvider = { pkg -> if (pkg == "com.android.chrome") "Chrome" else null },
        )

        assertEquals("https://example.com/app/", webApk.startUrl)
        assertEquals("https://example.com/", webApk.scope)
        assertEquals("4282562691L", webApk.themeColor)
        assertEquals("4294967295L", webApk.backgroundColor)
        assertEquals("https://example.com/manifest.webmanifest", webApk.manifestUrl)
        assertEquals("standalone", webApk.displayMode)
        assertEquals("portrait", webApk.orientation)
        assertEquals("com.android.chrome", webApk.runtimeHost)
        assertEquals("Chrome", webApk.runtimeHostApplicationName)
        assertEquals("165", webApk.shellApkVersion)
        assertEquals(true, webApk.isNewStyleWebApk)
        assertEquals(listOf("org.chromium.webapk.shell_apk.customVendorFlag"), webApk.extraKeys)
    }

    @Test
    fun formatEpochMsToUtcIso_andPackageSourceAndClipboardLimit() {
        assertNull(MetadataInspectorCore.formatEpochMsToUtcIso(0L))
        assertNull(MetadataInspectorCore.formatEpochMsToUtcIso(-100L))
        assertEquals("1970-01-01T00:00:00.001Z", MetadataInspectorCore.formatEpochMsToUtcIso(1L))
        // 2024-02-29T12:34:56.789Z (leap day)
        assertEquals("2024-02-29T12:34:56.789Z", MetadataInspectorCore.formatEpochMsToUtcIso(1709210096789L))

        assertEquals("unspecified", MetadataInspectorCore.formatPackageSourceCode(0))
        assertEquals("store", MetadataInspectorCore.formatPackageSourceCode(2))
        assertEquals("local_file", MetadataInspectorCore.formatPackageSourceCode(3))
        assertEquals("downloaded_file", MetadataInspectorCore.formatPackageSourceCode(4))

        assertTrue(MetadataInspectorCore.isClipboardPayloadWithinLimit("abc", maxBytes = 3))
        assertFalse(MetadataInspectorCore.isClipboardPayloadWithinLimit("あ", maxBytes = 2)) // 3 UTF-8 bytes
    }

    @Test
    fun classifyPackageAvailability_distinguishesUninstallDisableActivityChangeVisibilityAndErrors() {
        // Transient unexpected error -> check_failed (never misclassified as uninstalled)
        assertEquals(
            "check_failed",
            MetadataInspectorCore.classifyPackageAvailability(
                apiLevel = 36,
                packageInfoFound = false,
                packageEnabled = null,
                securityException = false,
                unexpectedError = true,
                launchableComponents = emptyList(),
                inspectedComponentName = "com.example/.Main",
                observedRemovedEvent = false,
            ).state,
        )

        // SecurityException -> visibility_restricted
        assertEquals(
            "visibility_restricted",
            MetadataInspectorCore.classifyPackageAvailability(
                apiLevel = 36,
                packageInfoFound = false,
                packageEnabled = null,
                securityException = true,
                unexpectedError = false,
                launchableComponents = emptyList(),
                inspectedComponentName = "com.example/.Main",
                observedRemovedEvent = false,
            ).state,
        )

        // API 30+ NameNotFound without explicit removed event -> removed_or_restricted
        assertEquals(
            "removed_or_restricted",
            MetadataInspectorCore.classifyPackageAvailability(
                apiLevel = 36,
                packageInfoFound = false,
                packageEnabled = null,
                securityException = false,
                unexpectedError = false,
                launchableComponents = emptyList(),
                inspectedComponentName = "com.example/.Main",
                observedRemovedEvent = false,
            ).state,
        )

        // API 30+ NameNotFound WITH explicit removed event -> uninstalled
        assertEquals(
            "uninstalled",
            MetadataInspectorCore.classifyPackageAvailability(
                apiLevel = 36,
                packageInfoFound = false,
                packageEnabled = null,
                securityException = false,
                unexpectedError = false,
                launchableComponents = emptyList(),
                inspectedComponentName = "com.example/.Main",
                observedRemovedEvent = true,
            ).state,
        )

        // API 29 NameNotFound -> uninstalled (no API 30 visibility filtering)
        assertEquals(
            "uninstalled",
            MetadataInspectorCore.classifyPackageAvailability(
                apiLevel = 29,
                packageInfoFound = false,
                packageEnabled = null,
                securityException = false,
                unexpectedError = false,
                launchableComponents = emptyList(),
                inspectedComponentName = "com.example/.Main",
                observedRemovedEvent = false,
            ).state,
        )

        // Installed but disabled -> disabled
        assertEquals(
            "disabled",
            MetadataInspectorCore.classifyPackageAvailability(
                apiLevel = 36,
                packageInfoFound = true,
                packageEnabled = false,
                securityException = false,
                unexpectedError = false,
                launchableComponents = emptyList(),
                inspectedComponentName = "com.example/.Main",
                observedRemovedEvent = false,
            ).state,
        )

        // Installed & enabled, different launcher activity -> activity_changed
        val changed = MetadataInspectorCore.classifyPackageAvailability(
            apiLevel = 36,
            packageInfoFound = true,
            packageEnabled = true,
            securityException = false,
            unexpectedError = false,
            launchableComponents = listOf("com.example/.NewMain"),
            inspectedComponentName = "com.example/.Main",
            observedRemovedEvent = false,
        )
        assertEquals("activity_changed", changed.state)
        assertEquals("com.example/.NewMain", changed.replacementComponentName)

        // Installed & enabled, zero launcher activities -> no_launcher_activity
        assertEquals(
            "no_launcher_activity",
            MetadataInspectorCore.classifyPackageAvailability(
                apiLevel = 36,
                packageInfoFound = true,
                packageEnabled = true,
                securityException = false,
                unexpectedError = false,
                launchableComponents = emptyList(),
                inspectedComponentName = "com.example/.Main",
                observedRemovedEvent = false,
            ).state,
        )

        // Installed & inspected component present -> available
        assertEquals(
            "available",
            MetadataInspectorCore.classifyPackageAvailability(
                apiLevel = 36,
                packageInfoFound = true,
                packageEnabled = true,
                securityException = false,
                unexpectedError = false,
                launchableComponents = listOf("com.example/.Main"),
                inspectedComponentName = "com.example/.Main",
                observedRemovedEvent = false,
            ).state,
        )
    }

    @Test
    fun buildSerializedInspection_strictlyGuaranteesPayloadCapEvenWithOversizedWebApkAndBasicInfo() {
        val config = MetadataInspectorCore.ExtractionConfig(maxPayloadBytes = 262_144)
        val emptyCollection = MetadataInspectorCore.MetadataCollectionModel(
            status = "ok",
            totalCount = 3,
            returnedCount = 0,
            omittedCount = 3,
            truncated = true,
            truncationReasons = listOf("max_payload_budget"),
            limits = config,
            entries = emptyList(),
        )
        // Oversized WebAPK strings (e.g. > 300 KB total across startUrl/manifestUrl/scope/loggedIntentUrlParam)
        val oversizedWebApk = MetadataInspectorCore.WebApkDetailModel(
            startUrl = "https://example.com/" + "あ".repeat(40_000),
            scope = "https://example.com/" + "s".repeat(100_000),
            manifestUrl = "https://example.com/" + "\"".repeat(80_000),
            iconUrlsAndIconMurmur2Hashes = "h".repeat(120_000),
            extraKeys = (1..200).map { "org.chromium.webapk.extra_$it" },
        )
        val baseModel = makeSampleInspectionModel(emptyCollection, isWebApk = true).copy(
            webApk = oversizedWebApk,
        )
        val webApkResult = MetadataInspectorCore.buildSerializedInspection(baseModel)
        assertTrue(
            "Oversized WebAPK fallback must fit <= 262144 bytes, got ${webApkResult.utf8Bytes}",
            webApkResult.utf8Bytes <= 262_144,
        )
        assertEquals(webApkResult.utf8Bytes, webApkResult.json.toByteArray(Charsets.UTF_8).size)
        assertTrue(webApkResult.model.metadataCollection.truncated)
        assertTrue(webApkResult.model.metadataCollection.truncationReasons.contains("max_payload_budget"))

        // Oversized basicInfo free-form strings (> 300 KB) must also shrink strictly under 262_144 bytes
        val oversizedBasicModel = baseModel.copy(
            basicInfo = baseModel.basicInfo.copy(
                label = "L".repeat(200_000),
                versionName = MetadataInspectorCore.StringField("ok", "V".repeat(150_000)),
                installSource = baseModel.basicInfo.installSource.copy(
                    installingPackageLabel = "S".repeat(150_000),
                ),
            ),
        )
        val basicResult = MetadataInspectorCore.buildSerializedInspection(oversizedBasicModel)
        assertTrue(
            "Oversized basicInfo fallback must fit <= 262144 bytes, got ${basicResult.utf8Bytes}",
            basicResult.utf8Bytes <= 262_144,
        )
        assertEquals(basicResult.utf8Bytes, basicResult.json.toByteArray(Charsets.UTF_8).size)
        assertTrue(basicResult.model.metadataCollection.truncated)
        assertTrue(basicResult.model.metadataCollection.truncationReasons.contains("max_payload_budget"))

        // Impossible budget smaller than the minimal JSON envelope MUST throw PayloadSizeLimitExceededException
        val impossibleConfig = MetadataInspectorCore.ExtractionConfig(maxPayloadBytes = 64)
        val impossibleModel = makeSampleInspectionModel(
            emptyCollection.copy(limits = impossibleConfig),
            isWebApk = false,
        )
        var threw = false
        try {
            MetadataInspectorCore.buildSerializedInspection(impossibleModel)
        } catch (e: MetadataInspectorCore.PayloadSizeLimitExceededException) {
            threw = true
            assertEquals(64, e.maxBytes)
            assertTrue(e.actualBytes > 64)
        }
        assertTrue("Expected PayloadSizeLimitExceededException when budget < minimal envelope", threw)
    }

    private fun makeSampleInspectionModel(
        collection: MetadataInspectorCore.MetadataCollectionModel,
        isWebApk: Boolean,
    ): MetadataInspectorCore.InspectionModel {
        return MetadataInspectorCore.InspectionModel(
            packageName = "com.example.app",
            componentName = "com.example.app/.Main",
            inspectedAtIso = "2026-12-26T06:31:00.000Z",
            basicInfo = MetadataInspectorCore.BasicInfoModel(
                label = "Example",
                packageName = "com.example.app",
                componentName = "com.example.app/.Main",
                isSystemApp = false,
                isUpdatedSystemApp = false,
                isWebApk = isWebApk,
                versionName = MetadataInspectorCore.StringField("ok", "1.0.0"),
                versionCode = MetadataInspectorCore.VersionCodeField("ok", "100", "longVersionCode"),
                targetSdkVersion = MetadataInspectorCore.NumberField("ok", 36),
                minSdkVersion = MetadataInspectorCore.NumberField("ok", 24),
                firstInstallTime = MetadataInspectorCore.buildTimestampField(1709210096789L),
                lastUpdateTime = MetadataInspectorCore.buildTimestampField(1709210096789L),
                installSource = MetadataInspectorCore.InstallSourceModel(
                    status = "ok",
                    installingPackageName = "com.android.vending",
                    sourceApi = "getInstallSourceInfo",
                ),
            ),
            metadataCollection = collection,
            webApk = if (isWebApk) MetadataInspectorCore.extractWebApkDetail(collection.entries) else null,
            metadataStatus = collection.status,
        )
    }
}
