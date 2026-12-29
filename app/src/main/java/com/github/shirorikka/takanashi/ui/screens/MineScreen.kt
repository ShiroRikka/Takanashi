package com.github.shirorikka.takanashi.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.ui.rules.RuleManagementController
import com.github.shirorikka.takanashi.ui.settings.AppInfo
import com.github.shirorikka.takanashi.ui.settings.CacheClearResult
import com.github.shirorikka.takanashi.ui.settings.LocalDataResetController
import com.github.shirorikka.takanashi.ui.settings.LocalDataResetUiState
import com.github.shirorikka.takanashi.ui.settings.SettingsController
import com.github.shirorikka.takanashi.ui.theme.TakanashiTokens
import com.github.shirorikka.takanashi.ui.update.AppUpdateController
import com.github.shirorikka.takanashi.ui.update.updateCheckFeedback

/**
 * “我的”页：观看足迹 + 规则管理 hero 瓦片 + 外观 / 播放 / 投屏 / 缓存 / 关于分组。
 * 不再铺开放置播放源列表。
 */
@Composable
fun MineScreen(
    ruleController: RuleManagementController,
    settingsController: SettingsController,
    localDataResetController: LocalDataResetController,
    appUpdateController: AppUpdateController,
    appInfo: AppInfo,
    favoriteCount: Int = 0,
    historyCount: Int = 0,
    searchHistoryCount: Int = 0,
    onOpenRuleManagement: () -> Unit = {},
    onOpenAppearance: () -> Unit = {},
) {
    val ruleState by ruleController.state.collectAsState()
    val appearance by settingsController.appearance.collectAsState()
    val adFilterEnabled by settingsController.adFilterEnabled.collectAsState()
    val cacheResult by settingsController.cacheClearResult.collectAsState()
    val updateState by appUpdateController.state.collectAsState()
    val localDataResetState by localDataResetController.state.collectAsState()
    val checkFeedback = updateCheckFeedback(updateState.checking, updateState.feedback)
    var showClearAllConfirm by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text(
                text = stringResource(R.string.screen_mine_title),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        item {
            WatchFootprintCard(
                ruleCount = ruleState.installedCount,
                favoriteCount = favoriteCount,
                historyCount = historyCount,
            )
        }
        item {
            RuleManagementHeroTile(
                ruleCount = ruleState.installedCount,
                enabledCount = ruleState.enabledCount,
                onClick = onOpenRuleManagement,
            )
        }
        item {
            MineGroup(title = stringResource(R.string.mine_section_appearance)) {
                MineRow(
                    title = stringResource(R.string.mine_appearance_title),
                    subtitle = "${appearance.themeMode.name} · ${stringResource(appearance.seedPreset.nameRes)}" +
                        (if (appearance.oledOptimized) " · OLED" else "") +
                        (if (appearance.dynamicColor) " · " + stringResource(R.string.mine_appearance_dynamic_color) else ""),
                    onClick = onOpenAppearance,
                )
            }
        }
        item {
            MineGroup(title = stringResource(R.string.mine_section_playback)) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    MineRow(
                        title = stringResource(R.string.mine_playback_title),
                        subtitle = stringResource(R.string.mine_playback_hint),
                    )
                    HorizontalDivider()
                    MineRow(
                        title = stringResource(R.string.ad_filter_title),
                        subtitle = stringResource(R.string.ad_filter_summary),
                        trailing = {
                            Switch(
                                checked = adFilterEnabled,
                                onCheckedChange = settingsController::setAdFilterEnabled,
                            )
                        },
                    )
                }
            }
        }
        item {
            MineGroup(title = stringResource(R.string.mine_section_cast)) {
                MineRow(
                    title = stringResource(R.string.mine_cast_title),
                    subtitle = stringResource(R.string.mine_cast_hint),
                )
            }
        }
        item {
            MineGroup(title = stringResource(R.string.mine_section_cache)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = settingsController::clearCache) {
                        Text(stringResource(R.string.mine_cache_clear))
                    }
                    cacheResult?.let { result ->
                        Text(
                            text = stringResource(
                                when (result) {
                                    CacheClearResult.Cleared -> R.string.mine_cache_cleared
                                    CacheClearResult.Failed -> R.string.mine_cache_failed
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (result == CacheClearResult.Failed) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        }
        item {
            MineGroup(title = stringResource(R.string.mine_danger_section)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = { showClearAllConfirm = true }) {
                        Text(stringResource(R.string.mine_clear_all_data))
                    }
                    if (localDataResetState == LocalDataResetUiState.Failed) {
                        Text(
                            text = stringResource(R.string.mine_clear_all_failed),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
        item {
            MineGroup(title = stringResource(R.string.mine_about_section)) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = appInfo.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.mine_about_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (appInfo.versionName.isNotBlank()) {
                            Text(
                                text = stringResource(
                                    R.string.mine_about_version,
                                    appInfo.versionName,
                                    appInfo.versionCode,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    HorizontalDivider()
                    MineRow(
                        title = stringResource(R.string.mine_update_check),
                        subtitle = checkFeedback?.text ?: stringResource(R.string.mine_update_check_hint),
                        subtitleColor = checkFeedback?.takeIf { it.isError }?.let { MaterialTheme.colorScheme.error },
                        onClick = {
                            if (!updateState.checking) appUpdateController.checkManually()
                        },
                    )
                    HorizontalDivider()
                    MineRow(
                        title = stringResource(R.string.mine_update_auto_check),
                        subtitle = stringResource(R.string.mine_update_auto_check_hint),
                        trailing = {
                            Switch(
                                checked = updateState.autoCheckEnabled,
                                onCheckedChange = appUpdateController::setAutoCheckEnabled,
                            )
                        },
                    )
                }
            }
        }
    }

    if (showClearAllConfirm) {
        ClearAllLocalDataConfirmDialog(
            favoriteCount = favoriteCount,
            historyCount = historyCount,
            searchHistoryCount = searchHistoryCount,
            installedRuleCount = ruleState.installedCount,
            onConfirm = {
                showClearAllConfirm = false
                localDataResetController.clearAll()
            },
            onDismiss = { showClearAllConfirm = false },
        )
    }
}

/** 清除全部本地数据前的确认弹窗：逐项列明范围与动态数量，取消不做任何事。 */
@Composable
private fun ClearAllLocalDataConfirmDialog(
    favoriteCount: Int,
    historyCount: Int,
    searchHistoryCount: Int,
    installedRuleCount: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.mine_clear_all_confirm_title)) },
        text = {
            Text(
                text = stringResource(
                    R.string.mine_clear_all_confirm_message,
                    favoriteCount,
                    historyCount,
                    searchHistoryCount,
                    installedRuleCount,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.mine_clear_all_confirm_action),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.mine_cancel))
            }
        },
    )
}

