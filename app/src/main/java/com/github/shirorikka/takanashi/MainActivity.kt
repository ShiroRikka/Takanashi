package com.github.shirorikka.takanashi

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import coil.imageLoader
import com.github.shirorikka.takanashi.data.cast.LocalRelayProxy
import com.github.shirorikka.takanashi.data.cast.JupnpDlnaCastApi
import com.github.shirorikka.takanashi.data.detail.DetailRepository
import com.github.shirorikka.takanashi.data.rule.RuleRepositoryClient
import com.github.shirorikka.takanashi.data.rule.SharedPrefsRuleStore
import com.github.shirorikka.takanashi.data.search.SearchRepository
import com.github.shirorikka.takanashi.data.source.OkHttpSourceApi
import com.github.shirorikka.takanashi.data.update.AndroidAppUpdateInstaller
import com.github.shirorikka.takanashi.data.update.AppUpdateChecker
import com.github.shirorikka.takanashi.data.update.SharedPrefsAppUpdateStore
import com.github.shirorikka.takanashi.data.update.WorkManagerAppUpdateDownloader
import com.github.shirorikka.takanashi.data.user.SharedPrefsUserDataStore
import com.github.shirorikka.takanashi.ui.cast.CastController
import com.github.shirorikka.takanashi.ui.detail.DetailController
import com.github.shirorikka.takanashi.ui.favorites.FavoritesController
import com.github.shirorikka.takanashi.ui.history.ContinueWatchingController
import com.github.shirorikka.takanashi.ui.history.PlayHistoryController
import com.github.shirorikka.takanashi.ui.navigation.TakanashiNavHost
import com.github.shirorikka.takanashi.ui.player.PlaybackResumeController
import com.github.shirorikka.takanashi.ui.player.PlayerController
import com.github.shirorikka.takanashi.ui.rules.OnboardingController
import com.github.shirorikka.takanashi.ui.rules.RuleManagementController
import com.github.shirorikka.takanashi.ui.rules.RuleRepositoryController
import com.github.shirorikka.takanashi.ui.rules.shouldShowOnboarding
import com.github.shirorikka.takanashi.ui.search.SearchController
import com.github.shirorikka.takanashi.ui.settings.CoilImageCacheCleaner
import com.github.shirorikka.takanashi.ui.settings.SettingsController
import com.github.shirorikka.takanashi.ui.settings.loadAppInfo
import com.github.shirorikka.takanashi.ui.theme.TakanashiTheme
import com.github.shirorikka.takanashi.ui.update.AppUpdateController
import com.github.shirorikka.takanashi.ui.update.AutoCheckGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class MainActivity : ComponentActivity() {

    private var relayProxy: LocalRelayProxy? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val sourceApi = OkHttpSourceApi()
        // 用户数据（偏好 / 收藏 / 播放记录 / 搜索历史）：takanashi_user
        val userDataStore = SharedPrefsUserDataStore(
            getSharedPreferences("takanashi_user", MODE_PRIVATE),
        )
        // 已安装规则与自定义仓库地址：takanashi_rules
        val ruleStore = SharedPrefsRuleStore(
            getSharedPreferences("takanashi_rules", MODE_PRIVATE),
        )
        val ruleRepositoryClient = RuleRepositoryClient(sourceApi = sourceApi, ruleStore = ruleStore)
        val searchRepository = SearchRepository(sourceApi)
        val ruleManagementController = RuleManagementController(
            ruleStore = ruleStore,
            userDataStore = userDataStore,
            ruleRepository = ruleRepositoryClient,
            onRuleChanged = searchRepository::invalidateRule,
        )
        val ruleRepositoryController = RuleRepositoryController(
            ruleStore = ruleStore,
            client = ruleRepositoryClient,
            management = ruleManagementController,
            onIndexLoaded = ruleManagementController::applyIndex,
        )
        val onboardingController = OnboardingController(
            userDataStore = userDataStore,
            installedCountProvider = { ruleManagementController.state.value.installedCount },
        )
        val searchController = SearchController(
            repository = searchRepository,
            sourcesProvider = ruleManagementController::enabledPlaySources,
            userDataStore = userDataStore,
        )
        ruleManagementController.start()
        onboardingController.start()
        searchController.start()

        val favoritesController = FavoritesController(userDataStore = userDataStore)
        favoritesController.start()
        val playHistoryController = PlayHistoryController(userDataStore = userDataStore)
        playHistoryController.start()

        val detailRepository = DetailRepository(sourceApi)
        val detailController = DetailController(detailRepository)
        val playbackResumeController = PlaybackResumeController(detailRepository::fetchDetail)
        val continueWatchingController = ContinueWatchingController(
            playHistoryController = playHistoryController,
            playbackResumeController = playbackResumeController,
        )
        // 控制点是进程级单实例，Activity 旋转重建不重置；不在 Activity 里创建或关停
        val castApi = JupnpDlnaCastApi.shared(applicationContext)
        val relayProxy = LocalRelayProxy.shared(applicationContext)
        this.relayProxy = relayProxy
        val castController = CastController(castApi, relayProxy)

        val playerController = PlayerController(
            castController = castController,
            userDataStore = userDataStore,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        )

        val settingsController = SettingsController(
            userDataStore = userDataStore,
            cacheCleaner = CoilImageCacheCleaner(applicationContext.imageLoader),
        )
        settingsController.start()
        val appInfo = loadAppInfo(this)

        // 应用更新偏好与下载状态：takanashi_update；自动检查闸门为进程级，Activity 重建后每进程仍只自动检查一次
        val appUpdateController = AppUpdateController(
            checker = AppUpdateChecker(sourceApi),
            store = SharedPrefsAppUpdateStore(
                getSharedPreferences("takanashi_update", MODE_PRIVATE),
            ),
            currentVersionCode = { appInfo.versionCode },
            currentVersionName = { appInfo.versionName },
            isOnboardingInProgress = {
                shouldShowOnboarding(
                    ruleManagementController.state.value.installedCount,
                    onboardingController.state.value.completed,
                )
            },
            autoCheckGate = AutoCheckGate.processDefault,
            downloader = WorkManagerAppUpdateDownloader(applicationContext),
            installer = AndroidAppUpdateInstaller(applicationContext),
        )
        appUpdateController.start()
        appUpdateController.onColdStart()

        setContent {
            val appearance by settingsController.appearance.collectAsState()
            TakanashiTheme(
                themeMode = appearance.themeMode,
                seedPreset = appearance.seedPreset,
                dynamicColor = appearance.dynamicColor,
                oledOptimized = appearance.oledOptimized,
                useSystemFont = appearance.useSystemFont,
            ) {
                TakanashiNavHost(
                    ruleManagementController = ruleManagementController,
                    ruleRepositoryController = ruleRepositoryController,
                    onboardingController = onboardingController,
                    searchController = searchController,
                    favoritesController = favoritesController,
                    playHistoryController = playHistoryController,
                    playbackResumeController = playbackResumeController,
                    continueWatchingController = continueWatchingController,
                    detailController = detailController,
                    playerController = playerController,
                    castController = castController,
                    settingsController = settingsController,
                    appUpdateController = appUpdateController,
                    appInfo = appInfo,
                )
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) relayProxy?.stop()
        relayProxy = null
        super.onDestroy()
    }
}
