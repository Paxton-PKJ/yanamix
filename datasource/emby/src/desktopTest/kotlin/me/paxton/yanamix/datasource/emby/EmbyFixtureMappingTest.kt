package me.paxton.yanamix.datasource.emby

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.PlaybackDelivery
import me.paxton.yanamix.datasource.emby.dto.EmbyAuthenticationResultDto
import me.paxton.yanamix.datasource.emby.dto.EmbyBaseItemDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackInfoResponseDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPublicSystemInfoDto
import me.paxton.yanamix.datasource.emby.dto.EmbyQueryResultDto
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.datasource.emby.mapper.toDatasourcePlayback
import me.paxton.yanamix.datasource.emby.mapper.toLibrarySummary
import me.paxton.yanamix.datasource.emby.mapper.toMediaDetail
import me.paxton.yanamix.datasource.emby.mapper.toMediaItem
import me.paxton.yanamix.datasource.emby.mapper.toSeasonSummary
import me.paxton.yanamix.datasource.emby.mapper.toEpisodeSummary
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.ExternalLink
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.WatchStatus

class EmbyFixtureMappingTest {
    private val serverId = ServerId("server-1")
    private val userId = UserId("user-1")
    private val imageUrlFactory: (String, MediaImageKind, String?) -> MediaImage = { itemId, kind, tag ->
        val url = "https://emby.example.test/Items/$itemId/Images/${kind.name}?Tag=$tag"
        MediaImage(url = url, fullSizeUrl = url, kind = kind)
    }
    private val chapterImageUrlFactory: (String, Int, String?) -> String = { itemId, index, tag ->
        "https://emby.example.test/Items/$itemId/Images/Chapter/$index?Tag=$tag"
    }

    @Test
    fun decodesSystemAndAuthFixtures() {
        val system = fixtureJson.decodeFromString(EmbyPublicSystemInfoDto.serializer(), fixture("system_info_public.json"))
        val auth = fixtureJson.decodeFromString(EmbyAuthenticationResultDto.serializer(), fixture("auth_success.json"))

        assertEquals("Yanamix Fixture Server", system.serverName)
        assertEquals("4.9.5.0", system.version)
        assertEquals("token-placeholder", auth.accessToken)
        assertEquals("user-placeholder", auth.user?.id)
        assertEquals("session-placeholder", auth.sessionInfo?.id)
    }

    @Test
    fun mapsViewsFixtureToLibrarySummaries() {
        val views = decodeItemResult("views.json")
        val libraries = views.items.mapNotNull { it.toLibrarySummary(serverId, imageUrlFactory) }

        assertEquals(2, libraries.size)
        assertLibrary(libraries[0], "library-movies", "Movies", MediaType.Movie)
        assertLibrary(libraries[1], "library-series", "Shows", MediaType.Series)
    }

    @Test
    fun mapsItemsAndSearchFixturesToMediaItems() {
        val items = decodeItemResult("items_movies.json").items.mapNotNull { item ->
            item.toMediaItem(serverId, userId, imageUrlFactory)
        }
        val searchItems = decodeItemResult("search_movie.json").items.mapNotNull { item ->
            item.toMediaItem(serverId, userId, imageUrlFactory)
        }

        assertEquals(2, items.size)
        val inProgress = items[0]
        assertMediaItem(inProgress)
        assertEquals(WatchStatus.InProgress, inProgress.watchedState?.status)
        assertEquals(5, inProgress.watchedState?.position?.position?.inWholeMinutes)
        assertEquals(90, inProgress.watchedState?.position?.duration?.inWholeMinutes)
        assertEquals(WatchStatus.Watched, items[1].watchedState?.status)
        assertEquals("movie-1", searchItems.single().ref.mediaId.value)
    }

