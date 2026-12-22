package com.github.shirorikka.takanashi.data.cast

import com.github.shirorikka.takanashi.data.hls.FilterResult
import com.github.shirorikka.takanashi.data.hls.HlsAdFilter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 中转代理播放列表处理结果：交给代理改写后的文本与广告过滤删除的分片数。
 */
internal data class RelayPlaylistOutcome(
    val text: String,
    val removedSegments: Int,
)

/**
 * 中转投屏代理侧的广告过滤管线（issue #146，规格 §2.1 / §2.4 守卫 3）：
 * 复用与本机播放同一份 [HlsAdFilter] 纯函数，无 Android 依赖、无 I/O。
 */
internal object RelayAdFiltering {

    /** 非法 UTF-8 解码失败留下的替换字符。 */
    private const val REPLACEMENT_CHAR = '\uFFFD'

    /**
     * 先过滤再代理改写：删除的广告分片 URI 不会进入 [rewrite]（代理白名单）。
     *
     * - [enabledProvider] 每次请求实时读取（切换开关只影响后续拉取），不在会话/服务器创建时快照；
     * - 文本解码出现替换字符（非法 UTF-8 残留）时按原文 [rewrite]（fail-open，计数 0）；
     * - 读取开关或过滤抛出任何异常时同样按原文 [rewrite]（fail-open，计数 0）；
     * - 未过滤出分片时原文交给 [rewrite]，行为与未接入过滤前一致。
     */
    fun filterThenRewrite(
        text: String,
        finalUrl: String,
        enabledProvider: () -> Boolean,
        rewrite: (String, String) -> String,
    ): RelayPlaylistOutcome {
        val filtered: FilterResult = if (text.indexOf(REPLACEMENT_CHAR) >= 0) {
            FilterResult(text, 0)
        } else {
            try {
                HlsAdFilter.filterWithResult(text, finalUrl, enabledProvider())
            } catch (_: Exception) {
                FilterResult(text, 0)
            }
        }
        return RelayPlaylistOutcome(
            text = rewrite(filtered.text, finalUrl),
            removedSegments = filtered.removedSegments,
        )
    }
}

/**
 * 单次中转投屏会话的广告过滤上报门（issue #146，规格 §2.8）：
 *
 * 会话 = 一个 [RelayServer] 实例上两次 [retarget] 之间；[retarget] 开始新会话时重置为
 * “未上报”并记住本次回调。会话内电视并发拉取播放列表（代理工作线程池）时只上报首次
 * `count > 0`，后续拉取/刷新不重复上报；重新投屏（[retarget]）后可再次上报一次。
 *
 * 线程安全：代理工作线程可能并发调用 [report]，[retarget] 在代理启动锁内调用。
 */
internal class RelayAdReportGate {

    private val reported = AtomicBoolean(false)

    @Volatile
    private var onAdFiltered: ((Int) -> Unit)? = null

    /** 开始新会话：记住本次上报回调并重置已上报状态。 */
    fun retarget(onAdFiltered: ((Int) -> Unit)?) {
        this.onAdFiltered = onAdFiltered
        reported.set(false)
    }

    /**
     * 会话内首次 `count > 0` 时调用回调并返回 true；`count <= 0`、重复上报返回 false。
     * 回调异常不影响代理转发，且仍视为本次会话已上报（不重复刷屏）。
     */
    fun report(count: Int): Boolean {
        if (count <= 0) return false
        if (!reported.compareAndSet(false, true)) return false
        try {
            onAdFiltered?.invoke(count)
        } catch (_: Exception) {
            // 上报回调失败不影响播放列表响应
        }
        return true
    }
}
