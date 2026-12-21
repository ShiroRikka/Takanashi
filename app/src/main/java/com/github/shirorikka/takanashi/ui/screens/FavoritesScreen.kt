package com.github.shirorikka.takanashi.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.items as lazyColumnItems
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.user.Favorite
import com.github.shirorikka.takanashi.data.user.PlayRecord
import com.github.shirorikka.takanashi.ui.components.FavoriteToggleButton
import com.github.shirorikka.takanashi.ui.components.PosterImage
import com.github.shirorikka.takanashi.ui.favorites.FavoritesController
import com.github.shirorikka.takanashi.ui.favorites.resolveFavoriteSource
import com.github.shirorikka.takanashi.ui.history.PlayHistoryController
import com.github.shirorikka.takanashi.ui.history.ResumeOutcome
import com.github.shirorikka.takanashi.ui.history.formatPlaybackClock
import com.github.shirorikka.takanashi.ui.history.historyEpisodeLabel
import com.github.shirorikka.takanashi.ui.history.historyKey
import com.github.shirorikka.takanashi.ui.history.historyLineLabel
import com.github.shirorikka.takanashi.ui.history.playbackProgressFraction
import com.github.shirorikka.takanashi.ui.player.ResumeResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** 收藏页分段（issue #29 收藏；issue #36 播放历史）。 */
private enum class FavoritesSegment(val labelRes: Int) {
    Favorites(R.string.favorites_segment_favorites),
    History(R.string.favorites_segment_history),
}

/**
 * “收藏”一级 Tab（issue #29 收藏 / issue #36 播放历史）：分段切换“收藏 / 历史”。
 *
 * 收藏分段（既有行为不变）：按保存时间倒序的圆角海报卡片网格（封面占位、片名、年份/备注）。
 * - 点击卡片：按收藏的源 api 在当前播放源配置中解析来源（[resolveFavoriteSource]），
 *   解析成功经 [onOpenFavorite] 进入该源详情（仅主源，不携带同片其他源候选）；
 *   来源已不在配置中时以 Snackbar 温和提示、不崩溃也不跳转；
 * - 卡片右上角爱心按钮移除收藏，收藏列表立即更新（空态随之出现）。
 *
 * 历史分段（issue #36）：按最近观看时间倒序展示 [PlayHistoryController.records]（封面、片名、
 * 线路/集、进度条与进度文案，已看完显示“已看完”）。
 * - 点击记录经 [onResumeRecord] 校验并进入续播（按记录的播放源/线路/集/位置）；续播进行中
 *   该行显示“正在打开…”，避免重复点击；校验失败（源已移除/禁用、详情拉取失败、线路或集
 *   失效）时以 Snackbar 温和提示，不崩溃也不跳转；
 * - 每条记录右侧删除按钮移除单条（立即生效并持久化）；列表上方“清空历史”经确认对话框后
 *   清空全部播放记录；历史为空时展示友好空态；
 * - 进入收藏页与切到历史分段时调用 [PlayHistoryController.refresh]，拿到播放器在播放页
 *   直接写入存储的最新记录与进度。
 */
@Composable
fun FavoritesScreen(
    favoritesController: FavoritesController,
    playHistoryController: PlayHistoryController,
    sources: List<PlaySource>,
    onOpenFavorite: (PlaySource, Favorite) -> Unit,
    onResumeRecord: suspend (PlayRecord) -> ResumeResult,
) {
    val favorites by favoritesController.favorites.collectAsState()
    val history by playHistoryController.records.collectAsState()
    var segment by rememberSaveable { mutableStateOf(FavoritesSegment.Favorites) }
    var resumingKey by remember { mutableStateOf<String?>(null) }
    var showClearHistoryDialog by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val sourceMissingHint = stringResource(R.string.favorite_source_missing)
    val resources = LocalResources.current

    // 播放器在播放页直接写存储，不经过历史控制器：进入收藏页/切到历史分段时刷新
    LaunchedEffect(Unit) { playHistoryController.refresh() }
    LaunchedEffect(segment) {
        if (segment == FavoritesSegment.History) playHistoryController.refresh()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.screen_favorites_title),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            FavoritesSegmentTabs(
                selected = segment,
                onSelect = { segment = it },
            )
            when (segment) {
                FavoritesSegment.Favorites -> FavoritesSection(
                    favorites = favorites,
                    onOpen = { favorite ->
                        val source = resolveFavoriteSource(sources, favorite)
                        if (source == null) {
                            scope.launch { snackbarHostState.showSnackbar(sourceMissingHint) }
                        } else {
                            onOpenFavorite(source, favorite)
                        }
                    },
                    onRemove = { favorite ->
                        favoritesController.removeFavorite(favorite.ruleId, favorite.vodId)
                    },
                )

                FavoritesSegment.History -> HistorySection(
                    records = history,
                    resumingKey = resumingKey,
                    onOpen = { record ->
                        if (resumingKey == null) {
                            resumingKey = record.historyKey()
                            scope.launch {
                                val outcome = try {
                                    val result = onResumeRecord(record)
                                    ResumeOutcome.from(result, record, sources)
                                } catch (cause: CancellationException) {
                                    throw cause
                                } catch (cause: Exception) {
                                    ResumeOutcome.from(ResumeResult.DetailFailed, record, sources)
                                } finally {
                                    resumingKey = null
                                }
                                // 收藏页历史续播只需失败提示文案；成功（messageRes 为 null）直接进入播放页
                                outcome.messageRes?.let { messageRes ->
                                    snackbarHostState.showSnackbar(resources.getString(messageRes))
                                }
                            }
                        }
                    },
                    onRemove = { record ->
                        playHistoryController.removeRecord(record.ruleId, record.vodId)
                    },
                    onClear = { showClearHistoryDialog = true },
                )
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    if (showClearHistoryDialog) {
        ClearHistoryConfirmDialog(
            onConfirm = {
                showClearHistoryDialog = false
                playHistoryController.clearHistory()
            },
            onDismiss = { showClearHistoryDialog = false },
        )
    }
}

/** 清空播放历史前的确认对话框（不可恢复的批量删除）。 */
@Composable
private fun ClearHistoryConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.history_clear_confirm_title)) },
        text = { Text(text = stringResource(R.string.history_clear_confirm_message)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(R.string.history_clear_confirm_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.history_cancel))
            }
        },
    )
}

