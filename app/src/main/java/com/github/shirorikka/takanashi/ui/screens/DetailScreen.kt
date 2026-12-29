package com.github.shirorikka.takanashi.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.data.detail.Episode
import com.github.shirorikka.takanashi.data.detail.MovieDetail
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.speed.LineSpeedState
import com.github.shirorikka.takanashi.data.speed.SpeedTestFailure
import com.github.shirorikka.takanashi.data.speed.SpeedTestMainButton
import com.github.shirorikka.takanashi.data.speed.formatStartupMs
import com.github.shirorikka.takanashi.data.speed.formatThroughput
import com.github.shirorikka.takanashi.data.speed.speedBadgeWithFastestPrefix
import com.github.shirorikka.takanashi.ui.components.FavoriteToggleButton
import com.github.shirorikka.takanashi.ui.components.PosterImage
import com.github.shirorikka.takanashi.ui.detail.DetailController
import com.github.shirorikka.takanashi.ui.detail.DetailInfoRow
import com.github.shirorikka.takanashi.ui.detail.DetailLineItem
import com.github.shirorikka.takanashi.ui.detail.DetailSourceOption
import com.github.shirorikka.takanashi.ui.detail.SourceDetailState
import com.github.shirorikka.takanashi.ui.detail.key
import com.github.shirorikka.takanashi.ui.detail.DetailScreenPhase
import com.github.shirorikka.takanashi.ui.detail.DetailUiState
import com.github.shirorikka.takanashi.ui.detail.detailScreenPhase
import com.github.shirorikka.takanashi.ui.detail.matches
import com.github.shirorikka.takanashi.ui.detail.EpisodeRange
import com.github.shirorikka.takanashi.ui.detail.detailInfoRows
import com.github.shirorikka.takanashi.ui.detail.detailMetadata
import com.github.shirorikka.takanashi.ui.detail.episodeRanges
import com.github.shirorikka.takanashi.ui.favorites.FavoritesController
import com.github.shirorikka.takanashi.ui.favorites.favoriteForDetail

/** Hero 区域高度：背景封面 + 前景海报/标题/元信息。 */
private val HERO_HEIGHT = 340.dp

/** 前景海报宽度（2:3 比例）。 */
private val HERO_POSTER_WIDTH = 108.dp

/** 集数网格每行列数。 */
private const val EPISODE_COLUMNS = 4

/** 简介默认折叠行数；超出时省略并出现"展开"。 */
private const val SYNOPSIS_COLLAPSED_LINES = 3

/**
 * 详情页（全屏二级页）：Hero 背景封面/前景海报、标题与元信息、
 * 可折叠简介、可切换播放源（仅聚合搜索带入候选时展示）、跨源平铺的可播放线路列表
 * （「源名 · 线路名」+ 测速徽标）、底部折叠的「无法播放的线路」与按每 50 集分段的选集网格
 * （见 GLOSSARY.md「播放源」「线路」「集」「影片详情」「无法播放的线路」「线路测速」）。
 *
 * - 顶部返回按钮调用 [onBack]；
 * - 详情加载成功后顶部栏提供收藏/取消收藏按钮（issue #29）：键为当前选中源的
 *   api + vodId，切换播放源后收藏状态随之切换到该源；状态来自共享的
 *   [FavoritesController]，与搜索卡片、收藏 Tab 实时同步；未加载出详情（加载中/
 *   失败/空）时不显示收藏按钮；
 * - 点选任意一集回调 [onPlayEpisode]（携带全部线路与选中下标）进入播放；
 * - 始终展示当前播放源（单个源时展示为不可切换的当前源行；有候选源时展示可切换列表），
 *   当前源高亮；点选其他源由控制器重新拉取并切换，切换失败时仅当前源报错，源列表仍可见
 *   以便重试或切回已加载源；
 * - 首帧按路由主目标（[routeSourceApi], [routeVodId]）匹配控制器状态：尚未打开当前影片时
 *   展示加载中，不闪现上一部影片或空态；详情内切到候选源再返回时主源仍匹配，保留选中状态；
 * - 加载中、加载失败（[onRetry] 重试当前选中源）、空详情、无可播放线路均有明确提示。
 */
