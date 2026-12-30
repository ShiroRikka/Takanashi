package com.github.shirorikka.takanashi.data.rule

import com.github.shirorikka.takanashi.data.source.SourceApi
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 规则索引加载结果。 */
sealed interface RuleIndexLoadResult {
    data class Success(
        val index: RuleIndex,
        val skippedInvalid: Int,
        val fromCache: Boolean,
        val usedMirror: String?,
    ) : RuleIndexLoadResult

    /** `schemaVersion != 1` 或根结构非法：不导入任何条目。 */
    data class Incompatible(val message: String) : RuleIndexLoadResult

    /** 网络/HTTP 等失败；[customRepository] 为 true 时提示检查自定义地址与网络。 */
    data class Failure(
        val customRepository: Boolean,
        val cause: Throwable,
    ) : RuleIndexLoadResult
}

/** 拉取规则文件失败。 */
class RuleRepositoryException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 规则仓库客户端：默认索引基址硬编码，按 `gh-proxy → ghfast → 直连` 镜像链回退，
 * 自定义仓库地址一律直连；成功索引仅内存缓存 5 分钟（不落盘）。
 */
class RuleRepositoryClient(
    private val sourceApi: SourceApi,
    private val ruleStore: RuleStore,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val cacheTtlMillis: Long = DEFAULT_CACHE_TTL_MILLIS,
    val defaultBaseUrl: String = DEFAULT_BASE_URL,
) {
    private data class CachedIndex(val index: RuleIndex, val skippedInvalid: Int, val expiresAt: Long)

    private val cache = mutableMapOf<String, CachedIndex>()

    /** 本次会话记住的默认仓库可用镜像（null 表示尚未成功或直接成功）。 */
    private var sessionMirror: Mirror? = null

    /** 当前生效的仓库基址：自定义地址 > 默认基址。 */
    suspend fun currentBaseUrl(): String {
        val custom = ruleStore.loadCustomRepositoryUrl()?.takeIf(String::isNotBlank)?.let {
            when (val result = RuleRepositoryUrl.validate(it)) {
                is RepositoryUrlResult.Valid -> result.baseUrl
                is RepositoryUrlResult.Invalid -> null
            }
        }
        return custom ?: defaultBaseUrl
    }

    suspend fun isUsingCustomRepository(): Boolean =
        ruleStore.loadCustomRepositoryUrl()?.isNotBlank() == true

    /** 当前可用镜像名称（供设置对话框展示；默认仓尚未成功加载时为首个尝试镜像）。 */
    fun activeMirrorName(): String = sessionMirror?.name ?: MIRRORS.first().name

    /** 加载规则索引；[force] 为 true 时绕过 5 分钟内存缓存。 */
    suspend fun loadIndex(force: Boolean = false): RuleIndexLoadResult {
        val customRaw = ruleStore.loadCustomRepositoryUrl()?.takeIf(String::isNotBlank)
        val custom = customRaw != null
        val baseUrl: String
        if (custom) {
            baseUrl = when (val result = RuleRepositoryUrl.validate(customRaw)) {
                is RepositoryUrlResult.Valid -> result.baseUrl
                is RepositoryUrlResult.Invalid -> return RuleIndexLoadResult.Failure(
                    customRepository = true,
                    cause = IllegalArgumentException(result.message),
                )
            }
        } else {
            baseUrl = defaultBaseUrl
        }

        val now = nowMillis()
        if (!force && cacheTtlMillis > 0L) {
            val cached = cache[baseUrl]
            if (cached != null && now < cached.expiresAt) {
                return RuleIndexLoadResult.Success(
                    index = cached.index,
                    skippedInvalid = cached.skippedInvalid,
                    fromCache = true,
                    usedMirror = if (custom) null else sessionMirror?.name ?: "direct",
                )
            }
        }

        val indexUrl = baseUrl + "index.json"
        val candidates = candidateUrls(indexUrl, custom, baseUrl)
        var lastFailure: Throwable? = null
        for (candidate in candidates) {
            val raw = try {
                sourceApi.fetch(candidate.url)
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                lastFailure = cause
                continue
            }
            if (!custom) sessionMirror = candidate.mirror
            return when (val parsed = parseIndex(raw)) {
                is IndexParseResult.Success -> {
                    if (cacheTtlMillis > 0L) {
                        cache[baseUrl] = CachedIndex(
                            index = parsed.index,
                            skippedInvalid = parsed.skippedInvalid,
                            expiresAt = now + cacheTtlMillis,
                        )
                    }
                    RuleIndexLoadResult.Success(
                        index = parsed.index,
                        skippedInvalid = parsed.skippedInvalid,
                        fromCache = false,
                        usedMirror = candidate.mirror?.name ?: "direct",
                    )
                }
                is IndexParseResult.Incompatible -> RuleIndexLoadResult.Incompatible(parsed.message)
            }
        }
        return RuleIndexLoadResult.Failure(
            customRepository = custom,
            cause = lastFailure ?: IllegalStateException("无法访问规则仓库"),
        )
    }

    /** 拉取单条规则文件内容（`<base><id>.json`），默认仓同样走镜像链。 */
    suspend fun fetchRuleFile(ruleId: String): String {
        val customRaw = ruleStore.loadCustomRepositoryUrl()?.takeIf(String::isNotBlank)
        val custom = customRaw != null
        val baseUrl = currentBaseUrl()
        val fileUrl = baseUrl + "$ruleId.json"
        var lastFailure: Throwable? = null
        for (candidate in candidateUrls(fileUrl, custom, baseUrl)) {
            try {
                val raw = sourceApi.fetch(candidate.url)
                if (!custom) sessionMirror = candidate.mirror
                return raw
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                lastFailure = cause
            }
        }
        throw RuleRepositoryException("无法拉取规则文件：$ruleId", lastFailure)
    }

    /** 清除索引内存缓存。 */
    fun clearIndexCache() {
        cache.clear()
    }

    fun clearSessionMirror() {
        sessionMirror = null
    }

    private data class Candidate(val url: String, val mirror: Mirror?)

    private fun candidateUrls(indexUrl: String, custom: Boolean, baseUrl: String): List<Candidate> {
        if (custom) return listOf(Candidate(indexUrl, null))
        val direct = Candidate(indexUrl, Mirror("direct", ""))
        val mirrored = MIRRORS.map { Candidate(it.prefix + indexUrl, it) }
        val remembered = sessionMirror
        val ordered = if (remembered != null) {
            val preferred = (mirrored + direct).filter { it.mirror?.name == remembered.name }
            preferred + (mirrored + direct).filter { it.mirror?.name != remembered.name }
        } else {
            mirrored + direct
        }
        return ordered
    }

    data class Mirror(val name: String, val prefix: String)

    private sealed interface IndexParseResult {
        data class Success(val index: RuleIndex, val skippedInvalid: Int) : IndexParseResult
        data class Incompatible(val message: String) : IndexParseResult
    }

    private fun parseIndex(raw: String): IndexParseResult {
        val root = try {
            Json.parseToJsonElement(raw)
        } catch (_: Exception) {
            return IndexParseResult.Incompatible("规则索引不兼容/损坏")
        }
        val obj = root as? JsonObject
            ?: return IndexParseResult.Incompatible("规则索引不兼容/损坏")
        val schemaVersion = (obj["schemaVersion"] as? JsonPrimitive)
            ?.takeIf { !it.isString }
            ?.content
            ?.trim()
            ?.toIntOrNull()
        if (schemaVersion != 1) return IndexParseResult.Incompatible("规则索引不兼容/损坏")
        val rulesArray = obj["rules"] as? JsonArray
            ?: return IndexParseResult.Incompatible("规则索引不兼容/损坏")
        val deprecatedElement = obj["deprecated"]
        val deprecatedArray = when (deprecatedElement) {
            null, is JsonNull -> JsonArray(emptyList())
            is JsonArray -> deprecatedElement
            else -> return IndexParseResult.Incompatible("规则索引不兼容/损坏")
        }

        var skipped = 0
        val rules = mutableListOf<RuleIndexEntry>()
        for (element in rulesArray) {
            val entry = parseIndexEntry(element)
            if (entry == null) skipped++ else rules += entry
        }
        val deprecated = deprecatedArray.mapNotNull { parseDeprecatedEntry(it) }
        return IndexParseResult.Success(
            RuleIndex(schemaVersion = 1, rules = rules, deprecated = deprecated),
            skippedInvalid = skipped,
        )
    }

    private fun parseIndexEntry(element: JsonElement): RuleIndexEntry? {
        val obj = element as? JsonObject ?: return null
        val required = setOf("id", "name", "api", "version", "author", "lastUpdate")
        if (!obj.keys.containsAll(required)) return null
        val id = primitiveString(obj["id"]) ?: return null
        val name = primitiveString(obj["name"]) ?: return null
        val api = primitiveString(obj["api"]) ?: return null
        if (RuleValidator.validateId(id) != null) return null
        if (RuleValidator.validateName(name) != null) return null
        if (RuleValidator.validateApi(api) != null) return null
        val version = (obj["version"] as? JsonPrimitive)
            ?.takeIf { !it.isString }
            ?.content
            ?.trim()
            ?.toIntOrNull()
            ?.takeIf { it >= 1 }
            ?: return null
        val author = primitiveString(obj["author"]) ?: return null
        if (author.isNotEmpty() && RuleValidator.validateAuthor(author) != null) return null
        val lastUpdate = primitiveString(obj["lastUpdate"]) ?: return null
        return RuleIndexEntry(
            id = id,
            name = name,
            api = api,
            version = version,
            author = author,
            lastUpdate = lastUpdate,
        )
    }

    private fun parseDeprecatedEntry(element: JsonElement): DeprecatedRuleEntry? {
        val obj = element as? JsonObject ?: return null
        val id = primitiveString(obj["id"]) ?: return null
        val name = primitiveString(obj["name"]) ?: return null
        val since = primitiveString(obj["since"]) ?: return null
        if (RuleValidator.validateId(id) != null) return null
        if (RuleValidator.validateName(name) != null) return null
        val reasonElement = obj["reason"]
        val reason = if (reasonElement == null || reasonElement is JsonNull) {
            null
        } else {
            primitiveString(reasonElement) ?: return null
        }
        return DeprecatedRuleEntry(id = id, name = name, since = since, reason = reason)
    }

    private fun primitiveString(element: JsonElement?): String? {
        val primitive = element as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        return primitive.content
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://raw.githubusercontent.com/ShiroRikka/TakanashiRules/main/"
        const val DEFAULT_CACHE_TTL_MILLIS = 5 * 60 * 1000L

        val MIRRORS: List<Mirror> = listOf(
            Mirror("gh-proxy", "https://gh-proxy.org/"),
            Mirror("ghfast", "https://ghfast.top/"),
        )
    }
}
