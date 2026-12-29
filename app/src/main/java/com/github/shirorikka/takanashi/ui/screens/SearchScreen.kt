package com.github.shirorikka.takanashi.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items as lazyRowItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.search.AggregatedMovie
import com.github.shirorikka.takanashi.data.search.MovieOpenTarget
import com.github.shirorikka.takanashi.data.search.SourceFailureReason
import com.github.shirorikka.takanashi.data.search.SourceSearchResult
import com.github.shirorikka.takanashi.data.user.Favorite
import com.github.shirorikka.takanashi.data.user.FavoriteKey
import com.github.shirorikka.takanashi.data.user.PlayRecord
import com.github.shirorikka.takanashi.data.user.SearchHistoryEntry
import com.github.shirorikka.takanashi.ui.components.FavoriteToggleButton
import com.github.shirorikka.takanashi.ui.components.PosterImage
import com.github.shirorikka.takanashi.ui.favorites.FavoritesController
import com.github.shirorikka.takanashi.ui.favorites.favoriteForOpenEntry
import com.github.shirorikka.takanashi.ui.history.ContinueWatchingController
import com.github.shirorikka.takanashi.ui.history.ResumeOutcome
import com.github.shirorikka.takanashi.ui.history.formatPlaybackClock
import com.github.shirorikka.takanashi.ui.history.historyEpisodeLabel
import com.github.shirorikka.takanashi.ui.history.historyKey
import com.github.shirorikka.takanashi.ui.history.historyLineLabel
import com.github.shirorikka.takanashi.ui.history.playbackProgressFraction
import com.github.shirorikka.takanashi.ui.player.ResumeResult
import com.github.shirorikka.takanashi.ui.search.SearchController
import com.github.shirorikka.takanashi.ui.search.SearchUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 聚合搜索页：输入关键词后对全部播放源并发搜索，结果按「规整片名 + 年份」
 * 跨源聚合为海报卡片网格（同片多源合并为一张卡片，展示封面、“N 个源”角标、
 * 片名、年份/备注与最大集数）；卡片按相关性评分（完全匹配 / 前缀 / 包含 /
 * 编辑距离相似度 + 年份远近加分）排序，并按“精确匹配”开关过滤（issue #23：
 * 默认开启，只保留规整片名包含规整查询的条目；关闭后展示全部聚合条目；
 * 开关状态经 UserDataStore 持久化，搜索框下方提供明显的开关入口）。
 * 可按播放源过滤，过滤到某源时只展示包含该源
 * 结果的卡片并按该源条目进入详情；未过滤时默认用集数最多的源（并列取配置
 * 顺序靠前者）。还有可加载的下一页时网格底部提供通栏「加载更多」按钮（用户主动追加
 * 每次 2 页、每源总上限 10 页；加载中禁用并显示「正在加载…」，到底后移除 footer）。
 * 搜索中显示进度（已返回 N/M 源）；单个源失败只标记该源，
 * 在状态区汇总为“失败 N”，展开后列出失败源名称、原因类别与单源重试入口；
 * 全部源无结果/全部源失败/部分源失败时均有明确提示。封面缺失或加载失败
 * 显示占位图；点击卡片回调 [onOpenMovie] 进入详情页（附带同片其他源候选）。
 * 每张卡片左下角的爱心按钮切换该卡片当前打开条目（默认源；按源过滤时为过滤源）
 * 的收藏状态（issue #29）：键为该源 api + vodId，与从卡片进入详情的主源一致；
 * 状态来自共享的 [FavoritesController]，与详情页、收藏 Tab 实时同步。
 *
 * 搜索首屏（尚未发起搜索，issue #28）：搜索框下方展示搜索状态引导、继续观看与“最近搜索”。
 * - 有效搜索发起时由控制器写入搜索历史（规整去重、重复搜索置顶、最多 20 条）；
 *   最近搜索 chips 点击即用该关键词发起搜索，每条可单独移除，也可一键清空；
 *   无历史时不展示空 chips 区。
 * - “继续观看”（issue #37）：展示 [ContinueWatchingController.items]（只因未看完且位置 > 0
 *   的记录按更新时间倒序），横向卡片含封面、片名、线路/集与进度；没有可续看条目不渲染该区。
 *   点击卡片经 [onResumeContinue] 按记录的源/线路/集/位置续播，进行中显示“正在打开…”并避免
 *   重复点击；源已移除/禁用、详情拉取失败、线路或集失效时以 Snackbar 明确提示，可按结果
 *   提供的“去详情”动作（[onOpenContinueDetail]）回详情重新选择，不崩溃。
 * - 无可用播放源时给出明确引导：配置加载中显示进度；未配置/全部禁用可前往“我的”配置；
 *   配置加载失败可重试或前往“我的”检查配置。此时搜索入口禁用，避免空源搜索。
 *
 * @param configStatus 当前播放源配置状态（由导航层根据配置与已启用源计算）。
 * @param onResumeContinue 点击“继续观看”卡片续播：成功时由导航层启动播放并进入播放页，
 *   失败时返回带提示文案与降级标记的 [ResumeOutcome]。
 * @param onOpenContinueDetail 续播失败后用户点击“去详情”：按记录对应的播放源与影片进入详情页。
 * @param onOpenMine 前往“我的”Tab（配置/启用播放源）。
 * @param onRetryConfig 重新加载播放源配置（仅配置加载失败时提供）。
 */