@Composable
private fun WatchFootprintCard(
    ruleCount: Int,
    favoriteCount: Int,
    historyCount: Int,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(TakanashiTokens.CARD_CORNER.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.mine_watch_footprint_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(
                    R.string.mine_watch_footprint_summary,
                    ruleCount,
                    favoriteCount,
                    historyCount,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RuleManagementHeroTile(
    ruleCount: Int,
    enabledCount: Int,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(
            topStart = TakanashiTokens.HERO_TILE_TOP_CORNER.dp,
            topEnd = TakanashiTokens.HERO_TILE_TOP_CORNER.dp,
            bottomStart = TakanashiTokens.HERO_TILE_TOP_CORNER.dp,
            bottomEnd = TakanashiTokens.HERO_TILE_BOTTOM_CORNER.dp,
        ),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(R.string.mine_rules_tile_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = stringResource(R.string.mine_rules_tile_summary, ruleCount, enabledCount),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = stringResource(R.string.mine_rules_tile_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun MineGroup(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(TakanashiTokens.CARD_CORNER.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            content()
        }
    }
}

@Composable
private fun MineRow(
    title: String,
    subtitle: String,
    onClick: (() -> Unit)? = null,
    subtitleColor: Color? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = subtitleColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        trailing?.let { content ->
            Box(modifier = Modifier.padding(start = 12.dp)) {
                content()
            }
        }
    }
}
