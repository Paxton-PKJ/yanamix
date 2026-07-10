package me.paxton.yanamix.ui.foundation.image

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * 覆盖 [mediaImageMemoryCacheKey] 的键变换契约（ADR：推荐页/详情页 hero 图 resize 变糊修复）。
 *
 * 关键不变量：小图（fullSize=false）与全屏 hero（fullSize=true）对同一 URL 必须产生**不同**内存键，
 * 从而在内存缓存中分槽存储——这是「小卡片先占坑不污染 hero」与「hero 全尺寸不被 upscale 变糊」的根据。
 */
class MediaImageMemoryCacheKeyTest {

    private val url = "https://emby.example.test/Items/movie-1/Images/Backdrop?Tag=abc"

    @Test
    fun defaultKeyIsUrlItself() {
        assertEquals(url, mediaImageMemoryCacheKey(url, fullSize = false))
    }

    @Test
    fun fullSizeKeyAppendsFullSuffix() {
        assertEquals("$url@full", mediaImageMemoryCacheKey(url, fullSize = true))
    }

    @Test
    fun fullSizeAndConstrainedKeysDiffer() {
        val constrained = mediaImageMemoryCacheKey(url, fullSize = false)
        val full = mediaImageMemoryCacheKey(url, fullSize = true)
        assertNotEquals(
            constrained,
            full,
            "hero 全尺寸键必须与小卡片按约束键不同，否则会互相占坑污染",
        )
    }

    @Test
    fun differentUrlsKeepDistinctFullSizeKeys() {
        val other = "https://emby.example.test/Items/movie-2/Images/Backdrop?Tag=xyz"
        assertNotEquals(
            mediaImageMemoryCacheKey(url, fullSize = true),
            mediaImageMemoryCacheKey(other, fullSize = true),
        )
    }
}
