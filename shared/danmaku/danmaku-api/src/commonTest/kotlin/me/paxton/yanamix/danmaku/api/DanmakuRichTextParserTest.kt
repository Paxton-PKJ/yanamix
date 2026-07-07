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
}
