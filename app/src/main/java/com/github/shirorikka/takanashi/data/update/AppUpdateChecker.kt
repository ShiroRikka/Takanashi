package com.github.shirorikka.takanashi.data.update

import com.github.shirorikka.takanashi.data.source.HttpStatusException
import com.github.shirorikka.takanashi.data.source.SourceApi
import kotlinx.coroutines.CancellationException

/** 「已是最新」的两种原因。 */
enum class UpToDateReason {
    /** `releases/latest` 返回 404：尚无任何正式 Release。 */
    NoRelease,

    /** 最新正式 Release 不高于当前版本。 */
    AlreadyLatest,
}

/** 检查失败的原因，供上层区分提示文案与静默策略。 */
enum class AppUpdateFailureReason {
    /** 直连与镜像链全部失败（网络/HTTP 错误）。 */
    Network,

    /** 直连失败，只有镜像返回了版本信息；镜像不参与信任，按失败处理。 */
    MirrorOnly,

    /** 响应不是合法 Release JSON，或为 draft / prerelease。 */
    InvalidResponse,

    /** 新版本 Release 没有可安装的 APK 资产。 */
    NoApkAsset,

    /** 直连 API 未返回合法 `sha256:<hex>` digest。 */
    MissingDigest,
}

/** 更新检查结果。 */
sealed interface AppUpdateCheckResult {
    /** 供「我的」页与弹窗直接展示的文案。 */
    val message: String

    data class UpToDate(val reason: UpToDateReason) : AppUpdateCheckResult {
        override val message: String
            get() = when (reason) {
                UpToDateReason.NoRelease -> AppUpdateChecker.MESSAGE_NO_RELEASE
                UpToDateReason.AlreadyLatest -> AppUpdateChecker.MESSAGE_UP_TO_DATE
            }
    }

    data class UpdateAvailable(
        val release: ReleaseInfo,
        val asset: ReleaseAsset,
        val expectedSha256: String,
    ) : AppUpdateCheckResult {
        override val message: String get() = "发现新版本 v${release.versionName}"
    }

    /**
     * 检查失败。按失败原因可能携带已解析的 [release]（例如镜像提示的版本、
     * 无 APK 资产的新版本、缺 digest 的新版本），供上层展示说明。
     */
    data class Failure(
        val reason: AppUpdateFailureReason,
        val release: ReleaseInfo? = null,
        val cause: Throwable? = null,
    ) : AppUpdateCheckResult {
        override val message: String
            get() = when (reason) {
                AppUpdateFailureReason.NoApkAsset -> AppUpdateChecker.MESSAGE_NO_APK
                AppUpdateFailureReason.MissingDigest,
                AppUpdateFailureReason.MirrorOnly,
                -> AppUpdateChecker.MESSAGE_UNVERIFIABLE
                AppUpdateFailureReason.Network -> AppUpdateChecker.MESSAGE_NETWORK_FAILURE
                AppUpdateFailureReason.InvalidResponse -> AppUpdateChecker.MESSAGE_INVALID_RESPONSE
            }
    }
}

/**
 * 更新检查接缝：控制器（#108）依赖此接口，测试可注入脚本化替身；
 * 生产实现为 [AppUpdateChecker]。
 */
fun interface AppUpdateCheck {
    suspend fun check(currentVersionCode: Long, currentVersionName: String): AppUpdateCheckResult
}

/**
 * 应用更新检查器（稳定通道）。
 *
 * 通过现有网络接缝 [SourceApi] 请求 `ShiroRikka/Takanashi` 的 `releases/latest`：
 * - 直连优先；直连成功不再尝试镜像；
 * - 直连失败时按固定镜像链 `gh-proxy.org → tvv.tw` 顺序回退，最后再重试一次直连；
 * - `releases/latest` 直连 404 视为「暂无正式版本，已是最新」，不当作错误；
 * - 只接受非 draft、非 prerelease 的 Release；
 * - 镜像返回的资产链接必须是官方
 *   `https://github.com/ShiroRikka/Takanashi/releases/download/<tag>/<asset>` 形态，否则丢弃；
 * - digest 只认直连 API 返回的 `digest` 字段；直连拿不到 digest 或只有镜像可达时检查按失败处理；
 * - 版本比较优先用 Release `build-metadata.json` 的 `versionCode`，缺失时回退 `versionName`。
 */
