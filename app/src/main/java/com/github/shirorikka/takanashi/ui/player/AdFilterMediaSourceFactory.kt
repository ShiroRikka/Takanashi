package com.github.shirorikka.takanashi.ui.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.CmcdConfiguration
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.ParsingLoadable
import androidx.media3.exoplayer.util.ReleasableExecutor
import androidx.media3.extractor.text.SubtitleParser
import com.github.shirorikka.takanashi.data.hls.FilterResult
import com.github.shirorikka.takanashi.data.hls.HlsAdFilter
import com.google.common.base.Supplier
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * 本机播放的 media3 广告过滤适配层（issue #143，规格 §2.1 / §2.8）。
 *
 * - 只拦 HLS 播放列表请求（manifest）：分片与密钥不经过解析器；
 * - 解析前按严格 UTF-8 解码整段播放列表，调用共享纯函数 [HlsAdFilter.filterWithResult]；
 *   解码失败（非法 UTF-8）或过滤异常时把**原始字节**交回默认解析器（fail-open）；
 *   过滤实际执行后（即使只删了 CUE 标记、分片计数为 0）把**过滤后文本**交默认解析器，
 *   与本机/中转输出保持一致；过滤后文本解析失败时同样回退原始字节；
 * - 删除 ≥1 个分片时通过 [onAdFiltered] 回调携带创建媒体源时捕获的加载代号与计数；
 *   回调异常不影响解析结果（仍返回已解析的过滤后播放列表）；
 * - 按 [Util.inferContentTypeForUriAndMimeType] 路由 HLS / 其它类型（与
 *   [DefaultMediaSourceFactory] 一致），非 HLS 一律委托默认工厂；转发 `MediaSource.Factory`
 *   的全部 setter。
 *
 * media3 适配层依赖 `android.net.Uri`，不做 JVM 单测，按真机/集成验证。
 *
 * @param context 用于构造默认数据源与默认媒体源工厂（使用 applicationContext）。
 * @param adFilterEnabledProvider 实时读取广告过滤开关（来自进程级单一真源）。
 * @param generationProvider 创建媒体源时读取当前媒体加载代号（[PlayerController.mediaLoadGeneration]）。
 * @param onAdFiltered 过滤掉 ≥1 个分片后的回调（加载代号, 删除的分片数）。
 */
@OptIn(UnstableApi::class)
class AdFilterMediaSourceFactory(
    context: Context,
    private val adFilterEnabledProvider: () -> Boolean = { true },
    private val generationProvider: () -> Long = { 0L },
    private val onAdFiltered: (generation: Long, count: Int) -> Unit = { _, _ -> },
) : MediaSource.Factory {

    private val dataSourceFactory = DefaultDataSource.Factory(context.applicationContext)
    private val defaultFactory = DefaultMediaSourceFactory(dataSourceFactory)
    private val hlsFactory = HlsMediaSource.Factory(dataSourceFactory)

    @OptIn(UnstableApi::class)
    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val localConfiguration = mediaItem.localConfiguration
        val contentType = if (localConfiguration != null) {
            Util.inferContentTypeForUriAndMimeType(localConfiguration.uri, localConfiguration.mimeType)
        } else {
            C.CONTENT_TYPE_OTHER
        }
        if (contentType != C.CONTENT_TYPE_HLS) {
            return defaultFactory.createMediaSource(mediaItem)
        }
        // 在创建媒体源时捕获本次加载代号：同一媒体源后续的播放列表解析/刷新共用该代号
        val generation = generationProvider()
        hlsFactory.setPlaylistParserFactory(
            AdFilteringHlsPlaylistParserFactory(
                delegateFactory = DefaultHlsPlaylistParserFactory(),
                adFilterEnabledProvider = adFilterEnabledProvider,
                generation = generation,
                onAdFiltered = onAdFiltered,
            ),
        )
        return hlsFactory.createMediaSource(mediaItem)
    }

    override fun getSupportedTypes(): IntArray =
        (defaultFactory.supportedTypes + hlsFactory.supportedTypes).distinct().toIntArray()

    override fun setDrmSessionManagerProvider(
        drmSessionManagerProvider: DrmSessionManagerProvider,
    ): MediaSource.Factory {
        hlsFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
        defaultFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(
        loadErrorHandlingPolicy: LoadErrorHandlingPolicy,
    ): MediaSource.Factory {
        hlsFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        defaultFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        return this
    }

    override fun setCmcdConfigurationFactory(
        cmcdConfigurationFactory: CmcdConfiguration.Factory,
    ): MediaSource.Factory {
        hlsFactory.setCmcdConfigurationFactory(cmcdConfigurationFactory)
        defaultFactory.setCmcdConfigurationFactory(cmcdConfigurationFactory)
        return this
    }

    override fun setSubtitleParserFactory(
        subtitleParserFactory: SubtitleParser.Factory,
    ): MediaSource.Factory {
        hlsFactory.setSubtitleParserFactory(subtitleParserFactory)
        defaultFactory.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    @Suppress("DEPRECATION")
    @OptIn(ExperimentalApi::class)
    override fun experimentalParseSubtitlesDuringExtraction(
        parseSubtitlesDuringExtraction: Boolean,
    ): MediaSource.Factory {
        hlsFactory.experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction)
        defaultFactory.experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction)
        return this
    }

    @OptIn(ExperimentalApi::class)
    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(
        codecsToParseWithinGopSampleDependencies: Int,
    ): MediaSource.Factory {
        hlsFactory.experimentalSetCodecsToParseWithinGopSampleDependencies(
            codecsToParseWithinGopSampleDependencies,
        )
        defaultFactory.experimentalSetCodecsToParseWithinGopSampleDependencies(
            codecsToParseWithinGopSampleDependencies,
        )
        return this
    }

    override fun setDownloadExecutor(
        downloadExecutor: Supplier<ReleasableExecutor>,
    ): MediaSource.Factory {
        hlsFactory.setDownloadExecutor(downloadExecutor)
        defaultFactory.setDownloadExecutor(downloadExecutor)
        return this
    }
}

