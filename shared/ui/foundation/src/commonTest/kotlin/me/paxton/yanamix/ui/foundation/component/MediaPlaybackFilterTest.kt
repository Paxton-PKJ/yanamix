package me.paxton.yanamix.ui.foundation.component

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState

/**
 * 「播放状态」筛选（ADR-0052 Context 3 列为**现存缺陷**）的回归测试。
 *
 * 缺陷成因在数据层：`CacheMappers.toDomain` 曾无条件写 `watchedState = null`，而 `CachedMediaItem`
 * 表一列都不涉及观看态。于是分区浏览页只有首次（走网络）筛选正确，此后 12h 内命中缓存则**所有条目
 * 都判为未观看**——筛「已观看」空列表、筛「未观看」全都在，且不抛异常。
 *
 * 本文件从**筛选这一侧**把正确语义钉死：三档筛选各自只放行对应状态，且
 * 「无观看记录（null）」与「有记录但 status=Unwatched」都算未观看。ADR-0052 的四列缓存
 * （由 `CachingMediaRepositoryTest.cacheKeepsNoWatchRecordDistinctFromExplicitlyUnwatched` 钉住）
 * 保证缓存命中时喂给本函数的 `watchedState` 是真值而非恒 null，两处合起来才覆盖整条链。
 */
class MediaPlaybackFilterTest {
    @Test
    fun eachPlaybackFilterAdmitsOnlyItsOwnStatus() {
        val items = listOf(noRecord, unwatched, inProgress, watched)

        assertEquals(
            listOf("no-record", "unwatched", "in-progress", "watched"),
            items.filterBy(MediaPlaybackFilter.All).ids(),
            "全部：不筛",
        )
        assertEquals(
            listOf("no-record", "unwatched"),
            items.filterBy(MediaPlaybackFilter.Unwatched).ids(),
            "未观看：无记录与显式 Unwatched 都算未观看",
        )
        assertEquals(
            listOf("in-progress"),
            items.filterBy(MediaPlaybackFilter.InProgress).ids(),
            "进行中：只放行 InProgress",
        )
        assertEquals(
            listOf("watched"),
            items.filterBy(MediaPlaybackFilter.Watched).ids(),
            "已观看：只放行 Watched",
        )
    }

    @Test
    fun watchedItemsAreNotMisreadAsUnwatchedWhenStateIsPresent() {
        // 缺陷的直接形状：观看态若丢成 null，「已观看」会返回空列表、「未观看」会把全部条目放行。
        // 这两条断言正是当年缓存命中时会红的那两条。
        val items = listOf(watched, inProgress)

        assertEquals(listOf("watched"), items.filterBy(MediaPlaybackFilter.Watched).ids())
        assertEquals(emptyList(), items.filterBy(MediaPlaybackFilter.Unwatched).ids())
    }

    @Test
    fun singleItemHelpersMatchListFilterUnwatchedVsNullSemantics() {
        assertTrue(noRecord.matchesPlayback(MediaPlaybackFilter.Unwatched))
        assertTrue(unwatched.matchesPlayback(MediaPlaybackFilter.Unwatched))
        assertFalse(inProgress.matchesPlayback(MediaPlaybackFilter.Unwatched))
        assertFalse(watched.matchesPlayback(MediaPlaybackFilter.Unwatched))

        assertTrue(noRecord.matchesMediaItemFilter(MediaItemFilterState(playback = MediaPlaybackFilter.Unwatched)))
        assertTrue(unwatched.matchesMediaItemFilter(MediaItemFilterState(playback = MediaPlaybackFilter.Unwatched)))
        assertFalse(watched.matchesMediaItemFilter(MediaItemFilterState(playback = MediaPlaybackFilter.Unwatched)))
        assertTrue(watched.matchesMediaItemFilter(MediaItemFilterState(playback = MediaPlaybackFilter.Watched)))
    }

    @Test
    fun defaultFilterReturnsSameListInstanceWithoutReallocation() {
        val items = listOf(noRecord, unwatched, inProgress, watched)

        val result = items.applyMediaItemFilter(MediaItemFilterState())

        assertSame(items, result)
    }

    private fun List<MediaItem>.filterBy(playback: MediaPlaybackFilter): List<MediaItem> =
        applyMediaItemFilter(MediaItemFilterState(playback = playback))

    private fun List<MediaItem>.ids(): List<String> = map { it.ref.mediaId.value }

    private companion object {
        val serverId = ServerId("server-1")

        fun item(id: String, status: WatchStatus?): MediaItem = MediaItem(
            ref = MediaRef(serverId, MediaId(id)),
            title = id,
            type = MediaType.Movie,
            watchedState = status?.let {
                WatchedState(
                    serverId = serverId,
                    userId = UserId("user-1"),
                    mediaId = MediaId(id),
                    status = it,
                )
            },
        )

        val noRecord = item("no-record", null)
        val unwatched = item("unwatched", WatchStatus.Unwatched)
        val inProgress = item("in-progress", WatchStatus.InProgress)
        val watched = item("watched", WatchStatus.Watched)
    }
}
