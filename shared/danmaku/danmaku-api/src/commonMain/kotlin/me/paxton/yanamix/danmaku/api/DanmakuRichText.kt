package me.paxton.yanamix.danmaku.api

typealias DanmakuRichText = List<DanmakuSpan>

sealed interface DanmakuSpan {
    data class Text(val content: String) : DanmakuSpan
    data class Emoji(val id: String) : DanmakuSpan
    data class StyledRun(val content: String, val bold: Boolean = false, val italic: Boolean = false) : DanmakuSpan
}

object DanmakuRichTextParser {
    private val TAG_REGEX = Regex("""\[(\w+)]""")

    fun parse(raw: String): DanmakuRichText {
        if (raw.isBlank()) return emptyList()
        if ('[' !in raw) return listOf(DanmakuSpan.Text(raw))

        val spans = mutableListOf<DanmakuSpan>()
        var lastEnd = 0

        for (match in TAG_REGEX.findAll(raw)) {
            if (match.range.first > lastEnd) {
                spans += DanmakuSpan.Text(raw.substring(lastEnd, match.range.first))
            }
            spans += DanmakuSpan.Emoji(match.groupValues[1])
            lastEnd = match.range.last + 1
        }

        if (lastEnd < raw.length) {
            spans += DanmakuSpan.Text(raw.substring(lastEnd))
        }

        return spans
    }
}
