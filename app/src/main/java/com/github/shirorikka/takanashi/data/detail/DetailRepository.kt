package com.github.shirorikka.takanashi.data.detail

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.source.CmsUrls
import com.github.shirorikka.takanashi.data.source.CoverUrl
import com.github.shirorikka.takanashi.data.source.SourceApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 影片详情（见 GLOSSARY.md「影片」「线路」「集」）：封面、简介与全部播放线路。
 *
 * @param title 片名。
 * @param posterUrl 封面地址（按 [CoverUrl] 规整，与搜索共用同一规则）；缺失或不可用时为 null。
 * @param synopsis 简介；缺失或为空串时为 null。
 * @param lines 全部有效播放线路（每条至少一集），按采集站给出的顺序；同播放源内逐集最终地址相同的线路已合并并保留线路别名。
 * @param year 上映年份（CMS `vod_year`）；缺失或空白为 null。
 * @param category 分类（CMS `type_name`，如"国产动漫"）；缺失或空白为 null。
 * @param remarks 备注（CMS `vod_remarks`，如"更新至204集"）；缺失或空白为 null。
 * @param director 导演（CMS `vod_director`，清洗后原文不拆分）；缺失为 null。
 * @param actor 主演（CMS `vod_actor`，清洗后原文不拆分）；缺失为 null。
 * @param area 地区（CMS `vod_area`，清洗后原文不拆分）；缺失为 null。
 * @param language 语言（CMS `vod_lang`）；缺失为 null。
 * @param pubdate 上映日期（CMS `vod_pubdate`，原样保留文本不格式化）；缺失为 null。
 */
data class MovieDetail(
    val title: String,
    val posterUrl: String?,
    val synopsis: String?,
    val lines: List<PlayLine>,
    val year: String? = null,
    val category: String? = null,
    val remarks: String? = null,
    val director: String? = null,
    val actor: String? = null,
    val area: String? = null,
    val language: String? = null,
    val pubdate: String? = null,
) {
    /** 全部线路都是无法播放的线路（或没有线路）时不可播，UI 应显示"无可播放线路"。 */
    val playable: Boolean get() = lines.any { it.playable && it.episodes.isNotEmpty() }

    /** 可播放线路（不含任何 `/share/` 播放页地址），保持采集站线路顺序。 */
    val playableLines: List<PlayLine> get() = lines.filter { it.playable }

    /** 无法播放的线路（含任一 `/share/` 播放页地址），详情页折叠置灰展示。 */
    val unplayableLines: List<PlayLine> get() = lines.filter { it.unplayable }
}

/**
 * 影片详情拉取：按 [PlaySource] 的 CMS 详情接口取回原始 JSON 并解析。
 *
 * 实测协议（issue #9 第 5 节）：
 * 1. 主请求 `ac=videolist&ids=<vod_id>`（与搜索同参数口径，URL 统一走 [CmsUrls]）；
 * 2. 校验响应：`list` 非空、首条目 `vod_id == 请求 id`、`vod_name` 非空白（不强制要求 `code`，
 *    部分采集站省略或返回变体 code）；空结果、校验失败、网络异常或超时都回退一次
 *    `ac=detail&ids=<vod_id>` 并再次校验；
 * 3. 回退仍失败则抛 [DetailFetchException]，由 UI 显示错误与重试入口。
 *
 * `vod_id` 校验不可省略：`ac=detail` 不带/忽略 `ids` 时服务端会返回最新列表，
 * 不校验会把最新第一条当成用户点开的影片。空结果（200 + `list=[]`）只回退一次。
 *
 * 容错原则：字段级脏数据宽容——缺封面/简介/年份/分类/备注/导演/主演/地区/语言/上映日期
 * 不算失败，线路地址按 [parsePlayLines] 的宽容规则解析。
 *
 * 网络侧 seam 是 [SourceApi]。
 */