/**
 * 包装默认 HLS 解析器工厂的广告过滤解析器工厂（[AdFilterMediaSourceFactory] 使用）。
 *
 * 每个媒体源创建时构造一份，绑定该次加载的 [generation]；两个重载分别覆盖初始/媒体播放列表
 * 与带 multivariant 上下文的媒体播放列表解析。
 */
@OptIn(UnstableApi::class)
internal class AdFilteringHlsPlaylistParserFactory(
    private val delegateFactory: HlsPlaylistParserFactory,
    private val adFilterEnabledProvider: () -> Boolean,
    private val generation: Long,
    private val onAdFiltered: (generation: Long, count: Int) -> Unit,
) : HlsPlaylistParserFactory {

    override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> =
        AdFilteringParser(
            delegate = delegateFactory.createPlaylistParser(),
            adFilterEnabledProvider = adFilterEnabledProvider,
            generation = generation,
            onAdFiltered = onAdFiltered,
        )

    override fun createPlaylistParser(
        multivariantPlaylist: HlsMultivariantPlaylist,
        previousMediaPlaylist: HlsMediaPlaylist?,
    ): ParsingLoadable.Parser<HlsPlaylist> =
        AdFilteringParser(
            delegate = delegateFactory.createPlaylistParser(multivariantPlaylist, previousMediaPlaylist),
            adFilterEnabledProvider = adFilterEnabledProvider,
            generation = generation,
            onAdFiltered = onAdFiltered,
        )
}

/**
 * 广告过滤 HLS 播放列表解析器：读取整段响应字节 → 严格 UTF-8 解码 → [HlsAdFilter.filterWithResult]
 * → 过滤后文本交默认解析器；过滤未执行（未启用、解码失败、过滤异常）或过滤后文本解析失败时
 * 把**原始字节**交默认解析器（fail-open）。过滤执行后即使只删了 CUE 标记、分片计数为 0，
 * 也解析过滤后文本（与本机/中转输出一致）；仅删除 ≥1 个分片时回调 [onAdFiltered]。
 *
 * 解析器跑在 Loader 线程；回调 [onAdFiltered] 需线程安全（控制器用 [kotlinx.coroutines.flow.MutableStateFlow]
 * 的原子更新记录提示状态）。
 */
@OptIn(UnstableApi::class)
internal class AdFilteringParser(
    private val delegate: ParsingLoadable.Parser<HlsPlaylist>,
    private val adFilterEnabledProvider: () -> Boolean,
    private val generation: Long,
    private val onAdFiltered: (generation: Long, count: Int) -> Unit,
) : ParsingLoadable.Parser<HlsPlaylist> {

    override fun parse(uri: Uri, inputStream: InputStream): HlsPlaylist {
        val originalBytes = inputStream.readBytes()
        val result = filterBytes(originalBytes, uri)
        if (result == null) {
            // 未启用、解码失败或过滤异常：原字节交回默认解析器
            return delegate.parse(uri, ByteArrayInputStream(originalBytes))
        }
        val filteredBytes = result.text.toByteArray(Charsets.UTF_8)
        return try {
            val playlist = delegate.parse(uri, ByteArrayInputStream(filteredBytes))
            if (result.removedSegments > 0) {
                try {
                    onAdFiltered(generation, result.removedSegments)
                } catch (_: Exception) {
                    // 回调失败不影响已解析的播放列表（不回退原始字节）
                }
            }
            playlist
        } catch (_: Exception) {
            // 过滤后的文本解析失败：fail-open 回退原始字节（ParserException 在默认策略里不可重试）
            delegate.parse(uri, ByteArrayInputStream(originalBytes))
        }
    }

    /** 严格解码并按开关过滤；未启用、非法 UTF-8 或任何异常（含读取开关异常）返回 null。 */
    private fun filterBytes(bytes: ByteArray, uri: Uri): FilterResult? = try {
        if (!adFilterEnabledProvider()) {
            null
        } else {
            val text = decodeStrictUtf8(bytes)
            if (text == null) {
                null
            } else {
                HlsAdFilter.filterWithResult(text, uri.toString(), enabled = true)
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }
}
