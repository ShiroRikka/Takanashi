package com.github.shirorikka.takanashi

import android.content.Intent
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
import com.github.shirorikka.takanashi.ui.settings.LocalDataResetController
import com.github.shirorikka.takanashi.ui.settings.SettingsController
import com.github.shirorikka.takanashi.ui.settings.loadAppInfo
import com.github.shirorikka.takanashi.ui.theme.TakanashiTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * 主界面容器：从 [TakanashiApplication] 取用进程级状态（唯一的用户数据存储与规则存储、
 * 广告过滤单一真源、投屏控制器与应用更新控制器），并创建本次 Activity 的页面/功能控制器
 * 显式注入。Activity 旋转/重建不会重新创建进程级实例，广告过滤开关与投屏状态跨重建保持。
 *
 * 页面/功能控制器统一由本次 Activity 的父协程作用域托管：从同一个父 [SupervisorJob]
 * 派生后台（[Dispatchers.Default]）与主线程（[Dispatchers.Main.immediate]）作用域，
 * 按各控制器原本的线程语义显式注入。[onDestroy] 统一取消父作用域，旧收集器与后台任务随之
 * 停止；不新增每个控制器的 `close()` 接口。退出应用（[isFinishing]）时先调用进程级
 * [com.github.shirorikka.takanashi.ui.cast.CastController] 的 `stop()`，再取消父作用域收尾；
 * 非 [isFinishing] 的重建不停止投屏。
 */
class MainActivity : ComponentActivity() {

    /** 本次 Activity 的父协程作用域：所有页面/功能控制器的作用域都从它的父 Job 派生。 */
    private val activityScope = CoroutineScope(SupervisorJob())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as TakanashiApplication
        val sourceApi = OkHttpSourceApi()
        // 页面/功能控制器作用域：同一个父 SupervisorJob 派生后台与主线程两种调度器作用域，
        // 保持各控制器原有线程语义；Activity 销毁时统一取消父作用域。
        val backgroundScope = CoroutineScope(activityScope.coroutineContext + Dispatchers.Default)
        val mainScope = CoroutineScope(activityScope.coroutineContext + Dispatchers.Main.immediate)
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
            scope = backgroundScope,
        )
        val ruleRepositoryController = RuleRepositoryController(
            ruleStore = ruleStore,
            client = ruleRepositoryClient,
            management = ruleManagementController,
            onIndexLoaded = ruleManagementController::applyIndex,
            scope = backgroundScope,
        )
        val onboardingController = OnboardingController(
            userDataStore = userDataStore,
            installedCountProvider = { ruleManagementController.state.value.installedCount },
            scope = backgroundScope,
        )
        val searchController = SearchController(
            repository = searchRepository,
            sourcesProvider = ruleManagementController::enabledPlaySources,
            scope = backgroundScope,
            userDataStore = userDataStore,
        )
        ruleManagementController.start()
        onboardingController.start()
        searchController.start()

        val favoritesController = FavoritesController(
            userDataStore = userDataStore,
            scope = backgroundScope,
        )
        favoritesController.start()
        val playHistoryController = PlayHistoryController(
            userDataStore = userDataStore,
            scope = backgroundScope,
        )
        playHistoryController.start()

        val detailRepository = DetailRepository(sourceApi)
        val detailController = DetailController(
            repository = detailRepository,
            speedTestRunner = LineSpeedTestRunner(OkHttpSpeedProbeClient()),
            scope = backgroundScope,
        )
        val playbackResumeController = PlaybackResumeController(detailRepository::fetchDetail)
        val continueWatchingController = ContinueWatchingController(
            playHistoryController = playHistoryController,
            playbackResumeController = playbackResumeController,
            scope = backgroundScope,
        )
        // 投屏控制器、DLNA 控制点与中转代理均为进程级单例（持有于 TakanashiApplication）：
        // Activity 旋转重建不重置控制点，投屏状态不丢失
        val castController = app.castController

        // 广告过滤全局开关：进程级单一真源，设置页/播放器/中转投屏共用
        val adFilterPreference = app.adFilterPreference

        val playerController = PlayerController(
            castController = castController,
            userDataStore = userDataStore,
            scope = mainScope,
            adFilterPreference = adFilterPreference,
        )

        val settingsController = SettingsController(
            userDataStore = userDataStore,
            cacheCleaner = CoilImageCacheCleaner(applicationContext.imageLoader),
            scope = mainScope,
            adFilterPreference = adFilterPreference,
        )
        settingsController.start()
        val appInfo = loadAppInfo(this)

        // 应用更新控制器为进程级单例（持有于 TakanashiApplication）：Activity 旋转/重建不会
        // 重复构造控制器或重复订阅 WorkManager 下载事件流；start()/onColdStart() 均幂等。
        val appUpdateController = app.appUpdateController
        appUpdateController.start()
        appUpdateController.onColdStart()

        // 「我的 → 危险操作 → 清除全部本地数据」：确认后执行清除，全部成功才冷重启回引导页
        val localDataResetController = LocalDataResetController(
            resetter = app.localDataResetter,
            restartApp = ::restartAppAfterLocalDataReset,
            scope = mainScope,
        )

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
                    localDataResetController = localDataResetController,
                )
            }
        }
    }

    /**
     * 清除全部本地数据成功后的显式冷重启（规格 `docs/specs/local-data-reset.md` §4）：
     * 起新任务栈后正常退出进程（不用 `Process.killProcess`），让 Application 重新初始化
     * 进程级状态并按首次启动路径回到引导页。
     */
    private fun restartAppAfterLocalDataReset() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        Runtime.getRuntime().exit(0)
    }

    override fun onDestroy() {
        // 退出应用：先通过进程级投屏控制器统一停止中转代理、通知并停止控制点、复位投屏状态；
        // 投屏控制器使用 Application 进程级作用域，随后取消 Activity 父作用域不会打断停止流程。
        // 非 isFinishing 的重建（配置变化）不停止投屏，仅取消本次 Activity 的父作用域。
        if (isFinishing) (application as TakanashiApplication).castController.stop()
        activityScope.cancel()
        super.onDestroy()
    }
}