class DetailRepository(
    private val sourceApi: SourceApi,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) {

    /**
     * 拉取 [source] 上 `vod_id` 为 [movieId] 的影片详情。
     *
     * @throws DetailFetchException 主请求与回退均失败（网络失败/超时/空结果/校验失败）时抛出。
     */
    suspend fun fetchDetail(source: PlaySource, movieId: String): MovieDetail {
        val expectedId = movieId.trim()
        if (expectedId.isEmpty()) throw DetailFetchException("缺少影片 ID")

        val attempts = listOf(
            detailUrl(source.api, ac = "videolist", movieId = expectedId),
            detailUrl(source.api, ac = "detail", movieId = expectedId),
        )
        val failures = mutableListOf<DetailFetchException>()
        for (url in attempts) {
            val failure = try {
                val raw = withTimeout(timeoutMillis) { sourceApi.fetch(url) }
                return parseDetail(raw, expectedId = expectedId, api = source.api)
            } catch (cause: TimeoutCancellationException) {
                DetailFetchException("详情请求超时", cause)
            } catch (cause: CancellationException) {
                throw cause // 协程取消不是失败，直接向上传播
            } catch (cause: DetailFetchException) {
                cause
            } catch (cause: Exception) {
                DetailFetchException("详情请求失败", cause)
            }
            failures += failure
        }
        val last = failures.last()
        failures.dropLast(1).forEach(last::addSuppressed)
        throw last
    }

    /** CMS 详情接口地址：`ac=videolist|detail&ids=<编码 id>`，经 [CmsUrls] 处理包装源。 */
    private fun detailUrl(api: String, ac: String, movieId: String): String =
        CmsUrls.build(api, "ac=$ac&ids=${CmsUrls.encodeQueryValue(movieId)}")

    /**
     * 宽容解析 CMS 详情响应：
     * `{"code":1,"list":[{"vod_id":…,"vod_name":…,"vod_pic":…,"vod_content":…,"vod_play_url":…}]}`
     *
     * - 根节点不是对象 / `list` 缺失为空 / 首条目不是对象 →
     *   [DetailFetchException]（无可展示内容，调用方回退）；`code` 字段缺失或非 1
     *   不作为失败条件（只按 `list` / `vod_id` / `vod_name` 校验）；
     * - 首条目 `vod_id`（数字或字符串均可）trim 后不等于 [expectedId] →
     *   [DetailFetchException]（响应不是所请求的影片，调用方回退）；
     * - 缺 `vod_name` 或全空白 → [DetailFetchException]（无法确认点开的影片）；
     * - 缺 `vod_pic`/`vod_content`/`vod_year`/`type_name`/`vod_remarks` → null，不算失败；
     * - `vod_director`/`vod_actor`/`vod_area`/`vod_lang`/`vod_pubdate` 只认标准字段名，
     *   缺失 / `null` / 空白 / 非字符串 / 清洗后为空 → null，不算失败（见 [cleanMetadataText]）；
     * - `vod_play_url` 缺失/不可解析 → 无线路，详情仍可展示但不可播；
     * - `vod_play_from` 提供线路名（真实 CMS 的形状），缺失时回退到票面示例
     *   的"线路名内嵌在地址串"形状（见 [parsePlayLines]）。
     */
    private fun parseDetail(raw: String, expectedId: String, api: String): MovieDetail {
        val root = Json.parseToJsonElement(raw) as? JsonObject
            ?: throw DetailFetchException("详情响应根节点不是对象")
        val list = root["list"] as? JsonArray
            ?: throw DetailFetchException("详情响应缺少 list")
        val item = list.firstOrNull() as? JsonObject
            ?: throw DetailFetchException("详情响应 list 为空")

        val vodId = item["vod_id"]?.stringOrNull()?.trim()
        if (vodId != expectedId) throw DetailFetchException("详情响应 vod_id 与请求不一致")

        val title = item["vod_name"]?.stringOrNull()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: throw DetailFetchException("详情响应缺少片名")

        return MovieDetail(
            title = title,
            posterUrl = CoverUrl.normalize(item["vod_pic"]?.stringOrNull(), api),
            synopsis = item["vod_content"]?.stringOrNull()
                ?.let(::stripHtml)
                ?.trim()
                ?.takeIf { it.isNotEmpty() },
            lines = parsePlayLines(
                playFrom = item["vod_play_from"]?.stringOrNull().orEmpty(),
                playUrl = item["vod_play_url"]?.stringOrNull().orEmpty(),
            ),
            year = item["vod_year"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() },
            category = item["type_name"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() },
            remarks = item["vod_remarks"]?.stringOrNull()?.trim()?.takeIf { it.isNotEmpty() },
            director = cleanMetadataText(item["vod_director"]),
            actor = cleanMetadataText(item["vod_actor"]),
            area = cleanMetadataText(item["vod_area"]),
            language = cleanMetadataText(item["vod_lang"]),
            pubdate = cleanMetadataText(item["vod_pubdate"]),
        )
    }

    /**
     * 元数据字段清洗：只接受 JSON 字符串（`JsonPrimitive.isString`），
     * 去 HTML 标签 → 解码 `&nbsp;` `&amp;` `&lt;` `&gt;` → 空白压缩 → trim，空串视为缺失。
     * `vod_pubdate` 同样走此清洗但不解析、不格式化日期文本。
     */
    private fun cleanMetadataText(element: JsonElement?): String? {
        val raw = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        return raw
            .replace(TAG, "")
            .let(::decodeEntities)
            .replace(WHITESPACE_RUN, " ")
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    private fun JsonElement.stringOrNull(): String? =
        (this as? JsonPrimitive)?.takeUnless { this is JsonNull }?.content

    /** 简介常含 HTML 标签/换行符，剥成纯文本供 UI 直接展示。 */
    private fun stripHtml(html: String): String =
        html.replace(BR_TAG, "\n")
            .replace(TAG, "")
            .let(::decodeEntities)
            .replace(SPACE_RUN, " ")

    /** 解码 CMS 文本里常见的 HTML 实体（`&nbsp;` `&amp;` `&lt;` `&gt;`）。 */
    private fun decodeEntities(text: String): String =
        text.replace(ENTITY_NBSP, " ")
            .replace(ENTITY_AMP, "&")
            .replace(ENTITY_LT, "<")
            .replace(ENTITY_GT, ">")

    private companion object {
        /** 坏源快速超时：单次详情请求（主请求或回退）最长等待时间。 */
        const val DEFAULT_TIMEOUT_MILLIS = 8_000L

        val BR_TAG = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
        val TAG = Regex("<[^>]*>")
        val SPACE_RUN = Regex("[\\t ]+")
        val WHITESPACE_RUN = Regex("[\\s\\p{Z}]+")
        const val ENTITY_NBSP = "&nbsp;"
        const val ENTITY_AMP = "&amp;"
        const val ENTITY_LT = "&lt;"
        const val ENTITY_GT = "&gt;"
    }
}

/** 详情拉取或解析失败；消息面向日志，UI 只显示统一的错误提示。 */
class DetailFetchException(message: String, cause: Throwable? = null) : Exception(message, cause)
