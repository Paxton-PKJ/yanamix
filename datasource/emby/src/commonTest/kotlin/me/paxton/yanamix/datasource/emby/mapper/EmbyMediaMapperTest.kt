package me.paxton.yanamix.datasource.emby.mapper

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.datasource.emby.dto.EmbyBaseItemDto
import me.paxton.yanamix.datasource.emby.dto.EmbyChapterInfoDto
import me.paxton.yanamix.datasource.emby.dto.EmbyUserItemDataDto
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.playback.WatchStatus

class EmbyMediaMapperTest {
    @Test
    fun isoEndDateMapsToYear() {
        assertEquals(2013, "2013-09-29T00:00:00.0000000Z".toIsoYearOrNull())
    }

    @Test
    fun invalidEndDateDoesNotProduceYear() {
        assertNull("2013".toIsoYearOrNull())
        assertNull("not-a-date".toIsoYearOrNull())
        assertNull(null.toIsoYearOrNull())
    }

    @Test
    fun mapsChaptersWithTimestampAndImageUrl() {
        // 章节图端点按序号寻址（Items/{id}/Images/Chapter/{index}），故工厂拼入 index 与 tag。
        val chapterImageUrlFactory: (String, Int, String?) -> String = { itemId, index, tag ->
            "https://emby.example.test/Items/$itemId/Images/Chapter/$index?Tag=$tag"
        }
        val dto = EmbyBaseItemDto(
            id = "movie-1",
            name = "Example",
            type = "Movie",
            chapters = listOf(
                // 章节 0：有标题、有图 tag，起始 0 ticks。
                EmbyChapterInfoDto(name = "Opening", startPositionTicks = 0L, imageTag = "tag0"),
                // 章节 1：无标题（映射为 null）、无图 tag（imageUrl 为 null），起始 600s = 6_000_000_000 ticks。
                EmbyChapterInfoDto(name = null, startPositionTicks = 6_000_000_000L, imageTag = null),
            ),
        )

        val detail = requireNotNull(
            dto.toMediaDetail(ServerId("server-1"), UserId("user-1"), imageUrlFactory, chapterImageUrlFactory),
        )

        assertEquals(2, detail.chapters.size)
        val first = detail.chapters[0]
        assertEquals("Opening", first.title)
        assertEquals(0, first.startPosition.inWholeSeconds)
        assertTrue(first.imageUrl?.contains("Chapter/0?Tag=tag0") == true, "章节 0 图 URL 应按序号 0 + tag0 生成：${first.imageUrl}")
        val second = detail.chapters[1]
        assertNull(second.title, "缺失 Name 的章节标题应为 null，不伪造标题")
        assertEquals(600, second.startPosition.inWholeSeconds)
        assertNull(second.imageUrl, "无 ImageTag 的章节不应生成图 URL")
    }

    @Test
    fun mapsEpisodeChapters() {
        val chapterImageUrlFactory: (String, Int, String?) -> String = { itemId, index, tag ->
            "https://emby.example.test/Items/$itemId/Images/Chapter/$index?Tag=$tag"
        }
        val dto = EmbyBaseItemDto(
            id = "episode-1",
            name = "Ep 1",
            type = "Episode",
            chapters = listOf(EmbyChapterInfoDto(name = "Cold Open", startPositionTicks = 300_000_000L)),
        )

        val episode = requireNotNull(
            dto.toEpisodeSummary(ServerId("server-1"), UserId("user-1"), imageUrlFactory, chapterImageUrlFactory),
        )

        assertEquals(1, episode.chapters.size)
        assertEquals("Cold Open", episode.chapters.single().title)
        assertEquals(30, episode.chapters.single().startPosition.inWholeSeconds)
    }