class AppUpdateChecker(
    private val sourceApi: SourceApi,
) : AppUpdateCheck {

    /** 检查是否存在可升级的新版本。 */
    override suspend fun check(currentVersionCode: Long, currentVersionName: String): AppUpdateCheckResult {
        var lastFailure: Exception? = null
        for (candidate in candidateUrls()) {
            when (val outcome = fetchCandidate(candidate.url)) {
                is CandidateOutcome.Ok -> {
                    if (candidate.direct) {
                        return checkDirect(outcome.raw, currentVersionCode, currentVersionName)
                    }
                    val parsed = ReleaseJsonParser.parseRelease(outcome.raw) ?: continue
                    return AppUpdateCheckResult.Failure(
                        reason = AppUpdateFailureReason.MirrorOnly,
                        release = officializeMirrorRelease(parsed),
                    )
                }
                is CandidateOutcome.NotFound -> {
                    // 直连 404 表示尚无任何正式 Release；镜像 404 则继续回退。
                    if (candidate.direct) return AppUpdateCheckResult.UpToDate(UpToDateReason.NoRelease)
                }
                is CandidateOutcome.Failed -> lastFailure = outcome.cause
            }
        }
        return AppUpdateCheckResult.Failure(
            reason = AppUpdateFailureReason.Network,
            cause = lastFailure,
        )
    }

    private data class Candidate(val url: String, val direct: Boolean)

    /**
     * 候选请求顺序：直连优先；直连失败后按固定镜像链 `gh-proxy.org → tvv.tw` 回退，
     * 最后再重试一次直连。
     */
    private fun candidateUrls(): List<Candidate> = buildList {
        add(Candidate(RELEASES_LATEST_URL, direct = true))
        MIRRORS.forEach { add(Candidate(it.prefix + RELEASES_LATEST_URL, direct = false)) }
        add(Candidate(RELEASES_LATEST_URL, direct = true))
    }

    private sealed interface CandidateOutcome {
        data class Ok(val raw: String) : CandidateOutcome
        data object NotFound : CandidateOutcome
        data class Failed(val cause: Exception?) : CandidateOutcome
    }

    private suspend fun fetchCandidate(url: String): CandidateOutcome = try {
        CandidateOutcome.Ok(sourceApi.fetch(url))
    } catch (cause: CancellationException) {
        throw cause
    } catch (cause: HttpStatusException) {
        if (cause.code == 404) CandidateOutcome.NotFound else CandidateOutcome.Failed(cause)
    } catch (cause: Exception) {
        CandidateOutcome.Failed(cause)
    }

    private suspend fun checkDirect(
        raw: String,
        currentVersionCode: Long,
        currentVersionName: String,
    ): AppUpdateCheckResult {
        val release = ReleaseJsonParser.parseRelease(raw)
            ?: return AppUpdateCheckResult.Failure(AppUpdateFailureReason.InvalidResponse)
        val metadata = fetchBuildMetadata(release)
        val shouldUpdate = ReleaseVersionPolicy.shouldUpdate(
            localVersionCode = currentVersionCode,
            localVersionName = currentVersionName,
            remoteVersionCode = metadata?.versionCode,
            remoteVersionName = release.versionName,
        )
        if (!shouldUpdate) {
            return AppUpdateCheckResult.UpToDate(UpToDateReason.AlreadyLatest)
        }
        val asset = UpdateAssetPolicy.selectPreferredApk(release.assets)
            ?: return AppUpdateCheckResult.Failure(
                reason = AppUpdateFailureReason.NoApkAsset,
                release = release.copy(buildMetadata = metadata),
            )
        // digest 只认直连 API 的 digest 字段；缺失或非法即失败，不信任 metadata 兜底。
        val expectedSha256 = asset.sha256
            ?: return AppUpdateCheckResult.Failure(
                reason = AppUpdateFailureReason.MissingDigest,
                release = release.copy(buildMetadata = metadata),
            )
        return AppUpdateCheckResult.UpdateAvailable(
            release = release.copy(buildMetadata = metadata),
            asset = asset,
            expectedSha256 = expectedSha256,
        )
    }

    private suspend fun fetchBuildMetadata(release: ReleaseInfo): ReleaseBuildMetadata? {
        val asset = release.assets.firstOrNull { it.isBuildMetadata } ?: return null
        val url = asset.downloadUrl.trim()
        if (url.isEmpty()) return null
        val raw = try {
            sourceApi.fetch(url)
        } catch (cause: CancellationException) {
            throw cause
        } catch (_: Exception) {
            return null
        }
        return ReleaseJsonParser.parseBuildMetadata(raw)
    }

    /**
     * 镜像 Release 只能提示版本：资产下载链接必须严格等于官方下载地址形态，
     * 否则丢弃；digest 与 build-metadata 一律清除（镜像不参与信任）。
     */
    private fun officializeMirrorRelease(release: ReleaseInfo): ReleaseInfo {
        val tag = release.tagName
        val tagValid = TAG_PATTERN.matches(tag)
        val assets = if (!tagValid) {
            emptyList()
        } else {
            release.assets.mapNotNull { asset ->
                if (!isValidAssetName(asset.name)) return@mapNotNull null
                if (asset.downloadUrl != officialDownloadUrl(tag, asset.name)) return@mapNotNull null
                asset.copy(digest = null)
            }
        }
        return release.copy(
            htmlUrl = if (tagValid) "https://github.com/$REPOSITORY/releases/tag/$tag" else "",
            assets = assets,
            buildMetadata = null,
        )
    }

    private fun officialDownloadUrl(tag: String, assetName: String): String =
        "https://github.com/$REPOSITORY/releases/download/$tag/$assetName"

    private fun isValidAssetName(name: String): Boolean =
        name.isNotBlank() &&
            name != "." &&
            name != ".." &&
            name.none { it == '/' || it == '\\' || it.isISOControl() }

    companion object {
        const val REPOSITORY = "ShiroRikka/Takanashi"
        const val RELEASES_LATEST_URL = "https://api.github.com/repos/$REPOSITORY/releases/latest"

        const val MESSAGE_NO_RELEASE = "暂无正式版本，已是最新"
        const val MESSAGE_UP_TO_DATE = "已是最新版本"
        const val MESSAGE_NO_APK = "该版本暂无安装包"
        const val MESSAGE_UNVERIFIABLE = "当前网络无法应用内更新"
        const val MESSAGE_NETWORK_FAILURE = "检查更新失败，请检查网络"
        const val MESSAGE_INVALID_RESPONSE = "检查更新失败"

        private val TAG_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._+-]*$")

        /**
         * 镜像链（仅传输加速，不参与信任）：直连失败后按此顺序回退。
         * 检查更新 API 与下载共用同一列表：`gh-proxy.org` 与 `tvv.tw` 都能代理 API；
         * `gh-proxy.com` 与 `gh-proxy.org` 同站已去重。
         */
        val MIRRORS: List<Mirror> = listOf(
            Mirror("gh-proxy.org", "https://gh-proxy.org/"),
            Mirror("tvv.tw", "https://tvv.tw/"),
        )
    }

    data class Mirror(val name: String, val prefix: String)
}
