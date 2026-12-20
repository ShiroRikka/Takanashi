package com.github.shirorikka.takanashi.data.update

/**
 * 应用更新版本比较纯函数（稳定通道）。
 *
 * - 版本号形态 `x.y.z`：比较前归一化（去空白与 `v`/`V` 前缀），缺段补零；
 * - 优先比较 Release `build-metadata.json` 的 `versionCode` 与本地 `versionCode`；
 *   远端缺失（null/<=0）或本地未知（<=0）时回退到 `versionName` 的 `x.y.z` 数值比较；
 * - 只有远端严格更高才视为可更新，绝不降级。
 */
object ReleaseVersionPolicy {

    /** 去掉首尾空白与 `v`/`V` 前缀。 */
    fun normalizeVersion(version: String): String = version
        .trim()
        .removePrefix("v")
        .removePrefix("V")
        .trim()

    /**
     * 解析 `x.y.z` 数值段；整串必须只含数字与 `.` 分隔，且至少一段有效数字。
     * 无法解析（空串、`latest-build`、含字母等）返回 null。
     */
    fun parseVersionParts(version: String): List<Int>? {
        val normalized = normalizeVersion(version)
        if (normalized.isEmpty()) return null
        if (!normalized.all { it.isDigit() || it == '.' }) return null
        val segments = normalized.split('.')
        if (segments.any { it.isEmpty() }) return null
        val parts = segments.map { it.toIntOrNull() ?: return null }
        return parts.takeIf { it.isNotEmpty() }
    }

    /**
     * 比较两个版本数值段（缺段补零）：[left] 大于 [right] 返回正数，小于返回负数，相等返回 0。
     * 供本策略与 [SkippedVersionPolicy] 共用。
     */
    internal fun compareVersionParts(left: List<Int>, right: List<Int>): Int {
        val size = maxOf(left.size, right.size)
        for (index in 0 until size) {
            val leftPart = left.getOrElse(index) { 0 }
            val rightPart = right.getOrElse(index) { 0 }
            if (leftPart != rightPart) return leftPart.compareTo(rightPart)
        }
        return 0
    }

    /** 远端 `versionName` 是否严格高于本地 `versionName`（`x.y.z` 数值比较，缺段补零）。 */
    fun isRemoteNewer(localVersion: String, remoteVersion: String): Boolean {
        val local = parseVersionParts(localVersion) ?: return false
        val remote = parseVersionParts(remoteVersion) ?: return false
        return compareVersionParts(remote, local) > 0
    }

    /**
     * 是否存在可升级的新版本。
     *
     * @param remoteVersionCode Release `build-metadata.json` 的 `versionCode`（缺失为 null）
     * @param remoteVersionName Release 的 `versionName`（回退比较用）
     */
    fun shouldUpdate(
        localVersionCode: Long,
        localVersionName: String,
        remoteVersionCode: Long?,
        remoteVersionName: String,
    ): Boolean {
        if (localVersionCode > 0L && remoteVersionCode != null && remoteVersionCode > 0L) {
            return remoteVersionCode > localVersionCode
        }
        return isRemoteNewer(localVersionName, remoteVersionName)
    }
}
