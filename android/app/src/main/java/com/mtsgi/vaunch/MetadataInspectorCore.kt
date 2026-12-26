package com.mtsgi.vaunch

import java.util.IdentityHashMap
import java.util.Locale

/**
 * Issue #12 アプリメタデータ閲覧機能（開発者向けインスペクター）の
 * Android フレームワーク非依存コアロジック。
 *
 * - 元のキー・型・値を可能な限り忠実に構造化し、Long 精度損失・非有限数 JSONException・
 *   未知型への任意 toString()・任意クラスデシリアライズ・循環参照・プロトタイプ汚染を防止する。
 * - 文字列・件数・ネスト深度の上限に加え、JSON エスケープ・型ラッパー・マルチバイト UTF-8 を含む
 *   最終シリアライズ UTF-8 バイト予算を厳密に保証する。
 * - リソース参照はマニフェスト解析の android:resource と実際の Bundle Int 値が完全一致する場合のみ補足する。
 * - WebAPK 拡張情報はワイヤ上でメタデータ配列を重複保持せず、抽出済みフィールドと余剰キー名のみ保持する。
 */
object MetadataInspectorCore {
    const val SCHEMA_VERSION = 2

    const val DEFAULT_MAX_TOP_LEVEL_ENTRIES = 500
    const val DEFAULT_MAX_STRING_LENGTH = 16_384
    const val DEFAULT_MAX_COLLECTION_ITEMS = 100
    const val DEFAULT_MAX_BYTE_ARRAY_BYTES = 256
    const val DEFAULT_MAX_NESTED_BUNDLE_ENTRIES = 100
    const val DEFAULT_MAX_NESTING_DEPTH = 6
    const val DEFAULT_MAX_PAYLOAD_BYTES = 262_144 // 256 KB UTF-8 final wire JSON
    const val DEFAULT_MAX_CLIPBOARD_BYTES = 393_216 // 384 KB UTF-8 clipboard transfer cap
    const val DEFAULT_MAX_MANIFEST_XML_EVENTS = 20_000

    private const val WEBAPK_KEY_PREFIX = "org.chromium.webapk."
    const val META_KEY_START_URL = "org.chromium.webapk.shell_apk.startUrl"
    const val META_KEY_SCOPE = "org.chromium.webapk.shell_apk.scope"
    const val META_KEY_THEME_COLOR = "org.chromium.webapk.shell_apk.themeColor"
    const val META_KEY_DARK_THEME_COLOR = "org.chromium.webapk.shell_apk.darkThemeColor"
    const val META_KEY_BACKGROUND_COLOR = "org.chromium.webapk.shell_apk.backgroundColor"
    const val META_KEY_DARK_BACKGROUND_COLOR = "org.chromium.webapk.shell_apk.darkBackgroundColor"
    const val META_KEY_MANIFEST_URL = "org.chromium.webapk.shell_apk.webManifestUrl"
    const val META_KEY_MANIFEST_ID = "org.chromium.webapk.shell_apk.webManifestId"
    const val META_KEY_DISPLAY_MODE = "org.chromium.webapk.shell_apk.displayMode"
    const val META_KEY_ORIENTATION = "org.chromium.webapk.shell_apk.orientation"
    const val META_KEY_RUNTIME_HOST = "org.chromium.webapk.shell_apk.runtimeHost"
    const val META_KEY_RUNTIME_HOST_APP_NAME = "org.chromium.webapk.shell_apk.runtimeHostApplicationName"
    const val META_KEY_SHELL_APK_VERSION = "org.chromium.webapk.shell_apk.shellApkVersion"
    const val META_KEY_DISTRIBUTOR = "org.chromium.webapk.shell_apk.distributor"
    const val META_KEY_IS_NEW_STYLE = "org.chromium.webapk.shell_apk.isNewStyleWebApk"
    const val META_KEY_LOGGED_INTENT_URL_PARAM = "org.chromium.webapk.shell_apk.loggedIntentUrlParam"
    const val META_KEY_ICON_URLS_AND_HASHES = "org.chromium.webapk.shell_apk.iconUrlsAndIconMurmur2Hashes"

    private val KNOWN_WEBAPK_KEYS = setOf(
        META_KEY_START_URL,
        META_KEY_SCOPE,
        META_KEY_THEME_COLOR,
        META_KEY_DARK_THEME_COLOR,
        META_KEY_BACKGROUND_COLOR,
        META_KEY_DARK_BACKGROUND_COLOR,
        META_KEY_MANIFEST_URL,
        META_KEY_MANIFEST_ID,
        META_KEY_DISPLAY_MODE,
        META_KEY_ORIENTATION,
        META_KEY_RUNTIME_HOST,
        META_KEY_RUNTIME_HOST_APP_NAME,
        META_KEY_SHELL_APK_VERSION,
        META_KEY_DISTRIBUTOR,
        META_KEY_IS_NEW_STYLE,
        META_KEY_LOGGED_INTENT_URL_PARAM,
        META_KEY_ICON_URLS_AND_HASHES,
    )

    data class ExtractionConfig(
        val maxTopLevelEntries: Int = DEFAULT_MAX_TOP_LEVEL_ENTRIES,
        val maxStringLength: Int = DEFAULT_MAX_STRING_LENGTH,
        val maxCollectionItems: Int = DEFAULT_MAX_COLLECTION_ITEMS,
        val maxByteArrayBytes: Int = DEFAULT_MAX_BYTE_ARRAY_BYTES,
        val maxNestedBundleEntries: Int = DEFAULT_MAX_NESTED_BUNDLE_ENTRIES,
        val maxNestingDepth: Int = DEFAULT_MAX_NESTING_DEPTH,
        val maxPayloadBytes: Int = DEFAULT_MAX_PAYLOAD_BYTES,
        val maxClipboardBytes: Int = DEFAULT_MAX_CLIPBOARD_BYTES,
        val maxManifestXmlEvents: Int = DEFAULT_MAX_MANIFEST_XML_EVENTS,
    )

    interface BundleReader {
        fun identityToken(): Any
        fun sortedKeys(): List<String>
        fun getRawValue(key: String): Any?
    }

    data class ManifestResourceDecl(
        val resourceId: Int,
        val ambiguous: Boolean = false,
    )

    data class ResolvedResourceName(
        val name: String?,
        val typeName: String?,
        val packageName: String?,
    )

    data class ResourceRefModel(
        val id: Int,
        val hexId: String,
        val name: String?,
        val typeName: String?,
        val packageName: String?,
        val verifiedBy: String = "manifest_resource_attr",
    )

    sealed class ValueNode {
        abstract val kind: String
        abstract val androidType: String
        open val truncated: Boolean = false
        open val truncationReason: String? = null

        data class StringNode(
            override val kind: String, // "string" | "char_sequence"
            override val androidType: String,
            val value: String,
            override val truncated: Boolean = false,
            override val truncationReason: String? = null,
            val originalLength: Int? = null,
            val returnedLength: Int? = null,
        ) : ValueNode()

        data class BooleanNode(
            val value: Boolean,
            override val androidType: String = "Boolean",
        ) : ValueNode() {
            override val kind: String = "boolean"
        }

        data class SmallIntNode(
            override val kind: String, // "byte" | "short"
            override val androidType: String,
            val value: Int,
        ) : ValueNode()

        data class IntNode(
            val value: Int,
            val resourceRef: ResourceRefModel? = null,
            override val androidType: String = "Integer",
        ) : ValueNode() {
            override val kind: String = "integer"
        }

        data class CharNode(
            val value: String,
            override val androidType: String = "Character",
        ) : ValueNode() {
            override val kind: String = "char"
        }

        data class LongNode(
            val value: String, // 64-bit decimal string
            override val androidType: String = "Long",
        ) : ValueNode() {
            override val kind: String = "long"
        }

        data class FloatingNode(
            override val kind: String, // "float" | "double"
            override val androidType: String,
            val numberState: String, // "finite" | "nan" | "positive_infinity" | "negative_infinity"
            val value: Double?, // null when non-finite
            val raw: String,
        ) : ValueNode()

        data class NullNode(
            override val androidType: String = "null",
        ) : ValueNode() {
            override val kind: String = "null"
        }

        data class CollectionNode(
            override val kind: String, // "array" | "list"
            override val androidType: String,
            val elementType: String,
            val totalLength: Int,
            val omittedCount: Int,
            val items: List<ValueNode>,
            override val truncated: Boolean = false,
            override val truncationReason: String? = null,
        ) : ValueNode()

