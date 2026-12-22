package com.github.shirorikka.takanashi.data.speed

import com.github.shirorikka.takanashi.data.source.PlayUrlShape
import com.github.shirorikka.takanashi.ui.player.PlaybackUrls
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/**
 * 测速失败原因：超时或无法访问（网络异常 / 非 2xx / 重定向超限 / 超 2MB / 0 字节）。
 */
sealed interface SpeedTestFailure {
    data object Timeout : SpeedTestFailure
    data object Unreachable : SpeedTestFailure
}

/** 测速阶段：阶段一播放列表预检 / 阶段二分片采样。 */
enum class SpeedTestPhase {
    Preflight,
    Sampling,
}

/**
 * 单条线路的测速状态（领域状态，与 UI 解耦）：
 * - [Idle]：待测；
 * - [Testing]：测速中（阶段见 [SpeedTestPhase]）；
 * - [Success]：测速成功，携带启动耗时、吞吐、评分与可选 master 变体信息；
 * - [Unsupported]：不支持测速（`/share/`、直链扩展名、非 HLS、无媒体分片等）；
 * - [Failed]：测速失败（超时 / 无法访问）。
 *
 * 失败与不支持仅表示测速结果，不计入播放失败，不影响默认线路与播放状态。
 */
sealed interface LineSpeedState {
    data object Idle : LineSpeedState
    data class Testing(val phase: SpeedTestPhase) : LineSpeedState
    data class Success(
        val startupMs: Long,
        val throughputBps: Long,
        val score: Int,
        val resolution: String? = null,
        val bandwidthBps: Long? = null,
    ) : LineSpeedState
    data object Unsupported : LineSpeedState
    data class Failed(val reason: SpeedTestFailure) : LineSpeedState
}

/** m3u8 解析结果：非 HLS 文本、master 播放列表或媒体播放列表（含分片列表）。 */
sealed interface ParsedPlaylist {
    data object NotHls : ParsedPlaylist
    data object Master : ParsedPlaylist
    data class Media(val segments: List<MediaSegment>) : ParsedPlaylist
}

/**
 * 媒体播放列表中的一个分片。
 *
 * @param url 已按最终 URL 解析为绝对地址的分片地址；
 * @param start 分片起始字节（无 BYTERANGE 为 0；BYTERANGE 绝对起点由 #138 扩展）。
 */
data class MediaSegment(val url: String, val start: Long)

/** 工具条主按钮形态：测速 / 测速中（带进度）/ 重新测速。 */
sealed interface SpeedTestMainButton {
    data object Start : SpeedTestMainButton
    data class Testing(val completed: Int, val total: Int) : SpeedTestMainButton
    data object Retest : SpeedTestMainButton
}

/**
 * 工具条状态派生结果：
 *
 * @param mainButton 主按钮形态（无结果且未测速 → 测速；测速中 → 进度；有任何结果且未测速 → 重新测速）；
 * @param completed 已到终态的线路数；
 * @param total 线路总数；
 * @param fastestIndex 最快线路下标（仅整轮结束且未取消、成功线路 ≥ 2 时非空；#139 使用）。
 */
data class SpeedTestToolbarState(
    val mainButton: SpeedTestMainButton,
    val completed: Int,
    val total: Int,
    val fastestIndex: Int?,
)

private val DIRECT_LINK_EXTENSIONS = listOf(".mp4", ".flv", ".mkv", ".webm", ".avi", ".mov", ".m4v")

/** 测速前对线路第 0 集地址做规整（`/play/<单段>` 补 `/index.m3u8`）。 */
fun resolveLineUrl(rawUrl: String): String = PlaybackUrls.resolve(rawUrl)

/**
 * 地址分类：`/share/<id>` 或常见直链扩展名（路径忽略大小写、不含 query）的线路
 * 直接判「不支持测速」，不发出任何请求。
 */
fun isUnsupportedLineUrl(rawUrl: String): Boolean {
    val resolved = PlaybackUrls.resolve(rawUrl)
    if (PlayUrlShape.isSharePageUrl(resolved)) return true
    val path = resolved.substringBefore('?').substringBefore('#').lowercase(Locale.US)
    return DIRECT_LINK_EXTENSIONS.any { path.endsWith(it) }
}

/**
 * 解析 m3u8 文本（纯函数，不做 I/O）：
 * - 去 BOM/空白后不以 `#EXTM3U` 开头 → [ParsedPlaylist.NotHls]；
 * - 含 `#EXT-X-STREAM-INF` → [ParsedPlaylist.Master]（多码率选择由 #138 扩展）；
 * - 其余按媒体播放列表解析，非标签行即分片 URI，相对地址按 [baseUrl]（重定向后最终 URL）解析。
 */