/** 分段切换条：收藏（默认）/ 历史。 */
@Composable
private fun FavoritesSegmentTabs(
    selected: FavoritesSegment,
    onSelect: (FavoritesSegment) -> Unit,
) {
    PrimaryTabRow(
        selectedTabIndex = selected.ordinal,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        FavoritesSegment.entries.forEach { item ->
            val isSelected = item == selected
            Tab(
                selected = isSelected,
                onClick = { onSelect(item) },
                selectedContentColor = MaterialTheme.colorScheme.primary,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = {
                    Text(
                        text = stringResource(item.labelRes),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                    )
                },
            )
        }
    }
}

@Composable
private fun ColumnScope.FavoritesSection(
    favorites: List<Favorite>,
    onOpen: (Favorite) -> Unit,
    onRemove: (Favorite) -> Unit,
) {
    if (favorites.isEmpty()) {
        EmptyFavoritesHint(modifier = Modifier.weight(1f))
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 104.dp),
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(
            items = favorites,
            key = { favorite -> "${favorite.ruleId}\u0000${favorite.vodId}" },
        ) { favorite ->
            FavoriteMovieCard(
                favorite = favorite,
                onClick = { onOpen(favorite) },
                onRemove = { onRemove(favorite) },
            )
        }
    }
}

/** 收藏海报卡片：2:3 封面（含占位图）、右上角移除收藏按钮、片名与年份/备注。 */
@Composable
private fun FavoriteMovieCard(
    favorite: Favorite,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .clickable(onClick = onClick),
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
                PosterImage(posterUrl = favorite.posterUrl, title = favorite.title)
                FavoriteToggleButton(
                    isFavorite = true,
                    onToggle = onRemove,
                    onScrim = true,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = favorite.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOfNotNull(favorite.year, favorite.remarks).joinToString(" · ")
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

/** 收藏为空时的友好空态：图标 + 文案 + 收藏入口提示。 */
@Composable
private fun EmptyFavoritesHint(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Favorite,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(48.dp),
            )
            Text(
                text = stringResource(R.string.favorites_empty),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.favorites_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * 历史分段（issue #36）：非空时顶部为“清空历史”入口，下方为按最近观看时间倒序的记录列表；
 * 为空时展示友好空态。
 */
@Composable
private fun ColumnScope.HistorySection(
    records: List<PlayRecord>,
    resumingKey: String?,
    onOpen: (PlayRecord) -> Unit,
    onRemove: (PlayRecord) -> Unit,
    onClear: () -> Unit,
) {
    if (records.isEmpty()) {
        EmptyHistoryHint(modifier = Modifier.weight(1f))
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = onClear,
            enabled = resumingKey == null,
        ) {
            Text(text = stringResource(R.string.history_clear))
        }
    }
    LazyColumn(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        lazyColumnItems(
            items = records,
            key = { record -> record.historyKey() },
        ) { record ->
            HistoryRecordRow(
                record = record,
                resuming = resumingKey == record.historyKey(),
                busy = resumingKey != null,
                onClick = { onOpen(record) },
                onRemove = { onRemove(record) },
            )
        }
    }
}

/** 单条播放历史：左侧 2:3 封面，右侧片名、线路/集、进度条与进度文案，最右删除按钮。 */
@Composable
private fun HistoryRecordRow(
    record: PlayRecord,
    resuming: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .clickable(enabled = !busy, onClick = onClick),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(72.dp)
                    .aspectRatio(2f / 3f)
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                PosterImage(posterUrl = record.posterUrl, title = record.title)
            }
            Column(
                modifier = Modifier.weight(1f),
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
                        historyProgressText(record)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onRemove,
                enabled = !busy,
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.history_remove, record.title),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 单条记录的进度文案：已看完 / 未开始 / 看到 位置 / 时长（时长未知时只显示位置）。 */
@Composable
private fun historyProgressText(record: PlayRecord): String = when {
    record.completed -> stringResource(R.string.history_progress_completed)
    record.positionMs <= 0L -> stringResource(R.string.history_progress_not_started)
    record.durationMs > 0L -> stringResource(
        R.string.history_progress_with_duration,
        formatPlaybackClock(record.positionMs),
        formatPlaybackClock(record.durationMs),
    )
    else -> stringResource(R.string.history_progress_position_only, formatPlaybackClock(record.positionMs))
}

/** 历史为空时的友好空态：图标 + 文案 + 提示播放过的影片会出现在这里。 */
@Composable
private fun EmptyHistoryHint(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Refresh,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(48.dp),
            )
            Text(
                text = stringResource(R.string.history_empty),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.history_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
