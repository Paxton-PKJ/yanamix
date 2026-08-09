package me.paxton.yanamix.ui.foundation.image

import kotlin.test.Test
import kotlin.test.assertEquals

class ImageLogScopeTest {
    @Test
    fun kindKeepsImageTypeAndDropsQuery() {
        // 日志归组键与节点标题只取图片类型片段，且不得含 query——URL 带 Tag / MaxWidth，token 也可能在 query 里。
        assertEquals(
            "Images/Primary",
            imageLogKindOf(
                "https://emby.example.test/Items/movie-1/Images/Primary?Tag=abc&MaxWidth=280&MaxHeight=420",
            ),
        )
    }

    @Test
    fun kindKeepsChapterIndex() {
        // 章节图按序号寻址，序号是区分不同章节图的关键，须保留。
        assertEquals(
            "Images/Chapter/3",
            imageLogKindOf("https://emby.example.test/Items/ep-1/Images/Chapter/3?Tag=xyz"),
        )
    }

    @Test
    fun kindFallsBackToLastSegmentForNonEmbyImageUrls() {
        // 本地图标包 / 非 Emby 图源没有 Images 段，回退末段路径而不是整条 URL。
        assertEquals("logo.png", imageLogKindOf("file:///icons/pack-1/logo.png"))
    }

    @Test
    fun sameKindOnSamePageGroupsToOneKeyWhileDifferentKindsSeparate() {
        // 归组语义：同页同类型的多张图共用同一分组内容（→ 同一操作节点），不同类型彼此分开。
        val posterA = imageLogKindOf("https://emby.example.test/Items/1/Images/Primary?Tag=a")
        val posterB = imageLogKindOf("https://emby.example.test/Items/2/Images/Primary?Tag=b")
        val backdrop = imageLogKindOf("https://emby.example.test/Items/1/Images/Backdrop?Tag=c")

        assertEquals(posterA, posterB)
        assertEquals("Images/Backdrop", backdrop)
    }
}
