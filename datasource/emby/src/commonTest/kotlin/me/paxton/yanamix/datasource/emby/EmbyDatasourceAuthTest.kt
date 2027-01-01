package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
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
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId

class EmbyDatasourceAuthTest {
    private val profile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0")

    @Test
    fun authenticateMapsEmbyResponseToDatasourceSession() = runTest {
        val datasource = datasourceWith(HttpStatusCode.OK, authResponse)

        val result = datasource.authenticate(
            DatasourceAuthRequest(
                serverId = ServerId("server-1"),
                serverUrl = "https://example.test",
                username = "demo",
                password = "secret",
            ),
        )

        val success = assertIs<DatasourceResult.Success<DatasourceAuthSession>>(result)
        assertEquals("server-1", success.value.serverId.value)
        assertEquals("https://example.test", success.value.serverUrl)
        assertEquals("session-1", success.value.sessionId)
        assertEquals("token-1", success.value.accessToken)
        assertEquals("user-1", success.value.user.id.value)
        assertEquals(DatasourceAuthState.Authenticated, success.value.authState)
    }

    @Test
    fun authenticateWithEmptyPasswordSerializesEmptyPwFieldAndMapsSession() = runTest {
        var capturedBody = ""
        val datasource = EmbyDatasource(
            clientProfile = profile,
            clientFactory = { baseUrl, clientProfile, _ ->
                EmbyHttpClient(
                    rawBaseUrl = baseUrl,
                    clientProfile = clientProfile,
                    ktorClient = HttpClient(MockEngine) {
                        install(ContentNegotiation) { json(embyJson) }
                        engine {
                            addHandler { request ->
                                capturedBody = request.body.toByteArray().decodeToString()
                                respond(
                                    content = authResponse,
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                )
                            }
                        }
                    },
                )
            },
        )

        val result = datasource.authenticate(
            DatasourceAuthRequest(
                serverId = ServerId("server-1"),
                serverUrl = "https://example.test",
                username = "demo",
                password = "",
            ),
        )

        val success = assertIs<DatasourceResult.Success<DatasourceAuthSession>>(result)
        assertEquals("token-1", success.value.accessToken)
        assertEquals("""{"Username":"demo","Pw":""}""", capturedBody)
    }

    // 分支 2 第 6 项：认证响应缺 SessionInfo 时，sessionId 必须如实为缺失，不能用 access token 冒充——
    // 它随服务器记录写进普通设置（桌面为明文 properties）。修复前 sessionId == "token-1"。
    @Test
    fun authenticateWithoutSessionInfoDoesNotUseTheTokenAsSessionId() = runTest {
        val datasource = datasourceWith(
            HttpStatusCode.OK,
            """{ "AccessToken": "token-1", "User": { "Id": "user-1", "Name": "Demo" } }""",
        )

        val result = datasource.authenticate(
            DatasourceAuthRequest(
                serverId = ServerId("server-1"),
                serverUrl = "https://example.test",
                username = "demo",
                password = "secret",
            ),
        )

        val success = assertIs<DatasourceResult.Success<DatasourceAuthSession>>(result)
        assertEquals("token-1", success.value.accessToken)
        assertFalse(success.value.sessionId == "token-1", "sessionId 不得等于 access token")
        assertEquals(null, success.value.sessionId?.takeIf { it.isNotEmpty() })
    }

    @Test
    fun restoreSessionUsesAuthenticatedSystemInfo() = runTest {
        val datasource = datasourceWith(HttpStatusCode.OK, "{\"Id\":\"server-system\"}")

        val result = datasource.restoreSession(session())

        assertIs<DatasourceResult.Success<DatasourceAuthSession>>(result)
    }

    @Test
    fun testConnectionSurfacesAuthRequiredPublicInfo() = runTest {
        val datasource = datasourceWith(HttpStatusCode.Unauthorized, "{}")

        val result = datasource.testConnection(
            DatasourceConnectionRequest(
                serverId = ServerId("server-1"),
                serverUrl = "https://example.test",
            ),
        )

        val failure = assertIs<DatasourceResult.Failure>(result)
        assertIs<DatasourceError.AuthenticationFailed>(failure.error)
    }

    @Test
    fun librariesMapsUserViewsToLibrarySummaries() = runTest {
        val datasource = datasourceWith(HttpStatusCode.OK, viewsResponse)

        val result = datasource.libraries(session(), LibraryQuery(ServerId("server-1"), setOf(MediaType.Movie)))

        val success = assertIs<DatasourceResult.Success<List<LibrarySummary>>>(result)
        assertEquals(1, success.value.size)
        assertEquals("library-movies", success.value.first().id.value)
        assertEquals("Movies", success.value.first().name)
        assertEquals(setOf(MediaType.Movie), success.value.first().supportedTypes)
    }

    @Test
    fun browseMapsItemsImagesTicksAndUserData() = runTest {
        val datasource = datasourceWith(HttpStatusCode.OK, itemsResponse)

        val result = datasource.browse(session(), MediaQuery(ServerId("server-1"), libraryId = me.paxton.yanamix.domain.id.LibraryId("library-movies")))

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertEquals(1, success.value.items.size)
        val item = success.value.items.first()
        assertEquals("movie-1", item.ref.mediaId.value)
        assertEquals("Example Movie", item.title)
        assertEquals(MediaType.Movie, item.type)
        assertEquals(2024, item.productionYear)
        assertEquals(2024, item.productionEndYear)
        assertEquals(90, item.runtime?.inWholeMinutes)
        assertTrue(item.images.first().url.startsWith("https://example.test/Items/movie-1/Images/Primary"))
        assertTrue(item.images.first().url.contains("Tag=primary-tag"))
        val watchedState = assertNotNull(item.watchedState)
        assertEquals(WatchStatus.InProgress, watchedState.status)
        assertEquals(5, watchedState.position?.position?.inWholeMinutes)
        assertEquals(90, watchedState.position?.duration?.inWholeMinutes)
    }

