package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.paxton.yanamix.videoplayer.api.PlayerEpisode

/**
 * 选集抽屉打开时的滚动目标（work 2676d3de 第 5 项）。抽屉 LazyColumn 的第 0 项是剧名标题、季卡片从第 1 项起；
 * 修复前 `scrollToItem(季序号)` 少加 1，打开时停在前一张季卡片（第一季时停在标题）。
 */
class EpisodeDrawerScrollTargetTest {
    private val episodes = listOf(
        PlayerEpisode("s1e1", "1", seasonNumber = 1, episodeNumber = 1),
        PlayerEpisode("s1e2", "2", seasonNumber = 1, episodeNumber = 2),
        PlayerEpisode("s2e1", "1", seasonNumber = 2, episodeNumber = 1),
        PlayerEpisode("s3e1", "1", seasonNumber = 3, episodeNumber = 1),
    )

    @Test
    fun targetIsTheCurrentSeasonCardAfterTheTitleItem() {
        assertEquals(1, episodeDrawerScrollTarget(episodes, currentIndex = 1), "第一季卡片是第 1 项")
        assertEquals(2, episodeDrawerScrollTarget(episodes, currentIndex = 2), "第二季卡片是第 2 项")
        assertEquals(3, episodeDrawerScrollTarget(episodes, currentIndex = 3), "第三季卡片是第 3 项")
    }

    @Test
    fun currentEpisodeOutsideTheListDoesNotScroll() {
        assertNull(episodeDrawerScrollTarget(episodes, currentIndex = -1))
        assertNull(episodeDrawerScrollTarget(emptyList(), currentIndex = 0))
    }
}
