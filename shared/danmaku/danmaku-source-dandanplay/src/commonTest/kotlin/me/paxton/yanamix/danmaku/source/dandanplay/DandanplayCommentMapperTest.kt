package me.paxton.yanamix.danmaku.source.dandanplay

import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class DandanplayCommentMapperTest {

    @Test
    fun mode1_mapsToRolling() {
        val comment = DandanplayComment(cid = 100, p = "12.5,1,16777215,user1", m = "hello world")
        val danmaku = DandanplayCommentMapper.toDanmaku(comment)

        assertNotNull(danmaku)
        assertEquals("dandanplay-100", danmaku.id)
        assertEquals("dandanplay", danmaku.providerId)
        assertEquals(12500L, danmaku.playTimeMs)
        assertEquals(16777215, danmaku.color)
        assertEquals("hello world", danmaku.text)
        assertEquals(DanmakuLocation.ROLLING, danmaku.location)
    }

    @Test
    fun mode4_mapsToBottom() {
        val comment = DandanplayComment(cid = 200, p = "5.0,4,255,user2", m = "bottom text")
        val danmaku = DandanplayCommentMapper.toDanmaku(comment)

        assertNotNull(danmaku)
        assertEquals(DanmakuLocation.BOTTOM, danmaku.location)
        assertEquals(5000L, danmaku.playTimeMs)
        assertEquals(255, danmaku.color)
    }

    @Test
    fun mode5_mapsToTop() {
        val comment = DandanplayComment(cid = 300, p = "10.0,5,16711680,user3", m = "top text")
        val danmaku = DandanplayCommentMapper.toDanmaku(comment)

        assertNotNull(danmaku)
        assertEquals(DanmakuLocation.TOP, danmaku.location)
        assertEquals(16711680, danmaku.color)
    }

    @Test
    fun unknownMode_defaultsToRolling() {
        val comment = DandanplayComment(cid = 400, p = "1.0,9,0,user4", m = "unknown mode")
        val danmaku = DandanplayCommentMapper.toDanmaku(comment)

        assertNotNull(danmaku)
        assertEquals(DanmakuLocation.ROLLING, danmaku.location)
    }

    @Test
    fun shift_appliedToPlayTime() {
        val comment = DandanplayComment(cid = 500, p = "10.0,1,16777215,user5", m = "shifted")
        val danmaku = DandanplayCommentMapper.toDanmaku(comment, shiftMs = 2500)

        assertNotNull(danmaku)
        assertEquals(12500L, danmaku.playTimeMs)
    }

    @Test
    fun negativeShift_clampsToZero() {
        val comment = DandanplayComment(cid = 600, p = "1.0,1,16777215,user6", m = "clamped")
        val danmaku = DandanplayCommentMapper.toDanmaku(comment, shiftMs = -5000)

        assertNotNull(danmaku)
        assertEquals(0L, danmaku.playTimeMs)
    }

    @Test
    fun richText_parsedFromText() {
        val comment = DandanplayComment(cid = 700, p = "3.0,1,16777215,user7", m = "hello [smile] world")
        val danmaku = DandanplayCommentMapper.toDanmaku(comment)

        assertNotNull(danmaku)
        assertEquals(3, danmaku.richContent.size)
    }

    @Test
    fun invalidP_returnsNull() {
        val comment = DandanplayComment(cid = 800, p = "invalid", m = "bad")
        val danmaku = DandanplayCommentMapper.toDanmaku(comment)

        assertNull(danmaku)
    }

    @Test
    fun toDanmakuList_filtersInvalid() {
        val comments = listOf(
            DandanplayComment(cid = 1, p = "5.0,1,0,u", m = "ok"),
            DandanplayComment(cid = 2, p = "bad", m = "invalid"),
            DandanplayComment(cid = 3, p = "1.0,1,0,u", m = "also ok"),
        )
        val result = DandanplayCommentMapper.toDanmakuList(comments)

        assertEquals(2, result.size)
        assertEquals(5000L, result[0].playTimeMs)
        assertEquals(1000L, result[1].playTimeMs)
    }
}
