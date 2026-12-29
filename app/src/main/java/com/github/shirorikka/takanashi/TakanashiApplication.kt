package com.github.shirorikka.takanashi

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.github.shirorikka.takanashi.data.cast.JupnpDlnaCastApi
import com.github.shirorikka.takanashi.data.cast.LocalRelayProxy
import com.github.shirorikka.takanashi.data.rule.RuleStore
import com.github.shirorikka.takanashi.data.rule.SharedPrefsRuleStore
import com.github.shirorikka.takanashi.data.source.ImageHeadersInterceptor
import com.github.shirorikka.takanashi.data.source.OkHttpSourceApi
import com.github.shirorikka.takanashi.data.update.AndroidAppUpdateInstaller
import com.github.shirorikka.takanashi.data.update.AppUpdateChecker
import com.github.shirorikka.takanashi.data.update.CacheDirAppUpdateFilesCleaner
import com.github.shirorikka.takanashi.data.update.SharedPrefsAppUpdateStore
import com.github.shirorikka.takanashi.data.update.WorkManagerAppUpdateDownloader
import com.github.shirorikka.takanashi.data.user.AdFilterPreference
import com.github.shirorikka.takanashi.data.user.SharedPrefsUserDataStore
import com.github.shirorikka.takanashi.data.user.UserDataStore
import com.github.shirorikka.takanashi.ui.cast.CastController
import com.github.shirorikka.takanashi.ui.rules.shouldShowOnboarding
import com.github.shirorikka.takanashi.ui.settings.LocalDataResetter
import com.github.shirorikka.takanashi.ui.settings.loadAppInfo
import com.github.shirorikka.takanashi.ui.update.AppUpdateController
import com.github.shirorikka.takanashi.ui.update.AutoCheckGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient

/**
 * 应用入口与进程级组合根。
 *
 * 持有生命周期与进程一致的进程级状态，Activity 旋转/重建不会重新创建：
 * - 唯一的 [userDataStore]（所有功能共享同一把写锁，并发更新不会互相覆盖）与 [ruleStore]；
 * - 广告过滤全局开关的单一真源 [adFilterPreference]：用进程级作用域创建，[onCreate] 时只启动一次；
 * - 进程级投屏控制器 [castController]：装配进程级 DLNA 控制点与中转代理单例，
 *   中转代理的广告过滤开关读取 provider 在 [onCreate] 时一次性指向 [adFilterPreference]；
 * - 进程级 [appUpdateController]：Activity 重建不会重复构造控制器或重复订阅 WorkManager
 *   下载事件流；`MainActivity` 只负责触发 `start()` / `onColdStart()`；
 * - 进程级 [localDataResetter]：与进程级存储共用同一批 SharedPreferences 实例，由
 *   「我的 → 清除全部本地数据」调用，任一步失败不重启并保留重试能力。
 *
 * 进程级状态由进程级作用域承载，不随 Activity 销毁取消：页面/功能控制器由 `MainActivity`
 * 用 Activity 可取消的父作用域托管，退出应用时 `MainActivity` 在 `isFinishing` 下先调用
 * [castController] 的 `stop()` 统一停止中转代理、通知并停止 DLNA 控制点与复位投屏状态，
 * 再取消 Activity 父作用域；取消 Activity 作用域不会打断进程级作用域上的停止流程。
 *
 * 进程级存储与同步引导判定共用同一份 SharedPreferences 实例和存储层的宽容解码/校验
 * 口径，不再各自打开同名文件或复制规则校验。
 *
 * 同时配置进程级 Coil [ImageLoader]，让所有封面图片请求统一携带浏览器 UA，并对豆瓣图床
 * 附加 Referer（见 [ImageHeadersInterceptor]）。`MainActivity` 只从本类取用进程级依赖，
 * 不再自行构造它们。
 */
class TakanashiApplication : Application(), ImageLoaderFactory {

    /** 进程级协程作用域：承载广告过滤偏好与投屏等进程级状态，不随 Activity 销毁取消。 */
    private val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 用户数据与同步引导判定共用的 SharedPreferences 实例（takanashi_user）。 */
    private val userPrefs by lazy {
        getSharedPreferences(SharedPrefsUserDataStore.PREFS_NAME, MODE_PRIVATE)
    }

    /** 规则存储与同步引导判定共用的 SharedPreferences 实例（takanashi_rules）。 */
    private val rulePrefs by lazy {
        getSharedPreferences(SharedPrefsRuleStore.PREFS_NAME, MODE_PRIVATE)
    }

