package com.github.shirorikka.takanashi.data.update

/**
 * 应用更新下载计划（纯函数结果）：仅在直连 digest 存在时生成。
 *
 * @property candidateUrls 下载地址候选顺序：镜像优先（gh-proxy.com → gh-proxy.org），
 *   最后回退官方直连 [ReleaseAsset.downloadUrl]
 * @property expectedSha256 下载完成后必须匹配的 SHA-256 小写十六进制
 * @property fileName 清洗后的本地 APK 文件名
 * @property expectedBytes 资产声明的大小（0 表示未知）
 */
data class DownloadPlan(
    val candidateUrls: List<String>,
    val expectedSha256: String,
    val fileName: String,
    val expectedBytes: Long,
)

/**
 * 下载计划与文件名清洗（纯函数）。
 *
 * - 仅当存在合法直连 digest（传入的 `expectedSha256` 或资产自身 `digest`）时才生成计划，
 *   无 digest 时不提供任何下载入口；
 * - 下载地址镜像优先：`gh-proxy.com` → `gh-proxy.org` → 官方直连；
 * - 文件名来自资产名，清洗掉路径分隔符、控制字符与非法字符，限定为安全的 `.apk` 文件名。
 */
object DownloadPlanner {

    /** 本地文件名最大长度（含 `.apk` 后缀）。 */
    const val MAX_FILE_NAME_LENGTH = 128

    /** 资产名无法清洗出有效文件名时的兜底名。 */
    const val FALLBACK_FILE_NAME = "update.apk"

    private val SAFE_FILE_NAME = Regex("^[A-Za-z0-9._-]+$")

    /**
     * 生成下载计划；[expectedSha256] 优先，缺失时回退资产自身的 `digest`。
     * 无合法 SHA-256、下载地址不是 http(s) 或资产名为空时返回 null。
     */
    fun plan(asset: ReleaseAsset, expectedSha256: String?): DownloadPlan? {
        val sha256 = UpdateDigest.parseHex(expectedSha256) ?: asset.sha256 ?: return null
        val downloadUrl = asset.downloadUrl.trim()
        if (!isHttpUrl(downloadUrl)) return null
        val fileName = sanitizeFileName(asset.name)
        return DownloadPlan(
            candidateUrls = candidateUrls(downloadUrl),
            expectedSha256 = sha256,
            fileName = fileName,
            expectedBytes = asset.sizeBytes.coerceAtLeast(0L),
        )
    }

    /** 下载候选地址顺序：镜像优先（gh-proxy.com → gh-proxy.org），最后回退官方直连。 */
    fun candidateUrls(downloadUrl: String): List<String> {
        val official = downloadUrl.trim()
        return buildList {
            AppUpdateChecker.MIRRORS.forEach { mirror -> add(mirror.prefix + official) }
            add(official)
        }
    }

    /**
     * 清洗资产名为安全的本地文件名：
     * - 去掉路径分隔符前的目录部分（`/` 与 `\` 都视为分隔符）；
     * - 控制字符直接丢弃；只保留 `[A-Za-z0-9._-]`，其它字符（空白、非 ASCII 等）替换为 `_`；
     * - 拒绝空名、`.`、`..` 与只由 `.` / `_` 组成的名字；
     * - 不以 `.apk` 结尾时补 `.apk`；
     * - 限定最大长度 [MAX_FILE_NAME_LENGTH]（保留 `.apk` 后缀）。
     */
    fun sanitizeFileName(assetName: String): String {
        val trimmed = assetName.trim()
        val baseName = trimmed.substringAfterLast('/').substringAfterLast('\\')
        val replaced = buildString {
            baseName.forEach { ch ->
                when {
                    ch.isISOControl() -> Unit
                    ch.code in 0x21..0x7e && SAFE_FILE_NAME.matches(ch.toString()) -> append(ch)
                    else -> append('_')
                }
            }
        }
        val cleaned = replaced.takeIf { candidate ->
            candidate.isNotEmpty() &&
                candidate != "." &&
                candidate != ".." &&
                candidate.any { it != '.' && it != '_' }
        } ?: return FALLBACK_FILE_NAME
        val withSuffix = if (cleaned.endsWith(".apk", ignoreCase = true)) cleaned else "$cleaned.apk"
        return if (withSuffix.length <= MAX_FILE_NAME_LENGTH) {
            withSuffix
        } else {
            val stem = withSuffix.dropLast(4).take(MAX_FILE_NAME_LENGTH - 4).trimEnd('.', '_')
            if (stem.isEmpty()) FALLBACK_FILE_NAME else "$stem.apk"
        }
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)
}

/** 应用更新下载文件的位置约定（缓存目录 `app_update/`，临时文件 `.part` 后缀）。 */
object AppUpdateFiles {
    const val DIRECTORY_NAME = "app_update"
    const val PART_SUFFIX = ".part"

    /** 缓存目录下的更新下载目录（不存在时创建）。 */
    fun directory(cacheDir: java.io.File): java.io.File =
        java.io.File(cacheDir, DIRECTORY_NAME).apply { mkdirs() }
}
