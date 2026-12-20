package com.github.shirorikka.takanashi.data.update

/** 更新说明（Release notes）简单块级 Markdown 解析结果。 */
sealed interface ReleaseNotesBlock {
    /** 标题：`#` 的个数即 [level]（1..6）。 */
    data class Heading(val text: String, val level: Int) : ReleaseNotesBlock

    /** 列表项：`-`/`*`/`+` 为无序，`1.`/`1)` 为有序。 */
    data class ListItem(val text: String, val ordered: Boolean) : ReleaseNotesBlock

    /** 分隔线：`---` / `***` / `___`。 */
    data object Divider : ReleaseNotesBlock

    /** 普通段落（单行文本）。 */
    data class Paragraph(val text: String) : ReleaseNotesBlock
}

/**
 * 更新说明 Markdown 简单解析（纯函数）：按行处理，支持标题、无序列表、有序列表、
 * 分隔线与段落；空行丢弃，行首尾空白去除。空输入返回空列表，由调用方决定占位文案。
 */
object ReleaseNotesParser {

    private val HEADING = Regex("^(#{1,6})\\s+(.+)$")
    private val UNORDERED = Regex("^[-*+]\\s+(.+)$")
    private val ORDERED = Regex("^\\d+[.)]\\s+(.+)$")

    fun parse(releaseNotes: String): List<ReleaseNotesBlock> = releaseNotes
        .lineSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .mapNotNull(::parseLine)
        .toList()

    private fun parseLine(line: String): ReleaseNotesBlock? {
        HEADING.matchEntire(line)?.let { match ->
            val level = match.groupValues[1].length
            return ReleaseNotesBlock.Heading(match.groupValues[2].trim(), level)
        }
        if (line == "---" || line == "***" || line == "___") return ReleaseNotesBlock.Divider
        UNORDERED.matchEntire(line)?.let { match ->
            return ReleaseNotesBlock.ListItem(match.groupValues[1].trim(), ordered = false)
        }
        ORDERED.matchEntire(line)?.let { match ->
            return ReleaseNotesBlock.ListItem(match.groupValues[1].trim(), ordered = true)
        }
        return ReleaseNotesBlock.Paragraph(line)
    }
}