fun parsePlaylist(text: String, baseUrl: String): ParsedPlaylist {
    val trimmed = text.trim().removePrefix("\uFEFF").trim()
    if (!trimmed.startsWith("#EXTM3U")) return ParsedPlaylist.NotHls
    if (trimmed.lineSequence().any { it.trim().startsWith("#EXT-X-STREAM-INF") }) {
        return ParsedPlaylist.Master
    }
    val base = baseUrl.toHttpUrlOrNull()
    val segments = buildList {
        trimmed.lineSequence().forEach { line ->
            val entry = line.trim()
            if (entry.isEmpty() || entry.startsWith("#")) return@forEach
            val resolved = try {
                base?.resolve(entry)?.toString() ?: entry
            } catch (cause: IllegalArgumentException) {
                entry
            }
            add(MediaSegment(url = resolved, start = 0L))
        }
    }
    return ParsedPlaylist.Media(segments)
}

/** 启动耗时格式化：始终毫秒整数。 */
fun formatStartupMs(startupMs: Long): String = "${startupMs}ms"

/**
 * 吞吐格式化：≥ 1024 KB/s（1 MB/s）用 MB/s 一位小数，否则 KB/s 取整。
 */
fun formatThroughput(throughputBps: Long): String =
    if (throughputBps >= 1024L * 1024L) {
        String.format(Locale.US, "%.1fMB/s", throughputBps / (1024.0 * 1024.0))
    } else {
        "${throughputBps / 1024L}KB/s"
    }

/** 成功徽标文案：`320ms · 1.2MB/s`。 */
fun formatSpeedBadge(startupMs: Long, throughputBps: Long): String =
    "${formatStartupMs(startupMs)} · ${formatThroughput(throughputBps)}"

/** 吞吐分（0–60），阈值闭区间、边界归更高档，1 MB/s = 1048576 B/s。 */
fun throughputScore(throughputBps: Long): Int = when {
    throughputBps >= 2L * 1024 * 1024 -> 60
    throughputBps >= 1024L * 1024 -> 50
    throughputBps >= 512L * 1024 -> 40
    throughputBps >= 300L * 1024 -> 28
    throughputBps >= 200L * 1024 -> 16
    throughputBps >= 100L * 1024 -> 8
    else -> 0
}

/** 启动分（0–40），阈值闭区间。 */
fun startupScore(startupMs: Long): Int = when {
    startupMs <= 300 -> 40
    startupMs <= 600 -> 32
    startupMs <= 1000 -> 24
    startupMs <= 2000 -> 14
    startupMs <= 3000 -> 6
    else -> 2
}

/**
 * 总分 = 吞吐分 + 启动分（0–100）。
 * 防卡顿护栏：仅当 master 给出选中变体 [bandwidthBps] 且 `吞吐 × 8 < BANDWIDTH` 时，
 * 吞吐分封顶 8 分。
 */
fun lineSpeedScore(startupMs: Long, throughputBps: Long, bandwidthBps: Long? = null): Int {
    val rawThroughput = throughputScore(throughputBps)
    val capped = if (bandwidthBps != null && throughputBps * 8 < bandwidthBps) {
        minOf(rawThroughput, 8)
    } else {
        rawThroughput
    }
    return capped + startupScore(startupMs)
}

/**
 * 最快线路下标：仅成功线路 ≥ 2 条时评选；总分最高优先，并列按吞吐更高 →
 * 启动耗时更短 → 原下标更小。不足 2 条成功或没有成功时返回 null。
 */
fun fastestLineIndex(results: Map<Int, LineSpeedState>): Int? {
    val successes = results.filterValues { it is LineSpeedState.Success }
    if (successes.size < 2) return null
    return successes.entries
        .sortedWith(
            compareByDescending<Map.Entry<Int, LineSpeedState>> { (it.value as LineSpeedState.Success).score }
                .thenByDescending { (it.value as LineSpeedState.Success).throughputBps }
                .thenBy { (it.value as LineSpeedState.Success).startupMs }
                .thenBy { it.key },
        )
        .first()
        .key
}

/**
 * 工具条状态派生（纯函数）：
 * - 测速中 → 主按钮「测速中 n/m」；
 * - 未测速且存在任何已测结果 → 主按钮「重新测速」；
 * - 未测速且无结果 → 主按钮「测速」；
 * - 最快线路仅在整轮结束（非测速中且未取消）且成功线路 ≥ 2 条时出现。
 */
fun speedTestToolbarState(
    total: Int,
    results: Map<Int, LineSpeedState>,
    testing: Boolean,
    canceled: Boolean,
): SpeedTestToolbarState {
    val completed = results.values.count { it !is LineSpeedState.Idle && it !is LineSpeedState.Testing }
    val hasAnyResult = results.values.any { it !is LineSpeedState.Idle && it !is LineSpeedState.Testing }
    val mainButton = when {
        testing -> SpeedTestMainButton.Testing(completed = completed, total = total)
        hasAnyResult -> SpeedTestMainButton.Retest
        else -> SpeedTestMainButton.Start
    }
    val fastest = if (!testing && !canceled) fastestLineIndex(results) else null
    return SpeedTestToolbarState(
        mainButton = mainButton,
        completed = completed,
        total = total,
        fastestIndex = fastest,
    )
}
