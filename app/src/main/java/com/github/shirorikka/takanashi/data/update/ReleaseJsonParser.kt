package com.github.shirorikka.takanashi.data.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * GitHub Release JSON 与 `build-metadata.json` 的解析（纯函数）。
 *
 * - 只接受非 draft、非 prerelease、带非空 `tag_name` 的 Release；
 * - 资产提取保留 `digest` 字段原文（只信任直连 API 的 digest 由检查器把关）；
 * - `build-metadata.json` 解析兼容扁平与 GitHub 风格字段名（`commit`/`gitCommitSha` 等）。
 */
object ReleaseJsonParser {

    private val json = Json { ignoreUnknownKeys = true }

    /** 解析 `releases/latest` 响应；非法 JSON、draft、prerelease、缺 tag 返回 null。 */
    fun parseRelease(raw: String): ReleaseInfo? {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        if (boolean(root["draft"]) == true) return null
        if (boolean(root["prerelease"]) == true) return null
        val tagName = string(root["tag_name"])?.trim().orEmpty()
        if (tagName.isEmpty()) return null
        val versionName = ReleaseVersionPolicy.normalizeVersion(tagName)
        val releaseNotes = string(root["body"]).orEmpty()
        val publishedAt = string(root["published_at"])?.trim()?.takeIf(String::isNotEmpty)
        val htmlUrl = string(root["html_url"])?.trim().orEmpty()
        val assets = (root["assets"] as? JsonArray)?.mapNotNull(::parseAsset).orEmpty()
        return ReleaseInfo(
            tagName = tagName,
            versionName = versionName,
            releaseNotes = releaseNotes,
            publishedAt = publishedAt,
            htmlUrl = htmlUrl,
            assets = assets,
        )
    }

    /** 解析 Release 资产 `build-metadata.json`；非法 JSON 返回 null。 */
    fun parseBuildMetadata(raw: String): ReleaseBuildMetadata? {
        val root = runCatching { json.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
        val workflow = root["workflow"] as? JsonObject
        val artifacts = (root["artifacts"] as? JsonArray)?.mapNotNull(::parseArtifact).orEmpty()
        return ReleaseBuildMetadata(
            schemaVersion = long(root["schemaVersion"])?.toInt() ?: 1,
            versionCode = long(root["versionCode"])?.takeIf { it > 0L },
            versionName = string(root["versionName"])?.trim().orEmpty(),
            tag = string(root["tag"])?.trim()?.takeIf(String::isNotEmpty)
                ?: string(root["releaseTag"])?.trim().orEmpty(),
            commit = string(root["commit"])?.trim()?.takeIf(String::isNotEmpty)
                ?: string(root["gitCommitSha"])?.trim().orEmpty(),
            workflowRunId = string(root["workflowRunId"])?.trim()?.takeIf(String::isNotEmpty)
                ?: string(root["runId"])?.trim()?.takeIf(String::isNotEmpty)
                ?: string(workflow?.get("runId"))?.trim().orEmpty(),
            workflowRunNumber = string(root["workflowRunNumber"])?.trim()?.takeIf(String::isNotEmpty)
                ?: string(root["runNumber"])?.trim()?.takeIf(String::isNotEmpty)
                ?: string(workflow?.get("runNumber"))?.trim().orEmpty(),
            workflowRunUrl = string(root["workflowRunUrl"])?.trim()?.takeIf(String::isNotEmpty)
                ?: string(root["runUrl"])?.trim()?.takeIf(String::isNotEmpty)
                ?: string(workflow?.get("runUrl"))?.trim().orEmpty(),
            builtAt = string(root["builtAt"])?.trim()?.takeIf(String::isNotEmpty)
                ?: string(root["generatedAt"])?.trim()?.takeIf(String::isNotEmpty),
            apkName = string(root["apk"])?.trim()?.takeIf(String::isNotEmpty)
                ?: string(root["apkName"])?.trim()?.takeIf(String::isNotEmpty)
                ?: string(root["apkAsset"])?.trim()?.takeIf(String::isNotEmpty),
            apkSha256 = UpdateDigest.parseHex(string(root["apkSha256"]))
                ?: UpdateDigest.parseHex(string(root["sha256"])),
            artifacts = artifacts,
        )
    }

    private fun parseAsset(element: JsonElement): ReleaseAsset? {
        val obj = element as? JsonObject ?: return null
        val name = string(obj["name"])?.trim().orEmpty()
        val downloadUrl = string(obj["browser_download_url"])?.trim().orEmpty()
        if (name.isEmpty() || downloadUrl.isEmpty()) return null
        return ReleaseAsset(
            name = name,
            downloadUrl = downloadUrl,
            sizeBytes = long(obj["size"]) ?: 0L,
            contentType = string(obj["content_type"])?.trim().orEmpty(),
            digest = string(obj["digest"])?.trim()?.takeIf(String::isNotEmpty),
        )
    }

    private fun parseArtifact(element: JsonElement): ReleaseBuildArtifact? {
        val obj = element as? JsonObject ?: return null
        val name = string(obj["name"])?.trim().orEmpty()
        val sha256 = UpdateDigest.parseHex(string(obj["sha256"]) ?: string(obj["digest"])) ?: return null
        if (name.isEmpty()) return null
        return ReleaseBuildArtifact(
            name = name,
            sha256 = sha256,
            sizeBytes = long(obj["sizeBytes"]) ?: long(obj["size"]) ?: 0L,
        )
    }

    private fun string(element: JsonElement?): String? {
        val primitive = element as? JsonPrimitive ?: return null
        if (element is JsonNull) return null
        return primitive.content
    }

    private fun boolean(element: JsonElement?): Boolean? {
        val primitive = element as? JsonPrimitive ?: return null
        if (element is JsonNull) return null
        return when (primitive.content.trim().lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private fun long(element: JsonElement?): Long? {
        val primitive = element as? JsonPrimitive ?: return null
        if (element is JsonNull) return null
        return primitive.content.trim().toLongOrNull()
    }
}