@Composable
fun DetailScreen(
    controller: DetailController,
    favoritesController: FavoritesController,
    routeRuleId: String,
    routeVodId: String,
    sourceAvailable: Boolean,
    onPlayEpisode: (lines: List<PlayLine>, lineIndex: Int, episodeIndex: Int) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val state by controller.state.collectAsState()
    val favorites by favoritesController.favorites.collectAsState()
    // 离开详情路由（包括进入播放页）立即取消在途测速，已完成结果保留在控制器内存中。
    // 键包含路由参数：简单重组不会触发 onDispose，仅离开路由或路由目标变化时取消。
    DisposableEffect(controller, routeRuleId, routeVodId) {
        onDispose { controller.cancelSpeedTestOnLeave() }
    }
    val phase = detailScreenPhase(state, routeRuleId, routeVodId, sourceAvailable)
    // 只有状态已对应本路由主目标时才展示其标题/源区，避免首帧闪现上一部影片的内容
    val routeMatched = sourceAvailable && state.matchesRoute(routeRuleId, routeVodId)
    val title = if (routeMatched) {
        state.detail?.title ?: stringResource(R.string.nav_detail)
    } else {
        stringResource(R.string.nav_detail)
    }
    val selectedSource = state.selectedSource
    val selectedVodId = state.selectedVodId
    // 收藏键跟随当前选中源：切换播放源后显示该源自己的收藏状态（同片多源各自独立）
    val isFavorite = routeMatched && selectedSource != null && selectedVodId != null &&
        favorites.any { it.ruleId == selectedSource.ruleId && it.vodId == selectedVodId }
    val sourceHeader: @Composable () -> Unit = {
        if (routeMatched && state.sources.isNotEmpty()) {
            SourceSwitcher(state = state, onSelectSource = controller::selectSource)
        }
    }

    when (phase) {
        DetailScreenPhase.Error -> DetailStateLayout(
            title = title,
            onBack = onBack,
            header = sourceHeader,
        ) {
            ErrorHint(onRetry = onRetry)
        }

        DetailScreenPhase.Content -> {
            val detail = state.detail ?: return
            val favorite = if (selectedSource != null && selectedVodId != null) {
                favoriteForDetail(selectedSource, selectedVodId, detail)
            } else {
                null
            }
            DetailContent(
                detail = detail,
                state = state,
                isFavorite = isFavorite,
                onToggleFavorite = favorite?.let { draft -> { favoritesController.toggleFavorite(draft) } },
                onSelectLine = { option, lineIndex -> controller.selectLine(option, lineIndex) },
                onSelectSource = controller::selectSource,
                onStartSpeedTest = controller::startSpeedTest,
                onCancelSpeedTest = controller::cancelSpeedTest,
                onRetestSpeedTest = controller::retestSpeedTest,
                onPlayEpisode = onPlayEpisode,
                onBack = onBack,
            )
        }

        DetailScreenPhase.Loading -> DetailStateLayout(
            title = title,
            onBack = onBack,
            header = sourceHeader,
        ) {
            LoadingHint()
        }

        DetailScreenPhase.Empty -> DetailStateLayout(
            title = title,
            onBack = onBack,
            header = sourceHeader,
        ) {
            EmptyHint()
        }
    }
}

