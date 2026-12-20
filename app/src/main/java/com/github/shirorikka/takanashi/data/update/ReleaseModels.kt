package com.github.shirorikka.takanashi.data.update

/** SHA-256 摘要格式判定与归一化（纯函数）。 */
object UpdateDigest {

    private val HEX_PATTERN = Regex("^[0-9a-fA-F]{64}$")

    /** 是否为 64 位十六进制 SHA-256（忽略首尾空白与大小写）。 */
    fun isValidSha256(value: String?): Boolean = value != null && HEX_PATTERN.matches(value.trim())

    /**
     * 解析 SHA-256 值：接受裸 64 位十六进制，或 `sha256:<hex>` 前缀形态（忽略大小写）。
     * 非法时返回 null；合法时返回小写十六进制。
     */
    fun parseHex(value: String?): String? {
        if (value == null) return null
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        val body = if (trimmed.startsWith("sha256:", ignoreCase = true)) {
            trimmed.substring("sha256:".length).trim()
        } else {
            trimmed
        }
        if (!HEX_PATTERN.matches(body)) return null
        return body.lowercase()
    }
}

/** Release 中的一个资产（APK、`build-metadata.json`、`checksums.txt` 等）。 */
data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long = 0L,
    val contentType: String = "",
    val digest: String? = null,
) {
    val isApk: Boolean
        get() = name.endsWith(".apk", ignoreCase = true) ||
            contentType.equals("application/vnd.android.package-archive", ignoreCase = true)

    val isBuildMetadata: Boolean
        get() = name.equals("build-metadata.json", ignoreCase = true) ||
            name.endsWith("-build-metadata.json", ignoreCase = true)

    val isChecksumsFile: Boolean
        get() = name.equals("checksums.txt", ignoreCase = true) ||
            name.endsWith("-checksums.txt", ignoreCase = true)

    /** 从 `digest` 字段解析出的 SHA-256 小写十六进制；缺失或非法为 null。 */
    val sha256: String?
        get() = UpdateDigest.parseHex(digest)
}

/** `build-metadata.json` 中记录的单个构建产物校验信息。 */
data class ReleaseBuildArtifact(
    val name: String,
    val sha256: String,
    val sizeBytes: Long = 0L,
)

/** Release 资产 `build-metadata.json` 的解析结果。 */
data class ReleaseBuildMetadata(
    val schemaVersion: Int = 1,
    val versionCode: Long? = null,
    val versionName: String = "",
    val tag: String = "",
    val commit: String = "",
    val workflowRunId: String = "",
    val workflowRunNumber: String = "",
    val workflowRunUrl: String = "",
    val builtAt: String? = null,
    val apkName: String? = null,
    val apkSha256: String? = null,
    val artifacts: List<ReleaseBuildArtifact> = emptyList(),
)

/** 一个 GitHub Release 的解析结果（仅非 draft、非 prerelease）。 */
data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseNotes: String,
    val publishedAt: String?,
    val htmlUrl: String,
    val assets: List<ReleaseAsset>,
    val buildMetadata: ReleaseBuildMetadata? = null,
)