        data class ByteArrayNode(
            val totalLength: Int,
            val omittedCount: Int,
            val bytes: List<Int>,
            val hexPreview: String,
            override val truncated: Boolean = false,
            override val truncationReason: String? = null,
            override val androidType: String = "byte[]",
        ) : ValueNode() {
            override val kind: String = "byte_array"
        }

        data class BundleNode(
            val totalCount: Int,
            val omittedCount: Int,
            val entries: List<TypedEntry>,
            override val truncated: Boolean = false,
            override val truncationReason: String? = null,
            override val androidType: String = "Bundle",
        ) : ValueNode() {
            override val kind: String = "bundle"
        }

        data class UnsupportedNode(
            override val androidType: String,
            val reason: String = "unsupported_type",
        ) : ValueNode() {
            override val kind: String = "unsupported"
        }

        data class UnavailableNode(
            override val androidType: String,
            val reason: String, // "unreadable" | "cyclic_reference"
        ) : ValueNode() {
            override val kind: String = "unavailable"
        }

        data class TruncatedNode(
            override val androidType: String,
            override val truncationReason: String, // "max_depth" | "max_payload_budget"
        ) : ValueNode() {
            override val kind: String = "truncated"
            override val truncated: Boolean = true
        }
    }

    data class TypedEntry(
        val key: String,
        val value: ValueNode,
    )

    data class MetadataCollectionModel(
        val status: String, // "ok" | "empty" | "unavailable"
        val unavailableReason: String? = null,
        val totalCount: Int,
        val returnedCount: Int,
        val omittedCount: Int,
        val truncated: Boolean,
        val truncationReasons: List<String>,
        val limits: ExtractionConfig,
        val entries: List<TypedEntry>,
    )

    data class StringField(
        val status: String, // "ok" | "unavailable"
        val value: String?,
        val unavailableReason: String? = null,
    )

    data class NumberField(
        val status: String, // "ok" | "unavailable"
        val value: Int?,
        val unavailableReason: String? = null,
    )

    data class TimestampField(
        val status: String, // "ok" | "unavailable"
        val epochMs: Long?,
        val iso: String?,
        val unavailableReason: String? = null,
    )

    data class VersionCodeField(
        val status: String, // "ok" | "unavailable"
        val value: String?, // 64-bit decimal string
        val sourceApi: String, // "longVersionCode" | "versionCode" | "unavailable"
        val unavailableReason: String? = null,
    )

    data class InstallSourceModel(
        val status: String, // "ok" | "unavailable"
        val installingPackageName: String? = null,
        val installingPackageLabel: String? = null,
        val initiatingPackageName: String? = null,
        val originatingPackageName: String? = null,
        val updateOwnerPackageName: String? = null,
        val packageSource: String? = null,
        val packageSourceCode: Int? = null,
        val sourceApi: String, // "getInstallSourceInfo" | "getInstallerPackageName" | "unavailable"
        val unavailableReason: String? = null,
    )

    data class BasicInfoModel(
        val label: String,
        val packageName: String,
        val componentName: String,
        val isSystemApp: Boolean?,
        val isUpdatedSystemApp: Boolean?,
        val isWebApk: Boolean,
        val versionName: StringField,
        val versionCode: VersionCodeField,
        val targetSdkVersion: NumberField,
        val minSdkVersion: NumberField,
        val firstInstallTime: TimestampField,
        val lastUpdateTime: TimestampField,
        val installSource: InstallSourceModel,
    )

    data class WebApkDetailModel(
        val startUrl: String? = null,
        val scope: String? = null,
        val themeColor: String? = null,
        val darkThemeColor: String? = null,
        val backgroundColor: String? = null,
        val darkBackgroundColor: String? = null,
        val manifestUrl: String? = null,
        val manifestId: String? = null,
        val displayMode: String? = null,
        val orientation: String? = null,
        val runtimeHost: String? = null,
        val runtimeHostApplicationName: String? = null,
        val shellApkVersion: String? = null,
        val distributor: String? = null,
        val isNewStyleWebApk: Boolean? = null,
        val loggedIntentUrlParam: String? = null,
        val iconUrlsAndIconMurmur2Hashes: String? = null,
        /** 余剰 org.chromium.webapk.* キー名のみを保持し、値ペイロードは重複送信しない */
        val extraKeys: List<String> = emptyList(),
    )

    data class InspectionModel(
        val schemaVersion: Int = SCHEMA_VERSION,
        val packageName: String,
        val componentName: String,
        val inspectedAtIso: String,
        val basicInfo: BasicInfoModel,
        val metadataCollection: MetadataCollectionModel,
        val webApk: WebApkDetailModel?,
        val metadataStatus: String,
    )

    data class SerializedInspection(
        val model: InspectionModel,
        val json: String,
        val utf8Bytes: Int,
    )

    data class PackageAvailabilityResult(
        val state: String, // "available" | "uninstalled" | "removed_or_restricted" | "disabled" | "activity_changed" | "no_launcher_activity" | "visibility_restricted" | "check_failed"
        val replacementComponentName: String? = null,
    )

    private class BudgetContext(
        val config: ExtractionConfig,
        val visited: IdentityHashMap<Any, Boolean> = IdentityHashMap(),
        val reasons: LinkedHashSet<String> = linkedSetOf(),
        var usedBytes: Int = 0,
    ) {
        // Reserve room for basicInfo / webApk / envelope JSON overhead during traversal
        val traversalByteLimit: Int = (config.maxPayloadBytes - 8_192).coerceAtLeast(config.maxPayloadBytes / 2)

        fun hasBudgetFor(additionalBytes: Int): Boolean {
            return usedBytes + additionalBytes <= traversalByteLimit
        }

        fun consume(bytes: Int) {
            usedBytes += bytes.coerceAtLeast(0)
        }

        fun markTruncated(reason: String) {
            reasons.add(reason)
        }
    }

