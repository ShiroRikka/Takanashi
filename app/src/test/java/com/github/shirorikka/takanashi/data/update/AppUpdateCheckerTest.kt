package com.github.shirorikka.takanashi.data.update

import com.github.shirorikka.takanashi.data.source.HttpStatusException
import com.github.shirorikka.takanashi.data.source.ScriptedSourceApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {

    private val api = AppUpdateChecker.RELEASES_LATEST_URL
    private val tvvTw = "https://tvv.tw/$api"
    private val proxyOrg = "https://gh-proxy.org/$api"
    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val apkUrl = officialApkUrl("v1.0.0")
    private val metadataUrl = officialMetadataUrl("v1.0.0")

    private fun officialApkUrl(tag: String = "v1.0.0", name: String = "Takanashi-${tag.removePrefix("v")}.apk") =
        "https://github.com/ShiroRikka/Takanashi/releases/download/$tag/$name"

    private fun officialMetadataUrl(tag: String = "v1.0.0") =
        "https://github.com/ShiroRikka/Takanashi/releases/download/$tag/build-metadata.json"

    private fun assetJson(
        name: String,
        url: String,
        size: Long = 100L,
        contentType: String = "application/octet-stream",
        digest: String? = null,
    ): String = buildString {
        append("""{"name":"$name","browser_download_url":"$url","size":$size,"content_type":"$contentType"""")
        if (digest != null) append(""","digest":"$digest"""")
        append("}")
    }

    private fun releaseJson(
        tag: String = "v1.0.0",
        draft: Boolean = false,
        prerelease: Boolean = false,
        body: String = "## 更新内容\n- 修复问题",
        assets: List<String> = listOf(
            assetJson(
                name = "Takanashi-${tag.removePrefix("v")}.apk",
                url = officialApkUrl(tag),
                size = 12345678L,
                contentType = "application/vnd.android.package-archive",
                digest = "sha256:$sha",
            ),
            assetJson(
                name = "build-metadata.json",
                url = officialMetadataUrl(tag),
                size = 256L,
                contentType = "application/json",
            ),
        ),
    ): String = buildString {
        append("{")
        append(""""tag_name":"$tag",""")
        append(""""draft":$draft,""")
        append(""""prerelease":$prerelease,""")
        append(""""html_url":"https://github.com/ShiroRikka/Takanashi/releases/tag/$tag",""")
        append(""""published_at":"2026-12-20T00:00:00Z",""")
        append(""""body":${kotlinx.serialization.json.JsonPrimitive(body)},""")
        append(""""assets":[${assets.joinToString(",")}]""")
        append("}")
    }

    private val metadataJson = """{"versionCode":2,"versionName":"1.0.0","sha256":"$sha"}"""

    private fun checker(source: ScriptedSourceApi) = AppUpdateChecker(source)

    @Test
    fun mirrorListIsGhProxyOrgThenTvvTwSharedByApiAndDownload() {
        assertEquals(
            listOf(
                AppUpdateChecker.Mirror("gh-proxy.org", "https://gh-proxy.org/"),
                AppUpdateChecker.Mirror("tvv.tw", "https://tvv.tw/"),
            ),
            AppUpdateChecker.MIRRORS,
        )
    }

    @Test
    fun directSuccessDoesNotTryMirrorsAndReturnsUpdateAvailable() = runTest {
        val source = ScriptedSourceApi(
            responses = mapOf(api to releaseJson(), metadataUrl to metadataJson),
        )
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")

        val available = result as AppUpdateCheckResult.UpdateAvailable
        assertEquals("v1.0.0", available.release.tagName)
        assertEquals("1.0.0", available.release.versionName)
        assertEquals("Takanashi-1.0.0.apk", available.asset.name)
        assertEquals("sha256:$sha", available.asset.digest)
        assertEquals(sha, available.expectedSha256)
        assertEquals(2L, available.release.buildMetadata?.versionCode)
        assertEquals(listOf(api, metadataUrl), source.fetchedUrls)
    }

    @Test
    fun directUpToDateWhenLatestReleaseIsNotNewer() = runTest {
        val source = ScriptedSourceApi(
            responses = mapOf(api to releaseJson(), metadataUrl to metadataJson),
        )
        val result = checker(source).check(currentVersionCode = 2L, currentVersionName = "1.0.0")
        assertEquals(
            AppUpdateCheckResult.UpToDate(UpToDateReason.AlreadyLatest),
            result,
        )
        assertEquals(listOf(api, metadataUrl), source.fetchedUrls)
    }

    @Test
    fun mirrorWithUnparseableJsonFallsThroughToNextMirror() = runTest {
        val source = ScriptedSourceApi(
            responses = mapOf(proxyOrg to "not json", tvvTw to releaseJson()),
            failures = mapOf(api to IllegalStateException("direct down")),
        )
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        val failure = result as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.MirrorOnly, failure.reason)
        assertEquals(listOf(api, proxyOrg, tvvTw), source.fetchedUrls)
    }

    @Test
    fun mirrorHigherVersionStillFailsAndDoesNotFetchBuildMetadata() = runTest {
        val source = ScriptedSourceApi(
            responses = mapOf(proxyOrg to releaseJson(tag = "v9.9.9")),
            failures = mapOf(api to IllegalStateException("direct down")),
        )
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        val failure = result as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.MirrorOnly, failure.reason)
        assertEquals("v9.9.9", failure.release?.tagName)
        assertNull(failure.release?.buildMetadata)
        assertEquals(listOf(api, proxyOrg), source.fetchedUrls)
    }

    @Test
    fun mirrorAssetLinkWithTrailingSlashOrOtherRepoIsDiscarded() = runTest {
        val wrongRepo = releaseJson(
            assets = listOf(
                assetJson(
                    name = "Takanashi-1.0.0.apk",
                    url = "https://github.com/ShiroRikka/OtherRepo/releases/download/v1.0.0/Takanashi-1.0.0.apk",
                ),
                assetJson(
                    name = "Takanashi-1.0.0.apk",
                    url = "$apkUrl?token=abc",
                ),
            ),
        )
        val source = ScriptedSourceApi(
            responses = mapOf(proxyOrg to wrongRepo),
            failures = mapOf(api to IllegalStateException("direct down")),
        )
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        val failure = result as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.MirrorOnly, failure.reason)
        assertTrue(failure.release!!.assets.none { it.isApk })
    }

    @Test
    fun directFailureFallsBackToGhProxyOrgThenTvvTwInOrder() = runTest {
        val source = ScriptedSourceApi(
            responses = mapOf(tvvTw to releaseJson()),
            failures = mapOf(
                api to IllegalStateException("direct down"),
                proxyOrg to IllegalStateException("org down"),
            ),
        )
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")

        // 只有镜像可达：检查按失败处理（digest 不可信）
        val failure = result as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.MirrorOnly, failure.reason)
        assertEquals("v1.0.0", failure.release?.tagName)
        assertEquals(listOf(api, proxyOrg, tvvTw), source.fetchedUrls)
    }

    @Test
    fun mirrorSuccessWithOfficialAssetLinksStillFailsBecauseDigestNotTrusted() = runTest {
        val source = ScriptedSourceApi(
            responses = mapOf(proxyOrg to releaseJson()),
            failures = mapOf(api to IllegalStateException("direct down")),
        )
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        val failure = result as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.MirrorOnly, failure.reason)
        assertEquals(listOf(api, proxyOrg), source.fetchedUrls)
        // 镜像返回的 digest 不可信，必须清空；官方链接形态的资产保留
        val apk = failure.release!!.assets.first { it.isApk }
        assertEquals(apkUrl, apk.downloadUrl)
        assertNull(apk.digest)
        assertNull(failure.release!!.buildMetadata)
    }

    @Test
    fun mirrorReturnedNonOfficialAssetLinksAreDiscarded() = runTest {
        val forged = releaseJson(
            assets = listOf(
                assetJson(
                    name = "Takanashi-1.0.0.apk",
                    url = "https://evil.example.test/Takanashi-1.0.0.apk",
                    digest = "sha256:$sha",
                ),
                assetJson(
                    name = "build-metadata.json",
                    url = officialMetadataUrl(),
                ),
            ),
        )
        val source = ScriptedSourceApi(
            responses = mapOf(proxyOrg to forged),
            failures = mapOf(api to IllegalStateException("direct down")),
        )
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        val failure = result as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.MirrorOnly, failure.reason)
        assertEquals(listOf(api, proxyOrg), source.fetchedUrls)
        assertTrue(failure.release!!.assets.none { it.isApk })
        assertEquals(listOf("build-metadata.json"), failure.release!!.assets.map { it.name })
    }

    @Test
    fun latestRelease404IsTreatedAsUpToDateWithoutTryingMirrors() = runTest {
        val source = ScriptedSourceApi(
            responses = emptyMap(),
            failures = mapOf(api to HttpStatusException(404, api)),
        )
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        assertEquals(
            AppUpdateCheckResult.UpToDate(UpToDateReason.NoRelease),
            result,
        )
        assertEquals("暂无正式版本，已是最新", result.message)
        assertEquals(listOf(api), source.fetchedUrls)
    }

    @Test
    fun directReleaseWithoutDigestFailsEvenIfAssetIsPresent() = runTest {
        val noDigest = releaseJson(
            assets = listOf(
                assetJson(
                    name = "Takanashi-1.0.0.apk",
                    url = apkUrl,
                    size = 12345678L,
                    contentType = "application/vnd.android.package-archive",
                    digest = null,
                ),
                assetJson(name = "build-metadata.json", url = metadataUrl),
            ),
        )
        val source = ScriptedSourceApi(
            responses = mapOf(api to noDigest, metadataUrl to metadataJson),
        )
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        val failure = result as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.MissingDigest, failure.reason)
        assertEquals("v1.0.0", failure.release?.tagName)
        assertEquals(listOf(api, metadataUrl), source.fetchedUrls)
    }

    @Test
    fun directReleaseWithMalformedDigestFails() = runTest {
        val badDigest = releaseJson(
            assets = listOf(
                assetJson(
                    name = "Takanashi-1.0.0.apk",
                    url = apkUrl,
                    digest = "sha256:not-a-sha",
                ),
            ),
        )
        val source = ScriptedSourceApi(responses = mapOf(api to badDigest))
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        val failure = result as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.MissingDigest, failure.reason)
    }

    @Test
    fun directReleaseWithoutApkAssetIsRejectedAsNoApkAsset() = runTest {
        val noApk = releaseJson(
            assets = listOf(
                assetJson(
                    name = "checksums.txt",
                    url = "https://github.com/ShiroRikka/Takanashi/releases/download/v1.0.0/checksums.txt",
                ),
            ),
        )
        val source = ScriptedSourceApi(responses = mapOf(api to noApk))
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        val failure = result as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.NoApkAsset, failure.reason)
        assertEquals("v1.0.0", failure.release?.tagName)
        assertEquals("该版本暂无安装包", failure.message)
        assertEquals(listOf(api), source.fetchedUrls)
    }

    @Test
    fun draftOrPrereleasePayloadIsRejectedAsInvalidResponse() = runTest {
        val source = ScriptedSourceApi(responses = mapOf(api to releaseJson(prerelease = true)))
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        val failure = result as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.InvalidResponse, failure.reason)
        assertEquals(listOf(api), source.fetchedUrls)
    }

    @Test
    fun wholeChainFailureReportsFailureAfterTryingDirectThenMirrorsThenDirectFallback() = runTest {
        val source = ScriptedSourceApi(
            responses = emptyMap(),
            failures = mapOf(
                api to IllegalStateException("direct"),
                proxyOrg to IllegalStateException("org"),
                tvvTw to IllegalStateException("tvv"),
            ),
        )
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        val failure = result as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.Network, failure.reason)
        assertEquals(listOf(api, proxyOrg, tvvTw, api), source.fetchedUrls)
    }

    @Test
    fun finalDirectFallbackAfterMirrorsIsTrustedAndRetainsDigest() = runTest {
        // 首次直连超时、镜像均失败、最终回退直连成功：直连响应受信任且保留 digest
        var directAttempts = 0
        val scripted = ScriptedSourceApi(
            responses = mapOf(api to releaseJson(), metadataUrl to metadataJson),
            failures = mapOf(
                proxyOrg to IllegalStateException("org"),
                tvvTw to IllegalStateException("tvv"),
            ),
        )
        val requested = mutableListOf<String>()
        val source = object : com.github.shirorikka.takanashi.data.source.SourceApi {
            override suspend fun fetch(url: String): String {
                requested += url
                if (url == api && directAttempts++ == 0) {
                    throw IllegalStateException("direct transient")
                }
                return scripted.fetch(url)
            }
        }
        val result = AppUpdateChecker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        val available = result as AppUpdateCheckResult.UpdateAvailable
        assertEquals(sha, available.expectedSha256)
        assertEquals(
            listOf(api, proxyOrg, tvvTw, api, metadataUrl),
            requested,
        )
    }

    @Test
    fun mirrorNotFoundIsFailureAfterTryingBothMirrorsAndFinalDirectFallback() = runTest {
        val source = ScriptedSourceApi(
            responses = emptyMap(),
            failures = mapOf(
                api to IllegalStateException("direct down"),
                proxyOrg to HttpStatusException(404, proxyOrg),
                tvvTw to HttpStatusException(404, tvvTw),
            ),
        )
        val result = checker(source).check(currentVersionCode = 1L, currentVersionName = "0.9.0")
        assertTrue(result is AppUpdateCheckResult.Failure)
        assertEquals(listOf(api, proxyOrg, tvvTw, api), source.fetchedUrls)
    }

    @Test
    fun versionNameFallbackWhenMetadataUnavailable() = runTest {
        val source = ScriptedSourceApi(
            responses = mapOf(api to releaseJson()),
            failures = mapOf(metadataUrl to IllegalStateException("metadata down")),
        )
        val result = checker(source).check(currentVersionCode = 2L, currentVersionName = "0.9.0")
        val available = result as AppUpdateCheckResult.UpdateAvailable
        assertEquals("1.0.0", available.release.versionName)
        assertNull(available.release.buildMetadata)
        assertEquals(listOf(api, metadataUrl), source.fetchedUrls)
    }

    @Test
    fun versionNameFallbackWhenReleaseHasNoBuildMetadataAsset() = runTest {
        val stripped = releaseJson(
            assets = listOf(
                assetJson(
                    name = "Takanashi-1.0.0.apk",
                    url = apkUrl,
                    size = 12345678L,
                    contentType = "application/vnd.android.package-archive",
                    digest = "sha256:$sha",
                ),
            ),
        )
        val source = ScriptedSourceApi(responses = mapOf(api to stripped))
        val result = checker(source).check(currentVersionCode = 2L, currentVersionName = "0.9.0")
        val available = result as AppUpdateCheckResult.UpdateAvailable
        assertEquals(listOf(api), source.fetchedUrls)
        assertNull(available.release.buildMetadata)
    }

    @Test
    fun versionCodeComparisonTakesPriorityOverHigherVersionName() = runTest {
        val source = ScriptedSourceApi(
            responses = mapOf(
                api to releaseJson(tag = "v9.9.9"),
                officialMetadataUrl("v9.9.9") to """{"versionCode":2,"versionName":"9.9.9"}""",
            ),
        )
        // 本地 versionCode 已等于远端 2，即便 versionName 更高也不算可更新
        val result = checker(source).check(currentVersionCode = 2L, currentVersionName = "1.0.0")
        assertEquals(
            AppUpdateCheckResult.UpToDate(UpToDateReason.AlreadyLatest),
            result,
        )
    }
}