    /** 应用更新偏好与下载状态共用的 SharedPreferences 实例（takanashi_update）。 */
    private val updatePrefs by lazy {
        getSharedPreferences(SharedPrefsAppUpdateStore.PREFS_NAME, MODE_PRIVATE)
    }

    /** 进程级用户数据存储（偏好 / 收藏 / 播放记录 / 搜索历史）：takanashi_user。 */
    val userDataStore: UserDataStore by lazy { SharedPrefsUserDataStore(userPrefs) }

    /** 进程级规则存储（已安装规则与自定义仓库地址）：takanashi_rules。 */
    val ruleStore: RuleStore by lazy { SharedPrefsRuleStore(rulePrefs) }

    /**
     * 广告过滤全局开关的进程级单一真源：与进程同生命周期，由 [onCreate] 启动一次，
     * 显式注入设置页、播放器与中转代理 provider。
     */
    val adFilterPreference: AdFilterPreference by lazy {
        AdFilterPreference(
            userDataStore = userDataStore,
            scope = processScope,
        )
    }

    /** 进程级中转代理单例：由本类私有持有并在启动时一次性接线广告过滤开关 provider。 */
    private val relayProxy: LocalRelayProxy by lazy { LocalRelayProxy.shared(this) }

    /**
     * 进程级投屏控制器：装配进程级 DLNA 控制点与中转代理单例，Activity 重建不丢失投屏状态。
     */
    val castController: CastController by lazy {
        CastController(
            castApi = JupnpDlnaCastApi.shared(this),
            relayProxy = relayProxy,
            scope = processScope,
        )
    }

    override fun onCreate() {
        super.onCreate()
        // 广告过滤单一真源在进程启动时初始化并读取持久化值，只启动一次；
        // 中转代理是进程级单例：provider 只在这里接线一次，始终指向同一份偏好实例。
        adFilterPreference.start()
        relayProxy.setAdFilterEnabledProvider { adFilterPreference.enabled.value }
    }

    /**
     * 进程级更新控制器（懒加载，整个进程只构造一次）。
     * 自动检查每进程一次由 [AutoCheckGate.processDefault] 保证。
     */
    val appUpdateController: AppUpdateController by lazy {
        val appInfo = loadAppInfo(this)
        AppUpdateController(
            checker = AppUpdateChecker(OkHttpSourceApi()),
            store = SharedPrefsAppUpdateStore(updatePrefs),
            currentVersionCode = { appInfo.versionCode },
            currentVersionName = { appInfo.versionName },
            isOnboardingInProgress = ::isOnboardingInProgress,
            autoCheckGate = AutoCheckGate.processDefault,
            downloader = WorkManagerAppUpdateDownloader(this),
            installer = AndroidAppUpdateInstaller(this),
        )
    }

    /**
     * 进程级「清除全部本地数据」执行器（规格 `docs/specs/local-data-reset.md` §2）：
     * 与进程级存储共用同一批 SharedPreferences 实例；注入进程级 [castController] 的
     * `stop()`、进程级 [appUpdateController] 的取消并等待收尾接缝与 `cacheDir/app_update/` 清理接缝。
     * 不注入图片缓存清理器（图片缓存不在清除范围）。
     */
    val localDataResetter: LocalDataResetter by lazy {
        val updateFilesCleaner = CacheDirAppUpdateFilesCleaner(cacheDir)
        LocalDataResetter(
            userPrefs = userPrefs,
            rulePrefs = rulePrefs,
            updatePrefs = updatePrefs,
            stopCast = { castController.stop() },
            cancelUpdateDownload = { appUpdateController.cancelAndAwaitSettled() },
            clearUpdateFiles = { updateFilesCleaner.clear() },
        )
    }

    /**
     * 同步读取首启引导是否进行中：无已安装规则且引导尚未完成。
     * 控制器是进程级单例，不能闭包引用 Activity 持有的控制器，因此直接从持久化数据判断；
     * 复用与存储相同的 SharedPreferences 实例和宽容解码/校验（含损坏回退默认/空列表），
     * 且不触发迁移写盘。
     */
    private fun isOnboardingInProgress(): Boolean = shouldShowOnboarding(
        installedCount = SharedPrefsRuleStore.installedCount(rulePrefs),
        onboardingCompleted = SharedPrefsUserDataStore.onboardingCompleted(userPrefs),
    )

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient {
                OkHttpClient.Builder()
                    .addInterceptor(ImageHeadersInterceptor())
                    .build()
            }
            .build()
}
