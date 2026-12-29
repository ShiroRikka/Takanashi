package com.github.shirorikka.takanashi.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.search.MovieSourceCandidate
import com.github.shirorikka.takanashi.ui.cast.CastController
import com.github.shirorikka.takanashi.ui.detail.DetailController
import com.github.shirorikka.takanashi.ui.favorites.FavoritesController
import com.github.shirorikka.takanashi.ui.history.ContinueWatchingController
import com.github.shirorikka.takanashi.ui.history.PlayHistoryController
import com.github.shirorikka.takanashi.ui.player.PlaybackMovieInfo
import com.github.shirorikka.takanashi.ui.player.PlaybackResumeController
import com.github.shirorikka.takanashi.ui.player.PlayerController
import com.github.shirorikka.takanashi.ui.rules.OnboardingController
import com.github.shirorikka.takanashi.ui.rules.OnboardingScreen
import com.github.shirorikka.takanashi.ui.rules.RuleImportScreen
import com.github.shirorikka.takanashi.ui.rules.RuleManagementController
import com.github.shirorikka.takanashi.ui.rules.RuleManagementScreen
import com.github.shirorikka.takanashi.ui.rules.RuleRepositoryController
import com.github.shirorikka.takanashi.ui.rules.RuleRepositoryScreen
import com.github.shirorikka.takanashi.ui.rules.RuleRepositorySettingsScreen
import com.github.shirorikka.takanashi.ui.rules.shouldShowOnboarding
import com.github.shirorikka.takanashi.ui.screens.AppearanceScreen
import com.github.shirorikka.takanashi.ui.screens.DetailScreen
import com.github.shirorikka.takanashi.ui.screens.FavoritesScreen
import com.github.shirorikka.takanashi.ui.screens.MineScreen
import com.github.shirorikka.takanashi.ui.screens.PlayerScreen
import com.github.shirorikka.takanashi.ui.screens.SearchScreen
import com.github.shirorikka.takanashi.ui.search.SearchController
import com.github.shirorikka.takanashi.ui.settings.AppInfo
import com.github.shirorikka.takanashi.ui.settings.LocalDataResetController
import com.github.shirorikka.takanashi.ui.settings.SettingsController
import com.github.shirorikka.takanashi.ui.update.AppUpdateController
import com.github.shirorikka.takanashi.ui.update.AppUpdateDialog
import com.github.shirorikka.takanashi.ui.update.UpdatePrimaryAction
import com.github.shirorikka.takanashi.ui.update.updateDialogState

