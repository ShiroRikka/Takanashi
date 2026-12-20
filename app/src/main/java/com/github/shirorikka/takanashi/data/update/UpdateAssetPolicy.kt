package com.github.shirorikka.takanashi.data.update

/**
 * 更新包选择与校验期望值解析（纯函数）。
 *
 * - 选包：只在 APK 资产中选；优先 universal/通用包，其次 arm64，再次其它架构；
 *   同档按大小从大到小（大小次级排序），仍并列取原列表靠前者；
 * - [resolveExpectedSha256]：asset 自身 `digest` 优先，缺失时回退到 Release
 *   `build-metadata.json` 中同名 artifact 的 `sha256`，再回退到 metadata 的 `apkSha256`。
 */
object UpdateAssetPolicy {

    /** 选出最合适的 APK 资产；没有 APK 时返回 null。 */
    fun selectPreferredApk(assets: List<ReleaseAsset>): ReleaseAsset? = assets
        .filter { it.isApk }
        .sortedWith(
            compareBy<ReleaseAsset> { tier(it.name) }
                .thenByDescending { it.sizeBytes },
        )
        .firstOrNull()

    private fun tier(name: String): Int {
        val lowercase = name.lowercase()
        return when {
            "arm64" in lowercase -> 1
            "universal" in lowercase -> 0
            "x86" in lowercase -> 2
            else -> 0
        }
    }

    /**
     * 解析下载完成后应校验的 SHA-256 小写十六进制。
     *
     * 注意：[AppUpdateChecker] 出于信任边界考虑**故意不调用**本方法，只使用直连 GitHub API
     * 返回的 `digest` 字段；来自镜像 / Release 资产的 `build-metadata.json` 回退值不可作为
     * 下载依据。本方法保留给需要离线解析构建元数据的场景。
     *
     * @param buildMetadata Release 的 `build-metadata.json` 解析结果（可为 null）
     */
    fun resolveExpectedSha256(asset: ReleaseAsset, buildMetadata: ReleaseBuildMetadata?): String? {
        asset.sha256?.let { return it }
        if (buildMetadata == null) return null
        buildMetadata.artifacts
            .firstOrNull { it.name.equals(asset.name, ignoreCase = true) }
            ?.let { artifact -> UpdateDigest.parseHex(artifact.sha256) }
            ?.let { return it }
        return UpdateDigest.parseHex(buildMetadata.apkSha256)
    }
}