    /**
     * UTF-16 サロゲートペアを分断せずに文字列を最大文字数へ切り詰める。
     */
    fun truncateUtf16Safe(raw: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        if (raw.length <= maxChars) return raw
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(raw[end - 1])) {
            end -= 1
        }
        return raw.substring(0, end)
    }

    /**
     * JSON 文字列リテラルとしてエスケープ・UTF-8 符号化した際の厳密なバイト長（両端の '"' を含む）を計算する。
     */
    fun measureJsonStringUtf8Bytes(raw: String): Int {
        var bytes = 2 // opening and closing quotes
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            bytes += when {
                ch == '"' || ch == '\\' || ch == '\b' || ch == '\u000C' || ch == '\n' || ch == '\r' || ch == '\t' -> 2
                ch.code < 0x20 -> 6 // \u00XX
                ch.code < 0x80 -> 1
                ch.code < 0x800 -> 2
                Character.isHighSurrogate(ch) && i + 1 < raw.length && Character.isLowSurrogate(raw[i + 1]) -> {
                    i += 1
                    4
                }
                else -> 3
            }
            i += 1
        }
        return bytes
    }

    /**
     * マニフェスト解析の android:resource 宣言と実際の Bundle Int 値が確実に対応する場合のみ ResourceRefModel を返す。
     */
    fun resolveVerifiedResourceRef(
        key: String,
        rawIntValue: Int,
        manifestResources: Map<String, ManifestResourceDecl>,
        resourceNameResolver: (Int) -> ResolvedResourceName?,
    ): ResourceRefModel? {
        if (rawIntValue == 0) {
            return null
        }
        val decl = manifestResources[key] ?: return null
        if (decl.ambiguous || decl.resourceId == 0 || decl.resourceId != rawIntValue) {
            return null
        }
        val hexId = "0x" + Integer.toHexString(rawIntValue).padStart(8, '0')
        val resolved = try {
            resourceNameResolver(rawIntValue)
        } catch (_: Exception) {
            null
        }
        return ResourceRefModel(
            id = rawIntValue,
            hexId = hexId,
            name = resolved?.name?.takeIf { it.isNotBlank() },
            typeName = resolved?.typeName?.takeIf { it.isNotBlank() },
            packageName = resolved?.packageName?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * BundleReader から型付きメタデータコレクションを安全に抽出する。
     */
    fun extractMetadataCollection(
        rootBundle: BundleReader?,
        config: ExtractionConfig = ExtractionConfig(),
        manifestResources: Map<String, ManifestResourceDecl> = emptyMap(),
        resourceNameResolver: (Int) -> ResolvedResourceName? = { null },
        bundleAdapter: (Any) -> BundleReader? = { it as? BundleReader },
    ): MetadataCollectionModel {
        if (rootBundle == null) {
            return MetadataCollectionModel(
                status = "empty",
                totalCount = 0,
                returnedCount = 0,
                omittedCount = 0,
                truncated = false,
                truncationReasons = emptyList(),
                limits = config,
                entries = emptyList(),
            )
        }

        val sortedKeys = try {
            rootBundle.sortedKeys()
        } catch (_: Exception) {
            return MetadataCollectionModel(
                status = "unavailable",
                unavailableReason = "unreadable",
                totalCount = 0,
                returnedCount = 0,
                omittedCount = 0,
                truncated = false,
                truncationReasons = emptyList(),
                limits = config,
                entries = emptyList(),
            )
        }

        if (sortedKeys.isEmpty()) {
            return MetadataCollectionModel(
                status = "empty",
                totalCount = 0,
                returnedCount = 0,
                omittedCount = 0,
                truncated = false,
                truncationReasons = emptyList(),
                limits = config,
                entries = emptyList(),
            )
        }

        val ctx = BudgetContext(config)
        ctx.visited[rootBundle.identityToken()] = true
        val entries = ArrayList<TypedEntry>(minOf(sortedKeys.size, config.maxTopLevelEntries))
        val limitCount = minOf(sortedKeys.size, config.maxTopLevelEntries)
        if (sortedKeys.size > config.maxTopLevelEntries) {
            ctx.markTruncated("max_entries")
        }

        for (index in 0 until limitCount) {
            val key = sortedKeys[index]
            val keyOverhead = measureJsonStringUtf8Bytes(key) + 32
            if (!ctx.hasBudgetFor(keyOverhead)) {
                ctx.markTruncated("max_payload_budget")
                break
            }
            ctx.consume(keyOverhead)

            val valueNode = try {
                val rawValue = rootBundle.getRawValue(key)
                convertValue(
                    rawValue = rawValue,
                    depth = 1,
                    ctx = ctx,
                    topLevelKey = key,
                    manifestResources = manifestResources,
                    resourceNameResolver = resourceNameResolver,
                    bundleAdapter = bundleAdapter,
                )
            } catch (_: Exception) {
                ctx.consume(64)
                ValueNode.UnavailableNode(androidType = "unknown", reason = "unreadable")
            }

            entries.add(TypedEntry(key = key, value = valueNode))
        }

        ctx.visited.remove(rootBundle.identityToken())

        val omitted = (sortedKeys.size - entries.size).coerceAtLeast(0)
        val hasAnyTruncated = omitted > 0 || ctx.reasons.isNotEmpty()
        return MetadataCollectionModel(
            status = "ok",
            totalCount = sortedKeys.size,
            returnedCount = entries.size,
            omittedCount = omitted,
            truncated = hasAnyTruncated,
            truncationReasons = ctx.reasons.toList(),
            limits = config,
            entries = entries,
        )
    }

    private fun convertValue(
        rawValue: Any?,
        depth: Int,
        ctx: BudgetContext,
        topLevelKey: String?,
        manifestResources: Map<String, ManifestResourceDecl>,
        resourceNameResolver: (Int) -> ResolvedResourceName?,
        bundleAdapter: (Any) -> BundleReader?,
    ): ValueNode {
        if (rawValue == null) {
            ctx.consume(48)
            return ValueNode.NullNode()
        }

        when (rawValue) {
            is String -> {
                return convertStringValue(rawValue, kind = "string", androidType = "String", ctx = ctx)
            }
            is Boolean -> {
                ctx.consume(56)
                return ValueNode.BooleanNode(rawValue)
            }
            is Byte -> {
                ctx.consume(56)
                return ValueNode.SmallIntNode(kind = "byte", androidType = "Byte", value = rawValue.toInt())
            }
            is Short -> {
                ctx.consume(56)
                return ValueNode.SmallIntNode(kind = "short", androidType = "Short", value = rawValue.toInt())
            }
            is Int -> {
                val resRef = if (topLevelKey != null && depth == 1) {
                    resolveVerifiedResourceRef(
                        key = topLevelKey,
                        rawIntValue = rawValue,
                        manifestResources = manifestResources,
                        resourceNameResolver = resourceNameResolver,
                    )
                } else {
                    null
                }
                ctx.consume(if (resRef != null) 220 else 64)
                return ValueNode.IntNode(value = rawValue, resourceRef = resRef)
            }
            is Char -> {
                val str = rawValue.toString()
                ctx.consume(56 + measureJsonStringUtf8Bytes(str))
                return ValueNode.CharNode(str)
            }
            is Long -> {
                val decimal = rawValue.toString()
                ctx.consume(56 + decimal.length)
                return ValueNode.LongNode(decimal)
            }
            is Float -> {
                return convertFloating(
                    kind = "float",
                    androidType = "Float",
                    isNaN = rawValue.isNaN(),
                    isPosInf = rawValue == Float.POSITIVE_INFINITY,
                    isNegInf = rawValue == Float.NEGATIVE_INFINITY,
                    doubleValue = rawValue.toDouble(),
                    rawText = rawValue.toString(),
                    ctx = ctx,
                )
            }
            is Double -> {
                return convertFloating(
                    kind = "double",
                    androidType = "Double",
                    isNaN = rawValue.isNaN(),
                    isPosInf = rawValue == Double.POSITIVE_INFINITY,
                    isNegInf = rawValue == Double.NEGATIVE_INFINITY,
                    doubleValue = rawValue,
                    rawText = rawValue.toString(),
                    ctx = ctx,
                )
            }
            is CharSequence -> {
                val text = try {
                    rawValue.toString()
                } catch (_: Exception) {
                    ctx.consume(64)
                    return ValueNode.UnavailableNode(androidType = safeClassName(rawValue), reason = "unreadable")
                }
                return convertStringValue(
                    raw = text,
                    kind = "char_sequence",
                    androidType = safeClassName(rawValue),
                    ctx = ctx,
                )
            }
            is ByteArray -> {
                return convertByteArray(rawValue, ctx)
            }
            is BooleanArray -> {
                return convertPrimitiveArray(
                    totalLength = rawValue.size,
                    androidType = "boolean[]",
                    elementType = "Boolean",
                    depth = depth,
                    ctx = ctx,
                    itemAt = { idx -> rawValue[idx] },
                    bundleAdapter = bundleAdapter,
                )
            }
            is ShortArray -> {
                return convertPrimitiveArray(
                    totalLength = rawValue.size,
                    androidType = "short[]",
                    elementType = "Short",
                    depth = depth,
                    ctx = ctx,
                    itemAt = { idx -> rawValue[idx] },
                    bundleAdapter = bundleAdapter,
                )
            }
            is IntArray -> {
                return convertPrimitiveArray(
                    totalLength = rawValue.size,
                    androidType = "int[]",
                    elementType = "Integer",
                    depth = depth,
                    ctx = ctx,
                    itemAt = { idx -> rawValue[idx] },
                    bundleAdapter = bundleAdapter,
                )
            }
            is LongArray -> {
                return convertPrimitiveArray(
                    totalLength = rawValue.size,
                    androidType = "long[]",
                    elementType = "Long",
                    depth = depth,
                    ctx = ctx,
                    itemAt = { idx -> rawValue[idx] },
                    bundleAdapter = bundleAdapter,
                )
            }
            is FloatArray -> {
                return convertPrimitiveArray(
                    totalLength = rawValue.size,
                    androidType = "float[]",
                    elementType = "Float",
                    depth = depth,
                    ctx = ctx,
                    itemAt = { idx -> rawValue[idx] },
                    bundleAdapter = bundleAdapter,
                )
            }
            is DoubleArray -> {
                return convertPrimitiveArray(
                    totalLength = rawValue.size,
                    androidType = "double[]",
                    elementType = "Double",
                    depth = depth,
                    ctx = ctx,
                    itemAt = { idx -> rawValue[idx] },
                    bundleAdapter = bundleAdapter,
                )
            }
            is CharArray -> {
                return convertPrimitiveArray(
                    totalLength = rawValue.size,
                    androidType = "char[]",
                    elementType = "Character",
                    depth = depth,
                    ctx = ctx,
                    itemAt = { idx -> rawValue[idx] },
                    bundleAdapter = bundleAdapter,
                )
            }
            is Array<*> -> {
                return convertObjectCollection(
                    identity = rawValue,
                    kind = "array",
                    androidType = "${rawValue.javaClass.componentType?.simpleName ?: "Object"}[]",
                    elementType = rawValue.javaClass.componentType?.simpleName ?: "Object",
                    totalLength = rawValue.size,
                    depth = depth,
                    ctx = ctx,
                    itemAt = { idx -> rawValue[idx] },
                    bundleAdapter = bundleAdapter,
                )
            }
            is List<*> -> {
                return convertObjectCollection(
                    identity = rawValue,
                    kind = "list",
                    androidType = safeClassName(rawValue),
                    elementType = "Any",
                    totalLength = rawValue.size,
                    depth = depth,
                    ctx = ctx,
                    itemAt = { idx -> rawValue[idx] },
                    bundleAdapter = bundleAdapter,
                )
            }
        }

        val nestedBundle = bundleAdapter(rawValue)
        if (nestedBundle != null) {
            return convertNestedBundle(nestedBundle, depth, ctx, bundleAdapter)
        }

        // 未知型・任意オブジェクトは toString() を呼ばずに明示的 unsupported として表現する
        ctx.consume(80)
        return ValueNode.UnsupportedNode(androidType = safeClassName(rawValue))
    }

    private fun convertStringValue(
        raw: String,
        kind: String,
        androidType: String,
        ctx: BudgetContext,
    ): ValueNode {
        val originalLength = raw.length
        var text = raw
        var truncated = false
        var truncationReason: String? = null

        if (text.length > ctx.config.maxStringLength) {
            text = truncateUtf16Safe(text, ctx.config.maxStringLength)
            truncated = true
            truncationReason = "max_string_length"
            ctx.markTruncated("max_string_length")
        }

        val wrapperOverhead = 128
        var jsonBytes = measureJsonStringUtf8Bytes(text)
        if (!ctx.hasBudgetFor(wrapperOverhead + jsonBytes)) {
            val remaining = (ctx.traversalByteLimit - ctx.usedBytes - wrapperOverhead).coerceAtLeast(0)
            if (remaining < 16) {
                ctx.markTruncated("max_payload_budget")
                return ValueNode.TruncatedNode(androidType = androidType, truncationReason = "max_payload_budget")
            }
            // Binary search largest prefix that fits within remaining UTF-8 JSON bytes
            text = shrinkStringToFitJsonBytes(text, remaining)
            jsonBytes = measureJsonStringUtf8Bytes(text)
            truncated = true
            truncationReason = "max_payload_budget"
            ctx.markTruncated("max_payload_budget")
        }

        ctx.consume(wrapperOverhead + jsonBytes)
        return ValueNode.StringNode(
            kind = kind,
            androidType = androidType,
            value = text,
            truncated = truncated,
            truncationReason = truncationReason,
            originalLength = if (truncated) originalLength else null,
            returnedLength = if (truncated) text.length else null,
        )
    }

    private fun shrinkStringToFitJsonBytes(text: String, maxJsonBytes: Int): String {
        if (maxJsonBytes <= 2) return ""
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            val candidate = truncateUtf16Safe(text, mid)
            if (measureJsonStringUtf8Bytes(candidate) <= maxJsonBytes) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }
        return truncateUtf16Safe(text, lo)
    }

    private fun convertFloating(
        kind: String,
        androidType: String,
        isNaN: Boolean,
        isPosInf: Boolean,
        isNegInf: Boolean,
        doubleValue: Double,
        rawText: String,
        ctx: BudgetContext,
    ): ValueNode.FloatingNode {
        ctx.consume(96 + rawText.length)
        val state = when {
            isNaN -> "nan"
            isPosInf -> "positive_infinity"
            isNegInf -> "negative_infinity"
            else -> "finite"
        }
        return ValueNode.FloatingNode(
            kind = kind,
            androidType = androidType,
            numberState = state,
            value = if (state == "finite") doubleValue else null,
            raw = rawText,
        )
    }

    private fun convertByteArray(raw: ByteArray, ctx: BudgetContext): ValueNode {
        val total = raw.size
        val limit = minOf(total, ctx.config.maxByteArrayBytes)
        var truncated = total > limit
        var reason: String? = if (truncated) "max_bytes" else null
        if (truncated) {
            ctx.markTruncated("max_bytes")
        }

        val bytes = ArrayList<Int>(limit)
        val hexBuilder = StringBuilder(limit * 3)
        ctx.consume(128)
        for (i in 0 until limit) {
            if (!ctx.hasBudgetFor(10)) {
                truncated = true
                reason = "max_payload_budget"
                ctx.markTruncated("max_payload_budget")
                break
            }
            val unsigned = raw[i].toInt() and 0xFF
            bytes.add(unsigned)
            if (i > 0) hexBuilder.append(' ')
            hexBuilder.append(unsigned.toString(16).padStart(2, '0'))
            ctx.consume(8)
        }

        return ValueNode.ByteArrayNode(
            totalLength = total,
            omittedCount = (total - bytes.size).coerceAtLeast(0),
            bytes = bytes,
            hexPreview = hexBuilder.toString(),
            truncated = truncated,
            truncationReason = reason,
        )
    }

    private fun convertPrimitiveArray(
        totalLength: Int,
        androidType: String,
        elementType: String,
        depth: Int,
        ctx: BudgetContext,
        itemAt: (Int) -> Any?,
        bundleAdapter: (Any) -> BundleReader?,
    ): ValueNode {
        if (depth >= ctx.config.maxNestingDepth) {
            ctx.markTruncated("max_depth")
            ctx.consume(80)
            return ValueNode.TruncatedNode(androidType = androidType, truncationReason = "max_depth")
        }
        val limit = minOf(totalLength, ctx.config.maxCollectionItems)
        var truncated = totalLength > limit
        var reason: String? = if (truncated) "max_items" else null
        if (truncated) {
            ctx.markTruncated("max_items")
        }

        ctx.consume(128)
        val items = ArrayList<ValueNode>(limit)
        for (i in 0 until limit) {
            if (!ctx.hasBudgetFor(64)) {
                truncated = true
                reason = "max_payload_budget"
                ctx.markTruncated("max_payload_budget")
                break
            }
            items.add(
                convertValue(
                    rawValue = itemAt(i),
                    depth = depth + 1,
                    ctx = ctx,
                    topLevelKey = null,
                    manifestResources = emptyMap(),
                    resourceNameResolver = { null },
                    bundleAdapter = bundleAdapter,
                ),
            )
        }

        return ValueNode.CollectionNode(
            kind = "array",
            androidType = androidType,
            elementType = elementType,
            totalLength = totalLength,
            omittedCount = (totalLength - items.size).coerceAtLeast(0),
            items = items,
            truncated = truncated,
            truncationReason = reason,
        )
    }

    private fun convertObjectCollection(
        identity: Any,
        kind: String,
        androidType: String,
        elementType: String,
        totalLength: Int,
        depth: Int,
        ctx: BudgetContext,
        itemAt: (Int) -> Any?,
        bundleAdapter: (Any) -> BundleReader?,
    ): ValueNode {
        if (ctx.visited.containsKey(identity)) {
            ctx.consume(80)
            return ValueNode.UnavailableNode(androidType = androidType, reason = "cyclic_reference")
        }
        if (depth >= ctx.config.maxNestingDepth) {
            ctx.markTruncated("max_depth")
            ctx.consume(80)
            return ValueNode.TruncatedNode(androidType = androidType, truncationReason = "max_depth")
        }

        ctx.visited[identity] = true
        try {
            val limit = minOf(totalLength, ctx.config.maxCollectionItems)
            var truncated = totalLength > limit
            var reason: String? = if (truncated) "max_items" else null
            if (truncated) {
                ctx.markTruncated("max_items")
            }

            ctx.consume(128)
            val items = ArrayList<ValueNode>(limit)
            for (i in 0 until limit) {
                if (!ctx.hasBudgetFor(64)) {
                    truncated = true
                    reason = "max_payload_budget"
                    ctx.markTruncated("max_payload_budget")
                    break
                }
                val elem = try {
                    itemAt(i)
                } catch (_: Exception) {
                    ctx.consume(64)
                    items.add(ValueNode.UnavailableNode(androidType = "unknown", reason = "unreadable"))
                    continue
                }
                items.add(
                    convertValue(
                        rawValue = elem,
                        depth = depth + 1,
                        ctx = ctx,
                        topLevelKey = null,
                        manifestResources = emptyMap(),
                        resourceNameResolver = { null },
                        bundleAdapter = bundleAdapter,
                    ),
                )
            }

            return ValueNode.CollectionNode(
                kind = kind,
                androidType = androidType,
                elementType = elementType,
                totalLength = totalLength,
                omittedCount = (totalLength - items.size).coerceAtLeast(0),
                items = items,
                truncated = truncated,
                truncationReason = reason,
            )
        } finally {
            ctx.visited.remove(identity)
        }
    }

    private fun convertNestedBundle(
        bundle: BundleReader,
        depth: Int,
        ctx: BudgetContext,
        bundleAdapter: (Any) -> BundleReader?,
    ): ValueNode {
        val token = bundle.identityToken()
        if (ctx.visited.containsKey(token)) {
            ctx.consume(80)
            return ValueNode.UnavailableNode(androidType = "Bundle", reason = "cyclic_reference")
        }
        if (depth >= ctx.config.maxNestingDepth) {
            ctx.markTruncated("max_depth")
            ctx.consume(80)
            return ValueNode.TruncatedNode(androidType = "Bundle", truncationReason = "max_depth")
        }

        val sortedKeys = try {
            bundle.sortedKeys()
        } catch (_: Exception) {
            ctx.consume(80)
            return ValueNode.UnavailableNode(androidType = "Bundle", reason = "unreadable")
        }

        ctx.visited[token] = true
        try {
            val limit = minOf(sortedKeys.size, ctx.config.maxNestedBundleEntries)
            var truncated = sortedKeys.size > limit
            var reason: String? = if (truncated) "max_entries" else null
            if (truncated) {
                ctx.markTruncated("max_entries")
            }

            ctx.consume(128)
            val entries = ArrayList<TypedEntry>(limit)
            for (i in 0 until limit) {
                val key = sortedKeys[i]
                val keyOverhead = measureJsonStringUtf8Bytes(key) + 32
                if (!ctx.hasBudgetFor(keyOverhead)) {
                    truncated = true
                    reason = "max_payload_budget"
                    ctx.markTruncated("max_payload_budget")
                    break
                }
                ctx.consume(keyOverhead)
                val node = try {
                    convertValue(
                        rawValue = bundle.getRawValue(key),
                        depth = depth + 1,
                        ctx = ctx,
                        topLevelKey = null,
                        manifestResources = emptyMap(),
                        resourceNameResolver = { null },
                        bundleAdapter = bundleAdapter,
                    )
                } catch (_: Exception) {
                    ctx.consume(64)
                    ValueNode.UnavailableNode(androidType = "unknown", reason = "unreadable")
                }
                entries.add(TypedEntry(key = key, value = node))
            }

            return ValueNode.BundleNode(
                totalCount = sortedKeys.size,
                omittedCount = (sortedKeys.size - entries.size).coerceAtLeast(0),
                entries = entries,
                truncated = truncated,
                truncationReason = reason,
            )
        } finally {
            ctx.visited.remove(token)
        }
    }

    private fun safeClassName(value: Any): String {
        val simple = value.javaClass.simpleName
        if (simple.isNotBlank()) return simple
        val full = value.javaClass.name
        return full.substringAfterLast('.').ifBlank { "Object" }
    }

    /**
     * 抽出済みメタデータから WebAPK 専用情報を組み立てる（ワイヤ重複回避のため余剰項目はキー名のみ記録）。
     */
    fun extractWebApkDetail(
        entries: List<TypedEntry>,
        runtimeHostLabelProvider: (String) -> String? = { null },
    ): WebApkDetailModel {
        val byKey = HashMap<String, ValueNode>(entries.size)
        val extraKeys = mutableListOf<String>()
        for (entry in entries) {
            byKey[entry.key] = entry.value
            if (
                entry.key.lowercase(Locale.ROOT).startsWith(WEBAPK_KEY_PREFIX) &&
                entry.key !in KNOWN_WEBAPK_KEYS
            ) {
                extraKeys.add(entry.key)
            }
        }

        val runtimeHost = scalarStringOrNull(byKey[META_KEY_RUNTIME_HOST])
        val rawHostAppName = scalarStringOrNull(byKey[META_KEY_RUNTIME_HOST_APP_NAME])
        val resolvedHostAppName = rawHostAppName ?: runtimeHost?.let { hostPkg ->
            try {
                runtimeHostLabelProvider(hostPkg)?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }
        }

        val isNewStyle = when (val node = byKey[META_KEY_IS_NEW_STYLE]) {
            is ValueNode.BooleanNode -> node.value
            is ValueNode.StringNode -> when (node.value.trim().lowercase(Locale.ROOT)) {
                "true" -> true
                "false" -> false
                else -> null
            }
            else -> null
        }

        return WebApkDetailModel(
            startUrl = scalarStringOrNull(byKey[META_KEY_START_URL]),
            scope = scalarStringOrNull(byKey[META_KEY_SCOPE]),
            themeColor = scalarStringOrNull(byKey[META_KEY_THEME_COLOR]),
            darkThemeColor = scalarStringOrNull(byKey[META_KEY_DARK_THEME_COLOR]),
            backgroundColor = scalarStringOrNull(byKey[META_KEY_BACKGROUND_COLOR]),
            darkBackgroundColor = scalarStringOrNull(byKey[META_KEY_DARK_BACKGROUND_COLOR]),
            manifestUrl = scalarStringOrNull(byKey[META_KEY_MANIFEST_URL]),
            manifestId = scalarStringOrNull(byKey[META_KEY_MANIFEST_ID]),
            displayMode = scalarStringOrNull(byKey[META_KEY_DISPLAY_MODE]),
            orientation = scalarStringOrNull(byKey[META_KEY_ORIENTATION]),
            runtimeHost = runtimeHost,
            runtimeHostApplicationName = resolvedHostAppName,
            shellApkVersion = scalarStringOrNull(byKey[META_KEY_SHELL_APK_VERSION]),
            distributor = scalarStringOrNull(byKey[META_KEY_DISTRIBUTOR]),
            isNewStyleWebApk = isNewStyle,
            loggedIntentUrlParam = scalarStringOrNull(byKey[META_KEY_LOGGED_INTENT_URL_PARAM]),
            iconUrlsAndIconMurmur2Hashes = scalarStringOrNull(byKey[META_KEY_ICON_URLS_AND_HASHES]),
            extraKeys = extraKeys,
        )
    }

    private fun scalarStringOrNull(node: ValueNode?): String? {
        return when (node) {
            is ValueNode.StringNode -> node.value.takeIf { it.isNotBlank() }
            is ValueNode.IntNode -> node.value.toString()
            is ValueNode.LongNode -> node.value.takeIf { it.isNotBlank() }
            is ValueNode.SmallIntNode -> node.value.toString()
            is ValueNode.BooleanNode -> node.value.toString()
            is ValueNode.FloatingNode -> node.raw.takeIf { it.isNotBlank() }
            is ValueNode.CharNode -> node.value.takeIf { it.isNotBlank() }
            else -> null
        }
    }

    class PayloadSizeLimitExceededException(
        val maxBytes: Int,
        val actualBytes: Int,
    ) : IllegalStateException("Serialized metadata payload exceeded limit ($actualBytes > $maxBytes bytes).")

    /**
     * 最終 JSON 文字列を生成し、UTF-8 実バイト長が maxPayloadBytes を超える場合は
     * 段階的に安全縮小して全返却経路で必ず上限内（既定 256 KB 以下）を保証する。
     * 最小エンベロープ自体が上限に収まらない場合は明確な PayloadSizeLimitExceededException を送出する。
     */
    fun buildSerializedInspection(initialModel: InspectionModel): SerializedInspection {
        val maxBytes = initialModel.metadataCollection.limits.maxPayloadBytes.coerceAtLeast(1)
        trySerializeWithinBudget(initialModel, maxBytes)?.let { return it }

        var current = initialModel

        // 1. Binary search max prefix of metadata entries that fits within maxBytes
        val allEntries = current.metadataCollection.entries
        if (allEntries.isNotEmpty()) {
            var lo = 0
            var hi = allEntries.size - 1
            var best: SerializedInspection? = null

            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val candidate = shrinkModelEntries(current, mid)
                val serialized = trySerializeWithinBudget(candidate, maxBytes)
                if (serialized != null) {
                    best = serialized
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }

            if (best != null) {
                return best
            }
            current = shrinkModelEntries(current, 0)
            trySerializeWithinBudget(current, maxBytes)?.let { return it }
        } else {
            current = markPayloadBudgetTruncated(current)
            trySerializeWithinBudget(current, maxBytes)?.let { return it }
        }

        // 2. Shrink oversized WebAPK fields progressively while explicitly recording truncation
        if (current.webApk != null) {
            current = markPayloadBudgetTruncated(
                current.copy(
                    webApk = current.webApk.copy(
                        iconUrlsAndIconMurmur2Hashes = current.webApk.iconUrlsAndIconMurmur2Hashes?.let {
                            truncateUtf16Safe(it, 512)
                        },
                        extraKeys = emptyList(),
                    ),
                ),
            )
            trySerializeWithinBudget(current, maxBytes)?.let { return it }

            for (fieldLimit in intArrayOf(256, 64)) {
                current = markPayloadBudgetTruncated(
                    current.copy(
                        webApk = shrinkWebApkStrings(current.webApk!!, fieldLimit),
                    ),
                )
                trySerializeWithinBudget(current, maxBytes)?.let { return it }
            }

            current = markPayloadBudgetTruncated(current.copy(webApk = WebApkDetailModel()))
            trySerializeWithinBudget(current, maxBytes)?.let { return it }

            current = markPayloadBudgetTruncated(current.copy(webApk = null))
            trySerializeWithinBudget(current, maxBytes)?.let { return it }
        }

        // 3. Shrink oversized free-form basicInfo / envelope fields progressively
        for (fieldLimit in intArrayOf(256, 64)) {
            current = markPayloadBudgetTruncated(
                current.copy(
                    basicInfo = shrinkBasicInfoStrings(current.basicInfo, fieldLimit, dropInstallSource = false),
                ),
            )
            trySerializeWithinBudget(current, maxBytes)?.let { return it }
        }

        current = markPayloadBudgetTruncated(
            current.copy(
                packageName = truncateUtf16Safe(current.packageName, 64),
                componentName = truncateUtf16Safe(current.componentName, 64),
                basicInfo = shrinkBasicInfoStrings(current.basicInfo, 32, dropInstallSource = true).copy(
                    packageName = truncateUtf16Safe(current.basicInfo.packageName, 64),
                    componentName = truncateUtf16Safe(current.basicInfo.componentName, 64),
                ),
            ),
        )
        trySerializeWithinBudget(current, maxBytes)?.let { return it }

        // 4. Hard invariant: never return a payload larger than maxBytes
        val minimalJson = serializeInspectionToJson(current)
        val minimalBytes = minimalJson.toByteArray(Charsets.UTF_8).size
        throw PayloadSizeLimitExceededException(maxBytes = maxBytes, actualBytes = minimalBytes)
    }

    private fun trySerializeWithinBudget(model: InspectionModel, maxBytes: Int): SerializedInspection? {
        val json = serializeInspectionToJson(model)
        val utf8Bytes = json.toByteArray(Charsets.UTF_8).size
        return if (utf8Bytes <= maxBytes) {
            SerializedInspection(model = model, json = json, utf8Bytes = utf8Bytes)
        } else {
            null
        }
    }

    private fun markPayloadBudgetTruncated(model: InspectionModel): InspectionModel {
        val reasons = (model.metadataCollection.truncationReasons + "max_payload_budget").distinct()
        return model.copy(
            metadataCollection = model.metadataCollection.copy(
                truncated = true,
                truncationReasons = reasons,
            ),
        )
    }

    private fun shrinkWebApkStrings(webApk: WebApkDetailModel, maxChars: Int): WebApkDetailModel {
        fun cap(value: String?): String? = value?.let { truncateUtf16Safe(it, maxChars) }
        return webApk.copy(
            startUrl = cap(webApk.startUrl),
            scope = cap(webApk.scope),
            themeColor = cap(webApk.themeColor),
            darkThemeColor = cap(webApk.darkThemeColor),
            backgroundColor = cap(webApk.backgroundColor),
            darkBackgroundColor = cap(webApk.darkBackgroundColor),
            manifestUrl = cap(webApk.manifestUrl),
            manifestId = cap(webApk.manifestId),
            displayMode = cap(webApk.displayMode),
            orientation = cap(webApk.orientation),
            runtimeHost = cap(webApk.runtimeHost),
            runtimeHostApplicationName = cap(webApk.runtimeHostApplicationName),
            shellApkVersion = cap(webApk.shellApkVersion),
            distributor = cap(webApk.distributor),
            loggedIntentUrlParam = cap(webApk.loggedIntentUrlParam),
            iconUrlsAndIconMurmur2Hashes = cap(webApk.iconUrlsAndIconMurmur2Hashes),
            extraKeys = emptyList(),
        )
    }

    private fun shrinkBasicInfoStrings(
        info: BasicInfoModel,
        maxChars: Int,
        dropInstallSource: Boolean,
    ): BasicInfoModel {
        fun cap(value: String?): String? = value?.let { truncateUtf16Safe(it, maxChars) }
        val shrunkInstallSource = if (dropInstallSource) {
            InstallSourceModel(
                status = "unavailable",
                sourceApi = info.installSource.sourceApi,
                unavailableReason = "truncated",
            )
        } else {
            info.installSource.copy(
                installingPackageName = cap(info.installSource.installingPackageName),
                installingPackageLabel = cap(info.installSource.installingPackageLabel),
                initiatingPackageName = cap(info.installSource.initiatingPackageName),
                originatingPackageName = cap(info.installSource.originatingPackageName),
                updateOwnerPackageName = cap(info.installSource.updateOwnerPackageName),
                packageSource = cap(info.installSource.packageSource),
            )
        }
        return info.copy(
            label = truncateUtf16Safe(info.label, maxChars),
            versionName = info.versionName.copy(value = cap(info.versionName.value)),
            versionCode = info.versionCode.copy(value = cap(info.versionCode.value)),
            installSource = shrunkInstallSource,
        )
    }

    private fun shrinkModelEntries(model: InspectionModel, keepCount: Int): InspectionModel {
        val keptEntries = model.metadataCollection.entries.take(keepCount)
        val keptKeySet = keptEntries.mapTo(HashSet(keepCount)) { it.key }
        val reasons = (model.metadataCollection.truncationReasons + "max_payload_budget").distinct()
        val total = model.metadataCollection.totalCount
        val omitted = (total - keptEntries.size).coerceAtLeast(0)
        val updatedWebApk = model.webApk?.let { web ->
            if (web.extraKeys.isEmpty()) web else web.copy(extraKeys = web.extraKeys.filter { it in keptKeySet })
        }
        return model.copy(
            webApk = updatedWebApk,
            metadataCollection = model.metadataCollection.copy(
                returnedCount = keptEntries.size,
                omittedCount = omitted,
                truncated = true,
                truncationReasons = reasons,
                entries = keptEntries,
            ),
        )
    }

    /**
     * epoch milliseconds (UTC) を曖昧さのない ISO-8601 UTC 文字列 (YYYY-MM-DDTHH:mm:ss.SSSZ) へ変換する。
     * API 24〜36 / JVM でタイムゾーン・ロケール非依存に決定論的動作する。
     */
    fun formatEpochMsToUtcIso(epochMs: Long): String? {
        if (epochMs <= 0L) {
            return null
        }
        val millis = Math.floorMod(epochMs, 1000L).toInt()
        val totalSeconds = Math.floorDiv(epochMs, 1000L)
        val secondsOfDay = Math.floorMod(totalSeconds, 86_400L).toInt()
        val daysSinceEpoch = Math.floorDiv(totalSeconds, 86_400L)

        // Howard Hinnant civil_from_days algorithm (proleptic Gregorian calendar)
        val z = daysSinceEpoch + 719_468L
        val era = (if (z >= 0L) z else z - 146_096L) / 146_097L
        val doe = (z - era * 146_097L).toInt()
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        var y = yoe.toLong() + era * 400L
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = mp + (if (mp < 10) 3 else -9)
        if (m <= 2) {
            y += 1L
        }

        val hour = secondsOfDay / 3600
        val minute = (secondsOfDay % 3600) / 60
        val second = secondsOfDay % 60

        return buildString(24) {
            append(y.toString().padStart(4, '0'))
            append('-')
            append(m.toString().padStart(2, '0'))
            append('-')
            append(d.toString().padStart(2, '0'))
            append('T')
            append(hour.toString().padStart(2, '0'))
            append(':')
            append(minute.toString().padStart(2, '0'))
            append(':')
            append(second.toString().padStart(2, '0'))
            append('.')
            append(millis.toString().padStart(3, '0'))
            append('Z')
        }
    }

    fun buildTimestampField(epochMs: Long?): TimestampField {
        if (epochMs == null || epochMs <= 0L) {
            return TimestampField(
                status = "unavailable",
                epochMs = null,
                iso = null,
                unavailableReason = "missing",
            )
        }
        val iso = formatEpochMsToUtcIso(epochMs)
        return if (iso != null) {
            TimestampField(status = "ok", epochMs = epochMs, iso = iso)
        } else {
            TimestampField(status = "unavailable", epochMs = null, iso = null, unavailableReason = "invalid")
        }
    }

    fun formatPackageSourceCode(code: Int): String {
        return when (code) {
            0 -> "unspecified"
            1 -> "other"
            2 -> "store"
            3 -> "local_file"
            4 -> "downloaded_file"
            else -> "unknown_$code"
        }
    }

    /**
     * コンポーネント消失時に、アンインストール確定・可視性制約・無効化・起動 Activity 変更・
     * ランチャー対象外・一時確認失敗を正確に分類する。
     */
    fun classifyPackageAvailability(
        apiLevel: Int,
        packageInfoFound: Boolean,
        packageEnabled: Boolean?,
        securityException: Boolean,
        unexpectedError: Boolean,
        launchableComponents: List<String>,
        inspectedComponentName: String,
        observedRemovedEvent: Boolean,
    ): PackageAvailabilityResult {
        if (unexpectedError) {
            return PackageAvailabilityResult(state = "check_failed")
        }
        if (securityException) {
            return PackageAvailabilityResult(state = "visibility_restricted")
        }
        if (!packageInfoFound) {
            return if (observedRemovedEvent || apiLevel < 30) {
                PackageAvailabilityResult(state = "uninstalled")
            } else {
                PackageAvailabilityResult(state = "removed_or_restricted")
            }
        }
        if (packageEnabled == false) {
            return PackageAvailabilityResult(state = "disabled")
        }
        if (launchableComponents.contains(inspectedComponentName)) {
            return PackageAvailabilityResult(state = "available")
        }
        if (launchableComponents.isNotEmpty()) {
            return PackageAvailabilityResult(
                state = "activity_changed",
                replacementComponentName = launchableComponents.sorted().first(),
            )
        }
        return PackageAvailabilityResult(state = "no_launcher_activity")
    }

    fun isClipboardPayloadWithinLimit(
        text: String,
        maxBytes: Int = DEFAULT_MAX_CLIPBOARD_BYTES,
    ): Boolean {
        return text.toByteArray(Charsets.UTF_8).size <= maxBytes
    }

    // ====================
    // RFC 8259 Pure Kotlin JSON Serializer
    // ====================

    fun serializeInspectionToJson(model: InspectionModel): String {
        val sb = StringBuilder(4096)
        sb.append('{')
        appendField(sb, "schemaVersion", false) { sb.append(model.schemaVersion) }
        appendField(sb, "packageName", true) { appendJsonString(sb, model.packageName) }
        appendField(sb, "componentName", true) { appendJsonString(sb, model.componentName) }
        appendField(sb, "inspectedAtIso", true) { appendJsonString(sb, model.inspectedAtIso) }
        appendField(sb, "basicInfo", true) { appendBasicInfo(sb, model.basicInfo) }
        appendField(sb, "metadataCollection", true) { appendMetadataCollection(sb, model.metadataCollection) }
        appendField(sb, "webApk", true) {
            if (model.webApk == null) {
                sb.append("null")
            } else {
                appendWebApk(sb, model.webApk)
            }
        }
        appendField(sb, "metadataStatus", true) { appendJsonString(sb, model.metadataStatus) }
        sb.append('}')
        return sb.toString()
    }

    private fun appendBasicInfo(sb: StringBuilder, info: BasicInfoModel) {
        sb.append('{')
        appendField(sb, "label", false) { appendJsonString(sb, info.label) }
        appendField(sb, "packageName", true) { appendJsonString(sb, info.packageName) }
        appendField(sb, "componentName", true) { appendJsonString(sb, info.componentName) }
        appendField(sb, "isSystemApp", true) { appendNullableBoolean(sb, info.isSystemApp) }
        appendField(sb, "isUpdatedSystemApp", true) { appendNullableBoolean(sb, info.isUpdatedSystemApp) }
        appendField(sb, "isWebApk", true) { sb.append(info.isWebApk) }
        appendField(sb, "versionName", true) { appendStringField(sb, info.versionName) }
        appendField(sb, "versionCode", true) { appendVersionCodeField(sb, info.versionCode) }
        appendField(sb, "targetSdkVersion", true) { appendNumberField(sb, info.targetSdkVersion) }
        appendField(sb, "minSdkVersion", true) { appendNumberField(sb, info.minSdkVersion) }
        appendField(sb, "firstInstallTime", true) { appendTimestampField(sb, info.firstInstallTime) }
        appendField(sb, "lastUpdateTime", true) { appendTimestampField(sb, info.lastUpdateTime) }
        appendField(sb, "installSource", true) { appendInstallSource(sb, info.installSource) }
        sb.append('}')
    }

    private fun appendStringField(sb: StringBuilder, field: StringField) {
        sb.append('{')
        appendField(sb, "status", false) { appendJsonString(sb, field.status) }
        appendField(sb, "value", true) { appendNullableString(sb, field.value) }
        if (field.unavailableReason != null) {
            appendField(sb, "unavailableReason", true) { appendJsonString(sb, field.unavailableReason) }
        }
        sb.append('}')
    }

    private fun appendNumberField(sb: StringBuilder, field: NumberField) {
        sb.append('{')
        appendField(sb, "status", false) { appendJsonString(sb, field.status) }
        appendField(sb, "value", true) {
            if (field.value == null) sb.append("null") else sb.append(field.value)
        }
        if (field.unavailableReason != null) {
            appendField(sb, "unavailableReason", true) { appendJsonString(sb, field.unavailableReason) }
        }
        sb.append('}')
    }

    private fun appendTimestampField(sb: StringBuilder, field: TimestampField) {
        sb.append('{')
        appendField(sb, "status", false) { appendJsonString(sb, field.status) }
        appendField(sb, "epochMs", true) {
            if (field.epochMs == null) sb.append("null") else sb.append(field.epochMs)
        }
        appendField(sb, "iso", true) { appendNullableString(sb, field.iso) }
        if (field.unavailableReason != null) {
            appendField(sb, "unavailableReason", true) { appendJsonString(sb, field.unavailableReason) }
        }
        sb.append('}')
    }

    private fun appendVersionCodeField(sb: StringBuilder, field: VersionCodeField) {
        sb.append('{')
        appendField(sb, "status", false) { appendJsonString(sb, field.status) }
        appendField(sb, "value", true) { appendNullableString(sb, field.value) }
        appendField(sb, "sourceApi", true) { appendJsonString(sb, field.sourceApi) }
        if (field.unavailableReason != null) {
            appendField(sb, "unavailableReason", true) { appendJsonString(sb, field.unavailableReason) }
        }
        sb.append('}')
    }

    private fun appendInstallSource(sb: StringBuilder, src: InstallSourceModel) {
        sb.append('{')
        appendField(sb, "status", false) { appendJsonString(sb, src.status) }
        appendField(sb, "installingPackageName", true) { appendNullableString(sb, src.installingPackageName) }
        appendField(sb, "installingPackageLabel", true) { appendNullableString(sb, src.installingPackageLabel) }
        appendField(sb, "initiatingPackageName", true) { appendNullableString(sb, src.initiatingPackageName) }
        appendField(sb, "originatingPackageName", true) { appendNullableString(sb, src.originatingPackageName) }
        appendField(sb, "updateOwnerPackageName", true) { appendNullableString(sb, src.updateOwnerPackageName) }
        appendField(sb, "packageSource", true) { appendNullableString(sb, src.packageSource) }
        appendField(sb, "packageSourceCode", true) {
            if (src.packageSourceCode == null) sb.append("null") else sb.append(src.packageSourceCode)
        }
        appendField(sb, "sourceApi", true) { appendJsonString(sb, src.sourceApi) }
        if (src.unavailableReason != null) {
            appendField(sb, "unavailableReason", true) { appendJsonString(sb, src.unavailableReason) }
        }
        sb.append('}')
    }

    private fun appendMetadataCollection(sb: StringBuilder, col: MetadataCollectionModel) {
        sb.append('{')
        appendField(sb, "status", false) { appendJsonString(sb, col.status) }
        if (col.unavailableReason != null) {
            appendField(sb, "unavailableReason", true) { appendJsonString(sb, col.unavailableReason) }
        }
        appendField(sb, "totalCount", true) { sb.append(col.totalCount) }
        appendField(sb, "returnedCount", true) { sb.append(col.returnedCount) }
        appendField(sb, "omittedCount", true) { sb.append(col.omittedCount) }
        appendField(sb, "truncated", true) { sb.append(col.truncated) }
        appendField(sb, "truncationReasons", true) { appendStringList(sb, col.truncationReasons) }
        appendField(sb, "limits", true) {
            sb.append('{')
            appendField(sb, "maxTopLevelEntries", false) { sb.append(col.limits.maxTopLevelEntries) }
            appendField(sb, "maxStringLength", true) { sb.append(col.limits.maxStringLength) }
            appendField(sb, "maxCollectionItems", true) { sb.append(col.limits.maxCollectionItems) }
            appendField(sb, "maxByteArrayBytes", true) { sb.append(col.limits.maxByteArrayBytes) }
            appendField(sb, "maxNestedBundleEntries", true) { sb.append(col.limits.maxNestedBundleEntries) }
            appendField(sb, "maxNestingDepth", true) { sb.append(col.limits.maxNestingDepth) }
            appendField(sb, "maxPayloadBytes", true) { sb.append(col.limits.maxPayloadBytes) }
            sb.append('}')
        }
        appendField(sb, "entries", true) { appendTypedEntryList(sb, col.entries) }
        sb.append('}')
    }

    private fun appendTypedEntryList(sb: StringBuilder, entries: List<TypedEntry>) {
        sb.append('[')
        for ((index, entry) in entries.withIndex()) {
            if (index > 0) sb.append(',')
            sb.append('{')
            appendField(sb, "key", false) { appendJsonString(sb, entry.key) }
            appendField(sb, "value", true) { appendValueNode(sb, entry.value) }
            sb.append('}')
        }
        sb.append(']')
    }

    private fun appendValueNode(sb: StringBuilder, node: ValueNode) {
        sb.append('{')
        appendField(sb, "kind", false) { appendJsonString(sb, node.kind) }
        appendField(sb, "androidType", true) { appendJsonString(sb, node.androidType) }
        if (node.truncated) {
            appendField(sb, "truncated", true) { sb.append(true) }
        }
        if (node.truncationReason != null) {
            appendField(sb, "truncationReason", true) { appendJsonString(sb, node.truncationReason!!) }
        }

        when (node) {
            is ValueNode.StringNode -> {
                appendField(sb, "value", true) { appendJsonString(sb, node.value) }
                if (node.originalLength != null) {
                    appendField(sb, "originalLength", true) { sb.append(node.originalLength) }
                }
                if (node.returnedLength != null) {
                    appendField(sb, "returnedLength", true) { sb.append(node.returnedLength) }
                }
            }
            is ValueNode.BooleanNode -> {
                appendField(sb, "value", true) { sb.append(node.value) }
            }
            is ValueNode.SmallIntNode -> {
                appendField(sb, "value", true) { sb.append(node.value) }
            }
            is ValueNode.IntNode -> {
                appendField(sb, "value", true) { sb.append(node.value) }
                if (node.resourceRef != null) {
                    appendField(sb, "resourceRef", true) {
                        val ref = node.resourceRef
                        sb.append('{')
                        appendField(sb, "id", false) { sb.append(ref.id) }
                        appendField(sb, "hexId", true) { appendJsonString(sb, ref.hexId) }
                        appendField(sb, "name", true) { appendNullableString(sb, ref.name) }
                        appendField(sb, "typeName", true) { appendNullableString(sb, ref.typeName) }
                        appendField(sb, "packageName", true) { appendNullableString(sb, ref.packageName) }
                        appendField(sb, "verifiedBy", true) { appendJsonString(sb, ref.verifiedBy) }
                        sb.append('}')
                    }
                }
            }
            is ValueNode.CharNode -> {
                appendField(sb, "value", true) { appendJsonString(sb, node.value) }
            }
            is ValueNode.LongNode -> {
                appendField(sb, "value", true) { appendJsonString(sb, node.value) }
            }
            is ValueNode.FloatingNode -> {
                appendField(sb, "numberState", true) { appendJsonString(sb, node.numberState) }
                appendField(sb, "value", true) {
                    val v = node.value
                    if (v == null || v.isNaN() || v.isInfinite()) {
                        sb.append("null")
                    } else {
                        sb.append(v)
                    }
                }
                appendField(sb, "raw", true) { appendJsonString(sb, node.raw) }
            }
            is ValueNode.NullNode -> {
                appendField(sb, "value", true) { sb.append("null") }
            }
            is ValueNode.CollectionNode -> {
                appendField(sb, "elementType", true) { appendJsonString(sb, node.elementType) }
                appendField(sb, "totalLength", true) { sb.append(node.totalLength) }
                appendField(sb, "omittedCount", true) { sb.append(node.omittedCount) }
                appendField(sb, "items", true) {
                    sb.append('[')
                    for ((index, item) in node.items.withIndex()) {
                        if (index > 0) sb.append(',')
                        appendValueNode(sb, item)
                    }
                    sb.append(']')
                }
            }
            is ValueNode.ByteArrayNode -> {
                appendField(sb, "totalLength", true) { sb.append(node.totalLength) }
                appendField(sb, "omittedCount", true) { sb.append(node.omittedCount) }
                appendField(sb, "bytes", true) {
                    sb.append('[')
                    for ((index, b) in node.bytes.withIndex()) {
                        if (index > 0) sb.append(',')
                        sb.append(b)
                    }
                    sb.append(']')
                }
                appendField(sb, "hexPreview", true) { appendJsonString(sb, node.hexPreview) }
            }
            is ValueNode.BundleNode -> {
                appendField(sb, "totalCount", true) { sb.append(node.totalCount) }
                appendField(sb, "omittedCount", true) { sb.append(node.omittedCount) }
                appendField(sb, "entries", true) { appendTypedEntryList(sb, node.entries) }
            }
            is ValueNode.UnsupportedNode -> {
                appendField(sb, "value", true) { sb.append("null") }
                appendField(sb, "reason", true) { appendJsonString(sb, node.reason) }
            }
            is ValueNode.UnavailableNode -> {
                appendField(sb, "value", true) { sb.append("null") }
                appendField(sb, "reason", true) { appendJsonString(sb, node.reason) }
            }
            is ValueNode.TruncatedNode -> {
                appendField(sb, "value", true) { sb.append("null") }
            }
        }
        sb.append('}')
    }

    private fun appendWebApk(sb: StringBuilder, webApk: WebApkDetailModel) {
        sb.append('{')
        var hasPrev = false
        fun optStr(name: String, value: String?) {
            if (value != null) {
                appendField(sb, name, hasPrev) { appendJsonString(sb, value) }
                hasPrev = true
            }
        }
        optStr("startUrl", webApk.startUrl)
        optStr("scope", webApk.scope)
        optStr("themeColor", webApk.themeColor)
        optStr("darkThemeColor", webApk.darkThemeColor)
        optStr("backgroundColor", webApk.backgroundColor)
        optStr("darkBackgroundColor", webApk.darkBackgroundColor)
        optStr("manifestUrl", webApk.manifestUrl)
        optStr("manifestId", webApk.manifestId)
        optStr("displayMode", webApk.displayMode)
        optStr("orientation", webApk.orientation)
        optStr("runtimeHost", webApk.runtimeHost)
        optStr("runtimeHostApplicationName", webApk.runtimeHostApplicationName)
        optStr("shellApkVersion", webApk.shellApkVersion)
        optStr("distributor", webApk.distributor)
        if (webApk.isNewStyleWebApk != null) {
            appendField(sb, "isNewStyleWebApk", hasPrev) { sb.append(webApk.isNewStyleWebApk) }
            hasPrev = true
        }
        optStr("loggedIntentUrlParam", webApk.loggedIntentUrlParam)
        optStr("iconUrlsAndIconMurmur2Hashes", webApk.iconUrlsAndIconMurmur2Hashes)
        appendField(sb, "extraKeys", hasPrev) { appendStringList(sb, webApk.extraKeys) }
        sb.append('}')
    }

    private fun appendStringList(sb: StringBuilder, list: List<String>) {
        sb.append('[')
        for ((index, item) in list.withIndex()) {
            if (index > 0) sb.append(',')
            appendJsonString(sb, item)
        }
        sb.append(']')
    }

    private inline fun appendField(
        sb: StringBuilder,
        name: String,
        comma: Boolean,
        writeValue: () -> Unit,
    ) {
        if (comma) sb.append(',')
        appendJsonString(sb, name)
        sb.append(':')
        writeValue()
    }

    private fun appendNullableString(sb: StringBuilder, value: String?) {
        if (value == null) sb.append("null") else appendJsonString(sb, value)
    }

    private fun appendNullableBoolean(sb: StringBuilder, value: Boolean?) {
        if (value == null) sb.append("null") else sb.append(value)
    }

    fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (i in 0 until value.length) {
            when (val ch = value[i]) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u")
                        sb.append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }
}