    @Test
    fun mapsMovieDetailFixture() {
        val detailItem = fixtureJson.decodeFromString(EmbyBaseItemDto.serializer(), fixture("item_detail_movie.json"))
        val detail = assertNotNull(detailItem.toMediaDetail(serverId, userId, imageUrlFactory, chapterImageUrlFactory))

        assertEquals("movie-1", detail.ref.mediaId.value)
        assertEquals(MediaType.Movie, detail.type)
        assertEquals("12345", detail.externalIds[ExternalIdSource.TMDB])
        assertEquals("tt1234567", detail.externalIds[ExternalIdSource.IMDB])
        assertEquals(90, detail.runtime?.inWholeMinutes)
        assertEquals(WatchStatus.InProgress, detail.watchedState?.status)
        assertEquals(2, detail.credits.size)
        assertEquals("Actor Placeholder", detail.credits[0].name)
        assertEquals("Lead Placeholder", detail.credits[0].role)
        assertEquals("Actor", detail.credits[0].category)
        assertTrue(detail.credits[0].image?.url?.contains("person-1-primary-placeholder") == true)
        // LogoLightColor 标签映射到 MediaImageKind.LogoLight，与普通 Logo 区分。
        val logo = detail.images.firstOrNull { it.kind == MediaImageKind.Logo }
        assertNotNull(logo, "Logo image should be mapped from ImageTags.Logo")
        assertTrue(logo.url.contains("logo-tag-placeholder"), "Logo URL should use Logo tag: ${logo.url}")
        val lightLogo = detail.images.firstOrNull { it.kind == MediaImageKind.LogoLight }
        assertNotNull(lightLogo, "LogoLight image should be mapped from ImageTags.LogoLightColor")
        assertTrue(lightLogo.url.contains("logo-light-tag-placeholder"), "LogoLight URL should use LogoLightColor tag: ${lightLogo.url}")
        // 入库时间从 DateCreated 透传（UTC ISO-8601，Instant.parse 解析）。
        assertEquals("2024-01-20T15:45:00Z", detail.dateCreated?.toString())
        // 外部链接从 ExternalUrls 原样透传；name/url 任一为空的项被丢弃（fixture 含一个空 Name 项）。
        assertEquals(
            listOf(
                ExternalLink("IMDb", "https://www.imdb.com/title/tt1234567/"),
                ExternalLink("TheMovieDb", "https://www.themoviedb.org/movie/12345"),
            ),
            detail.externalLinks,
        )
    }

    @Test
    fun mapsSeriesDetailSeasonsAndEpisodesFixtures() {
        val detailItem = fixtureJson.decodeFromString(EmbyBaseItemDto.serializer(), fixture("item_detail_series.json"))
        val seasons = decodeItemResult("seasons_series.json").items.mapNotNull {
            it.toSeasonSummary(serverId, userId, imageUrlFactory)
        }
        val episodes = decodeItemResult("episodes_series.json").items.mapNotNull {
            it.toEpisodeSummary(serverId, userId, imageUrlFactory, chapterImageUrlFactory)
        }
        val detail = assertNotNull(
            detailItem.toMediaDetail(serverId, userId, imageUrlFactory, chapterImageUrlFactory, seasons, episodes),
        )

        assertEquals(MediaType.Series, detail.type)
        assertEquals("777", detail.externalIds[ExternalIdSource.TVDB])
        assertEquals(2, detail.seasons.size)
        assertEquals(3, detail.episodes.size)
        assertEquals(58, detail.episodes.first().runtime?.inWholeMinutes)
        // 入库时间为集级字段：episode-1 有 DateCreated，episode-2 缺失时保持 null（不伪造时间）。
        assertEquals("2023-05-14T08:30:00Z", detail.episodes.first { it.id.value == "episode-1" }.dateCreated?.toString())
        assertEquals(null, detail.episodes.first { it.id.value == "episode-2" }.dateCreated)
        // 外部链接为各层独立字段：剧集主体、季、集分别只透传自身 ExternalUrls，缺失不向上回退。
        assertEquals(
            listOf(ExternalLink("TheTVDB", "https://thetvdb.com/series/777")),
            detail.externalLinks,
        )
        assertEquals(
            listOf(ExternalLink("TheTVDB", "https://thetvdb.com/series/example/seasons/official/1")),
            detail.seasons.first { it.seasonNumber == 1 }.externalLinks,
        )
        assertEquals(emptyList(), detail.seasons.first { it.seasonNumber == 2 }.externalLinks)
        assertEquals(
            listOf(
                ExternalLink("IMDb", "https://www.imdb.com/title/tt2000001/"),
                ExternalLink("TheTVDB", "https://thetvdb.com/?tab=episode&id=3000001"),
            ),
            detail.episodes.first { it.id.value == "episode-1" }.externalLinks,
        )
        assertEquals(emptyList(), detail.episodes.first { it.id.value == "episode-2" }.externalLinks)
    }

