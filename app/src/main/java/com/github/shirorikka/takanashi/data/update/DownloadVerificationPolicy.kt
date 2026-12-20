package com.github.shirorikka.takanashi.data.update

/**
 * 下载大小上限校验与下载完成后的完整性判定（纯函数）。
 *
 * - 资产声明大小或响应总大小超过 [MAX_APK_BYTES] 直接拒绝，避免被恶意/错误资产撑爆存储；
 * - 校验顺序：大小上限 → 期望 digest 合法 → 实际大小与声明大小一致 → SHA-256 匹配；
 * - 期望 digest 缺失或非法时永远不通过（无 digest 不允许安装）。
 */
object DownloadVerificationPolicy {

    /** 安装包大小上限（512 MiB）：正常 APK 远小于此值，仅用于拦截异常/恶意资产。 */
    const val MAX_APK_BYTES: Long = 512L * 1024L * 1024L

    enum class Rejection {
        SizeCapExceeded,
        SizeMismatch,
        Sha256Mismatch,
        MissingDigest,
    }

    sealed interface Result {
        data object Verified : Result

        data class Rejected(val reason: Rejection, val message: String) : Result
    }

    /** 校验资产声明大小；未知（<=0）或未超上限返回 null，超上限返回 [Rejection.SizeCapExceeded]。 */
    fun checkDeclaredSize(declaredBytes: Long, maxBytes: Long = MAX_APK_BYTES): Rejection? =
        if (declaredBytes > maxBytes) Rejection.SizeCapExceeded else null

    /** 校验响应 `Content-Range` 总大小；未知（null）或未超上限返回 null。 */
    fun checkTotalSize(totalBytes: Long?, maxBytes: Long = MAX_APK_BYTES): Rejection? =
        if (totalBytes != null && totalBytes > maxBytes) Rejection.SizeCapExceeded else null

    /**
     * 下载完成后的完整性判定。
     *
     * @param actualSha256 下载文件的 SHA-256（裸十六进制或 `sha256:` 前缀均可）
     * @param expectedSha256 直连 API 给出的期望 SHA-256
     * @param actualBytes 实际下载字节数
     * @param expectedBytes 资产声明大小；null 或 <=0 表示未知，跳过大小一致性检查
     */
    fun verify(
        actualSha256: String?,
        expectedSha256: String?,
        actualBytes: Long,
        expectedBytes: Long?,
        maxBytes: Long = MAX_APK_BYTES,
    ): Result {
        if (expectedBytes != null && expectedBytes > maxBytes) return rejected(Rejection.SizeCapExceeded)
        if (actualBytes > maxBytes) return rejected(Rejection.SizeCapExceeded)
        val expected = UpdateDigest.parseHex(expectedSha256) ?: return rejected(Rejection.MissingDigest)
        if (expectedBytes != null && expectedBytes > 0L && actualBytes != expectedBytes) {
            return rejected(Rejection.SizeMismatch)
        }
        val actual = UpdateDigest.parseHex(actualSha256) ?: return rejected(Rejection.Sha256Mismatch)
        if (actual != expected) return rejected(Rejection.Sha256Mismatch)
        return Result.Verified
    }

    /** 拒绝原因对应的用户可读文案。 */
    fun messageFor(reason: Rejection): String = when (reason) {
        Rejection.SizeCapExceeded -> "安装包超过大小上限"
        Rejection.SizeMismatch -> "安装包大小与预期不一致"
        Rejection.Sha256Mismatch -> "安装包完整性校验失败"
        Rejection.MissingDigest -> "缺少校验信息，无法验证安装包"
    }

    private fun rejected(reason: Rejection): Result.Rejected = Result.Rejected(
        reason = reason,
        message = messageFor(reason),
    )
}