    @Test
    fun browseMapsPremiereDateToProductionYearWhenProductionYearIsMissing() = runTest {
        val datasource = datasourceWith(HttpStatusCode.OK, premiereDateOnlyItemsResponse)

        val result = datasource.browse(session(), MediaQuery(ServerId("server-1")))

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        val item = success.value.items.single()
        assertEquals("movie-premiere-only", item.ref.mediaId.value)
        assertEquals(1999, item.productionYear)
        assertEquals(1999, item.productionEndYear)
    }

    @Test
    fun browseIncludesRequestedMediaTypesLimitAndSort() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith(HttpStatusCode.OK, itemsResponse) { requestedUrl = it }

        val result = datasource.browse(
            session(),
            MediaQuery(
                serverId = ServerId("server-1"),
                libraryId = me.paxton.yanamix.domain.id.LibraryId("library-movies"),
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
                sort = me.paxton.yanamix.domain.media.MediaSort(
                    me.paxton.yanamix.domain.media.MediaSortField.CreatedAt,
                    me.paxton.yanamix.domain.media.SortDirection.Descending,
                ),
                page = me.paxton.yanamix.domain.media.PageRequest(limit = 15),
            ),
        )

        assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertTrue(requestedUrl.contains("IncludeItemTypes=Movie%2CSeries"))
        assertTrue(requestedUrl.contains("Limit=15"))
        assertTrue(requestedUrl.contains("SortBy=DateCreated"))
        assertTrue(requestedUrl.contains("SortOrder=Descending"))
        assertTrue(requestedUrl.contains("PremiereDate"))
        assertTrue(requestedUrl.contains("EndDate"))
    }

    @Test
    fun latestUsesSuggestionsEndpointWhenPersonalizedResultsExist() = runTest {
        // 推荐页主路径（ADR-0036 v1.4）：/Users/{UserId}/Suggestions 只回裸条目（忽略 Fields），
        // 故取其 Id 后走 /Items?Ids= 两步补全完整元数据，不请求 /Items/Latest 回退链路。
        val requestedUrls = mutableListOf<String>()
        val datasource = datasourceWith { url ->
            requestedUrls += url
            when {
                url.contains("/Users/user-1/Suggestions") -> suggestionsItemsResponse
                url.contains("/Users/user-1/Items/Latest") -> latestLatestIdsResponse
                url.contains("/Users/user-1/Items") -> suggestionsDetailItemsResponse
                else -> error("Unexpected URL: $url")
            }
        }

        val result = datasource.latest(
            session(),
            MediaQuery(
                serverId = ServerId("server-1"),
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
            ),
        )

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertEquals(listOf("suggested-movie", "suggested-series"), success.value.items.map { it.ref.mediaId.value })
        // 补全步骤（/Items?Ids=）带回门控字段：评分/分级/题材现在映射进 MediaItem（修复轮播只显示年份+类型）。
        val movie = success.value.items.first { it.ref.mediaId.value == "suggested-movie" }
        assertEquals(8.5, movie.communityRating)
        assertEquals("PG-13", movie.contentRating)
        assertEquals(listOf("Action", "Sci-Fi"), movie.genres)
        val suggestionsUrl = requestedUrls.first { it.contains("/Users/user-1/Suggestions") }
        // Recursive=true 与 IncludeItemTypes 同发（ADR-0036 修订）：与 resume/browse 查询构造器一致。
        // 注：部分服务器即便带此参数 IncludeItemTypes 仍不可靠（ADR-0025），故补全后另有客户端类型
        // 收敛兜底，见 latestKeepsOnlyRequestedMediaTypesWhenSuggestionsReturnMixedTypes。
        assertTrue(suggestionsUrl.contains("Recursive=true"))
        assertTrue(suggestionsUrl.contains("IncludeItemTypes=Movie%2CSeries"))
        // 补全请求命中 /Items（非 /Items/Latest 回退链路）。
        assertTrue(requestedUrls.any { it.contains("/Users/user-1/Items") && it.contains("Ids=") })
        assertFalse(requestedUrls.any { it.contains("/Users/user-1/Items/Latest") })
    }

    @Test
    fun latestKeepsOnlyRequestedMediaTypesWhenSuggestionsReturnMixedTypes() = runTest {
        // 客户端类型收敛（ADR-0025 / ADR-0036 v1.3、v1.4）：部分 Emby 服务器即便请求带
        // IncludeItemTypes=Movie,Series&Recursive=true，仍返回 CollectionFolder/BoxSet 等非请求
        // 类型（IncludeItemTypes 运行时不可靠）。v1.4 起类型收敛发生在补全响应（/Items?Ids=）上：
        // latest() 必须按 query.mediaTypes 收敛，剔除这些「打不开详情页」的奇怪条目，只保留 Movie/Series。
        val datasource = datasourceWith { url ->
            when {
                url.contains("/Users/user-1/Suggestions") -> mixedTypeSuggestionsResponse
                url.contains("/Users/user-1/Items") -> mixedTypeDetailItemsResponse
                else -> error("Unexpected URL: $url")
            }
        }

        val result = datasource.latest(
            session(),
            MediaQuery(
                serverId = ServerId("server-1"),
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
            ),
        )

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        // 只保留 Movie/Series，CollectionFolder/BoxSet 被剔除。
        assertEquals(listOf("suggested-movie", "suggested-series"), success.value.items.map { it.ref.mediaId.value })
    }

    @Test
    fun latestFallsBackToRecentlyAddedWhenSuggestionsAreEmpty() = runTest {
        // 回退路径（ADR-0036）：Suggestions「成功但为空」（新用户/无观看历史）时，
        // 回退到 /Items/Latest 两步流程（Step 1 轻量拿 ID，Step 2 按 ID 拉完整字段）。
        // 同时校验 Step 1 保持轻量：不带日期字段。
        val requestedUrls = mutableListOf<String>()
        val datasource = datasourceWith { url ->
            requestedUrls += url
            when {
                url.contains("/Users/user-1/Suggestions") -> emptySuggestionsResponse
                url.contains("/Users/user-1/Items/Latest") -> latestLatestIdsResponse
                url.contains("/Users/user-1/Items") -> latestDetailItemsResponse
                else -> error("Unexpected URL: $url")
            }
        }

        val result = datasource.latest(
            session(),
            MediaQuery(
                serverId = ServerId("server-1"),
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
            ),
        )

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertEquals(listOf("latest-movie", "latest-series"), success.value.items.map { it.ref.mediaId.value })
        assertTrue(requestedUrls.any { it.contains("/Users/user-1/Suggestions") })
        val idsStepUrl = requestedUrls.first { it.contains("/Users/user-1/Items/Latest") }
        assertFalse(idsStepUrl.contains("PremiereDate"))
        assertFalse(idsStepUrl.contains("EndDate"))
    }

    @Test
    fun latestFallsBackToRecentlyAddedWhenSuggestionsRequestFails() = runTest {
        // 回退（用户需求 §一.2 / ADR-0036 v1.5）：Suggestions 请求失败（此处状态码 500）时，
        // 记录 Warning 后回退到 /Items/Latest 最新入库两步流程（非静默降级），
        // 保证首页推荐区不因个性化端点故障而空白。
        val requestedUrls = mutableListOf<String>()
        val datasource = datasourceWithResponses(onRequestUrl = { requestedUrls += it }) { url ->
            when {
                url.contains("/Users/user-1/Suggestions") -> HttpStatusCode.InternalServerError to "{}"
                url.contains("/Users/user-1/Items/Latest") -> HttpStatusCode.OK to latestLatestIdsResponse
                url.contains("/Users/user-1/Items") -> HttpStatusCode.OK to latestDetailItemsResponse
                else -> error("Unexpected URL: $url")
            }
        }

        val result = datasource.latest(
            session(),
            MediaQuery(
                serverId = ServerId("server-1"),
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
            ),
        )

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertEquals(listOf("latest-movie", "latest-series"), success.value.items.map { it.ref.mediaId.value })
        assertTrue(requestedUrls.any { it.contains("/Users/user-1/Suggestions") })
        // 回退确实发生：命中 /Items/Latest 链路。
        assertTrue(requestedUrls.any { it.contains("/Users/user-1/Items/Latest") })
    }

    @Test
    fun latestSurfacesFailureWhenSuggestionsAndFallbackBothFail() = runTest {
        // 错误暴露（ADR-0036 v1.5 / AGENTS.md）：Suggestions 与回退的 /Items/Latest 均失败（此处都 500）时，
        // 返回真实失败，不伪造成功、不吞异常；且回退确实被尝试过（命中 /Items/Latest）。
        val requestedUrls = mutableListOf<String>()
        val datasource = datasourceWith(HttpStatusCode.InternalServerError, "{}") { requestedUrls += it }

        val result = datasource.latest(
            session(),
            MediaQuery(
                serverId = ServerId("server-1"),
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
            ),
        )

        assertIs<DatasourceResult.Failure>(result)
        assertTrue(requestedUrls.any { it.contains("/Users/user-1/Suggestions") })
        assertTrue(requestedUrls.any { it.contains("/Users/user-1/Items/Latest") })
    }

    @Test
    fun watchHistoryUsesResumeEndpointAndMapsEpisodeDisplayMetadata() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith(HttpStatusCode.OK, resumeItemsResponse) { requestedUrl = it }

        val result = datasource.watchHistory(
            session(),
            MediaQuery(
                serverId = ServerId("server-1"),
                mediaTypes = setOf(MediaType.Movie, MediaType.Episode),
            ),
        )

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertEquals(2, success.value.items.size)
        val episode = success.value.items.first()
        assertEquals("episode-1", episode.ref.mediaId.value)
        assertEquals(MediaType.Episode, episode.type)
        assertEquals("Pilot", episode.title)
        assertEquals("Example Series", episode.seriesTitle)
        assertEquals("series-1", episode.seriesRef?.mediaId?.value)
        assertEquals(1, episode.seasonNumber)
        assertEquals(2, episode.episodeNumber)
        assertEquals(10, episode.watchedState?.position?.position?.inWholeMinutes)
        assertEquals(45, episode.watchedState?.position?.duration?.inWholeMinutes)
        assertTrue(requestedUrl.contains("/Users/user-1/Items/Resume"))
        assertTrue(requestedUrl.contains("IncludeItemTypes=Movie%2CEpisode"))
        assertTrue(requestedUrl.contains("Recursive=true"))
        assertTrue(requestedUrl.contains("EnableUserData=true"))
        assertFalse(requestedUrl.contains("PremiereDate"))
        assertFalse(requestedUrl.contains("EndDate"))
    }

    @Test
    fun searchMapsItemsAndUsesSearchQueryParameters() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith(HttpStatusCode.OK, itemsResponse) { requestedUrl = it }

        val result = datasource.search(session(), SearchQuery(ServerId("server-1"), keyword = "Example Movie"))

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertEquals(1, success.value.items.size)
        assertTrue(requestedUrl.contains("/Users/user-1/Items"))
        assertTrue(requestedUrl.contains("SearchTerm=Example+Movie"))
        assertTrue(requestedUrl.contains("Recursive=true"))
        assertTrue(requestedUrl.contains("EnableUserData=true"))
        assertTrue(requestedUrl.contains("PremiereDate"))
        assertTrue(requestedUrl.contains("EndDate"))
    }

    @Test
    fun searchIncludesRequestedMediaTypes() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith(HttpStatusCode.OK, itemsResponse) { requestedUrl = it }

        val result = datasource.search(
            session(),
            SearchQuery(
                serverId = ServerId("server-1"),
                keyword = "Example",
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
            ),
        )

        assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertTrue(requestedUrl.contains("IncludeItemTypes=Movie%2CSeries"))
    }

    @Test
    fun searchMapsSeriesEpisodeCountFromRecursiveItemCount() = runTest {
        // Series 集数角标语义为「全季总集数」= RecursiveItemCount（62），而非 ChildCount（5=季数）。
        val datasource = datasourceWith(HttpStatusCode.OK, seriesItemsResponse)

        val result = datasource.search(
            session(),
            SearchQuery(
                serverId = ServerId("server-1"),
                keyword = "Example Series",
                mediaTypes = setOf(MediaType.Series),
            ),
        )

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        val series = success.value.items.single()
        assertEquals(MediaType.Series, series.type)
        assertEquals(2008, series.productionYear)
        assertEquals(2013, series.productionEndYear)
        assertEquals(62, series.episodeCount)
    }

    @Test
    fun searchResolvesDisplayRatingWithCriticRatingFallback() = runTest {
        // 评分解析（ADR-0040 v1.3）：CommunityRating 优先（0-10）；缺失时回退 CriticRating 并 /10 归一化
        // （0-100 RT 番茄计 → 0-10）；两者均缺失为 null（角标不显示）。
        val datasource = datasourceWith(HttpStatusCode.OK, ratingFallbackItemsResponse)

        val result = datasource.search(
            session(),
            SearchQuery(
                serverId = ServerId("server-1"),
                keyword = "Example",
                mediaTypes = setOf(MediaType.Movie),
            ),
        )

        val success = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        val byId = success.value.items.associateBy { it.ref.mediaId.value }
        // CommunityRating=7.5 优先，不被 CriticRating=85 覆盖。
        assertEquals(7.5, byId["movie-community"]?.communityRating)
        // CommunityRating 缺失，回退 CriticRating=85 → /10 归一化为 8.5。
        assertEquals(8.5, byId["movie-critic-only"]?.communityRating)
        // 两者均缺失，为 null。
        assertEquals(null, byId["movie-none"]?.communityRating)
    }

    @Test
    fun searchResultsCombinesMediaAndPersonResults() = runTest {
        val requestedUrls = mutableListOf<String>()
        val datasource = datasourceWith { url ->
            requestedUrls += url
            when {
                url.contains("/Users/user-1/Items") -> itemsResponse
                url.contains("/Persons?") -> personsResponse
                else -> error("Unexpected URL: $url")
            }
        }

        val result = datasource.searchResults(
            session(),
            SearchQuery(
                serverId = ServerId("server-1"),
                keyword = "Example",
                mediaTypes = setOf(MediaType.Movie),
                includePeople = true,
            ),
        )

        val success = assertIs<DatasourceResult.Success<PagedResult<SearchResult>>>(result)
        assertEquals(2, success.value.items.size)
        val media = assertIs<SearchResult.Media>(success.value.items[0]).item
        assertEquals("PG-13", media.contentRating)
        assertEquals(listOf("Action", "Sci-Fi"), media.genres)
        assertEquals(listOf("Sci-Fi", "Dream"), media.tags)
        assertTrue(media.images.any { it.kind.name == "Banner" })
        val person = assertIs<SearchResult.Person>(success.value.items[1]).person
        assertEquals("person-1", person.ref.personId.value)
        assertEquals("Actor One", person.name)
        assertTrue(requestedUrls.any { it.contains("/Users/user-1/Items") && it.contains("IncludeItemTypes=Movie") })
        assertTrue(requestedUrls.any { it.contains("/Users/user-1/Items") && it.contains("Genres") })
        assertTrue(requestedUrls.any { it.contains("/Persons?") && it.contains("SearchTerm=Example") && it.contains("UserId=user-1") })
    }

    @Test
    fun searchSuggestionsUseSearchHintsEndpointAndMapText() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith(HttpStatusCode.OK, searchHintsResponse) { requestedUrl = it }

        val result = datasource.searchSuggestions(session(), SearchSuggestionQuery(ServerId("server-1")))

        val success = assertIs<DatasourceResult.Success<List<SearchSuggestion>>>(result)
        assertEquals(listOf("Inception", "Breaking Bad"), success.value.map { it.text })
        assertTrue(requestedUrl.contains("/Search/Hints"))
        assertTrue(requestedUrl.contains("SearchTerm="))
        assertTrue(requestedUrl.contains("UserId=user-1"))
    }

    @Test
    fun searchSuggestionsAcceptsRawArrayResponse() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith(
            HttpStatusCode.OK,
            """
                [
                    {
                        "Name": "Inception",
                        "MatchedTerm": "Inception"
                    },
                    {
                        "Name": "Breaking Bad"
                    }
                ]
            """,
        ) { requestedUrl = it }

        val result = datasource.searchSuggestions(session(), SearchSuggestionQuery(ServerId("server-1")))

        val success = assertIs<DatasourceResult.Success<List<SearchSuggestion>>>(result)
        assertEquals(listOf("Inception", "Breaking Bad"), success.value.map { it.text })
        assertTrue(requestedUrl.contains("/Search/Hints"))
        assertTrue(requestedUrl.contains("SearchTerm="))
        assertTrue(requestedUrl.contains("UserId=user-1"))
    }

    @Test
    fun searchSuggestionsUsesLatestTitlesWhenHintsAreEmpty() = runTest {
        // /Search/Hints 空结果时，searchSuggestions 回退到标准 /Users/{id}/Items 端点
        // （SortBy=DateCreated 取最新条目标题），见 EmbyDatasource.loadLatestSuggestionTexts()。
        val requestedUrls = mutableListOf<String>()
        val datasource = datasourceWith { url ->
            requestedUrls += url
            when {
                url.contains("/Search/Hints") -> "[]"
                url.contains("/Users/user-1/Items") -> latestDetailItemsResponse
                else -> error("Unexpected URL: $url")
            }
        }

        val result = datasource.searchSuggestions(session(), SearchSuggestionQuery(ServerId("server-1")))

        val success = assertIs<DatasourceResult.Success<List<SearchSuggestion>>>(result)
        assertEquals(listOf("Latest Movie", "Latest Series"), success.value.map { it.text })
        assertTrue(requestedUrls.any { it.contains("/Search/Hints") && it.contains("SearchTerm=") })
        assertTrue(
            requestedUrls.any {
                it.contains("/Users/user-1/Items") &&
                    it.contains("IncludeItemTypes=Movie%2CSeries") &&
                    it.contains("SortBy=DateCreated") &&
                    it.contains("Limit=100")
            },
        )
    }

    @Test
    fun searchFilterOptionsUseServerOptionEndpoints() = runTest {
        val requestedUrls = mutableListOf<String>()
        val datasource = datasourceWith { url ->
            requestedUrls += url
            when {
                url.contains("/Genres") && !url.contains("StartIndex") -> filterOptionResponse(
                    FilterOption("Drama"),
                    FilterOption("Sci-Fi"),
                    totalRecordCount = 3,
                )
                url.contains("/Genres") && url.contains("StartIndex=2") -> filterOptionResponse(
                    FilterOption("Library-wide genre"),
                    totalRecordCount = 3,
                )
                url.contains("/Tags") && !url.contains("StartIndex") -> filterOptionResponse(
                    FilterOption("Drama"),
                    FilterOption("Sci-Fi"),
                    totalRecordCount = 3,
                )
                url.contains("/Tags") && url.contains("StartIndex=2") -> filterOptionResponse(
                    FilterOption("Library-wide tag"),
                    totalRecordCount = 3,
                )
                url.contains("/Years") -> filterOptionResponse("1", "1967", "2024")
                url.contains("/OfficialRatings") -> filterOptionResponse("PG-13", "TV-MA")
                else -> error("Unexpected URL: $url")
            }
        }

        val result = datasource.searchFilterOptions(session(), SearchFilterOptionsQuery(ServerId("server-1")))

        val success = assertIs<DatasourceResult.Success<me.paxton.yanamix.domain.media.SearchFilterOptions>>(result)
        assertEquals(listOf("Drama", "Library-wide genre", "Sci-Fi"), success.value.genres)
        assertEquals(listOf("Drama", "Library-wide tag", "Sci-Fi"), success.value.tags)
        assertEquals(listOf(2024, 1967), success.value.years)
        assertEquals(listOf("PG-13", "TV-MA"), success.value.officialRatings)
        assertTrue(requestedUrls.any { it.contains("/Genres") })
        assertTrue(requestedUrls.any { it.contains("/Tags") })
        assertTrue(requestedUrls.any { it.contains("/Years") })
        assertTrue(requestedUrls.any { it.contains("/OfficialRatings") })
        assertTrue(requestedUrls.any { it.contains("/Genres") && it.contains("StartIndex=2") })
        assertTrue(requestedUrls.any { it.contains("/Tags") && it.contains("StartIndex=2") })
        requestedUrls.forEach { url ->
            assertTrue(url.contains("UserId=user-1"))
            assertTrue(url.contains("Recursive=true"))
        }
        requestedUrls.forEach { url ->
            assertTrue(url.contains("IncludeItemTypes=Movie%2CSeries"))
        }
    }

    @Test
    fun listQueriesAlwaysIncludeExplicitTypesAndTotalCountWhenRequested() = runTest {
        var requestedUrl = ""
        val datasource = datasourceWith(HttpStatusCode.OK, itemsResponse) { requestedUrl = it }

        val result = datasource.browse(
            session(),
            MediaQuery(
                serverId = ServerId("server-1"),
                mediaTypes = setOf(MediaType.Movie, MediaType.Series),
                enableTotalRecordCount = true,
            ),
        )

        assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(result)
        assertTrue(requestedUrl.contains("IncludeItemTypes=Movie%2CSeries"))
        assertTrue(requestedUrl.contains("EnableTotalRecordCount=true"))
    }

    @Test
    fun userActivityQueriesExposeTheirOwnResponseDate() = runTest {
        val requestedUrls = mutableListOf<String>()
        val datasource = EmbyDatasource(clientProfile = profile, clientFactory = { baseUrl, clientProfile, _ ->
            EmbyHttpClient(rawBaseUrl = baseUrl, clientProfile = clientProfile, ktorClient = HttpClient(MockEngine) {
                install(ContentNegotiation) { json(embyJson) }
                engine {
                    addHandler { request ->
                        requestedUrls += request.url.toString()
                        val date = if (request.url.encodedPath.endsWith("/Resume")) {
                            "Sun, 30 Aug 2026 07:31:21 GMT"
                        } else {
                            "Sun, 30 Aug 2026 07:31:31 GMT"
                        }
                        respond("""{"Items":[],"TotalRecordCount":0}""", HttpStatusCode.OK,
                            headersOf(HttpHeaders.ContentType to listOf(ContentType.Application.Json.toString()),
                                HttpHeaders.Date to listOf(date)))
                    }
                }
            })
        })
        val query = MediaQuery(ServerId("server-1"), mediaTypes = setOf(MediaType.Movie, MediaType.Series, MediaType.Episode),
            recursive = true, enableTotalRecordCount = true)
        val history = assertIs<DatasourceResult.Success<PagedResult<MediaItem>>>(datasource.watchHistory(session(), query))
        val favorites = assertIs<DatasourceResult.Success<PagedResult<SearchResult>>>(datasource.favorites(session(), query))
        assertEquals(Instant.parse("2026-08-30T07:31:21Z"), history.serverDate)
        assertEquals(Instant.parse("2026-08-30T07:31:31Z"), favorites.serverDate)
        assertEquals(2, requestedUrls.size, "Date must come from the activity responses, not a probe request")
        assertTrue(requestedUrls.all { it.contains("IncludeItemTypes=Movie%2CSeries%2CEpisode") })
    }

    @Test
    fun searchFilterOptionsWithoutTotalRecordCountContinueUntilAnEmptyPage() = runTest {
        val requestedUrls = mutableListOf<String>()
        val datasource = datasourceWith { url ->
            requestedUrls += url
            if (url.contains("StartIndex=1")) {
                """{"Items":[]}"""
            } else {
                when {
                    url.contains("/Genres") -> """{"Items":[{"Name":"Drama"}]}"""
                    url.contains("/Tags") -> """{"Items":[{"Name":"tag-1"}]}"""
                    url.contains("/Years") -> """{"Items":[{"Name":"2024"}]}"""
                    url.contains("/OfficialRatings") -> """{"Items":[{"Name":"PG-13"}]}"""
                    else -> error("Unexpected URL: $url")
                }
            }
        }

        val result = datasource.searchFilterOptions(session(), SearchFilterOptionsQuery(ServerId("server-1")))

        val success = assertIs<DatasourceResult.Success<me.paxton.yanamix.domain.media.SearchFilterOptions>>(result)
        assertEquals(listOf("Drama"), success.value.genres)
        assertEquals(listOf("tag-1"), success.value.tags)
        assertEquals(listOf(2024), success.value.years)
        assertEquals(listOf("PG-13"), success.value.officialRatings)
        assertEquals(4, requestedUrls.count { it.contains("StartIndex=1") })
    }

    @Test
    fun searchResultsRunsMediaAndPersonRequestsConcurrentlyAndPreservesOrder() = runTest {
        val mediaStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val peopleStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val datasource = EmbyDatasource(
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
                                val body = when {
                                    url.contains("/Users/user-1/Items") -> {
                                        mediaStarted.complete(Unit)
                                        peopleStarted.await()
                                        itemsResponse
                                    }
                                    url.contains("/Persons?") -> {
                                        peopleStarted.complete(Unit)
                                        mediaStarted.await()
                                        personsResponse
                                    }
                                    else -> error("Unexpected URL: $url")
                                }
                                respond(
                                    content = body,
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                )
                            }
                        }
                    },
                )
            },
        )

        val result = datasource.searchResults(
            session(),
            SearchQuery(
                serverId = ServerId("server-1"),
                keyword = "Example",
                mediaTypes = setOf(MediaType.Movie),
                includePeople = true,
            ),
        )

        val success = assertIs<DatasourceResult.Success<PagedResult<SearchResult>>>(result)
        assertEquals(2, success.value.items.size)
        assertIs<SearchResult.Media>(success.value.items[0])
        assertIs<SearchResult.Person>(success.value.items[1])
    }

    @Test
    fun searchFilterOptionsRunsAllFourEndpointsConcurrently() = runTest {
        val genresStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val tagsStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val yearsStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val ratingsStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        suspend fun awaitAllStarted() {
            genresStarted.await()
            tagsStarted.await()
            yearsStarted.await()
            ratingsStarted.await()
        }

        val datasource = EmbyDatasource(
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
                                val body = when {
                                    url.contains("/Genres") -> {
                                        genresStarted.complete(Unit)
                                        awaitAllStarted()
                                        filterOptionResponse("Sci-Fi", "Drama", "Drama")
                                    }
                                    url.contains("/Tags") -> {
                                        tagsStarted.complete(Unit)
                                        awaitAllStarted()
                                        filterOptionResponse("Space", "Classic", "Space")
                                    }
                                    url.contains("/Years") -> {
                                        yearsStarted.complete(Unit)
                                        awaitAllStarted()
                                        filterOptionResponse("1999", "2024", "1", "2024")
                                    }
                                    url.contains("/OfficialRatings") -> {
                                        ratingsStarted.complete(Unit)
                                        awaitAllStarted()
                                        filterOptionResponse("TV-MA", "PG-13", "PG-13")
                                    }
                                    else -> error("Unexpected URL: $url")
                                }
                                respond(
                                    content = body,
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                )
                            }
                        }
                    },
                )
            },
        )

        val result = datasource.searchFilterOptions(session(), SearchFilterOptionsQuery(ServerId("server-1")))

        val success = assertIs<DatasourceResult.Success<me.paxton.yanamix.domain.media.SearchFilterOptions>>(result)
        assertEquals(listOf("Drama", "Sci-Fi"), success.value.genres)
        assertEquals(listOf("Classic", "Space"), success.value.tags)
        assertEquals(listOf(2024, 1999), success.value.years)
        assertEquals(listOf("PG-13", "TV-MA"), success.value.officialRatings)
    }

    private fun datasourceWith(
        status: HttpStatusCode,
        content: String,
        onRequestUrl: (String) -> Unit = {},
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
                            onRequestUrl(request.url.toString())
                            respond(
                                content = content,
                                status = status,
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

    private fun datasourceWithResponses(
        onRequestUrl: (String) -> Unit = {},
        responseForUrl: (String) -> Pair<HttpStatusCode, String>,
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
                            val url = request.url.toString()
                            onRequestUrl(url)
                            val (status, body) = responseForUrl(url)
                            respond(
                                content = body,
                                status = status,
                                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                            )
                        }
                    }
                },
            )
        },
    )

    private fun session(): DatasourceAuthSession = DatasourceAuthSession(
        sessionId = "session-1",
        serverId = ServerId("server-1"),
        serverUrl = "https://example.test",
        user = DatasourceUser(UserId("user-1"), "Demo"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = "token-1",
    )

    private companion object {
        const val authResponse = """
            {
              "AccessToken": "token-1",
              "User": { "Id": "user-1", "Name": "Demo" },
              "SessionInfo": { "Id": "session-1", "UserId": "user-1" }
            }
        """

                const val viewsResponse = """
                        {
                            "Items": [
                                { "Id": "library-movies", "Name": "Movies", "Type": "CollectionFolder", "CollectionType": "movies" },
                                { "Id": "library-series", "Name": "Shows", "Type": "CollectionFolder", "CollectionType": "tvshows" }
                            ],
                            "TotalRecordCount": 2
                        }
                """

                const val itemsResponse = """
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
                                    "EndDate": "2024-12-31T00:00:00.0000000Z",
                                    "OfficialRating": "PG-13",
                                    "Genres": ["Action", "Sci-Fi"],
                                    "Tags": ["Sci-Fi", "Dream"],
                                    "ImageTags": { "Primary": "primary-tag", "Banner": "banner-tag" },
                                    "UserData": {
                                        "PlaybackPositionTicks": 3000000000,
                                        "Played": false,
                                        "PlayCount": 0
                                    }
                                }
                            ],
                            "TotalRecordCount": 1
                        }
                """

        const val seriesItemsResponse = """
                {
                    "Items": [
                        {
                            "Id": "series-1",
                            "Name": "Example Series",
                            "Type": "Series",
                            "ProductionYear": 2008,
                            "EndDate": "2013-09-29T00:00:00.0000000Z",
                            "ChildCount": 5,
                            "RecursiveItemCount": 62,
                            "ImageTags": { "Primary": "series-primary-tag", "Banner": "series-banner-tag" },
                            "BackdropImageTags": ["series-backdrop-tag"]
                        }
                    ],
                    "TotalRecordCount": 1
                }
        """

        const val ratingFallbackItemsResponse = """
                {
                    "Items": [
                        {
                            "Id": "movie-community",
                            "Name": "Community Movie",
                            "Type": "Movie",
                            "CommunityRating": 7.5,
                            "CriticRating": 85
                        },
                        {
                            "Id": "movie-critic-only",
                            "Name": "Critic Only Movie",
                            "Type": "Movie",
                            "CriticRating": 85
                        },
                        {
                            "Id": "movie-none",
                            "Name": "No Rating Movie",
                            "Type": "Movie"
                        }
                    ],
                    "TotalRecordCount": 3
                }
        """

        const val premiereDateOnlyItemsResponse = """
                {
                    "Items": [
                        {
                            "Id": "movie-premiere-only",
                            "Name": "Premiere Only Movie",
                            "Type": "Movie",
                            "PremiereDate": "1999-03-31T00:00:00.0000000Z",
                            "EndDate": "1999-12-31T00:00:00.0000000Z"
                        }
                    ],
                    "TotalRecordCount": 1
                }
        """

        const val resumeItemsResponse = """
                {
                    "Items": [
                                {
                                    "Id": "episode-1",
                                    "Name": "Pilot",
                                    "Type": "Episode",
                                    "SeriesId": "series-1",
                                    "SeriesName": "Example Series",
                                    "ParentIndexNumber": 1,
                                    "IndexNumber": 2,
                                    "RunTimeTicks": 27000000000,
                                    "ImageTags": { "Primary": "episode-primary-tag" },
                                    "UserData": {
                                        "PlaybackPositionTicks": 6000000000,
                                        "Played": false,
                                        "PlayCount": 0
                                    }
                                },
                                {
                                    "Id": "movie-1",
                                    "Name": "Example Movie",
                                    "Type": "Movie",
                                    "RunTimeTicks": 54000000000,
                                    "ImageTags": { "Primary": "movie-primary-tag" },
                                    "UserData": {
                                        "PlaybackPositionTicks": 3000000000,
                                        "Played": false,
                                        "PlayCount": 0
                                    }
                                }
                            ],
                            "TotalRecordCount": 2
                        }
                """

                const val personsResponse = """
                        {
                            "Items": [
                                {
                                    "Id": "person-1",
                                    "Name": "Actor One",
                                    "Type": "Person",
                                    "Overview": "Bio text",
                                    "ImageTags": { "Primary": "person-primary" }
                                }
                            ],
                            "TotalRecordCount": 1
                        }
                """

        const val searchHintsResponse = """
                {
                    "SearchHints": [
                        {
                            "Name": "Inception",
                            "MatchedTerm": "Inception"
                        },
                        {
                            "Name": "Breaking Bad"
                        }
                    ],
                    "TotalRecordCount": 2
                }
        """

        // /Users/{UserId}/Suggestions 的对象型响应（EmbyQueryResultDto 形状，含完整字段）：
        // 推荐页主路径（ADR-0036），一步返回个性化条目。
        const val suggestionsItemsResponse = """
                {
                    "Items": [
                        {
                            "Id": "suggested-movie",
                            "Name": "Suggested Movie",
                            "Type": "Movie"
                        },
                        {
                            "Id": "suggested-series",
                            "Name": "Suggested Series",
                            "Type": "Series"
                        }
                    ],
                    "TotalRecordCount": 2
                }
        """

        // Suggestions 返回混杂类型的响应：即便请求带 IncludeItemTypes=Movie,Series&Recursive=true，
        // 部分 Emby 服务器（实测 emby.bangumi.ca）仍返回库视图文件夹/合集等非请求类型（ADR-0025：
        // IncludeItemTypes 运行时不可靠）。用于验证 latest() 在客户端按 mediaTypes 收敛，剔除
        // CollectionFolder/BoxSet，只保留 Movie/Series。
        const val mixedTypeSuggestionsResponse = """
                {
                    "Items": [
                        {
                            "Id": "suggested-movie",
                            "Name": "Suggested Movie",
                            "Type": "Movie"
                        },
                        {
                            "Id": "library-folder",
                            "Name": "电影库",
                            "Type": "CollectionFolder"
                        },
                        {
                            "Id": "some-boxset",
                            "Name": "合集",
                            "Type": "BoxSet"
                        },
                        {
                            "Id": "suggested-series",
                            "Name": "Suggested Series",
                            "Type": "Series"
                        }
                    ],
                    "TotalRecordCount": 4
                }
        """

        // Suggestions「成功但为空」的响应：触发回退到 /Items/Latest（ADR-0036）。
        const val emptySuggestionsResponse = """
                {
                    "Items": [],
                    "TotalRecordCount": 0
                }
        """

        // /Items/Latest 的轻量响应：Emby 该端点直接返回裸数组（不含完整字段），
        // 回退链路第一步仅用它拿 ID 列表。见 EmbyDatasource.latestByRecentlyAdded() Step 1。
        const val latestLatestIdsResponse = """
                [
                    {
                        "Id": "latest-movie",
                        "Name": "Latest Movie",
                        "Type": "Movie"
                    },
                    {
                        "Id": "latest-series",
                        "Name": "Latest Series",
                        "Type": "Series"
                    }
                ]
        """

        // 标准 /Items 端点的对象型响应（EmbyQueryResultDto 形状）：
        // 回退链路第二步按 Ids 拉取完整元数据，searchSuggestions 空 hints 回退也用它取标题。
        // 与 latestLatestIdsResponse 保持相同的 Id/Name，以便两步链路按 Id 关联。
        const val latestDetailItemsResponse = """
                {
                    "Items": [
                        {
                            "Id": "latest-movie",
                            "Name": "Latest Movie",
                            "Type": "Movie"
                        },
                        {
                            "Id": "latest-series",
                            "Name": "Latest Series",
                            "Type": "Series"
                        }
                    ],
                    "TotalRecordCount": 2
                }
        """

        // Suggestions 两步补全（ADR-0036 v1.4）第二步 /Items?Ids= 的完整元数据响应：
        // Suggestions 端点只回裸条目，主路径取其 Id 后走此端点补全 CommunityRating/OfficialRating/Genres。
        // Id 与 suggestionsItemsResponse 对应，附带门控字段以验证补全后评分/分级/题材可用。
        const val suggestionsDetailItemsResponse = """
                {
                    "Items": [
                        {
                            "Id": "suggested-movie",
                            "Name": "Suggested Movie",
                            "Type": "Movie",
                            "CommunityRating": 8.5,
                            "OfficialRating": "PG-13",
                            "Genres": ["Action", "Sci-Fi"]
                        },
                        {
                            "Id": "suggested-series",
                            "Name": "Suggested Series",
                            "Type": "Series",
                            "CommunityRating": 9.1,
                            "OfficialRating": "TV-14",
                            "Genres": ["Drama"]
                        }
                    ],
                    "TotalRecordCount": 2
                }
        """

        // 混杂类型两步补全的第二步响应：补全后仍含 CollectionFolder/BoxSet 等非请求类型
        // （ADR-0025：IncludeItemTypes 运行时不可靠），供 latest() 客户端按 mediaTypes 收敛验证。
        const val mixedTypeDetailItemsResponse = """
                {
                    "Items": [
                        {
                            "Id": "suggested-movie",
                            "Name": "Suggested Movie",
                            "Type": "Movie"
                        },
                        {
                            "Id": "library-folder",
                            "Name": "电影库",
                            "Type": "CollectionFolder"
                        },
                        {
                            "Id": "some-boxset",
                            "Name": "合集",
                            "Type": "BoxSet"
                        },
                        {
                            "Id": "suggested-series",
                            "Name": "Suggested Series",
                            "Type": "Series"
                        }
                    ],
                    "TotalRecordCount": 4
                }
        """

        data class FilterOption(val name: String, val id: String? = null)

        fun filterOptionResponse(vararg names: String): String =
            filterOptionResponse(*names.map { FilterOption(it) }.toTypedArray())

        fun filterOptionResponse(
            vararg options: FilterOption,
            totalRecordCount: Int = options.size,
        ): String =
            options.joinToString(
                prefix = """{"Items":[""",
                separator = ",",
                postfix = """],"TotalRecordCount":$totalRecordCount}""",
            ) { option ->
                buildString {
                    append("""{"Name":"${option.name}"""")
                    option.id?.let { id -> append(""","Id":"$id"""") }
                    append("}")
                }
            }
    }
}
