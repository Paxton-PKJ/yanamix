package me.paxton.yanamix.danmaku.api

import kotlin.test.Test
import kotlin.test.assertEquals

class DanmakuRichTextParserTest {

    @Test
    fun plainText_returnsSingleTextSpan() {
        val result = DanmakuRichTextParser.parse("hello world")
        assertEquals(listOf(DanmakuSpan.Text("hello world")), result)
    }

    @Test
    fun singleEmoji_returnsSingleEmojiSpan() {
        val result = DanmakuRichTextParser.parse("[laugh]")
        assertEquals(listOf(DanmakuSpan.Emoji("laugh")), result)
    }

    @Test
    fun mixedContent_returnsCorrectSpans() {
        val result = DanmakuRichTextParser.parse("前面[smile]后面")
        assertEquals(
            listOf(
                DanmakuSpan.Text("前面"),
                DanmakuSpan.Emoji("smile"),
                DanmakuSpan.Text("后面"),
            ),
            result,
        )
    }

    @Test
    fun multipleEmojis_allParsed() {
        val result = DanmakuRichTextParser.parse("[a][b][c]")
        assertEquals(
            listOf(
                DanmakuSpan.Emoji("a"),
                DanmakuSpan.Emoji("b"),
                DanmakuSpan.Emoji("c"),
            ),
            result,
        )
    }

    @Test
    fun emojiBetweenText_correctSplit() {
        val result = DanmakuRichTextParser.parse("start[mid]end")
        assertEquals(
            listOf(
                DanmakuSpan.Text("start"),
                DanmakuSpan.Emoji("mid"),
                DanmakuSpan.Text("end"),
            ),
            result,
        )
    }

    @Test
    fun blankInput_returnsEmptyList() {
        val result = DanmakuRichTextParser.parse("   ")
        assertEquals(emptyList(), result)
    }

    @Test
    fun emptyBrackets_notTreatedAsEmoji() {
        val result = DanmakuRichTextParser.parse("[]text")
        assertEquals(listOf(DanmakuSpan.Text("[]text")), result)
    }

    @Test
    fun nestedBrackets_parsedAsInnerTag() {
        val result = DanmakuRichTextParser.parse("[a[b]]")
        assertEquals(
            listOf(
                DanmakuSpan.Text("[a"),
                DanmakuSpan.Emoji("b"),
                DanmakuSpan.Text("]"),
            ),
            result,
        )
    }

    @Test
    fun fastPath_matchesRegexParsingAcrossRepresentativeInputs() {
        val tagRegex = Regex("""\[(\w+)]""")
        fun referenceParse(raw: String): DanmakuRichText {
            if (raw.isBlank()) return emptyList()
            val spans = mutableListOf<DanmakuSpan>()
            var lastEnd = 0
            for (match in tagRegex.findAll(raw)) {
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

        val samples = listOf(
            "",
            "   \t\n ",
            "plain text comment",
            "  padded plain text  ",
            "closing bracket only]text",
            "中文弹幕内容 23333",
            "[laugh]",
            "前面[smile]后面",
            "[a][b][c]",
            "[]text",
            "[unclosed tag",
            "[a[b]]",
            "text [123] [] [x[y]] end",
        )

        for (sample in samples) {
            assertEquals(
                expected = referenceParse(sample),
                actual = DanmakuRichTextParser.parse(sample),
                message = "Mismatch for input: <$sample>",
            )
        }
    }
}