    @Test
    fun mapsEpisodeFavoriteFromUserData() {
        val chapterImageUrlFactory: (String, Int, String?) -> String = { _, _, _ -> "" }
        val favorited = EmbyBaseItemDto(
            id = "episode-1",
            name = "Ep 1",
            type = "Episode",
            userData = EmbyUserItemDataDto(isFavorite = true),
        )
        val notFavorited = EmbyBaseItemDto(
            id = "episode-2",
            name = "Ep 2",
            type = "Episode",
            userData = EmbyUserItemDataDto(isFavorite = false),
        )
        val missingUserData = EmbyBaseItemDto(id = "episode-3", name = "Ep 3", type = "Episode")

        assertTrue(
            requireNotNull(favorited.toEpisodeSummary(ServerId("s"), UserId("u"), imageUrlFactory, chapterImageUrlFactory)).isFavorite,
        )
        assertEquals(
            false,
            requireNotNull(notFavorited.toEpisodeSummary(ServerId("s"), UserId("u"), imageUrlFactory, chapterImageUrlFactory)).isFavorite,
        )
        // 缺 UserData 时按未收藏处理（与 MediaDetail/MediaItem 同口径），不伪造 true。
        assertEquals(
            false,
            requireNotNull(missingUserData.toEpisodeSummary(ServerId("s"), UserId("u"), imageUrlFactory, chapterImageUrlFactory)).isFavorite,
        )
    }

    @Test
    fun mapsSeasonUserDataFromPlayedFavoriteAndUnplayedCount() {
        val serverId = ServerId("s")
        val userId = UserId("u")
        val watched = requireNotNull(
            EmbyBaseItemDto(
                id = "season-1",
                name = "Season 1",
                type = "Season",
                userData = EmbyUserItemDataDto(
                    played = true,
                    playCount = 0,
                    isFavorite = true,
                    unplayedItemCount = 0,
                ),
            ).toSeasonSummary(serverId, userId, imageUrlFactory),
        )
        val unwatched = requireNotNull(
            EmbyBaseItemDto(
                id = "season-2",
                name = "Season 2",
                type = "Season",
                userData = EmbyUserItemDataDto(
                    played = false,
                    playCount = 8,
                    isFavorite = false,
                    unplayedItemCount = 3,
                ),
            ).toSeasonSummary(serverId, userId, imageUrlFactory),
        )
        val missingPlayed = requireNotNull(
            EmbyBaseItemDto(
                id = "season-3",
                name = "Season 3",
                type = "Season",
                userData = EmbyUserItemDataDto(unplayedItemCount = 2),
            ).toSeasonSummary(serverId, userId, imageUrlFactory),
        )

        assertEquals(WatchStatus.Watched, watched.watchedState?.status)
        assertTrue(watched.isFavorite)
        assertEquals(0, watched.unplayedItemCount)
        assertEquals(WatchStatus.Unwatched, unwatched.watchedState?.status)
        assertEquals(3, unwatched.unplayedItemCount)
        assertNull(missingPlayed.watchedState)
        assertEquals(2, missingPlayed.unplayedItemCount)
    }

    @Test
    fun missingWatchFieldsDoNotCreateAnUnwatchedRecord() {
        val unknown = requireNotNull(
            EmbyBaseItemDto(
                id = "movie-unknown-watch",
                name = "Unknown Watch State",
                type = "Movie",
                userData = EmbyUserItemDataDto(isFavorite = false),
            ).toMediaItem(ServerId("s"), UserId("u"), imageUrlFactory),
        )
        val explicitlyUnwatched = requireNotNull(
            EmbyBaseItemDto(
                id = "movie-unwatched",
                name = "Explicitly Unwatched",
                type = "Movie",
                userData = EmbyUserItemDataDto(played = false, playCount = 0, playbackPositionTicks = 0L),
            ).toMediaItem(ServerId("s"), UserId("u"), imageUrlFactory),
        )

        assertNull(unknown.watchedState)
        assertEquals(WatchStatus.Unwatched, explicitlyUnwatched.watchedState?.status)
    }

    private companion object {
        val imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage = { itemId, kind, tag ->
            val url = "https://emby.example.test/Items/$itemId/Images/${kind.name}?Tag=$tag"
            MediaImage(url = url, fullSizeUrl = url, kind = kind)
        }
    }
}