@Composable
fun SearchScreen(
    controller: SearchController,
    favoritesController: FavoritesController,
    continueWatchingController: ContinueWatchingController,
    onOpenMovie: (MovieOpenTarget) -> Unit,
    onResumeContinue: suspend (PlayRecord) -> ResumeOutcome,
    onOpenContinueDetail: (PlayRecord) -> Unit,
    hasInstalledRules: Boolean = true,
    hasEnabledRules: Boolean = true,
    onOpenRuleRepository: () -> Unit = {},
    onOpenRuleImport: () -> Unit = {},
    onOpenRuleManagement: () -> Unit = {},
    focusTrigger: Int = 0,
) {
    val state by controller.state.collectAsState()
    val favorites by favoritesController.favorites.collectAsState()
    val favoriteKeys = remember(favorites) { favorites.mapTo(HashSet()) { it.key } }
    val continueWatching by continueWatchingController.items.collectAsState()
    var keywordText by rememberSaveable { mutableStateOf("") }
    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(focusTrigger) {
        if (focusTrigger > 0) runCatching { searchFocusRequester.requestFocus() }
    }
    var failuresExpanded by rememberSaveable { mutableStateOf(false) }
    var resumingKey by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val openDetailLabel = stringResource(R.string.continue_watching_open_detail)
    val canSearch = hasEnabledRules
    // 返回搜索首页：清空输入与搜索结果（保留搜索历史、精确匹配偏好与播放源列表）
    val clearToHome: () -> Unit = {
        keywordText = ""
        failuresExpanded = false
        controller.clearSearch()
    }

    // 展示搜索结果时，系统返回键先回到搜索首页（继续观看 + 最近搜索），不直接退出应用
    BackHandler(enabled = state.aggregate != null) { clearToHome() }

    // 播放器在播放页直接写存储，不经过历史控制器：进入搜索首屏/从播放页或详情返回时刷新
    LaunchedEffect(Unit) { continueWatchingController.refresh() }

    // 新搜索开始时收起失败面板；结果返回后若仍有失败源可再次展开
    LaunchedEffect(state.searching) {
        if (state.searching) failuresExpanded = false
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.screen_search_title),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )

            OutlinedTextField(
                value = keywordText,
                onValueChange = { keywordText = it },
                label = { Text(stringResource(R.string.search_keyword_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { if (canSearch) controller.search(keywordText) },
                ),
                trailingIcon = if (keywordText.isNotEmpty() || state.aggregate != null) {
                    {
                        IconButton(onClick = clearToHome) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.search_clear_home),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(searchFocusRequester),
            )

            Button(
                onClick = { controller.search(keywordText) },
                enabled = keywordText.isNotBlank() && !state.searching && canSearch,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.search_action))
            }

            ExactMatchToggle(
                enabled = state.exactMatchEnabled,
                onEnabledChange = controller::setExactMatchEnabled,
            )

            if (state.aggregate == null) {
                SearchHome(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    hasInstalledRules = hasInstalledRules,
                    hasEnabledRules = hasEnabledRules,
                    history = state.searchHistory,
                    continueWatching = continueWatching,
                    resumingKey = resumingKey,
                    canSearch = canSearch,
                    onSearchRecent = { keyword ->
                        if (canSearch) {
                            keywordText = keyword
                            controller.search(keyword)
                        }
                    },
                    onRemoveRecent = controller::removeSearchHistory,
                    onClearHistory = controller::clearSearchHistory,
                    onOpenContinue = { record ->
                        if (resumingKey == null) {
                            resumingKey = record.historyKey()
                            scope.launch {
                                val outcome = try {
                                    onResumeContinue(record)
                                } catch (cause: CancellationException) {
                                    throw cause
                                } catch (cause: Exception) {
                                    // 兜底：校验控制器不抛异常；意外失败也温和提示而不崩溃
                                    ResumeOutcome(
                                        result = ResumeResult.DetailFailed,
                                        messageRes = R.string.resume_detail_failed,
                                        canOpenDetail = false,
                                    )
                                } finally {
                                    resumingKey = null
                                }
                                val messageRes = outcome.messageRes ?: return@launch
                                val snackbarResult = snackbarHostState.showSnackbar(
                                    message = resources.getString(messageRes),
                                    actionLabel = if (outcome.canOpenDetail) openDetailLabel else null,
                                    duration = if (outcome.canOpenDetail) SnackbarDuration.Long
                                    else SnackbarDuration.Short,
                                )
                                if (snackbarResult == SnackbarResult.ActionPerformed && outcome.canOpenDetail) {
                                    onOpenContinueDetail(record)
                                }
                            }
                        }
                    },
                    onOpenRuleRepository = onOpenRuleRepository,
                    onOpenRuleImport = onOpenRuleImport,
                    onOpenRuleManagement = onOpenRuleManagement,
                )
            } else {
                SearchBody(
                    state = state,
                    failuresExpanded = failuresExpanded,
                    favoriteKeys = favoriteKeys,
                    onToggleFailures = { failuresExpanded = !failuresExpanded },
                    onRetrySource = controller::retrySource,
                    onRetryAllFailed = controller::retryAllFailed,
                    onLoadMore = controller::loadMore,
                    onSelectSource = controller::setSourceFilter,
                    onToggleFavorite = favoritesController::toggleFavorite,
                    onOpenMovie = onOpenMovie,
                )
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/**
 * 搜索首屏内容（issue #28，issue #37）：播放源配置状态引导 + “继续观看”横向列表
 * （没有可续看条目不渲染）+ 最近搜索 chips（无历史时不渲染该区）；均无内容时展示搜索提示。
 */
@Composable
private fun SearchHome(
    modifier: Modifier = Modifier,
    hasInstalledRules: Boolean,
    hasEnabledRules: Boolean,
    history: List<SearchHistoryEntry>,
    continueWatching: List<PlayRecord>,
    resumingKey: String?,
    canSearch: Boolean,
    onSearchRecent: (String) -> Unit,
    onRemoveRecent: (String) -> Unit,
    onClearHistory: () -> Unit,
    onOpenContinue: (PlayRecord) -> Unit,
    onOpenRuleRepository: () -> Unit,
    onOpenRuleImport: () -> Unit,
    onOpenRuleManagement: () -> Unit,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (!hasInstalledRules) {
            NoRulesEmptyCard(
                onOpenRuleRepository = onOpenRuleRepository,
                onOpenRuleImport = onOpenRuleImport,
            )
        } else if (!hasEnabledRules) {
            AllRulesDisabledCard(onOpenRuleManagement = onOpenRuleManagement)
        }
        if (continueWatching.isNotEmpty()) {
            ContinueWatchingSection(
                records = continueWatching,
                resumingKey = resumingKey,
                onOpen = onOpenContinue,
            )
        }
        if (history.isNotEmpty()) {
            RecentSearchesSection(
                history = history,
                enabled = canSearch,
                onSearch = onSearchRecent,
                onRemove = onRemoveRecent,
                onClear = onClearHistory,
            )
        } else if (hasEnabledRules && continueWatching.isEmpty()) {
            Text(
                text = stringResource(R.string.search_home_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * “继续观看”区（issue #37）：标题 + 横向滚动的海报卡片列表（只因未看完且位置 > 0 的
 * 记录，按最近观看时间倒序）。卡片点击按记录的源/线路/集/位置续播。
 */
@Composable
private fun ContinueWatchingSection(
    records: List<PlayRecord>,
    resumingKey: String?,
    onOpen: (PlayRecord) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.continue_watching_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            lazyRowItems(
                items = records,
                key = { record -> record.historyKey() },
            ) { record ->
                ContinueWatchingCard(
                    record = record,
                    resuming = resumingKey == record.historyKey(),
                    busy = resumingKey != null,
                    onClick = { onOpen(record) },
                )
            }
        }
    }
}

/** “继续观看”单张卡片：2:3 封面（占位回退）、片名、线路/集、进度条与进度文案。 */
@Composable
private fun ContinueWatchingCard(
    record: PlayRecord,
    resuming: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .width(156.dp)
            .clip(RoundedCornerShape(28.dp))
            .clickable(enabled = !busy, onClick = onClick),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                PosterImage(posterUrl = record.posterUrl, title = record.title)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = record.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        R.string.history_line_episode,
                        historyLineLabel(record),
                        historyEpisodeLabel(record),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val fraction = playbackProgressFraction(record)
                if (fraction > 0f) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp),
                    )
                }
                Text(
                    text = if (resuming) {
                        stringResource(R.string.history_resuming)
                    } else {
                        continueWatchingProgressText(record)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** “继续观看”卡片的进度文案：只会出现在未看完且位置 > 0 的记录上，时长未知时只显示位置。 */
@Composable
private fun continueWatchingProgressText(record: PlayRecord): String =
    if (record.durationMs > 0L) {
        stringResource(
            R.string.history_progress_with_duration,
            formatPlaybackClock(record.positionMs),
            formatPlaybackClock(record.durationMs),
        )
    } else {
        stringResource(
            R.string.history_progress_position_only,
            formatPlaybackClock(record.positionMs),
        )
    }

/** 无规则空态卡：引导去规则仓库或粘贴 JSON 导入。 */
@Composable
private fun NoRulesEmptyCard(
    onOpenRuleRepository: () -> Unit,
    onOpenRuleImport: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(com.github.shirorikka.takanashi.ui.theme.TakanashiTokens.CARD_CORNER.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.search_no_rules_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.search_no_rules_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpenRuleRepository) {
                    Text(stringResource(R.string.search_no_rules_action_repository))
                }
                TextButton(onClick = onOpenRuleImport) {
                    Text(stringResource(R.string.search_no_rules_action_import))
                }
            }
        }
    }
}

@Composable
private fun AllRulesDisabledCard(onOpenRuleManagement: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(com.github.shirorikka.takanashi.ui.theme.TakanashiTokens.CARD_CORNER.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.search_all_rules_disabled_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.search_all_rules_disabled_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onOpenRuleManagement) {
                Text(stringResource(R.string.search_all_rules_disabled_action))
            }
        }
    }
}

