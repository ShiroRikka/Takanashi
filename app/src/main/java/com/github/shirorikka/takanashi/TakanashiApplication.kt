package com.github.shirorikka.takanashi

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.github.shirorikka.takanashi.data.rule.InstalledRule
import com.github.shirorikka.takanashi.data.rule.SharedPrefsRuleStore
import com.github.shirorikka.takanashi.data.source.ImageHeadersInterceptor
import com.github.shirorikka.takanashi.data.source.OkHttpSourceApi
import com.github.shirorikka.takanashi.data.update.AndroidAppUpdateInstaller
import com.github.shirorikka.takanashi.data.update.AppUpdateChecker
import com.github.shirorikka.takanashi.data.update.SharedPrefsAppUpdateStore
import com.github.shirorikka.takanashi.data.update.WorkManagerAppUpdateDownloader
import com.github.shirorikka.takanashi.data.user.SharedPrefsUserDataStore
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.ui.rules.shouldShowOnboarding
import com.github.shirorikka.takanashi.ui.settings.loadAppInfo
import com.github.shirorikka.takanashi.ui.update.AppUpdateController
import com.github.shirorikka.takanashi.ui.update.AutoCheckGate
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/**
 * 应用入口：配置进程级 Coil [ImageLoader]，让所有封面图片请求统一携带
 * 浏览器 UA，并对豆瓣图床附加 Referer（见 [ImageHeadersInterceptor]）。
 *
 * 同时持有进程级 [AppUpdateController]：Activity 旋转/重建不会重复构造控制器或
 * 重复订阅 WorkManager 下载事件流；`MainActivity` 只负责触发 `start()` / `onColdStart()`。
 */
class TakanashiApplication : Application(), ImageLoaderFactory {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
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
