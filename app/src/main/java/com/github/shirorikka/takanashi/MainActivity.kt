package com.github.shirorikka.takanashi

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import coil.imageLoader
import com.github.shirorikka.takanashi.data.detail.DetailRepository
import com.github.shirorikka.takanashi.data.rule.RuleRepositoryClient
import com.github.shirorikka.takanashi.data.search.SearchRepository
import com.github.shirorikka.takanashi.data.source.OkHttpSourceApi
import com.github.shirorikka.takanashi.data.speed.LineSpeedTestRunner
import com.github.shirorikka.takanashi.data.speed.OkHttpSpeedProbeClient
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
import com.github.shirorikka.takanashi.ui.search.SearchController
import com.github.shirorikka.takanashi.ui.settings.CoilImageCacheCleaner
import com.github.shirorikka.takanashi.ui.settings.SettingsController
import com.github.shirorikka.takanashi.ui.settings.loadAppInfo
import com.github.shirorikka.takanashi.ui.theme.TakanashiTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * 主界面容器：从 [TakanashiApplication] 取用进程级状态（唯一的用户数据存储与规则存储、
 * 广告过滤单一真源、投屏控制器与应用更新控制器），并创建本次 Activity 的页面/功能控制器
 * 显式注入。Activity 旋转/重建不会重新创建进程级实例，广告过滤开关与投屏状态跨重建保持。
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as TakanashiApplication
        val sourceApi = OkHttpSourceApi()
        // 用户数据（偏好 / 收藏 / 播放记录 / 搜索历史）：进程级单实例，共享同一把写锁
        val userDataStore = app.userDataStore
        // 已安装规则与自定义仓库地址：进程级单实例
        val ruleStore = app.ruleStore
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
        val detailController = DetailController(
            repository = detailRepository,
            speedTestRunner = LineSpeedTestRunner(OkHttpSpeedProbeClient()),
        )
        val playbackResumeController = PlaybackResumeController(detailRepository::fetchDetail)
        val continueWatchingController = ContinueWatchingController(
            playHistoryController = playHistoryController,
            playbackResumeController = playbackResumeController,
        )
        // 投屏控制器、DLNA 控制点与中转代理均为进程级单例（持有于 TakanashiApplication）：
        // Activity 旋转重建不重置控制点，投屏状态不丢失
        val castController = app.castController

        // 广告过滤全局开关：进程级单一真源，设置页/播放器/中转投屏共用
        val adFilterPreference = app.adFilterPreference

        val playerController = PlayerController(
            castController = castController,
            userDataStore = userDataStore,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            adFilterPreference = adFilterPreference,
        )

        val settingsController = SettingsController(
            userDataStore = userDataStore,
            cacheCleaner = CoilImageCacheCleaner(applicationContext.imageLoader),
            adFilterPreference = adFilterPreference,
        )
        settingsController.start()
        val appInfo = loadAppInfo(this)

        // 应用更新控制器为进程级单例（持有于 TakanashiApplication）：Activity 旋转/重建不会
        // 重复构造控制器或重复订阅 WorkManager 下载事件流；start()/onColdStart() 均幂等。
        val appUpdateController = app.appUpdateController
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
        if (isFinishing) (application as TakanashiApplication).relayProxy.stop()
        super.onDestroy()
    }
}
