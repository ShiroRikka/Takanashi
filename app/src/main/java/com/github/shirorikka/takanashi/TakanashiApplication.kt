package com.github.shirorikka.takanashi

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.github.shirorikka.takanashi.data.cast.JupnpDlnaCastApi
import com.github.shirorikka.takanashi.data.cast.LocalRelayProxy
import com.github.shirorikka.takanashi.data.rule.InstalledRule
import com.github.shirorikka.takanashi.data.rule.RuleStore
import com.github.shirorikka.takanashi.data.rule.SharedPrefsRuleStore
import com.github.shirorikka.takanashi.data.source.ImageHeadersInterceptor
import com.github.shirorikka.takanashi.data.source.OkHttpSourceApi
import com.github.shirorikka.takanashi.data.update.AndroidAppUpdateInstaller
import com.github.shirorikka.takanashi.data.update.AppUpdateChecker
import com.github.shirorikka.takanashi.data.update.SharedPrefsAppUpdateStore
import com.github.shirorikka.takanashi.data.update.WorkManagerAppUpdateDownloader
import com.github.shirorikka.takanashi.data.user.AdFilterPreference
import com.github.shirorikka.takanashi.data.user.SharedPrefsUserDataStore
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.data.user.UserDataStore
import com.github.shirorikka.takanashi.ui.cast.CastController
import com.github.shirorikka.takanashi.ui.rules.shouldShowOnboarding
import com.github.shirorikka.takanashi.ui.settings.loadAppInfo
import com.github.shirorikka.takanashi.ui.update.AppUpdateController
import com.github.shirorikka.takanashi.ui.update.AutoCheckGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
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
 *   下载事件流；`MainActivity` 只负责触发 `start()` / `onColdStart()`。
 *
 * 进程级状态由进程级作用域承载，不随 Activity 销毁取消：页面/功能控制器由 `MainActivity`
 * 用 Activity 可取消的父作用域托管，退出应用时 `MainActivity` 在 `isFinishing` 下先调用
 * [castController] 的 `stop()` 统一停止中转代理、通知并停止 DLNA 控制点与复位投屏状态，
 * 再取消 Activity 父作用域；取消 Activity 作用域不会打断进程级作用域上的停止流程。
 *
 * 同时配置进程级 Coil [ImageLoader]，让所有封面图片请求统一携带浏览器 UA，并对豆瓣图床
 * 附加 Referer（见 [ImageHeadersInterceptor]）。`MainActivity` 只从本类取用进程级依赖，
 * 不再自行构造它们。
 */
class TakanashiApplication : Application(), ImageLoaderFactory {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    /** 进程级协程作用域：承载广告过滤偏好与投屏等进程级状态，不随 Activity 销毁取消。 */
    private val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 进程级用户数据存储（偏好 / 收藏 / 播放记录 / 搜索历史）：takanashi_user。 */
    val userDataStore: UserDataStore by lazy {
        SharedPrefsUserDataStore(getSharedPreferences("takanashi_user", MODE_PRIVATE))
    }

    /** 进程级规则存储（已安装规则与自定义仓库地址）：takanashi_rules。 */
    val ruleStore: RuleStore by lazy {
        SharedPrefsRuleStore(getSharedPreferences("takanashi_rules", MODE_PRIVATE))
    }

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

    /** 进程级中转代理单例：由本类持有并在启动时一次性接线广告过滤开关 provider。 */
    val relayProxy: LocalRelayProxy by lazy { LocalRelayProxy.shared(this) }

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
            store = SharedPrefsAppUpdateStore(
                getSharedPreferences("takanashi_update", MODE_PRIVATE),
            ),
            currentVersionCode = { appInfo.versionCode },
            currentVersionName = { appInfo.versionName },
            isOnboardingInProgress = ::isOnboardingInProgress,
            autoCheckGate = AutoCheckGate.processDefault,
            downloader = WorkManagerAppUpdateDownloader(this),
            installer = AndroidAppUpdateInstaller(this),
        )
    }

    /**
     * 同步读取首启引导是否进行中：无已安装规则且引导尚未完成。
     * 控制器是进程级单例，不能闭包引用 Activity 持有的控制器，因此直接从持久化数据判断。
     */
    private fun isOnboardingInProgress(): Boolean {
        val onboardingCompleted = try {
            val raw = getSharedPreferences("takanashi_user", MODE_PRIVATE)
                .getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
            if (raw.isNullOrBlank()) {
                false
            } else {
                json.decodeFromString(UserData.serializer(), raw).onboardingCompleted
            }
        } catch (_: Exception) {
            false
        }
        val installedCount = try {
            val raw = getSharedPreferences("takanashi_rules", MODE_PRIVATE)
                .getString(SharedPrefsRuleStore.KEY_RULES, null)
            if (raw.isNullOrBlank()) {
                0
            } else {
                json.decodeFromString(ListSerializer(InstalledRule.serializer()), raw)
                    .count { it.id.isNotBlank() && it.name.isNotBlank() && it.api.isNotBlank() }
            }
        } catch (_: Exception) {
            0
        }
        return shouldShowOnboarding(installedCount, onboardingCompleted)
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient {
                OkHttpClient.Builder()
                    .addInterceptor(ImageHeadersInterceptor())
                    .build()
            }
            .build()
}
