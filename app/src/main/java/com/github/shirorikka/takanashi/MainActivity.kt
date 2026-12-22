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
import com.github.shirorikka.takanashi.data.speed.LineSpeedTestRunner
import com.github.shirorikka.takanashi.data.speed.OkHttpSpeedProbeClient
import com.github.shirorikka.takanashi.data.user.AdFilterPreference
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
import com.github.shirorikka.takanashi.ui.search.SearchController
import com.github.shirorikka.takanashi.ui.settings.CoilImageCacheCleaner
import com.github.shirorikka.takanashi.ui.settings.SettingsController
import com.github.shirorikka.takanashi.ui.settings.loadAppInfo
import com.github.shirorikka.takanashi.ui.theme.TakanashiTheme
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
        val detailController = DetailController(
            repository = detailRepository,
            speedTestRunner = LineSpeedTestRunner(OkHttpSpeedProbeClient()),
        )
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

        // 广告过滤全局开关：进程内单一真源，设置页/播放器/中转投屏共用
        val adFilterPreference = AdFilterPreference(
            userDataStore = userDataStore,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        )
        adFilterPreference.start()
        // LocalRelayProxy 是进程级单例：每次 onCreate 都重设 provider（读当前偏好实例），
        // 旋转重建后仍实时指向新创建的 AdFilterPreference
        relayProxy.setAdFilterEnabledProvider { adFilterPreference.enabled.value }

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
        val appUpdateController = (application as TakanashiApplication).appUpdateController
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