    @Test
    fun mapsPlaybackInfoFixtures() {
        val direct = decodePlayback("playbackinfo_directplay.json")
        val transcode = decodePlayback("playbackinfo_transcode.json")

        assertEquals("play-session-1", direct.playSessionId)
        assertEquals(PlaybackDelivery.Direct, direct.sources.single().delivery)
        assertEquals("https://emby.example.test/emby/Videos/movie-1/stream.mp4?Static=true&MediaSourceId=source-direct", direct.sources.single().uri)
        assertEquals("source-direct", direct.sources.single().mediaSourceId)
        assertEquals("h264", direct.sources.single().videoTracks.single().codec)
        assertEquals("aac", direct.sources.single().audioTracks.single().codec)
        assertTrue(direct.sources.single().subtitleTracks.single().external)
        // 媒体信息栏新增字段：源文件路径/大小、音频声道数/比特率、视频比特率均从 DTO 透传。
        assertEquals("https://media.example.invalid/movie-1.mkv", direct.sources.single().path)
        assertEquals(1610612736L, direct.sources.single().sizeBytes)
        assertEquals(6, direct.sources.single().audioTracks.single().channels)
        assertEquals(384000, direct.sources.single().audioTracks.single().bitRate)
        assertEquals(8000000, direct.sources.single().videoTracks.single().bitRate)
        // 扩展元信息：视频 profile/级别/位深/宽高比/像素格式/色彩/帧率/AVC/参考帧，
        // 音频 profile/声道布局/采样率，均逐层透传到 datasource 层。
        val video = direct.sources.single().videoTracks.single()
        assertEquals("High", video.profile)
        assertEquals(4.1, video.level)
        assertEquals(8, video.bitDepth)
        assertEquals("16:9", video.aspectRatio)
        assertEquals("yuv420p", video.pixelFormat)
        assertEquals("bt709", video.colorSpace)
        assertEquals("SDR", video.videoRange)
        assertEquals(23.976, video.frameRate) // 真实帧率优先
        assertTrue(video.isAvc)
        assertEquals(1, video.refFrames)
        val audio = direct.sources.single().audioTracks.single()
        assertEquals("LC", audio.profile)
        assertEquals("5.1", audio.channelLayout)
        assertEquals(48000, audio.sampleRate)

        assertEquals("play-session-2", transcode.playSessionId)
        assertEquals(PlaybackDelivery.Transcoded, transcode.sources.single().delivery)
        assertEquals("https://emby.example.test/emby/Videos/movie-1/master.m3u8?MediaSourceId=source-transcode&PlaySessionId=play-session-2", transcode.sources.single().uri)
        assertEquals("token-placeholder", transcode.sources.single().requiredHttpHeaders["X-Playback-Token"])
    }

    private fun decodeItemResult(name: String): EmbyQueryResultDto<EmbyBaseItemDto> = fixtureJson.decodeFromString(
        EmbyQueryResultDto.serializer(EmbyBaseItemDto.serializer()),
        fixture(name),
    )

    private fun decodePlayback(name: String): DatasourcePlayback {
        val response = fixtureJson.decodeFromString(EmbyPlaybackInfoResponseDto.serializer(), fixture(name))
        val result = response.toDatasourcePlayback(
            ref = MediaRef(serverId, MediaId("movie-1")),
            resolveUrl = client::resolveUrl,
        )
        return assertIs<DatasourceResult.Success<DatasourcePlayback>>(result).value
    }

    private fun assertLibrary(summary: LibrarySummary, id: String, name: String, supportedType: MediaType) {
        assertEquals(id, summary.id.value)
        assertEquals(name, summary.name)
        assertEquals(setOf(supportedType), summary.supportedTypes)
    }

    private fun assertMediaItem(item: MediaItem) {
        assertEquals("movie-1", item.ref.mediaId.value)
        assertEquals("Example Movie", item.title)
        assertEquals(MediaType.Movie, item.type)
        assertEquals("library-movies", item.libraryId?.value)
        assertEquals(90, item.runtime?.inWholeMinutes)
        assertTrue(item.images.any { it.kind == MediaImageKind.Primary })
        // Backdrop 标签在 Emby 中存放在独立的 BackdropImageTags 数组字段，不在 ImageTags 字典里。
        val backdrop = item.images.firstOrNull { it.kind == MediaImageKind.Backdrop }
        assertNotNull(backdrop, "Backdrop image should be mapped from BackdropImageTags")
        assertTrue(backdrop.url.contains("backdrop-tag-placeholder"), "Backdrop URL should use tag from BackdropImageTags: ${backdrop.url}")
    }

    private fun fixture(name: String): String = requireNotNull(javaClass.classLoader.getResource("fixtures/emby/$name")) {
        "Missing fixture: $name"
    }.readText()

    private companion object {
        val fixtureJson = embyJson
        val client = EmbyHttpClient(
            rawBaseUrl = "https://emby.example.test/emby",
            clientProfile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0"),
        )
    }
}
