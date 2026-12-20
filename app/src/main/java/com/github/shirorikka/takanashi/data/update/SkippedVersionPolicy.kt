package com.github.shirorikka.takanashi.data.update

/**
 * **跳过版本** 判定（纯函数）：自动检查遇到与跳过记录相同的版本不再提示，
 * 出现更高版本时重新提示；手动检查不受跳过版本约束（不调用本判定）。
 */
object SkippedVersionPolicy {

    /**
     * 自动检查是否应抑制对 [remoteVersion] 的提示。
     *
     * 归一化后字符串完全相等视为同一版本；两者都能解析为 `x.y.z` 时，
     * 远端不高于跳过版本即抑制（只有严格更高的版本才重新提示）。
     */
    fun shouldSuppressAutoPrompt(skippedVersion: String?, remoteVersion: String): Boolean {
        val skipped = skippedVersion?.trim()?.takeIf(String::isNotEmpty) ?: return false
        val normalizedSkipped = ReleaseVersionPolicy.normalizeVersion(skipped)
        val normalizedRemote = ReleaseVersionPolicy.normalizeVersion(remoteVersion)
        if (normalizedSkipped.isEmpty()) return false
        if (normalizedSkipped == normalizedRemote) return true
        val skippedParts = ReleaseVersionPolicy.parseVersionParts(normalizedSkipped) ?: return false
        val remoteParts = ReleaseVersionPolicy.parseVersionParts(normalizedRemote) ?: return false
        val size = maxOf(skippedParts.size, remoteParts.size)
        for (index in 0 until size) {
            val skippedPart = skippedParts.getOrElse(index) { 0 }
            val remotePart = remoteParts.getOrElse(index) { 0 }
            if (remotePart != skippedPart) return remotePart < skippedPart
        }
        return true
    }
}