@Composable
private fun DetailContent(
    detail: MovieDetail,
    state: DetailUiState,
    isFavorite: Boolean,
    onToggleFavorite: (() -> Unit)?,
    onSelectLine: (DetailSourceOption, Int) -> Unit,
    onSelectSource: (DetailSourceOption) -> Unit,
    onStartSpeedTest: () -> Unit,
    onCancelSpeedTest: () -> Unit,
    onRetestSpeedTest: () -> Unit,
    onPlayEpisode: (lines: List<PlayLine>, lineIndex: Int, episodeIndex: Int) -> Unit,
    onBack: () -> Unit,
) {
    val selectedLine = state.selectedLine
    val synopsis = detail.synopsis?.takeIf { it.isNotBlank() }
    val infoRows = detailInfoRows(
        director = detail.director,
        actor = detail.actor,
        area = detail.area,
        language = detail.language,
        pubdate = detail.pubdate,
    )
    val detailKey = state.detailKey ?: ""
    val lineIndex = state.selectedLineIndex
    val episodes = selectedLine?.episodes.orEmpty()
    val ranges = episodeRanges(episodes.size)
    val listState = rememberLazyListState()
    // 切换播放源后内容整体替换：回到顶部，避免停留在上一源滚动到的位置
    LaunchedEffect(state.selectedSource?.ruleId, state.selectedVodId) {
        listState.scrollToItem(0)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        item(key = "hero") {
            DetailHero(
                detail = detail,
                posterCandidates = state.effectivePosterCandidates,
                isFavorite = isFavorite,
                onToggleFavorite = onToggleFavorite,
                onBack = onBack,
            )
        }

        if (state.sources.isNotEmpty()) {
            item(key = "sources") {
                SourceSwitcher(
                    state = state,
                    onSelectSource = onSelectSource,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        if (synopsis != null) {
            item(key = "synopsis") {
                SynopsisSection(synopsis = synopsis)
            }
        }

        if (infoRows.isNotEmpty()) {
            item(key = "detail-info") {
                DetailInfoSection(rows = infoRows, detailKey = detailKey)
            }
        }

        val playableLines = state.playableLines
        val unplayableLines = state.unplayableLines
        if (playableLines.isEmpty() && unplayableLines.isEmpty()) {
            item(key = "no-lines") {
                NoPlayableLines()
            }
        } else {
            if (playableLines.isNotEmpty()) {
                item(key = "speed-toolbar") {
                    SpeedTestToolbar(
                        state = state,
                        onStart = onStartSpeedTest,
                        onCancel = onCancelSpeedTest,
                        onRetest = onRetestSpeedTest,
                    )
                }
                item(key = "line-list") {
                    PlayableLineList(
                        items = playableLines,
                        selectedKey = state.selectedLineItem?.key,
                        speedResults = state.lineSpeedResults,
                        fastestUrl = state.speedTestToolbar.fastestUrl,
                        onSelect = onSelectLine,
                    )
                }
            } else {
                item(key = "no-lines") {
                    NoPlayableLines()
                }
            }
            if (selectedLine != null && episodes.isNotEmpty()) {
                // 每段（50 集）是独立的 LazyColumn item：长剧集只构建可见段，不一次性铺满整页网格
                ranges.forEach { range ->
                    if (ranges.size > 1) {
                        item(key = "range-header-$lineIndex-${range.start}") {
                            EpisodeRangeHeader(range = range)
                        }
                    }
                    item(key = "range-grid-$lineIndex-${range.start}") {
                        EpisodeGridPage(
                            episodes = episodes.subList(range.start, range.end),
                            startIndex = range.start,
                            selectedIndex = state.selectedEpisodeIndex,
                            onSelect = { index -> onPlayEpisode(detail.lines, lineIndex, index) },
                        )
                    }
                }
            }
            if (unplayableLines.isNotEmpty()) {
                item(key = "unplayable-lines") {
                    UnplayableLinesSection(
                        items = unplayableLines,
                        resetKey = detailKey,
                    )
                }
            }
        }

        if (selectedLine != null && episodes.isNotEmpty()) {
            item(key = "play-button") {
                val targetIndex = state.selectedEpisodeIndex ?: 0
                Button(
                    onClick = { onPlayEpisode(detail.lines, lineIndex, targetIndex) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    Text(stringResource(R.string.detail_play_episode, targetIndex + 1))
                }
            }
        }
        item(key = "bottom-space") {
            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * Hero 头图：整宽封面做背景并叠加渐变压暗（底部过渡到页面背景色），
 * 顶部悬浮返回与标题，底部为圆角前景海报、标题与元信息标签。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailHero(
    detail: MovieDetail,
    posterCandidates: List<String>,
    isFavorite: Boolean,
    onToggleFavorite: (() -> Unit)?,
    onBack: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(HERO_HEIGHT),
    ) {
        HeroBackdrop(posterUrl = posterCandidates.firstOrNull(), fallbackPosterUrls = posterCandidates.drop(1))
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.45f),
                        0.6f to Color.Black.copy(alpha = 0.65f),
                        0.88f to Color.Black.copy(alpha = 0.55f),
                        1f to MaterialTheme.colorScheme.background,
                    ),
                ),
        )
        Column(modifier = Modifier.fillMaxSize()) {
            DetailTopBar(
                title = detail.title,
                onBack = onBack,
                tint = Color.White,
                isFavorite = isFavorite,
                onToggleFavorite = onToggleFavorite,
            )
            Spacer(Modifier.weight(1f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, bottom = 36.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                HeroPoster(posterUrl = posterCandidates.firstOrNull(), fallbackPosterUrls = posterCandidates.drop(1), title = detail.title)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = detail.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = detailMetadata(detail.year, detail.category, detail.remarks)
                    if (meta.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            meta.forEach { field -> MetaChip(text = field) }
                        }
                    }
                }
            }
        }
    }
}

/** 背景封面：无封面或加载失败时保留底层渐变占位，不出现空白块。 */
@Composable
private fun HeroBackdrop(posterUrl: String?, fallbackPosterUrls: List<String>) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ),
            ),
    ) {
        if (!posterUrl.isNullOrBlank()) {
            PosterImage(
                posterUrl = posterUrl,
                title = "",
                fallbackPosterUrls = fallbackPosterUrls,
                modifier = Modifier.matchParentSize(),
                placeholderIconSize = 28.dp,
            )
        }
    }
}