/**
 * “最近搜索”区：标题 + “清空”按钮，下方流式排列历史 chips。
 * 每个 chip 的关键词区域点击发起搜索，右侧独立关闭按钮移除该条（两个独立点击目标）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecentSearchesSection(
    history: List<SearchHistoryEntry>,
    enabled: Boolean,
    onSearch: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.search_recent_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClear) {
                Text(stringResource(R.string.search_recent_clear))
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            history.forEach { entry ->
                RecentSearchChip(
                    keyword = entry.keyword,
                    enabled = enabled,
                    onClick = { onSearch(entry.keyword) },
                    onRemove = { onRemove(entry.keyword) },
                )
            }
        }
    }
}

@Composable
private fun RecentSearchChip(
    keyword: String,
    enabled: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = keyword,
                style = MaterialTheme.typography.labelLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .widthIn(max = 200.dp)
                    .clickable(enabled = enabled, onClick = onClick)
                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            )
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.search_recent_remove, keyword),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * “精确匹配”开关行（issue #23）：标题 + 当前状态说明 + Switch，位于搜索按钮下方，
 * 尚未搜索时也可预先切换偏好。开启时只展示片名包含关键词的结果，关闭后展示全部并按相关性排序。
 */
@Composable
private fun ExactMatchToggle(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
) {
    val label = stringResource(R.string.search_exact_match)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(
                    if (enabled) R.string.search_exact_match_on_hint
                    else R.string.search_exact_match_off_hint,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = onEnabledChange,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

@Composable
private fun ColumnScope.SearchBody(
    state: SearchUiState,
    failuresExpanded: Boolean,
    favoriteKeys: Set<FavoriteKey>,
    onToggleFailures: () -> Unit,
    onRetrySource: (PlaySource) -> Unit,
    onRetryAllFailed: () -> Unit,
    onLoadMore: () -> Unit,
    onSelectSource: (PlaySource?) -> Unit,
    onToggleFavorite: (Favorite) -> Unit,
    onOpenMovie: (MovieOpenTarget) -> Unit,
) {
    val aggregate = state.aggregate
    when {
        aggregate == null -> Unit // 尚未搜索：只显示输入区

        state.searching -> {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                text = stringResource(
                    R.string.search_progress,
                    aggregate.completed,
                    aggregate.total,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        aggregate.groups.isEmpty() -> EmptySearchHint(R.string.search_no_sources)

        else -> {
            val failed = state.failedSources
            val emptyResultSources = state.emptyResultSources
            val suspectedSources = state.suspectedSearchUnavailableSources
            val unplayableSources = state.unplayableSources
            // 源过滤条只为有可播放结果的源提供入口，按播放源配置顺序排列（失败源在失败面板中展示）
            val sourceOrder = state.sources.withIndex().associate { (index, source) -> source to index }
            val succeededWithMovies = aggregate.groups
                .filter { !it.failed && it.movies.any { movie -> movie.hasPlayableLines } }
                .sortedBy { group -> sourceOrder[group.source] ?: Int.MAX_VALUE }
            when {
                // 全部源失败：明确提示 + 失败列表（含原因与单源重试）
                aggregate.groups.all { it.failed } -> {
                    FailedSourcesSection(
                        failed = failed,
                        retrying = state.retryingSources,
                        expanded = failuresExpanded,
                        onToggle = onToggleFailures,
                        onRetry = onRetrySource,
                        onRetryAll = onRetryAllFailed,
                    )
                    EmptySearchHint(R.string.search_all_failed)
                }

                // 没有任何成功源返回影片（可能同时有失败源、空结果源或疑似搜索不可用源）
                succeededWithMovies.isEmpty() -> {
                    if (failed.isNotEmpty()) {
                        FailedSourcesSection(
                            failed = failed,
                            retrying = state.retryingSources,
                            expanded = failuresExpanded,
                            onToggle = onToggleFailures,
                            onRetry = onRetrySource,
                            onRetryAll = onRetryAllFailed,
                        )
                    }
                    SourceResultStatusSummary(
                        emptyResultSources = emptyResultSources,
                        suspectedSources = suspectedSources,
                        unplayableSources = unplayableSources,
                    )
                    EmptySearchHint(R.string.search_no_results)
                }

                // 部分源失败：失败汇总与源过滤条作为网格头部随内容滚动，成功源结果聚合为卡片网格
                else -> {
                    // 相关性排序后的卡片；开启精确匹配时只保留规整片名包含规整查询的条目
                    val cards = state.visibleMovies
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (failed.isNotEmpty()) {
                            item(key = "failed-sources", span = { GridItemSpan(maxLineSpan) }) {
                                FailedSourcesSection(
                                    failed = failed,
                                    retrying = state.retryingSources,
                                    expanded = failuresExpanded,
                                    onToggle = onToggleFailures,
                                    onRetry = onRetrySource,
                                    onRetryAll = onRetryAllFailed,
                                )
                            }
                        }
                        item(key = "source-filter", span = { GridItemSpan(maxLineSpan) }) {
                            SourceFilterRow(
                                groups = succeededWithMovies,
                                selected = state.sourceFilter,
                                onSelect = onSelectSource,
                            )
                        }
                        if (emptyResultSources.isNotEmpty() || suspectedSources.isNotEmpty() ||
                            unplayableSources.isNotEmpty()
                        ) {
                            item(key = "source-status", span = { GridItemSpan(maxLineSpan) }) {
                                SourceResultStatusSummary(
                                    emptyResultSources = emptyResultSources,
                                    suspectedSources = suspectedSources,
                                    unplayableSources = unplayableSources,
                                )
                            }
                        }
                        if (cards.isEmpty()) {
                            // 过滤到了无结果的源，或精确匹配过滤掉了全部聚合条目：给出明确提示而非空白
                            item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                                EmptySearchHint(
                                    if (state.exactMatchEnabled && state.aggregatedMovies.isNotEmpty()) {
                                        R.string.search_no_exact_match
                                    } else {
                                        R.string.search_no_results
                                    },
                                )
                            }
                        } else {
                            items(cards, key = { it.key }) { card ->
                                val entry = card.openEntry(state.sourceFilter)
                                val favorite = favoriteForOpenEntry(entry)
                                AggregatedMovieCard(
                                    card = card,
                                    enabled = entry.movie.hasDetail,
                                    isFavorite = favorite.key in favoriteKeys,
                                    onToggleFavorite = { onToggleFavorite(favorite) },
                                    onClick = { onOpenMovie(card.openTarget(state.sourceFilter)) },
                                )
                            }
                        }
                        // 加载更多 footer：可加载 → 通栏按钮；加载中 → 禁用并显示「正在加载…」；
                        // 到底后不渲染 footer（不显示「没有更多了」）。
                        if (state.canLoadMore || state.loadingMore) {
                            item(key = "load-more", span = { GridItemSpan(maxLineSpan) }) {
                                Button(
                                    onClick = onLoadMore,
                                    enabled = !state.searching && !state.loadingMore,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        stringResource(
                                            if (state.loadingMore) R.string.search_loading_more
                                            else R.string.search_load_more,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 失败源状态区：汇总为“失败 N”筛选芯片，点按展开/收起失败源列表；
 * 每项展示源名称、失败原因类别与单源重试入口（重试中禁用并提示）；
 * 失败源不少于 2 个时，展开区顶部提供“全部重试”（任一源在途重试时禁用并提示）。
 */
@Composable
private fun FailedSourcesSection(
    failed: List<SourceSearchResult>,
    retrying: Set<PlaySource>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onRetry: (PlaySource) -> Unit,
    onRetryAll: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = expanded,
            onClick = onToggle,
            label = { Text(stringResource(R.string.search_failed_count, failed.size)) },
            colors = FilterChipDefaults.filterChipColors(
                labelColor = MaterialTheme.colorScheme.error,
                selectedContainerColor = MaterialTheme.colorScheme.errorContainer,
                selectedLabelColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
        )
        if (expanded) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (failed.size >= 2) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = onRetryAll,
                                enabled = retrying.isEmpty(),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (retrying.isNotEmpty()) R.string.search_retry_all_in_progress
                                        else R.string.search_retry_all,
                                    ),
                                )
                            }
                        }
                    }
                    failed.forEach { group ->
                        FailedSourceRow(
                            group = group,
                            retrying = group.source in retrying,
                            onRetry = { onRetry(group.source) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FailedSourceRow(
    group: SourceSearchResult,
    retrying: Boolean,
    onRetry: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = group.source.name,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            group.failureReason?.let { reason ->
                Text(
                    text = stringResource(reason.labelRes()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        TextButton(
            onClick = onRetry,
            enabled = !retrying,
        ) {
            Text(
                text = stringResource(
                    if (retrying) R.string.search_retry_source_in_progress
                    else R.string.search_retry_source,
                ),
            )
        }
    }
}

/**
 * 非失败源的结果状态摘要（ADR-0004）：区分“成功但返回 0 条”的源与
 * “返回了非空列表但整页 0 条命中关键词（疑似搜索不可用）”的源，避免看起来都像没结果。
 */
@Composable
private fun SourceResultStatusSummary(
    emptyResultSources: List<SourceSearchResult>,
    suspectedSources: List<SourceSearchResult>,
    unplayableSources: List<SourceSearchResult> = emptyList(),
) {
    if (emptyResultSources.isEmpty() && suspectedSources.isEmpty() && unplayableSources.isEmpty()) return
    val separator = stringResource(R.string.search_sources_separator)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (unplayableSources.isNotEmpty()) {
            Text(
                text = stringResource(
                    R.string.search_unplayable_sources,
                    unplayableSources.joinToString(separator) { it.source.name },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (emptyResultSources.isNotEmpty()) {
            Text(
                text = stringResource(
                    R.string.search_empty_result_sources,
                    emptyResultSources.joinToString(separator) { it.source.name },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (suspectedSources.isNotEmpty()) {
            Text(
                text = stringResource(
                    R.string.search_suspected_unavailable_sources,
                    suspectedSources.joinToString(separator) { it.source.name },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

private fun SourceFailureReason.labelRes(): Int = when (this) {
    SourceFailureReason.Timeout -> R.string.search_failure_timeout
    SourceFailureReason.HttpError -> R.string.search_failure_http
    SourceFailureReason.ParseError -> R.string.search_failure_parse
    SourceFailureReason.NetworkError -> R.string.search_failure_network
}

@Composable
private fun SourceFilterRow(
    groups: List<SourceSearchResult>,
    selected: PlaySource?,
    onSelect: (PlaySource?) -> Unit,
) {
    // 播放源配置常见几十项，过滤条横向滚动避免挤压/溢出；失败源在失败面板中展示，不占过滤芯片
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = selected == null,
            onClick = { onSelect(null) },
            label = { Text(stringResource(R.string.search_filter_all)) },
        )
        groups.forEach { group ->
            FilterChip(
                selected = selected == group.source,
                onClick = { onSelect(group.source) },
                label = { Text(group.source.name) },
            )
        }
    }
}

/**
 * 聚合影片海报卡片：2:3 封面（缺失/失败按卡片多源海报回退后显示占位图，ADR-0004）、右上角“N 个源”角标、
 * 片名、年份/备注（均缺失时隐藏）与最大集数。当前打开条目缺少影片 ID 时禁用点击
 * 并提示（见 issue #20）。左下角为收藏切换按钮（issue #29）：实心暖红爱心表示
 * 已收藏，空心表示未收藏；按钮自身消费点击，不会误触卡片进入详情。
 */
@Composable
private fun AggregatedMovieCard(
    card: AggregatedMovie,
    enabled: Boolean,
    isFavorite: Boolean,
    onToggleFavorite: () -> Unit,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                PosterImage(
                    posterUrl = card.posterUrl,
                    title = card.title,
                    fallbackPosterUrls = card.posterCandidates,
                )
                SourceCountBadge(
                    count = card.sourceCount,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (enabled) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(
                    card.year,
                    stringResource(R.string.search_episode_count, card.episodeCount),
                ).joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** 封面右上角“N 个源”角标：参与聚合的播放源数量。 */
@Composable
private fun SourceCountBadge(
    count: Int,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Text(
            text = stringResource(R.string.search_source_count, count),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** 卡片底部集数标签：展示各源中的最大可播集数。 */
@Composable
private fun EpisodeCountBadge(episodeCount: Int) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(
            text = stringResource(R.string.search_episode_count, episodeCount),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun EmptySearchHint(messageRes: Int) {
    Text(
        text = stringResource(messageRes),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