@Composable
fun TakanashiNavHost(
    ruleManagementController: RuleManagementController,
    ruleRepositoryController: RuleRepositoryController,
    onboardingController: OnboardingController,
    searchController: SearchController,
    favoritesController: FavoritesController,
    playHistoryController: PlayHistoryController,
    playbackResumeController: PlaybackResumeController,
    continueWatchingController: ContinueWatchingController,
    detailController: DetailController,
    playerController: PlayerController,
    castController: CastController,
    settingsController: SettingsController,
    appUpdateController: AppUpdateController,
    appInfo: AppInfo,
    localDataResetController: LocalDataResetController,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val currentRoute = currentDestination?.route
    val isTopLevel = currentDestination?.hierarchy?.any { destination ->
        TopLevelDestination.entries.any { it.route == destination.route }
    } == true

    val managementState by ruleManagementController.state.collectAsState()
    val onboardingState by onboardingController.state.collectAsState()
    val favorites by favoritesController.favorites.collectAsState()
    val history by playHistoryController.records.collectAsState()
    val appUpdateState by appUpdateController.state.collectAsState()
    val searchState by searchController.state.collectAsState()

    // 聚合卡片 → 详情的内存交接（键为规则标识 + vodId）；不进入路由参数
    val candidatesByTarget = remember { mutableMapOf<Pair<String, String>, List<MovieSourceCandidate>>() }
    val postersByTarget = remember { mutableMapOf<Pair<String, String>, List<String>>() }
    var openedDetailKey by remember { mutableStateOf<Pair<String, String>?>(null) }
    var searchFocusTick by remember { mutableIntStateOf(0) }

    fun navigateToTopLevel(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val startResumePlayback: (List<PlayLine>, Int, Int, PlaybackMovieInfo) -> Unit =
        { lines, lineIndex, episodeIndex, movie ->
            playerController.start(lines, lineIndex, episodeIndex, movie)
            navController.navigate(SecondaryDestination.Player)
        }

    LaunchedEffect(managementState.loaded, onboardingState.completed, managementState.installedCount, currentRoute) {
        if (!managementState.loaded) return@LaunchedEffect
        if (currentRoute == SecondaryDestination.Onboarding) {
            if (onboardingState.completed) {
                navController.navigate(TopLevelDestination.Search.route) {
                    popUpTo(SecondaryDestination.Onboarding) { inclusive = true }
                    launchSingleTop = true
                }
            }
        } else if (shouldShowOnboarding(managementState.installedCount, onboardingState.completed) &&
            currentRoute != null && currentRoute != SecondaryDestination.Onboarding
        ) {
            navController.navigate(SecondaryDestination.Onboarding) {
                launchSingleTop = true
            }
        }
    }

    val navHostContent: @Composable () -> Unit = {
        NavHost(
            navController = navController,
            startDestination = TopLevelDestination.start.route,
            modifier = Modifier.fillMaxSize(),
        ) {
            composable(TopLevelDestination.Search.route) {
                SearchScreen(
                    controller = searchController,
                    favoritesController = favoritesController,
                    continueWatchingController = continueWatchingController,
                    onOpenMovie = { target ->
                        val entry = target.entry
                        val key = entry.source.ruleId to entry.movie.vodId
                        candidatesByTarget[key] = target.candidates
                        postersByTarget[key] = target.posterCandidates
                        openedDetailKey = null
                        navController.navigate(
                            SecondaryDestination.detailRoute(entry.source.ruleId, entry.movie.vodId),
                        )
                    },
                    onResumeContinue = { record ->
                        val all = ruleManagementController.allPlaySources()
                        val enabled = ruleManagementController.enabledPlaySources().mapTo(HashSet()) { it.ruleId }
                        continueWatchingController.resume(
                            record = record,
                            sources = all,
                            enabledSourceApis = enabled,
                            onStart = startResumePlayback,
                        )
                    },
                    onOpenContinueDetail = { record ->
                        val ruleId = record.ruleId.trim()
                        val vodId = record.vodId.trim()
                        candidatesByTarget.remove(ruleId to vodId)
                        postersByTarget.remove(ruleId to vodId)
                        openedDetailKey = null
                        navController.navigate(SecondaryDestination.detailRoute(ruleId, vodId))
                    },
                    hasInstalledRules = managementState.installedCount > 0,
                    hasEnabledRules = managementState.enabledCount > 0,
                    onOpenRuleRepository = { navController.navigate(SecondaryDestination.RuleRepository) },
                    onOpenRuleImport = { navController.navigate(SecondaryDestination.RuleImport) },
                    onOpenRuleManagement = { navController.navigate(SecondaryDestination.RuleManagement) },
                    focusTrigger = searchFocusTick,
                )
            }
            composable(TopLevelDestination.Favorites.route) {
                FavoritesScreen(
                    favoritesController = favoritesController,
                    playHistoryController = playHistoryController,
                    sources = ruleManagementController.allPlaySources(),
                    onOpenFavorite = { source, favorite ->
                        candidatesByTarget.remove(source.ruleId to favorite.vodId)
                        postersByTarget.remove(source.ruleId to favorite.vodId)
                        openedDetailKey = null
                        navController.navigate(
                            SecondaryDestination.detailRoute(source.ruleId, favorite.vodId),
                        )
                    },
                    onResumeRecord = { record ->
                        val all = ruleManagementController.allPlaySources()
                        val enabled = ruleManagementController.enabledPlaySources().mapTo(HashSet()) { it.ruleId }
                        playbackResumeController.resume(
                            record = record,
                            sources = all,
                            enabledSourceApis = enabled,
                            onStart = startResumePlayback,
                        )
                    },
                )
            }
            composable(TopLevelDestination.Mine.route) {
                MineScreen(
                    ruleController = ruleManagementController,
                    settingsController = settingsController,
                    localDataResetController = localDataResetController,
                    appUpdateController = appUpdateController,
                    appInfo = appInfo,
                    favoriteCount = favorites.size,
                    historyCount = history.size,
                    searchHistoryCount = searchState.searchHistory.size,
                    onOpenRuleManagement = { navController.navigate(SecondaryDestination.RuleManagement) },
                    onOpenAppearance = { navController.navigate(SecondaryDestination.Appearance) },
                )
            }
            composable(SecondaryDestination.RuleManagement) {
                RuleManagementScreen(
                    controller = ruleManagementController,
                    onBack = { navController.popBackStack() },
                    onOpenRepository = { navController.navigate(SecondaryDestination.RuleRepository) },
                    onOpenRepositorySettings = {
                        navController.navigate(SecondaryDestination.RuleRepositorySettings)
                    },
                    onOpenImport = { navController.navigate(SecondaryDestination.RuleImport) },
                )
            }
            composable(SecondaryDestination.RuleRepository) {
                RuleRepositoryScreen(
                    controller = ruleRepositoryController,
                    onBack = { navController.popBackStack() },
                    onOpenSettings = { navController.navigate(SecondaryDestination.RuleRepositorySettings) },
                )
            }
            composable(SecondaryDestination.RuleRepositorySettings) {
                RuleRepositorySettingsScreen(
                    controller = ruleRepositoryController,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(SecondaryDestination.RuleImport) {
                RuleImportScreen(
                    controller = ruleManagementController,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(SecondaryDestination.Appearance) {
                AppearanceScreen(
                    controller = settingsController,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(SecondaryDestination.Onboarding) {
                OnboardingScreen(
                    repositoryController = ruleRepositoryController,
                    managementController = ruleManagementController,
                    onboardingController = onboardingController,
                    onOpenSettings = { navController.navigate(SecondaryDestination.RuleRepositorySettings) },
                )
            }
            composable(
                route = SecondaryDestination.Detail,
                arguments = listOf(
                    navArgument(SecondaryDestination.ARG_RULE_ID) { type = NavType.StringType },
                    navArgument(SecondaryDestination.ARG_VOD_ID) { type = NavType.StringType },
                ),
            ) { entry ->
                val ruleId = SecondaryDestination.decode(
                    entry.arguments?.getString(SecondaryDestination.ARG_RULE_ID).orEmpty(),
                )
                val vodId = SecondaryDestination.decode(
                    entry.arguments?.getString(SecondaryDestination.ARG_VOD_ID).orEmpty(),
                )
                val allSources = ruleManagementController.allPlaySources()
                val source = allSources.firstOrNull { it.ruleId == ruleId }
                val candidates = candidatesByTarget[ruleId to vodId].orEmpty()
                val posters = postersByTarget[ruleId to vodId].orEmpty()
                DetailScreen(
                    controller = detailController,
                    favoritesController = favoritesController,
                    routeRuleId = ruleId,
                    routeVodId = vodId,
                    sourceAvailable = source != null,
                    onPlayEpisode = { lines, lineIndex, episodeIndex ->
                        val current = detailController.state.value
                        val detail = current.detail
                        val selectedRuleId = current.selectedSource?.ruleId
                        val selectedVodId = current.selectedVodId
                        detailController.selectEpisode(episodeIndex)
                        val movie = if (detail != null && selectedRuleId != null && selectedVodId != null) {
                            PlaybackMovieInfo(
                                ruleId = selectedRuleId,
                                vodId = selectedVodId,
                                title = detail.title,
                                posterUrl = detail.posterUrl,
                                year = detail.year,
                                remarks = detail.remarks,
                            )
                        } else {
                            null
                        }
                        playerController.start(lines, lineIndex, episodeIndex, movie)
                        navController.navigate(SecondaryDestination.Player)
                    },
                    onRetry = { detailController.retry() },
                    onBack = { navController.popBackStack() },
                )
                LaunchedEffect(ruleId, vodId, source) {
                    val targetKey = ruleId to vodId
                    if (source != null) {
                        if (openedDetailKey != targetKey) {
                            detailController.open(source, vodId, candidates, posters)
                            openedDetailKey = targetKey
                        }
                    } else {
                        openedDetailKey = null
                        detailController.failOpen()
                    }
                }
            }
            composable(SecondaryDestination.Player) {
                PlayerScreen(
                    controller = playerController,
                    castController = castController,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = SecondaryDestination.useNavigationRail(maxWidth.value)
        val showNavigation = isTopLevel && !SecondaryDestination.isFullscreen(currentRoute)
        if (useRail && showNavigation) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.primaryContainer),
            ) {
                NavigationRail(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    header = {
                        FloatingActionButton(
                            onClick = {
                                searchFocusTick++
                                if (currentRoute != TopLevelDestination.Search.route) {
                                    navigateToTopLevel(TopLevelDestination.Search.route)
                                }
                            },
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ) {
                            Icon(Icons.Filled.Search, contentDescription = stringResource(com.github.shirorikka.takanashi.R.string.nav_search))
                        }
                    },
                ) {
                    TopLevelDestination.entries.forEach { destination ->
                        val selected = currentDestination?.hierarchy
                            ?.any { it.route == destination.route } == true
                        NavigationRailItem(
                            selected = selected,
                            onClick = { navigateToTopLevel(destination.route) },
                            icon = { Icon(destination.icon, contentDescription = null) },
                            label = { Text(stringResource(destination.labelRes)) },
                            alwaysShowLabel = selected,
                        )
                    }
                }
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = 16.dp)
                        .clip(RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Box(modifier = Modifier.fillMaxSize()) { navHostContent() }
                }
            }
        } else {
            Scaffold(
                bottomBar = {
                    if (showNavigation) {
                        NavigationBar {
                            TopLevelDestination.entries.forEach { destination ->
                                val selected = currentDestination?.hierarchy
                                    ?.any { it.route == destination.route } == true
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateToTopLevel(destination.route) },
                                    icon = { Icon(destination.icon, contentDescription = null) },
                                    label = { Text(stringResource(destination.labelRes)) },
                                )
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    navHostContent()
                }
            }
        }
    }

    // 更新弹窗浮在任意顶层页面之上：主按钮随下载状态在下载/取消/安装/重试间切换
    updateDialogState(appUpdateState.prompt, appUpdateState.download)?.let { dialogState ->
        AppUpdateDialog(
            state = dialogState,
            onPrimaryAction = {
                when (dialogState.primaryAction) {
                    UpdatePrimaryAction.Download, UpdatePrimaryAction.Retry -> appUpdateController.startDownload()
                    UpdatePrimaryAction.Cancel -> appUpdateController.cancelDownload()
                    UpdatePrimaryAction.Install -> appUpdateController.installDownloaded()
                    null -> Unit
                }
            },
            onSkip = appUpdateController::skipPromptedVersion,
            onDismiss = appUpdateController::dismissPrompt,
        )
    }
}