/** 前景圆角海报；复用共享 [PosterImage]，无封面或加载失败时显示占位图标。 */
@Composable
private fun HeroPoster(
    posterUrl: String?,
    fallbackPosterUrls: List<String>,
    title: String,
) {
    PosterImage(
        posterUrl = posterUrl,
        title = title,
        fallbackPosterUrls = fallbackPosterUrls,
        modifier = Modifier
            .width(HERO_POSTER_WIDTH)
            .aspectRatio(2f / 3f)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        placeholderIconSize = 36.dp,
    )
}

/** 单条元信息（年份/分类/备注）的半透明胶囊标签。 */
@Composable
private fun MetaChip(text: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = Color.White.copy(alpha = 0.18f),
        contentColor = Color.White,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/**
 * 顶部栏：返回按钮 + 单行标题 +（详情已加载时）收藏切换按钮；
 * [tint] 使 Hero 上为白色、普通页面上为主题前景色。
 */
@Composable
private fun DetailTopBar(
    title: String,
    onBack: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onBackground,
    isFavorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(start = 4.dp, end = if (onToggleFavorite != null) 8.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.detail_back),
                tint = tint,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = 4.dp),
        )
        if (onToggleFavorite != null) {
            FavoriteToggleButton(
                isFavorite = isFavorite,
                onToggle = onToggleFavorite,
                inactiveTint = tint,
            )
        }
    }
}

/** 简介：默认折叠为 3 行，超出时点击文本或"展开/收起"切换；文字为空白时调用方不渲染本节。 */
@Composable
private fun SynopsisSection(synopsis: String) {
    var expanded by rememberSaveable(synopsis) { mutableStateOf(false) }
    var hasOverflow by remember(synopsis) { mutableStateOf(false) }
    val toggleable = expanded || hasOverflow

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 4.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.detail_synopsis_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = synopsis,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else SYNOPSIS_COLLAPSED_LINES,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result ->
                if (!expanded) hasOverflow = result.hasVisualOverflow
            },
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = toggleable) { expanded = !expanded },
        )
        if (toggleable) {
            ExpandCollapseButton(expanded = expanded, onToggle = { expanded = !expanded })
        }
    }
}

