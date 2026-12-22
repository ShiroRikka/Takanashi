package com.github.shirorikka.takanashi.ui.detail

import com.github.shirorikka.takanashi.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [detailInfoRows] 的行为测试：详情页「详细信息」区的纯函数展示映射。
 *
 * - 字段行序固定：导演、主演、地区、语言、上映日期；缺失整行省略，全缺失返回空列表；
 * - 多值字段（导演、主演、地区）按 `,` `，` `、` `/` 拆分、去空白、丢空项后用 ` / ` 连接，
 *   保留原序不去重；
 * - 语言、上映日期原样展示（不拆分、不改写）。
 */
class DetailInfoTest {

    @Test
    fun allFieldsPresentKeepsFixedRowOrder() {
        val rows = detailInfoRows(
            director = "导演甲",
            actor = "演员甲",
            area = "中国大陆",
            language = "国语",
            pubdate = "2024-01-01",
        )

        assertEquals(
            listOf(
                DetailInfoRow(R.string.detail_info_director, "导演甲"),
                DetailInfoRow(R.string.detail_info_actor, "演员甲"),
                DetailInfoRow(R.string.detail_info_area, "中国大陆"),
                DetailInfoRow(R.string.detail_info_lang, "国语"),
                DetailInfoRow(R.string.detail_info_pubdate, "2024-01-01"),
            ),
            rows,
        )
    }

    @Test
    fun missingRowsAreOmittedWithoutGaps() {
        assertEquals(
            listOf(
                DetailInfoRow(R.string.detail_info_director, "导演甲"),
                DetailInfoRow(R.string.detail_info_pubdate, "2024"),
            ),
            detailInfoRows(
                director = "导演甲",
                actor = null,
                area = "  ",
                language = "",
                pubdate = "2024",
            ),
        )
    }

    @Test
    fun allFieldsMissingReturnsEmptyList() {
        assertEquals(
            emptyList<DetailInfoRow>(),
            detailInfoRows(
                director = null,
                actor = null,
                area = null,
                language = null,
                pubdate = null,
            ),
        )
        assertEquals(
            emptyList<DetailInfoRow>(),
            detailInfoRows(
                director = " ",
                actor = "",
                area = "\t",
                language = "\n",
                pubdate = "   ",
            ),
        )
    }

    @Test
    fun sectionVisibilityPredicateIsTrueWhenAnyFieldPresent() {
        assertTrue(detailInfoVisible(director = null, actor = null, area = null, language = null, pubdate = "2024"))
        assertTrue(detailInfoVisible(director = null, actor = "演员甲", area = null, language = null, pubdate = null))
        assertFalse(detailInfoVisible(director = null, actor = null, area = null, language = null, pubdate = null))
        assertFalse(detailInfoVisible(director = "  ", actor = "", area = null, language = "\t", pubdate = "\n"))
    }

    @Test
    fun multiValueFieldsSplitOnEachSeparatorAndJoinWithSlash() {
        val cases = listOf(
            "甲,乙" to "甲 / 乙",
            "甲，乙" to "甲 / 乙",
            "甲、乙" to "甲 / 乙",
            "甲/乙" to "甲 / 乙",
            "甲,乙，丙、丁/戊" to "甲 / 乙 / 丙 / 丁 / 戊",
            "甲 / 乙" to "甲 / 乙",
            " 甲 , 乙 ， 丙 、 丁 / 戊 " to "甲 / 乙 / 丙 / 丁 / 戊",
        )
        for ((raw, expected) in cases) {
            assertEquals("director $raw", expected, detailInfoRows(raw, null, null, null, null).single().value)
            assertEquals("actor $raw", expected, detailInfoRows(null, raw, null, null, null).single().value)
            assertEquals("area $raw", expected, detailInfoRows(null, null, raw, null, null).single().value)
        }
    }

    @Test
    fun emptyItemsAreDroppedAfterSplitting() {
        assertEquals(
            "甲 / 乙 / 丙",
            detailInfoRows(actor = ",甲,,乙，、丙/  ", director = null, area = null, language = null, pubdate = null)
                .single().value,
        )
        assertEquals(
            emptyList<DetailInfoRow>(),
            detailInfoRows(director = ",，、/", actor = null, area = null, language = null, pubdate = null),
        )
    }

    @Test
    fun multiValuePreservesOrderWithoutDeduplication() {
        assertEquals(
            "乙 / 甲 / 乙 / 丙 / 甲",
            detailInfoRows(
                director = null,
                actor = "乙,甲，乙、丙/甲",
                area = null,
                language = null,
                pubdate = null,
            ).single().value,
        )
    }

    @Test
    fun languageAndPubdateAreShownVerbatim() {
        val rows = detailInfoRows(
            director = null,
            actor = null,
            area = null,
            language = "国语/粤语",
            pubdate = "2024-01-01(中国大陆)",
        )

        assertEquals(
            listOf(
                DetailInfoRow(R.string.detail_info_lang, "国语/粤语"),
                DetailInfoRow(R.string.detail_info_pubdate, "2024-01-01(中国大陆)"),
            ),
            rows,
        )
        assertEquals(
            "2024/01/01",
            detailInfoRows(null, null, null, null, "2024/01/01").single().value,
        )
    }

    @Test
    fun singleValueFieldsAreTrimmed() {
        val rows = detailInfoRows(
            director = " 导演甲 ",
            actor = " 演员甲 ",
            area = " 中国大陆 ",
            language = " 国语 ",
            pubdate = " 2024 ",
        )

        assertEquals(
            listOf(
                DetailInfoRow(R.string.detail_info_director, "导演甲"),
                DetailInfoRow(R.string.detail_info_actor, "演员甲"),
                DetailInfoRow(R.string.detail_info_area, "中国大陆"),
                DetailInfoRow(R.string.detail_info_lang, "国语"),
                DetailInfoRow(R.string.detail_info_pubdate, "2024"),
            ),
            rows,
        )
    }
}
