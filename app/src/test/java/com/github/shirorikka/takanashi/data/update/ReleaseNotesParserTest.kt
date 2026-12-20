package com.github.shirorikka.takanashi.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesParserTest {

    @Test
    fun parsesHeadingsListsDividerAndParagraphs() {
        val blocks = ReleaseNotesParser.parse(
            """
            # v1.0.0
            ## 新功能
            - 支持应用更新
            * 支持镜像回退
            + 支持跳过版本
            1. 第一步
            2) 第二步
            ---
            其他说明文字
            ### 小标题
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                ReleaseNotesBlock.Heading("v1.0.0", 1),
                ReleaseNotesBlock.Heading("新功能", 2),
                ReleaseNotesBlock.ListItem("支持应用更新", ordered = false),
                ReleaseNotesBlock.ListItem("支持镜像回退", ordered = false),
                ReleaseNotesBlock.ListItem("支持跳过版本", ordered = false),
                ReleaseNotesBlock.ListItem("第一步", ordered = true),
                ReleaseNotesBlock.ListItem("第二步", ordered = true),
                ReleaseNotesBlock.Divider,
                ReleaseNotesBlock.Paragraph("其他说明文字"),
                ReleaseNotesBlock.Heading("小标题", 3),
            ),
            blocks,
        )
    }

    @Test
    fun trimsLinesAndSkipsBlankLinesAndKeepsNonHeadingHashesAsParagraph() {
        val blocks = ReleaseNotesParser.parse(
            "\n   \n  普通段落  \n#没有空格不算标题\n# 标题  \n\n-  列表项  \n",
        )
        assertEquals(
            listOf(
                ReleaseNotesBlock.Paragraph("普通段落"),
                ReleaseNotesBlock.Paragraph("#没有空格不算标题"),
                ReleaseNotesBlock.Heading("标题", 1),
                ReleaseNotesBlock.ListItem("列表项", ordered = false),
            ),
            blocks,
        )
    }

    @Test
    fun supportsAsteriskUnderscoreDividersAndEmptyNotes() {
        assertTrue(ReleaseNotesParser.parse("").isEmpty())
        assertTrue(ReleaseNotesParser.parse("   \n\n  ").isEmpty())
        assertEquals(
            listOf(ReleaseNotesBlock.Divider, ReleaseNotesBlock.Divider, ReleaseNotesBlock.Divider),
            ReleaseNotesParser.parse("***\n___\n---"),
        )
    }

    @Test
    fun emptyReleaseNotesProduceEmptyListSoCallerCanShowPlaceholder() {
        assertEquals(emptyList<ReleaseNotesBlock>(), ReleaseNotesParser.parse("  \n "))
    }
}