/** 折叠区的「展开 / 收起」文字按钮，简介与详细信息共用。 */
@Composable
private fun ExpandCollapseButton(expanded: Boolean, onToggle: () -> Unit) {
    TextButton(
        onClick = onToggle,
        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
    ) {
        Text(
            text = stringResource(
                if (expanded) R.string.detail_synopsis_collapse
                else R.string.detail_synopsis_expand,
            ),
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/**
 * 「详细信息」区：默认折叠，折叠态仅标题 + 展开/收起按钮，整行可点；
 * 展开后每行「标签：值」自动换行不截断，每行合并为一个语义节点朗读「标签：值」。
 * 折叠态以 [detailKey]（播放源 + vodId）为 key，换影片或切源后重置为折叠。
 */
@Composable
private fun DetailInfoSection(
    rows: List<DetailInfoRow>,
    detailKey: String,
) {
    var expanded by rememberSaveable(detailKey) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.detail_info_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            ExpandCollapseButton(expanded = expanded, onToggle = { expanded = !expanded })
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                rows.forEach { row ->
                    // 每行单个 Text：天然合并为一个语义节点，读屏朗读「标签：值」
                    Text(
                        text = stringResource(R.string.detail_info_row, stringResource(row.labelRes), row.value),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/**
 * 详情当前播放源区：主源在首位、其后为同片候选（按配置顺序），
 * 当前选中源以 FilterChip 高亮；横向滚动避免源多时挤压。
 * 仅主源（无候选）时仍展示当前源标签（单个已选中的 chip，不可切换），
 * 满足"当前选中播放源始终可见"；有候选时可点选其他源切换。
 */
@Composable
private fun SourceSwitcher(
    state: DetailUiState,
    onSelectSource: (DetailSourceOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.sources.isEmpty()) return
    val switchable = state.canSwitchSource
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.detail_source_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 4.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            state.sources.forEach { option ->
                val selected = option.matches(state.selectedSource, state.selectedVodId)
                val failed = state.sourceState(option) is SourceDetailState.Failed
                FilterChip(
                    selected = selected,
                    onClick = { if (switchable || failed) onSelectSource(option) },
                    label = {
                        Text(
                            text = when {
                                failed -> stringResource(
                                    R.string.detail_source_load_failed,
                                    option.source.name,
                                )
                                option.episodeCount != null -> stringResource(
                                    R.string.detail_source_option,
                                    option.source.name,
                                    option.episodeCount,
                                )
                                else -> option.source.name
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
    }
}

/**
 * 线路测速工具条：主按钮随状态变化：
 * 无结果且未测速 → 「测速」；测速中 → 进度「测速中 n/m」+「取消测速」；
 * 存在任何已测结果且未测速 → 「重新测速」（清空重跑）。
 * 不提供「选最快」按钮，由用户看线路行徽标自行点选。
 */
@Composable
private fun SpeedTestToolbar(
    state: DetailUiState,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onRetest: () -> Unit,
) {
    val toolbar = state.speedTestToolbar
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        when (val mainButton = toolbar.mainButton) {
            SpeedTestMainButton.Start -> TextButton(onClick = onStart) {
                Text(text = stringResource(R.string.detail_speed_test_start))
            }
            is SpeedTestMainButton.Testing -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(
                        R.string.detail_speed_test_progress,
                        mainButton.completed,
                        mainButton.total,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onCancel) {
                    Text(text = stringResource(R.string.detail_speed_test_cancel))
                }
            }
            SpeedTestMainButton.Retest -> TextButton(onClick = onRetest) {
                Text(text = stringResource(R.string.detail_speed_test_retest))
            }
        }
    }
}

/**
 * 可播放线路平铺列表（跨播放源，按播放源配置顺序 → 源内线路顺序，不重排）：
 * 每行「源名 · 线路名」+ 测速结果徽标（最快线路徽标前加「最快 ·」）；
 * 点击一行切到对应播放源并选中该线路；语义朗读「源名，线路名，状态/结果」。
 */
@Composable
private fun PlayableLineList(
    items: List<DetailLineItem>,
    selectedKey: String?,
    speedResults: Map<String, LineSpeedState>,
    fastestUrl: String?,
    onSelect: (DetailSourceOption, Int) -> Unit,
) {
    val fastestPrefix = stringResource(R.string.detail_speed_test_fastest)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEach { item ->
            val selected = item.key == selectedKey
            val badge = speedBadgeText(speedResults[item.resolvedUrl] ?: LineSpeedState.Idle)?.let { text ->
                speedBadgeWithFastestPrefix(
                    badge = text,
                    fastestPrefix = fastestPrefix,
                    isFastest = fastestUrl != null && item.resolvedUrl == fastestUrl,
                )
            }
            val a11yLabel = if (badge == null) {
                item.displayName
            } else {
                stringResource(R.string.detail_speed_test_a11y_success, item.displayName, badge)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(
                        if (selected) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                    )
                    .clickable { onSelect(item.option, item.lineIndex) }
                    .semantics(mergeDescendants = true) { contentDescription = a11yLabel }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (badge != null) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 底部折叠区「无法播放的线路（N）」：默认收起；展开后逐行「源名 · 线路名」置灰、
 * 不可点击（避免误触）；不参与测速与最快评选。N=0 时调用方不渲染本节。
 */
@Composable
private fun UnplayableLinesSection(
    items: List<DetailLineItem>,
    resetKey: String,
) {
    var expanded by rememberSaveable(resetKey) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.detail_unplayable_lines_header, items.size),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            ExpandCollapseButton(expanded = expanded, onToggle = { expanded = !expanded })
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items.forEach { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(MaterialTheme.shapes.small)
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .semantics(mergeDescendants = true) { disabled() }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** 线路测速结果徽标文案；[LineSpeedState.Idle] 无第二行返回 null。 */
@Composable
private fun speedBadgeText(state: LineSpeedState): String? = when (state) {
    LineSpeedState.Idle -> null
    is LineSpeedState.Testing -> stringResource(R.string.detail_speed_test_testing)
    is LineSpeedState.Success -> stringResource(
        R.string.detail_speed_test_badge,
        formatStartupMs(state.startupMs),
        formatThroughput(state.throughputBps),
    )
    LineSpeedState.Unsupported -> stringResource(R.string.detail_speed_test_unsupported)
    is LineSpeedState.Failed -> when (state.reason) {
        SpeedTestFailure.Timeout -> stringResource(R.string.detail_speed_test_timeout)
        SpeedTestFailure.Unreachable -> stringResource(R.string.detail_speed_test_unreachable)
    }
}

/** 分段标题（仅在多段即超过 50 集时显示）："第 1-50 集"。 */
@Composable
private fun EpisodeRangeHeader(range: EpisodeRange) {
    Text(
        text = stringResource(R.string.detail_episode_range, range.start + 1, range.end),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp),
    )
}

/**
 * 一页集数网格（最多 50 集，4 列）：每行显式补齐空位，
 * 末行不满时各格仍与上方列对齐。
 */
@Composable
private fun EpisodeGridPage(
    episodes: List<Episode>,
    startIndex: Int,
    selectedIndex: Int?,
    onSelect: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        episodes.chunked(EPISODE_COLUMNS).forEachIndexed { rowOffset, rowEpisodes ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowEpisodes.forEachIndexed { column, episode ->
                    val index = startIndex + rowOffset * EPISODE_COLUMNS + column
                    EpisodeCell(
                        episode = episode,
                        selected = index == selectedIndex,
                        onClick = { onSelect(index) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(EPISODE_COLUMNS - rowEpisodes.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun EpisodeCell(
    episode: Episode,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(MaterialTheme.shapes.small)
            .background(
                if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.surfaceContainerHigh,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = episode.name,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

/** 无可播放线路：卡片式居中提示，不让用户对着空白区困惑。 */
@Composable
private fun NoPlayableLines() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Text(
            text = stringResource(R.string.detail_no_playable_lines),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 24.dp),
        )
    }
}

@Composable
private fun LoadingHint() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator()
        Text(
            text = stringResource(R.string.detail_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ErrorHint(onRetry: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.detail_error_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.detail_error_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
        )
        Button(onClick = onRetry) {
            Text(stringResource(R.string.config_retry))
        }
    }
}

@Composable
private fun EmptyHint() {
    Text(
        text = stringResource(R.string.detail_empty),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

/**
 * 加载/失败/空详情的通用布局：保留顶部返回与标题（及可选的播放源切换区），内容居中。
 */
@Composable
private fun DetailStateLayout(
    title: String,
    onBack: () -> Unit,
    header: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        DetailTopBar(title = title, onBack = onBack)
        header()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}
