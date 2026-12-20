package com.github.shirorikka.takanashi.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseJsonParserTest {

    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private val releaseJson = """
        {
          "tag_name": "v1.0.0",
          "name": "Takanashi v1.0.0",
          "draft": false,
          "prerelease": false,
          "html_url": "https://github.com/ShiroRikka/Takanashi/releases/tag/v1.0.0",
          "published_at": "2026-12-20T00:00:00Z",
          "body": "## 更新内容\n- 修复问题",
          "assets": [
            {
              "name": "Takanashi-1.0.0.apk",
              "browser_download_url": "https://github.com/ShiroRikka/Takanashi/releases/download/v1.0.0/Takanashi-1.0.0.apk",
              "size": 12345678,
              "content_type": "application/vnd.android.package-archive",
              "digest": "sha256:$sha"
            },
            {
              "name": "build-metadata.json",
              "browser_download_url": "https://github.com/ShiroRikka/Takanashi/releases/download/v1.0.0/build-metadata.json",
              "size": 256,
              "content_type": "application/json"
            },
            {
              "name": "checksums.txt",
              "browser_download_url": "https://github.com/ShiroRikka/Takanashi/releases/download/v1.0.0/checksums.txt",
              "size": 100,
              "content_type": "text/plain"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsesStableReleaseWithTagNotesAndAssets() {
        val release = ReleaseJsonParser.parseRelease(releaseJson)!!
        assertEquals("v1.0.0", release.tagName)
        assertEquals("1.0.0", release.versionName)
        assertEquals("## 更新内容\n- 修复问题", release.releaseNotes)
        assertEquals("2026-12-20T00:00:00Z", release.publishedAt)
        assertEquals("https://github.com/ShiroRikka/Takanashi/releases/tag/v1.0.0", release.htmlUrl)
        assertEquals(3, release.assets.size)

        val apk = release.assets[0]
        assertEquals("Takanashi-1.0.0.apk", apk.name)
        assertEquals(
            "https://github.com/ShiroRikka/Takanashi/releases/download/v1.0.0/Takanashi-1.0.0.apk",
            apk.downloadUrl,
        )
        assertEquals(12345678L, apk.sizeBytes)
        assertEquals("application/vnd.android.package-archive", apk.contentType)
        assertEquals("sha256:$sha", apk.digest)
        assertEquals(sha, apk.sha256)
        assertTrue(apk.isApk)

        val metadata = release.assets[1]
        assertEquals(256L, metadata.sizeBytes)
        assertNull(metadata.digest)
        assertNull(metadata.sha256)
        assertTrue(metadata.isBuildMetadata)
        assertTrue(!metadata.isApk)

        assertTrue(release.assets[2].isChecksumsFile)
    }

    @Test
    fun rejectsDraftAndPrereleaseReleases() {
        assertNull(ReleaseJsonParser.parseRelease(releaseJson.replace("\"draft\": false", "\"draft\": true")))
        assertNull(ReleaseJsonParser.parseRelease(releaseJson.replace("\"prerelease\": false", "\"prerelease\": true")))
    }

    @Test
    fun rejectsMalformedJsonAndMissingTag() {
        assertNull(ReleaseJsonParser.parseRelease("not json"))
        assertNull(ReleaseJsonParser.parseRelease("[]"))
        assertNull(ReleaseJsonParser.parseRelease("""{"draft":false,"prerelease":false,"assets":[]}"""))
        assertNull(ReleaseJsonParser.parseRelease("""{"tag_name":"  ","draft":false,"prerelease":false}"""))
    }

    @Test
    fun skipsAssetsMissingNameOrDownloadUrlAndNormalizesDigest() {
        val raw = """
            {
              "tag_name": "v1.2.3",
              "draft": false,
              "prerelease": false,
              "assets": [
                {"name": "", "browser_download_url": "https://example.test/a.apk"},
                {"name": "a.apk", "browser_download_url": ""},
                {"name": "b.apk", "browser_download_url": "https://example.test/b.apk", "digest": "sha256:${sha.uppercase()}"},
                {"name": "c.apk", "browser_download_url": "https://example.test/c.apk", "digest": "sha256:nothex"}
              ]
            }
        """.trimIndent()
        val release = ReleaseJsonParser.parseRelease(raw)!!
        assertEquals(listOf("b.apk", "c.apk"), release.assets.map { it.name })
        assertEquals(sha, release.assets[0].sha256)
        assertNull(release.assets[1].sha256)
        assertEquals("1.2.3", release.versionName)
    }

    @Test
    fun parsesBuildMetadataWithVersionCodeAndArtifacts() {
        val raw = """
            {
              "schemaVersion": 1,
              "versionCode": 2,
              "versionName": "1.0.0",
              "tag": "v1.0.0",
              "commit": "abc123",
              "runId": "42",
              "runNumber": "7",
              "runUrl": "https://github.com/ShiroRikka/Takanashi/actions/runs/42",
              "builtAt": "2026-12-20T00:00:00Z",
              "apk": "Takanashi-1.0.0.apk",
              "sha256": "$sha",
              "artifacts": [
                {"name": "Takanashi-1.0.0.apk", "sha256": "$sha", "sizeBytes": 12345678}
              ]
            }
        """.trimIndent()
        val metadata = ReleaseJsonParser.parseBuildMetadata(raw)!!
        assertEquals(2L, metadata.versionCode)
        assertEquals("1.0.0", metadata.versionName)
        assertEquals("v1.0.0", metadata.tag)
        assertEquals("abc123", metadata.commit)
        assertEquals("42", metadata.workflowRunId)
        assertEquals("7", metadata.workflowRunNumber)
        assertEquals("https://github.com/ShiroRikka/Takanashi/actions/runs/42", metadata.workflowRunUrl)
        assertEquals("2026-12-20T00:00:00Z", metadata.builtAt)
        assertEquals("Takanashi-1.0.0.apk", metadata.apkName)
        assertEquals(sha, metadata.apkSha256)
        assertEquals(1, metadata.artifacts.size)
        assertEquals("Takanashi-1.0.0.apk", metadata.artifacts.single().name)
        assertEquals(sha, metadata.artifacts.single().sha256)
        assertEquals(12345678L, metadata.artifacts.single().sizeBytes)
    }

    @Test
    fun parsesBuildMetadataWithGitHubStyleFieldNames() {
        val raw = """
            {
              "schemaVersion": 1,
              "versionCode": 5,
              "versionName": "1.2.3",
              "gitCommitSha": "def456",
              "releaseTag": "v1.2.3",
              "workflowRunId": "99",
              "workflowRunUrl": "https://github.com/ShiroRikka/Takanashi/actions/runs/99",
              "generatedAt": "2026-12-21T00:00:00Z",
              "artifacts": [
                {"name": "Takanashi-1.2.3.apk", "sha256": "sha256:$sha", "sizeBytes": 1}
              ]
            }
        """.trimIndent()
        val metadata = ReleaseJsonParser.parseBuildMetadata(raw)!!
        assertEquals(5L, metadata.versionCode)
        assertEquals("1.2.3", metadata.versionName)
        assertEquals("def456", metadata.commit)
        assertEquals("v1.2.3", metadata.tag)
        assertEquals("99", metadata.workflowRunId)
        assertEquals("https://github.com/ShiroRikka/Takanashi/actions/runs/99", metadata.workflowRunUrl)
        assertEquals("2026-12-21T00:00:00Z", metadata.builtAt)
        assertEquals(sha, metadata.artifacts.single().sha256)
    }

    @Test
    fun parsesBuildMetadataProducedByReleaseWorkflowScript() {
        // 与 #106 scripts/ci/write-build-metadata.sh 输出形态逐字段对齐
        val raw = """
            {
              "schemaVersion": 1,
              "versionCode": 2,
              "versionName": "1.0.0",
              "tag": "v1.0.0",
              "commit": "abc123",
              "workflowRunId": "42",
              "workflowRunNumber": "7",
              "workflowRunUrl": "https://github.com/ShiroRikka/Takanashi/actions/runs/42",
              "builtAt": "2026-12-20T00:00:00Z",
              "apk": "Takanashi-1.0.0.apk",
              "apkSha256": "$sha",
              "artifacts": [
                {"name": "Takanashi-1.0.0.apk", "sha256": "$sha", "sizeBytes": 12345678}
              ]
            }
        """.trimIndent()
        val metadata = ReleaseJsonParser.parseBuildMetadata(raw)!!
        assertEquals(1, metadata.schemaVersion)
        assertEquals(2L, metadata.versionCode)
        assertEquals("1.0.0", metadata.versionName)
        assertEquals("v1.0.0", metadata.tag)
        assertEquals("abc123", metadata.commit)
        assertEquals("42", metadata.workflowRunId)
        assertEquals("7", metadata.workflowRunNumber)
        assertEquals("https://github.com/ShiroRikka/Takanashi/actions/runs/42", metadata.workflowRunUrl)
        assertEquals("2026-12-20T00:00:00Z", metadata.builtAt)
        assertEquals("Takanashi-1.0.0.apk", metadata.apkName)
        assertEquals(sha, metadata.apkSha256)
        assertEquals(listOf(ReleaseBuildArtifact("Takanashi-1.0.0.apk", sha, 12345678L)), metadata.artifacts)
    }

    @Test
    fun buildMetadataMissingVersionCodeOrInvalidJsonYieldsFallback() {
        assertNull(ReleaseJsonParser.parseBuildMetadata("not json"))
        val noCode = ReleaseJsonParser.parseBuildMetadata("""{"versionName":"1.0.0"}""")!!
        assertNull(noCode.versionCode)
        assertEquals("1.0.0", noCode.versionName)
        val badCode = ReleaseJsonParser.parseBuildMetadata("""{"versionCode":"abc"}""")!!
        assertNull(badCode.versionCode)
    }
}
