package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.ExternalLink
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.WatchStatus

class EmbyDatasourceDetailsTest {
    private val profile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0")
    private val serverId = ServerId("server-1")

    @Test
    fun detailsMapsMovieMetadataProviderIdsImagesAndUserData() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith { url ->
            requestedUrl = url
            detailMovieResponse
        }

        val result = datasource.details(session(), MediaRef(serverId, MediaId("movie-1")))

        val success = assertIs<DatasourceResult.Success<me.paxton.yanamix.domain.media.MediaDetail>>(result)
        val detail = success.value
        assertEquals("movie-1", detail.ref.mediaId.value)
        assertEquals("Example Movie", detail.title)
        assertEquals(MediaType.Movie, detail.type)
        assertEquals("library-movies", detail.libraryId?.value)
        assertEquals("Example overview", detail.overview)
        assertEquals(90, detail.runtime?.inWholeMinutes)
        assertEquals(2024, detail.productionYear)
        assertEquals("PG-13", detail.contentRating)
        assertEquals(8.4, detail.communityRating)
        assertEquals(listOf("Action", "Sci-Fi"), detail.genres)
        assertEquals("12345", detail.externalIds[ExternalIdSource.TMDB])
        assertEquals("tt1234567", detail.externalIds[ExternalIdSource.IMDB])
        assertTrue(detail.images.first().url.startsWith("https://example.test/Items/movie-1/Images/Primary"))
        assertTrue(detail.images.first().url.contains("Tag=primary-tag"))
        assertEquals(2, detail.credits.size)
        assertEquals("Actor One", detail.credits[0].name)
        assertEquals("Lead", detail.credits[0].role)
        assertEquals("Actor", detail.credits[0].category)
        assertTrue(
            detail.credits[0].image?.url?.contains("/Items/person-1/Images/Primary") == true,
            "Person image should use the person item id: ${detail.credits[0].image?.url}",
        )
        assertEquals("Director One", detail.credits[1].name)
        assertEquals("Director", detail.credits[1].category)
        // Backdrop 标签在 Emby 中存放在独立的 BackdropImageTags 数组字段。
        val backdrop = detail.images.firstOrNull { it.kind == MediaImageKind.Backdrop }
        assertNotNull(backdrop, "Backdrop image should be mapped from BackdropImageTags")
        assertTrue(backdrop.url.contains("/Images/Backdrop"), "Backdrop URL should target Backdrop image type: ${backdrop.url}")
        assertTrue(backdrop.url.contains("Tag=backdrop-tag"), "Backdrop URL should use tag from BackdropImageTags: ${backdrop.url}")
        val watchedState = assertNotNull(detail.watchedState)
        assertEquals(WatchStatus.InProgress, watchedState.status)
        assertEquals(5, watchedState.position?.position?.inWholeMinutes)
        assertEquals(90, watchedState.position?.duration?.inWholeMinutes)
        assertEquals(Instant.parse("2026-05-01T12:30:00.0000000Z"), watchedState.lastPlayedDate)
        assertFalse(detail.isFavorite)
        // 外部链接经真实 HTTP 反序列化路径（client.send + embyJson）从 ExternalUrls 映射，
        // 验证运行时链路而非仅 DTO 直构（EmbyFixtureMappingTest 覆盖后者）。
        assertEquals(
            listOf(
                ExternalLink("IMDb", "https://www.imdb.com/title/tt1234567/"),
                ExternalLink("TheMovieDb", "https://www.themoviedb.org/movie/12345"),
            ),
            detail.externalLinks,
        )
        assertTrue(requestedUrl.contains("/Users/user-1/Items?"))
        assertTrue(requestedUrl.contains("Ids=movie-1"))
        assertTrue(requestedUrl.contains("Fields=Overview%2CProviderIds%2CImageTags%2CPeople"))
        assertFalse(requestedUrl.contains("PrimaryImageAspectRatio"))
        // Fields 必须包含 ExternalUrls，否则 Emby 不会在响应中构造该数组（服务端按 ProviderIds 即时生成）。
        assertTrue(
            requestedUrl.contains("ExternalUrls"),
            "detailQueryParameters 的 Fields 必须请求 ExternalUrls：$requestedUrl",
        )
        // Genres 同为 Fields 门控：详情 hero 流派行依赖 detail.genres；不请求则恒空、UI 整行不出现。
        assertTrue(
            requestedUrl.contains("Genres"),
            "detailQueryParameters 的 Fields 必须请求 Genres：$requestedUrl",
        )
    }

    @Test
    fun detailsDropsNonHttpAndMalformedExternalUrlsWhileKeepingValidLinks() = runTest {
        val response = """
            {
              "Items": [
                {
                  "Id": "movie-ext-filter",
                  "Name": "Filter Test Movie",
                  "Type": "Movie",
                  "ExternalUrls": [
                    { "Name": "IMDb", "Url": "file:///tmp/yanamix-scheme-marker.txt" },
                    { "Name": "TheMovieDb", "Url": "custom-scheme:yanamix-marker" },
                    { "Name": "JS", "Url": "javascript:alert(1)" },
                    { "Name": "SMB", "Url": "smb://server/share/file" },
                    { "Name": "SchemeRelative", "Url": "//evil.example/path" },
                    { "Name": "MissingHost", "Url": "https:///path" },
                    { "Name": "EmbeddedSpace", "Url": "https://example.com/bad url" },
                    { "Name": "ValidHttps", "Url": "  HTTPS://www.imdb.com/title/tt1234567/  " },
                    { "Name": "ValidHttp", "Url": "http://thetvdb.com/series/777" }
                  ],
                  "UserData": { "Played": false, "PlayCount": 0 }
                }
              ],
              "TotalRecordCount": 1
            }
        """
        val datasource = datasourceWith { response }

        val result = datasource.details(session(), MediaRef(serverId, MediaId("movie-ext-filter")))

        val detail = assertIs<DatasourceResult.Success<me.paxton.yanamix.domain.media.MediaDetail>>(result).value
        assertEquals(
            listOf(
                ExternalLink("ValidHttps", "https://www.imdb.com/title/tt1234567/"),
                ExternalLink("ValidHttp", "http://thetvdb.com/series/777"),
            ),
            detail.externalLinks,
        )
    }

    @Test
    fun detailsMapsEpisodeParentLogoAsLogoWhenEpisodeHasNoOwnLogo() = runTest {
        val datasource = datasourceWith { detailEpisodeWithParentLogoResponse }

        val result = datasource.details(session(), MediaRef(serverId, MediaId("episode-1")))

        val detail = assertIs<DatasourceResult.Success<me.paxton.yanamix.domain.media.MediaDetail>>(result).value
        assertEquals("series-1", detail.seriesId?.value, "Episode detail should carry its parent SeriesId")
        val logo = detail.images.firstOrNull { it.kind == MediaImageKind.Logo }
        assertNotNull(logo, "Episode should surface the series logo via ParentLogo fields")
        // The series (parent) item id is used in the URL, not the episode id.
        assertTrue(logo.url.contains("/Items/series-1/Images/Logo"), "Logo URL should target the parent series item: ${logo.url}")
        assertTrue(logo.url.contains("Tag=series-1-logo"), "Logo URL should use the ParentLogoImageTag: ${logo.url}")
    }

    @Test
    fun detailsMapsEpisodeWatchedStateAndImages() = runTest {
        val datasource = datasourceWith { url ->
            when {
                url.contains("/Users/user-1/Items?") && url.contains("Ids=series-1") -> detailSeriesResponse
                url.contains("/Shows/series-1/Seasons") -> seasonsResponse
                url.contains("/Shows/series-1/Episodes") -> episodesResponse
                else -> error("Unexpected URL: $url")
            }
        }

        val result = datasource.details(session(), MediaRef(serverId, MediaId("series-1")))

        val detail = assertIs<DatasourceResult.Success<me.paxton.yanamix.domain.media.MediaDetail>>(result).value
        val inProgressEpisode = detail.episodes.first { it.id.value == "episode-1" }
        assertEquals(WatchStatus.InProgress, inProgressEpisode.watchedState?.status)
        assertEquals(10, inProgressEpisode.watchedState?.position?.position?.inWholeMinutes)
        assertTrue(inProgressEpisode.images.any { it.kind == MediaImageKind.Primary })
        assertTrue(inProgressEpisode.images.none { it.kind == MediaImageKind.Backdrop })
        // 季 Primary 海报也被映射。
        assertTrue(detail.seasons.first().images.any { it.kind == MediaImageKind.Primary })
    }

    @Test
    fun detailsMapsSeriesSeasonsAndEpisodes() = runTest {
        val requestedUrls = mutableListOf<String>()
        val datasource = datasourceWith { url ->
            requestedUrls += url
            when {
                url.contains("/Users/user-1/Items?") && url.contains("Ids=series-1") -> detailSeriesResponse
                url.contains("/Shows/series-1/Seasons") -> seasonsResponse
                url.contains("/Shows/series-1/Episodes") -> episodesResponse
                else -> error("Unexpected URL: $url")
            }
        }

        val result = datasource.details(session(), MediaRef(serverId, MediaId("series-1")))

        val success = assertIs<DatasourceResult.Success<me.paxton.yanamix.domain.media.MediaDetail>>(result)
        val detail = success.value
        assertEquals(MediaType.Series, detail.type)
        assertEquals(2, detail.seasons.size)
        assertEquals("Season 1", detail.seasons[0].title)
        assertEquals(1, detail.seasons[0].seasonNumber)
        assertEquals(2, detail.seasons[0].episodeCount)
        assertEquals(1, detail.seasons[1].episodeCount)
        assertEquals(WatchStatus.Unwatched, detail.seasons[0].watchedState?.status)
        assertTrue(detail.seasons[0].isFavorite)
        assertEquals(2, detail.seasons[0].unplayedItemCount)
        assertEquals(WatchStatus.Watched, detail.seasons[1].watchedState?.status)
        assertEquals(0, detail.seasons[1].unplayedItemCount)
        assertEquals(3, detail.episodes.size)
        assertEquals("Pilot", detail.episodes[0].title)
        assertEquals(1, detail.episodes[0].seasonNumber)
        assertEquals(1, detail.episodes[0].episodeNumber)
        assertEquals(58, detail.episodes[0].runtime?.inWholeMinutes)
        assertTrue(
            requestedUrls.any {
                it.contains("/Shows/series-1/Seasons") &&
                    it.contains("IncludeItemTypes=Season") &&
                    it.contains("EnableUserData=true")
            },
        )
        assertTrue(
            requestedUrls.any {
                it.contains("/Shows/series-1/Episodes") &&
                    it.contains("IncludeItemTypes=Episode") &&
                    it.contains("EnableUserData=true")
            },
        )
    }

    @Test
    fun seriesSeasonsAndEpisodesAreRequestedConcurrently() = runTest {
        // ADR-0056：季与集只依赖 mediaId + userId，互不依赖，故必须并发取——剧集详情此前要等
        // 3 个串行往返（本体 → 季 → 集）。
        //
        // 装置本身就是断言：两个 handler 各自「先报到、再等对方报到」。
        // - 并发 ⇒ 两个请求同时在途，两边都能等到对方，正常返回。
        // - 串行 ⇒ 先发的那个永远等不到后一个（它还没被发出），withTimeout 到点即失败。
        // 这样「退回串行」不是通过计时间快慢来判定，而是直接把它变成一个挂死，不存在临界值。
        val seasonsEntered = CompletableDeferred<Unit>()
        val episodesEntered = CompletableDeferred<Unit>()
        val datasource = datasourceWithSuspendingHandler { url ->
            when {
                url.contains("/Users/user-1/Items?") && url.contains("Ids=series-1") -> detailSeriesResponse
                url.contains("/Shows/series-1/Seasons") -> {
                    seasonsEntered.complete(Unit)
                    episodesEntered.await()
                    seasonsResponse
                }
                url.contains("/Shows/series-1/Episodes") -> {
                    episodesEntered.complete(Unit)
                    seasonsEntered.await()
                    episodesResponse
                }
                else -> error("Unexpected URL: $url")
            }
        }

        // 必须走**真实**时间：runTest 的 withTimeout 用虚拟时钟，而 ktor MockEngine 的响应跑在别的
        // 调度器上，测试调度器一空闲就把虚拟时间推到超时点 ⇒ 并发实现也会被判超时（本例第一版即如此）。
        // Dispatchers.Default 同时提供真实并行，使「两个请求真的同时在途」成立。
        val result = withContext(Dispatchers.Default) {
            withTimeout(10.seconds) {
                datasource.details(session(), MediaRef(serverId, MediaId("series-1")))
            }
        }

        val detail = assertIs<DatasourceResult.Success<me.paxton.yanamix.domain.media.MediaDetail>>(result).value
        // 并发不得改变结果：季 / 集 与串行版本逐字段一致（含由集回填的 episodeCount）。
        assertEquals(2, detail.seasons.size)
        assertEquals(3, detail.episodes.size)
        assertEquals(2, detail.seasons[0].episodeCount)
    }

    @Test
    fun movieDetailsDoesNotRequestSeasonsOrEpisodes() = runTest {
        // 并发改造后仍必须先等本体返回：`isSeries` 只有它能回答。
        // 若为了「更早并发」在不知类型时就发那两个请求，电影会白发两次——本例把这一点钉住。
        val requestedUrls = mutableListOf<String>()
        val datasource = datasourceWith { url ->
            requestedUrls += url
            detailMovieResponse
        }

        assertIs<DatasourceResult.Success<me.paxton.yanamix.domain.media.MediaDetail>>(
            datasource.details(session(), MediaRef(serverId, MediaId("movie-1"))),
        )

        assertEquals(1, requestedUrls.size, "电影只该有一个请求，实际: $requestedUrls")
        assertFalse(requestedUrls.any { it.contains("/Seasons") || it.contains("/Episodes") })
    }

    @Test
    fun detailsWithoutTokenReturnsInvalidSession() = runTest {
        val datasource = datasourceWith { detailMovieResponse }

        val result = datasource.details(session(accessToken = null), MediaRef(serverId, MediaId("movie-1")))

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.InvalidSession>(failure.error)
    }

    /**
     * 同 [datasourceWith]，但 handler 可挂起（ADR-0056 的并发用例需要它在响应里等对方报到）。
     * MockEngine 的 addHandler 本就是 suspend lambda，此处只是把这一能力暴露给调用方。
     */
    private fun datasourceWithSuspendingHandler(
        responseForUrl: suspend (String) -> String,
    ): EmbyDatasource = EmbyDatasource(
        clientProfile = profile,
        clientFactory = { baseUrl, clientProfile, _ ->
            EmbyHttpClient(
                rawBaseUrl = baseUrl,
                clientProfile = clientProfile,
                ktorClient = HttpClient(MockEngine) {
                    install(ContentNegotiation) { json(embyJson) }
                    engine {
                        addHandler { request ->
                            respond(
                                content = responseForUrl(request.url.toString()),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                    }
                },
            )
        },
    )

    private fun datasourceWith(responseForUrl: (String) -> String): EmbyDatasource = EmbyDatasource(
        clientProfile = profile,
        clientFactory = { baseUrl, clientProfile, _ ->
            EmbyHttpClient(
                rawBaseUrl = baseUrl,
                clientProfile = clientProfile,
                ktorClient = HttpClient(MockEngine) {
                    install(ContentNegotiation) { json(embyJson) }
                    engine {
                        addHandler { request ->
                            val url = request.url.toString()
                            respond(
                                content = responseForUrl(url),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                    }
                },
            )
        },
    )

    private fun session(accessToken: String? = "token-1"): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = serverId,
        serverUrl = "https://example.test",
        user = DatasourceUser(UserId("user-1"), "Demo"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = accessToken,
    )

    private companion object {
        const val detailEpisodeWithParentLogoResponse = """
            {
              "Items": [
                {
                  "Id": "episode-1",
                  "Name": "Pilot",
                  "Type": "Episode",
                  "SeriesId": "series-1",
                  "ParentIndexNumber": 1,
                  "IndexNumber": 1,
                  "RunTimeTicks": 34800000000,
                  "ImageTags": { "Primary": "episode-1-primary" },
                  "ParentLogoItemId": "series-1",
                  "ParentLogoImageTag": "series-1-logo"
                }
              ],
              "TotalRecordCount": 1
            }
        """

        const val detailMovieResponse = """
            {
              "Items": [
                {
                  "Id": "movie-1",
                  "Name": "Example Movie",
                  "Type": "Movie",
                  "ParentId": "library-movies",
                  "Overview": "Example overview",
                  "RunTimeTicks": 54000000000,
                  "ProductionYear": 2024,
                  "OfficialRating": "PG-13",
                  "CommunityRating": 8.4,
                  "Genres": ["Action", "Sci-Fi"],
                  "ProviderIds": { "Tmdb": "12345", "Imdb": "tt1234567", "UnknownProvider": "ignored" },
                  "ExternalUrls": [
                    { "Name": "IMDb", "Url": "https://www.imdb.com/title/tt1234567/" },
                    { "Name": "TheMovieDb", "Url": "https://www.themoviedb.org/movie/12345" }
                  ],
                  "ImageTags": { "Primary": "primary-tag" },
                  "BackdropImageTags": ["backdrop-tag"],
                  "People": [
                    { "Id": "person-1", "Name": "Actor One", "Role": "Lead", "Type": "Actor", "PrimaryImageTag": "person-1-primary" },
                    { "Id": "person-2", "Name": "Director One", "Type": "Director" }
                  ],
                  "UserData": {
                    "PlaybackPositionTicks": 3000000000,
                    "Played": false,
                    "PlayCount": 0,
                    "LastPlayedDate": "2026-05-01T12:30:00.0000000Z"
                  }
                }
              ],
              "TotalRecordCount": 1
            }
        """

        const val detailSeriesResponse = """
            {
              "Items": [
                {
                  "Id": "series-1",
                  "Name": "Example Series",
                  "Type": "Series",
                  "ParentId": "library-series",
                  "Overview": "Series overview",
                  "ProductionYear": 2020,
                  "ProviderIds": { "Tvdb": "777" },
                  "ImageTags": { "Primary": "series-primary-tag" },
                  "BackdropImageTags": ["series-backdrop-tag"],
                  "UserData": { "Played": false, "PlayCount": 0 }
                }
              ],
              "TotalRecordCount": 1
            }
        """

        const val seasonsResponse = """
            {
              "Items": [
                                { "Id": "season-1", "Name": "Season 1", "Type": "Season", "IndexNumber": 1, "ImageTags": { "Primary": "season-1-primary" }, "UserData": { "Played": false, "IsFavorite": true, "UnplayedItemCount": 2 } },
                                { "Id": "season-2", "Name": "Season 2", "Type": "Season", "IndexNumber": 2, "UserData": { "Played": true, "IsFavorite": false, "UnplayedItemCount": 0 } }
              ],
              "TotalRecordCount": 2
            }
        """

        const val episodesResponse = """
            {
              "Items": [
                { "Id": "episode-1", "Name": "Pilot", "Type": "Episode", "ParentIndexNumber": 1, "IndexNumber": 1, "RunTimeTicks": 34800000000, "ImageTags": { "Primary": "episode-1-primary" }, "UserData": { "PlaybackPositionTicks": 6000000000, "Played": false, "PlayCount": 0, "LastPlayedDate": "2026-05-02T10:00:00.0000000Z" } },
                { "Id": "episode-2", "Name": "Second", "Type": "Episode", "ParentIndexNumber": 1, "IndexNumber": 2, "RunTimeTicks": 28800000000 },
                { "Id": "episode-3", "Name": "Third", "Type": "Episode", "ParentIndexNumber": 2, "IndexNumber": 1, "RunTimeTicks": 28200000000 }
              ],
              "TotalRecordCount": 3
            }
        """
    }
}
