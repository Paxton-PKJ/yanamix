package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.playback.WatchStatus

class EmbyQueryParametersPolicyTest {
    private val profile = EmbyClientProfile(deviceId = "device-1", version = "0.1.0")
    private val serverId = ServerId("server-1")

    private data class CapturedRequest(
        val url: Url,
    ) {
        val path: String get() = url.encodedPath
        fun param(name: String): String? = url.parameters[name]
        fun fields(): List<String> = param("Fields")?.split(",")?.filter { it.isNotBlank() }.orEmpty()
        fun imageTypes(): List<String> = param("EnableImageTypes")?.split(",")?.filter { it.isNotBlank() }.orEmpty()
    }

    @Test
    fun allEndpointsSendExactTrimmedFieldsAndImageParameters() = runTest {
        val captured = MutableStateFlow(emptyList<CapturedRequest>())
        val datasource = datasourceWith { url ->
            captured.update { it + CapturedRequest(url) }
            responseFor(url)
        }
        val session = session()

        // 1. Library views
        captured.value = emptyList()
        assertIs<DatasourceResult.Success<*>>(datasource.libraries(session, LibraryQuery(serverId)))
        val viewsReq = captured.value.single()
        assertEquals("/Users/user-1/Views", viewsReq.path)
        assertEquals("true", viewsReq.param("EnableImages"))
        assertEquals(embyImageTypes, viewsReq.param("EnableImageTypes"))
        assertNull(viewsReq.param("EnableUserData"))
        assertEquals("ImageTags", viewsReq.param("Fields"))

        // 2. Browse
        captured.value = emptyList()
        assertIs<DatasourceResult.Success<*>>(
            datasource.browse(session, MediaQuery(serverId = serverId, libraryId = LibraryId("lib-1"))),
        )
        val browseReq = captured.value.single()
        assertEquals("/Users/user-1/Items", browseReq.path)
        assertEquals("true", browseReq.param("EnableUserData"))
        assertEquals("true", browseReq.param("EnableImages"))
        assertEquals(embyImageTypes, browseReq.param("EnableImageTypes"))
        assertEquals(
            "ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,ChildCount,RecursiveItemCount",
            browseReq.param("Fields"),
        )

        // 3. Favorites (media)
        captured.value = emptyList()
        assertIs<DatasourceResult.Success<*>>(
            datasource.favorites(session, MediaQuery(serverId = serverId, mediaTypes = setOf(MediaType.Movie))),
        )
        val favMediaReq = captured.value.single()
        assertEquals("true", favMediaReq.param("EnableUserData"))
        assertEquals("true", favMediaReq.param("EnableImages"))
        assertEquals(embyImageTypes, favMediaReq.param("EnableImageTypes"))
        assertEquals(
            "ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,ChildCount,RecursiveItemCount",
            favMediaReq.param("Fields"),
        )

        // 3b. Favorites (people)
        captured.value = emptyList()
        assertIs<DatasourceResult.Success<*>>(
            datasource.favorites(session, MediaQuery(serverId = serverId, favoritePeople = true)),
        )
        val favPeopleReq = captured.value.single()
        assertEquals("true", favPeopleReq.param("EnableUserData"))
        assertEquals("true", favPeopleReq.param("EnableImages"))
        assertEquals("Primary", favPeopleReq.param("EnableImageTypes"))
        assertEquals("Overview,ImageTags", favPeopleReq.param("Fields"))

        // 4. Resume / watchHistory
        captured.value = emptyList()
        assertIs<DatasourceResult.Success<*>>(
            datasource.watchHistory(session, MediaQuery(serverId = serverId)),
        )
        val resumeReq = captured.value.single()
        assertEquals("/Users/user-1/Items/Resume", resumeReq.path)
        assertEquals("true", resumeReq.param("EnableUserData"))
        assertEquals("true", resumeReq.param("EnableImages"))
        assertEquals(embyImageTypes, resumeReq.param("EnableImageTypes"))
        assertEquals("ImageTags,Genres,Tags", resumeReq.param("Fields"))

        // 5. Search (media) & findByExternalIds
        captured.value = emptyList()
        assertIs<DatasourceResult.Success<*>>(
            datasource.search(session, SearchQuery(serverId = serverId, keyword = "dune")),
        )
        val searchReq = captured.value.single()
        assertEquals("true", searchReq.param("EnableUserData"))
        assertEquals("true", searchReq.param("EnableImages"))
        assertEquals(embyImageTypes, searchReq.param("EnableImageTypes"))
        assertEquals(
            "ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,ChildCount,RecursiveItemCount",
            searchReq.param("Fields"),
        )

        // 6. Person search
        captured.value = emptyList()
        assertIs<DatasourceResult.Success<*>>(
            datasource.searchResults(
                session,
                SearchQuery(serverId = serverId, keyword = "Actor", mediaTypes = emptySet(), includePeople = true),
            ),
        )
        val personSearchReq = captured.value.single()
        assertEquals("/Persons", personSearchReq.path)
        assertEquals("true", personSearchReq.param("EnableImages"))
        assertEquals("Primary", personSearchReq.param("EnableImageTypes"))
        assertNull(personSearchReq.param("EnableUserData"))
        assertEquals("Overview,ImageTags", personSearchReq.param("Fields"))

        // 7. Person detail & person works
        captured.value = emptyList()
        assertIs<DatasourceResult.Success<*>>(
            datasource.personDetails(session, PersonRef(serverId, PersonId("person-1"), "Actor One")),
        )
        val personDetailReq = captured.value.first { it.path.startsWith("/Persons/") }
        val personWorksReq = captured.value.first { it.path == "/Users/user-1/Items" }
        assertEquals("Overview,ProviderIds,ImageTags", personDetailReq.param("Fields"))
        assertEquals("true", personWorksReq.param("EnableUserData"))
        assertEquals("true", personWorksReq.param("EnableImages"))
        assertEquals(embyImageTypes, personWorksReq.param("EnableImageTypes"))
        assertEquals("ImageTags", personWorksReq.param("Fields"))

        // 8. Suggestions Step 1 & Recommendations Step 2
        captured.value = emptyList()
        assertIs<DatasourceResult.Success<*>>(
            datasource.latest(session, MediaQuery(serverId = serverId, mediaTypes = setOf(MediaType.Movie))),
        )
        assertEquals(2, captured.value.size)
        val suggestionsReq = captured.value[0]
        val hydrateReq = captured.value[1]
        assertEquals("/Users/user-1/Suggestions", suggestionsReq.path)
        assertEquals("false", suggestionsReq.param("EnableImages"))
        assertNull(suggestionsReq.param("EnableUserData"))
        assertNull(suggestionsReq.param("EnableImageTypes"))
        assertNull(suggestionsReq.param("Fields"))
        assertEquals("/Users/user-1/Items", hydrateReq.path)
        assertEquals("true", hydrateReq.param("EnableUserData"))
        assertEquals("true", hydrateReq.param("EnableImages"))
        assertEquals(embyImageTypes, hydrateReq.param("EnableImageTypes"))
        assertEquals(
            "Overview,ImageTags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,Genres",
            hydrateReq.param("Fields"),
        )

        // 9. Batch details
        captured.value = emptyList()
        assertIs<DatasourceResult.Success<*>>(
            datasource.details(
                session,
                listOf(MediaRef(serverId, MediaId("movie-1")), MediaRef(serverId, MediaId("series-1"))),
            ),
        )
        val batchReq = captured.value.single()
        assertEquals("true", batchReq.param("EnableUserData"))
        assertEquals("true", batchReq.param("EnableImages"))
        assertEquals(embyImageTypes, batchReq.param("EnableImageTypes"))
        assertEquals(
            "Overview,ProviderIds,ImageTags,DateCreated,ExternalUrls,Chapters,CommunityRating,CriticRating,OfficialRating,Genres,PremiereDate,EndDate",
            batchReq.param("Fields"),
        )

        // 10. Series detail (header + seasons + episodes)
        captured.value = emptyList()
        assertIs<DatasourceResult.Success<*>>(
            datasource.details(session, MediaRef(serverId, MediaId("series-1"))),
        )
        val seriesHeaderReq = captured.value.first { it.path == "/Users/user-1/Items" }
        val seriesSeasonsReq = captured.value.first { it.path == "/Shows/series-1/Seasons" }
        val seriesEpisodesReq = captured.value.first { it.path == "/Shows/series-1/Episodes" }
        assertEquals(
            "Overview,ProviderIds,ImageTags,People,DateCreated,ExternalUrls,Chapters,ParentLogoImageTag,CommunityRating,CriticRating,OfficialRating,PremiereDate,EndDate,Genres",
            seriesHeaderReq.param("Fields"),
        )
        assertEquals("true", seriesSeasonsReq.param("EnableUserData"))
        assertEquals("true", seriesSeasonsReq.param("EnableImages"))
        assertEquals("Primary", seriesSeasonsReq.param("EnableImageTypes"))
        assertEquals(
            "Overview,ImageTags,ExternalUrls,CommunityRating,CriticRating,ChildCount",
            seriesSeasonsReq.param("Fields"),
        )
        assertEquals("true", seriesEpisodesReq.param("EnableUserData"))
        assertEquals("true", seriesEpisodesReq.param("EnableImages"))
        assertEquals("Primary", seriesEpisodesReq.param("EnableImageTypes"))
        assertEquals(
            "Overview,ImageTags,DateCreated,ExternalUrls,Chapters",
            seriesEpisodesReq.param("Fields"),
        )

        // 11. Playback series context
        captured.value = emptyList()
        val playbackContextResult = assertIs<DatasourceResult.Success<MediaDetail>>(
            datasource.playbackSeriesContext(session, MediaRef(serverId, MediaId("series-1"))),
        )
        val pbSeriesReq = captured.value.first { it.path == "/Users/user-1/Items" }
        val pbSeasonsReq = captured.value.first { it.path == "/Shows/series-1/Seasons" }
        val pbEpisodesReq = captured.value.first { it.path == "/Shows/series-1/Episodes" }
        assertEquals("false", pbSeriesReq.param("EnableImages"))
        assertNull(pbSeriesReq.param("EnableUserData"))
        assertNull(pbSeriesReq.param("EnableImageTypes"))
        assertEquals("PremiereDate", pbSeriesReq.param("Fields"))
        assertEquals("false", pbSeasonsReq.param("EnableImages"))
        assertNull(pbSeasonsReq.param("EnableUserData"))
        assertNull(pbSeasonsReq.param("EnableImageTypes"))
        assertNull(pbSeasonsReq.param("Fields"))
        assertEquals("true", pbEpisodesReq.param("EnableUserData"))
        assertEquals("true", pbEpisodesReq.param("EnableImages"))
        assertEquals("Primary", pbEpisodesReq.param("EnableImageTypes"))
        assertEquals("ImageTags", pbEpisodesReq.param("Fields"))

        // Verify mapped playback context preserves title, year, season names, thumbnails, watched & progress
        val pbDetail = playbackContextResult.value
        assertEquals("Example Series", pbDetail.title)
        assertEquals(2020, pbDetail.productionYear)
        assertEquals("Season 1", pbDetail.seasons.first().title)
        assertEquals(1, pbDetail.seasons.first().seasonNumber)
        val ep1 = pbDetail.episodes.first { it.id.value == "episode-1" }
        assertEquals("Pilot", ep1.title)
        assertEquals(1, ep1.seasonNumber)
        assertEquals(1, ep1.episodeNumber)
        assertTrue(ep1.images.any { it.kind == MediaImageKind.Primary })
        assertEquals(WatchStatus.InProgress, ep1.watchedState?.status)
        assertTrue(ep1.chapters.isEmpty(), "Playback series context must not request episode chapters")
    }

    @Test
    fun playbackSeriesContextRequestsPremiereDateAndFallsBackToPremiereYearWhenProductionYearMissing() = runTest {
        val captured = MutableStateFlow(emptyList<CapturedRequest>())
        val datasource = datasourceWith { url ->
            captured.update { it + CapturedRequest(url) }
            val path = url.encodedPath
            when {
                path == "/Users/user-1/Items" && url.parameters["Ids"] == "series-no-prod-year" -> {
                    val requestedFields = url.parameters["Fields"]?.split(",").orEmpty()
                    if ("PremiereDate" in requestedFields) {
                        """{"Items":[{"Id":"series-no-prod-year","Name":"Fallback Series","Type":"Series","PremiereDate":"2023-07-08T00:00:00.0000000Z"}],"TotalRecordCount":1}"""
                    } else {
                        """{"Items":[{"Id":"series-no-prod-year","Name":"Fallback Series","Type":"Series"}],"TotalRecordCount":1}"""
                    }
                }
                path == "/Shows/series-no-prod-year/Seasons" ->
                    """{"Items":[{"Id":"season-1","Name":"Season 1","Type":"Season","IndexNumber":1}],"TotalRecordCount":1}"""
                path == "/Shows/series-no-prod-year/Episodes" ->
                    """{"Items":[{"Id":"episode-1","Name":"Pilot","Type":"Episode","ParentIndexNumber":1,"IndexNumber":1,"RunTimeTicks":24000000000,"ImageTags":{"Primary":"ep1-p"}}],"TotalRecordCount":1}"""
                else -> error("Unexpected URL: $url")
            }
        }

        val result = assertIs<DatasourceResult.Success<MediaDetail>>(
            datasource.playbackSeriesContext(session(), MediaRef(serverId, MediaId("series-no-prod-year"))),
        )

        val seriesReq = captured.value.first { it.path == "/Users/user-1/Items" }
        assertEquals("PremiereDate", seriesReq.param("Fields"))
        assertEquals("false", seriesReq.param("EnableImages"))
        assertEquals(2023, result.value.productionYear, "Series missing ProductionYear must fall back to PremiereDate year for danmaku matching")
    }

    @Test
    fun regressionGuardsRejectUnparsedOrOverfetchedParametersAcrossAllRequests() = runTest {
        val allRequests = mutableListOf<Pair<String, CapturedRequest>>()
        var currentLabel = ""
        val datasource = datasourceWith { url ->
            allRequests += currentLabel to CapturedRequest(url)
            responseFor(url)
        }
        val session = session()

        suspend fun record(label: String, block: suspend () -> Unit) {
            currentLabel = label
            block()
        }

        record("libraries") { datasource.libraries(session, LibraryQuery(serverId)) }
        record("browse") { datasource.browse(session, MediaQuery(serverId = serverId, libraryId = LibraryId("lib-1"))) }
        record("favorites-media") { datasource.favorites(session, MediaQuery(serverId = serverId, mediaTypes = setOf(MediaType.Movie))) }
        record("favorites-people") { datasource.favorites(session, MediaQuery(serverId = serverId, favoritePeople = true)) }
        record("resume") { datasource.watchHistory(session, MediaQuery(serverId = serverId)) }
        record("search") { datasource.search(session, SearchQuery(serverId = serverId, keyword = "dune")) }
        record("findByExternalIds") {
            datasource.findByExternalIds(session, mapOf(ExternalIdSource.TMDB to "123"), setOf(MediaType.Movie))
        }
        record("person-search") {
            datasource.searchResults(session, SearchQuery(serverId = serverId, keyword = "Actor", mediaTypes = emptySet(), includePeople = true))
        }
        record("recommendations") {
            datasource.latest(session, MediaQuery(serverId = serverId, mediaTypes = setOf(MediaType.Movie)))
        }
        record("batch-details") {
            datasource.details(session, listOf(MediaRef(serverId, MediaId("movie-1"))))
        }
        record("series-detail") {
            datasource.details(session, MediaRef(serverId, MediaId("series-1")))
        }
        record("person-detail") {
            datasource.personDetails(session, PersonRef(serverId, PersonId("person-1"), "Actor One"))
        }
        record("playback-series-context") {
            datasource.playbackSeriesContext(session, MediaRef(serverId, MediaId("series-1")))
        }

        assertTrue(allRequests.isNotEmpty())
        val providerIdsAllowedPaths = setOf(
            "batch-details" to "/Users/user-1/Items",
            "series-detail" to "/Users/user-1/Items",
            "person-detail" to "/Persons/Actor%20One",
        )

        allRequests.forEach { (label, req) ->
            val fields = req.fields()
            assertFalse(
                "PrimaryImageAspectRatio" in fields,
                "PrimaryImageAspectRatio must never be requested ($label -> ${req.url})",
            )
            if ((label to req.path) !in providerIdsAllowedPaths) {
                assertFalse(
                    "ProviderIds" in fields,
                    "ProviderIds must not be requested on list/child endpoint ($label -> ${req.url})",
                )
            }
            if (req.path.endsWith("/Seasons")) {
                assertFalse(
                    "Chapters" in fields,
                    "Chapters must never be requested on Seasons ($label -> ${req.url})",
                )
                req.imageTypes().forEach { type ->
                    assertEquals("Primary", type, "Seasons must only request Primary image type ($label -> ${req.url})")
                }
            }
            if (req.path.endsWith("/Episodes")) {
                req.imageTypes().forEach { type ->
                    assertEquals("Primary", type, "Episodes must only request Primary image type ($label -> ${req.url})")
                }
                if (label == "playback-series-context") {
                    assertFalse(
                        "Chapters" in fields,
                        "Chapters must never be requested on playback-context episodes (${req.url})",
                    )
                }
            }
        }
    }

    @Test
    fun payloadMeasurementShowsReducedFieldCountsAndSerializedBytesAcrossKeyFlows() {
        val baselineBrowseFields = "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,Genres,Tags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,ChildCount,RecursiveItemCount".split(",")
        val trimmedBrowseFields = EmbyFields.browseAndFavorites.split(",")

        val baselineSuggestionsFields = "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,PremiereDate,EndDate,CommunityRating,CriticRating,OfficialRating,Genres".split(",")
        val trimmedSuggestionsFields = emptyList<String>()

        val baselineSeriesChildFields = "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,DateCreated,ExternalUrls,Chapters,CommunityRating,CriticRating,OfficialRating,Genres".split(",")
        val trimmedSeriesSeasonFields = EmbyFields.seriesSeasons.split(",")
        val trimmedSeriesEpisodeFields = EmbyFields.seriesEpisodes.split(",")

        val baselinePlaybackSeriesFields =
            "Overview,PrimaryImageAspectRatio,ProviderIds,ImageTags,People,DateCreated,ExternalUrls,Chapters,ParentLogoImageTag,CommunityRating,CriticRating,OfficialRating,PremiereDate,EndDate,Genres".split(",")
        val trimmedPlaybackSeriesFields = EmbyFields.playbackSeriesHeader.split(",")
        val trimmedPlaybackSeasonFields = emptyList<String>()
        val trimmedPlaybackEpisodeFields = EmbyFields.playbackSeriesEpisodes.split(",")

        // Representative fixtures filtered by requested fields + image types (simulating Emby server projection)
        val fullBrowseItems = (1..20).map { i -> richMovieJson("movie-$i") }
        val browseBaselineBytes = projectPayloadBytes(fullBrowseItems, baselineBrowseFields, enableImages = true, imageTypes = embyImageTypes.split(","))
        val browseTrimmedBytes = projectPayloadBytes(fullBrowseItems, trimmedBrowseFields, enableImages = true, imageTypes = embyImageTypes.split(","))

        val suggestionsBaselineBytes = projectPayloadBytes(fullBrowseItems.take(15), baselineSuggestionsFields, enableImages = true, imageTypes = embyImageTypes.split(","))
        val suggestionsTrimmedBytes = projectPayloadBytes(fullBrowseItems.take(15), trimmedSuggestionsFields, enableImages = false, imageTypes = emptyList())

        val fullSeasons = (1..3).map { s -> richSeasonJson("season-$s", s) }
        val fullEpisodes = (1..24).map { e -> richEpisodeJson("ep-$e", season = ((e - 1) / 8) + 1, ep = ((e - 1) % 8) + 1) }
        val fullSeriesHeader = listOf(richSeriesJson("series-1"))

        val seriesDetailBaselineBytes =
            projectPayloadBytes(fullSeasons, baselineSeriesChildFields, enableImages = true, imageTypes = embyImageTypes.split(",")) +
                projectPayloadBytes(fullEpisodes, baselineSeriesChildFields, enableImages = true, imageTypes = embyImageTypes.split(","))
        val seriesDetailTrimmedBytes =
            projectPayloadBytes(fullSeasons, trimmedSeriesSeasonFields, enableImages = true, imageTypes = listOf("Primary")) +
                projectPayloadBytes(fullEpisodes, trimmedSeriesEpisodeFields, enableImages = true, imageTypes = listOf("Primary"))

        val playbackStartupBaselineBytes =
            projectPayloadBytes(fullSeriesHeader, baselinePlaybackSeriesFields, enableImages = true, imageTypes = embyImageTypes.split(",")) +
                seriesDetailBaselineBytes
        val playbackStartupTrimmedBytes =
            projectPayloadBytes(fullSeriesHeader, trimmedPlaybackSeriesFields, enableImages = false, imageTypes = emptyList()) +
                projectPayloadBytes(fullSeasons, trimmedPlaybackSeasonFields, enableImages = false, imageTypes = emptyList()) +
                projectPayloadBytes(fullEpisodes, trimmedPlaybackEpisodeFields, enableImages = true, imageTypes = listOf("Primary"))

        assertTrue(trimmedBrowseFields.size < baselineBrowseFields.size)
        assertTrue(browseTrimmedBytes < browseBaselineBytes, "Browse bytes should shrink: $browseTrimmedBytes < $browseBaselineBytes")

        assertTrue(trimmedSuggestionsFields.size < baselineSuggestionsFields.size)
        assertTrue(suggestionsTrimmedBytes < suggestionsBaselineBytes, "Suggestions Step 1 bytes should shrink: $suggestionsTrimmedBytes < $suggestionsBaselineBytes")

        assertTrue(trimmedSeriesSeasonFields.size + trimmedSeriesEpisodeFields.size < baselineSeriesChildFields.size * 2)
        assertTrue(seriesDetailTrimmedBytes < seriesDetailBaselineBytes, "Series detail child bytes should shrink: $seriesDetailTrimmedBytes < $seriesDetailBaselineBytes")

        val playbackBaselineFieldCount = baselinePlaybackSeriesFields.size + baselineSeriesChildFields.size * 2
        val playbackTrimmedFieldCount = trimmedPlaybackSeriesFields.size + trimmedPlaybackSeasonFields.size + trimmedPlaybackEpisodeFields.size
        assertTrue(playbackTrimmedFieldCount < playbackBaselineFieldCount)
        assertTrue(playbackStartupTrimmedBytes < playbackStartupBaselineBytes, "Playback startup bytes should shrink: $playbackStartupTrimmedBytes < $playbackStartupBaselineBytes")

        println(
            """
            |Emby Query Payload Measurement (Baseline -> Trimmed):
            |  browse (20 movies):        fields ${baselineBrowseFields.size} -> ${trimmedBrowseFields.size}, bytes $browseBaselineBytes -> $browseTrimmedBytes
            |  suggestions Step 1 (15):   fields ${baselineSuggestionsFields.size} -> ${trimmedSuggestionsFields.size}, bytes $suggestionsBaselineBytes -> $suggestionsTrimmedBytes
            |  series children (3s/24e):  fields ${baselineSeriesChildFields.size * 2} -> ${trimmedSeriesSeasonFields.size + trimmedSeriesEpisodeFields.size}, bytes $seriesDetailBaselineBytes -> $seriesDetailTrimmedBytes
            |  playback startup (3s/24e): fields $playbackBaselineFieldCount -> $playbackTrimmedFieldCount, bytes $playbackStartupBaselineBytes -> $playbackStartupTrimmedBytes
            """.trimMargin(),
        )
    }

    private fun projectPayloadBytes(
        items: List<JsonObject>,
        requestedFields: List<String>,
        enableImages: Boolean,
        imageTypes: List<String>,
    ): Int {
        val fieldSet = requestedFields.toSet()
        val imageTypeSet = imageTypes.toSet()
        val projected = buildJsonObject {
            put(
                "Items",
                buildJsonArray {
                    items.forEach { item ->
                        add(
                            buildJsonObject {
                                item.forEach { (key, value) ->
                                    when (key) {
                                        "Id", "Name", "Type", "ProductionYear", "RunTimeTicks", "IndexNumber", "ParentIndexNumber", "UserData" ->
                                            put(key, value)
                                        "ImageTags" -> if (enableImages && "ImageTags" in fieldSet && value is JsonObject) {
                                            put(
                                                key,
                                                buildJsonObject {
                                                    value.filterKeys { it in imageTypeSet }.forEach { (imgKey, imgVal) ->
                                                        put(imgKey, imgVal)
                                                    }
                                                },
                                            )
                                        }
                                        "BackdropImageTags" -> if (enableImages && "Backdrop" in imageTypeSet) {
                                            put(key, value)
                                        }
                                        else -> if (key in fieldSet) put(key, value)
                                    }
                                }
                            },
                        )
                    }
                },
            )
            put("TotalRecordCount", items.size)
        }
        return embyJson.encodeToString(JsonElement.serializer(), projected).encodeToByteArray().size
    }

    private fun richMovieJson(id: String): JsonObject = buildJsonObject {
        put("Id", id)
        put("Name", "Example Movie $id")
        put("Type", "Movie")
        put("ProductionYear", 2024)
        put("RunTimeTicks", 65_000_000_000L)
        put("Overview", "A detailed multi-sentence movie plot synopsis that is not rendered in grid cards or search results and would otherwise be transferred and stored in SQLite.")
        put("PrimaryImageAspectRatio", 0.6666666666666666)
        put("ProviderIds", buildJsonObject { put("Tmdb", "1017163"); put("Imdb", "tt27811040") })
        put("Genres", JsonArray(listOf(JsonPrimitive("Action"), JsonPrimitive("Drama"))))
        put("Tags", JsonArray(listOf(JsonPrimitive("4K"))))
        put("PremiereDate", "2024-04-24T00:00:00.0000000Z")
        put("CommunityRating", 8.2)
        put("OfficialRating", "PG-13")
        put("ImageTags", buildJsonObject { put("Primary", "p-tag"); put("Logo", "l-tag"); put("Thumb", "t-tag"); put("Banner", "b-tag") })
        put("BackdropImageTags", JsonArray(listOf(JsonPrimitive("bd-tag"))))
    }

    private fun richSeriesJson(id: String): JsonObject = buildJsonObject {
        put("Id", id)
        put("Name", "Example Series")
        put("Type", "Series")
        put("ProductionYear", 2020)
        put("PremiereDate", "2020-01-15T00:00:00.0000000Z")
        put("Overview", "Long series synopsis describing multiple seasons, characters, and production history.")
        put("PrimaryImageAspectRatio", 0.68)
        put("ProviderIds", buildJsonObject { put("Tmdb", "100565"); put("Tvdb", "378609") })
        put("Genres", JsonArray(listOf(JsonPrimitive("Drama"), JsonPrimitive("Sci-Fi"))))
        put("CommunityRating", 8.7)
        put("OfficialRating", "TV-MA")
        put("People", buildJsonArray {
            repeat(10) { idx ->
                add(buildJsonObject {
                    put("Id", "p-$idx")
                    put("Name", "Cast Member $idx")
                    put("Role", "Character $idx")
                    put("Type", "Actor")
                    put("PrimaryImageTag", "tag-$idx")
                })
            }
        })
        put("ExternalUrls", buildJsonArray {
            add(buildJsonObject { put("Name", "IMDb"); put("Url", "https://www.imdb.com/title/tt13718450/") })
            add(buildJsonObject { put("Name", "TheMovieDb"); put("Url", "https://www.themoviedb.org/tv/100565") })
        })
        put("ImageTags", buildJsonObject { put("Primary", "sp-tag"); put("Logo", "sl-tag"); put("Thumb", "st-tag"); put("Banner", "sb-tag") })
        put("BackdropImageTags", JsonArray(listOf(JsonPrimitive("sbd-tag"))))
    }

    private fun richSeasonJson(id: String, number: Int): JsonObject = buildJsonObject {
        put("Id", id)
        put("Name", "Season $number")
        put("Type", "Season")
        put("IndexNumber", number)
        put("ChildCount", 8)
        put("Overview", "Season $number overview describing the overarching story arc for the entire season.")
        put("PrimaryImageAspectRatio", 0.6667)
        put("ProviderIds", buildJsonObject { put("Tmdb", "200$number") })
        put("Genres", JsonArray(listOf(JsonPrimitive("Drama"), JsonPrimitive("Sci-Fi"))))
        put("CommunityRating", 8.5)
        put("OfficialRating", "TV-MA")
        put("ExternalUrls", buildJsonArray {
            add(buildJsonObject { put("Name", "TheMovieDb"); put("Url", "https://www.themoviedb.org/tv/100565/season/$number") })
        })
        put("ImageTags", buildJsonObject { put("Primary", "s$number-p"); put("Logo", "s$number-l"); put("Thumb", "s$number-t"); put("Banner", "s$number-b") })
        put("BackdropImageTags", JsonArray(listOf(JsonPrimitive("s$number-bd"))))
    }

    private fun richEpisodeJson(id: String, season: Int, ep: Int): JsonObject = buildJsonObject {
        put("Id", id)
        put("Name", "Episode $ep")
        put("Type", "Episode")
        put("ParentIndexNumber", season)
        put("IndexNumber", ep)
        put("RunTimeTicks", 28_000_000_000L)
        put("DateCreated", "2024-05-01T12:00:00.0000000Z")
        put("Overview", "Detailed episode synopsis for S${season}E${ep} describing plot events in full detail.")
        put("PrimaryImageAspectRatio", 1.7778)
        put("ProviderIds", buildJsonObject { put("Tmdb", "300$season$ep"); put("Imdb", "tt99$season$ep") })
        put("Genres", JsonArray(listOf(JsonPrimitive("Drama"), JsonPrimitive("Sci-Fi"))))
        put("CommunityRating", 8.4)
        put("OfficialRating", "TV-MA")
        put("ExternalUrls", buildJsonArray {
            add(buildJsonObject { put("Name", "IMDb"); put("Url", "https://www.imdb.com/title/tt99$season$ep/") })
        })
        put("Chapters", buildJsonArray {
            repeat(8) { c ->
                add(buildJsonObject {
                    put("Name", "Chapter ${c + 1}")
                    put("StartPositionTicks", c * 3_500_000_000L)
                    put("ImageTag", "ch-tag-$ep-$c")
                })
            }
        })
        put("ImageTags", buildJsonObject { put("Primary", "e$ep-p"); put("Logo", "e$ep-l"); put("Thumb", "e$ep-t"); put("Banner", "e$ep-b") })
        put("BackdropImageTags", JsonArray(listOf(JsonPrimitive("e$ep-bd"))))
        put("UserData", buildJsonObject { put("PlaybackPositionTicks", 6_000_000_000L); put("Played", false); put("PlayCount", 0) })
    }

    private fun responseFor(url: Url): String {
        val path = url.encodedPath
        return when {
            path == "/Users/user-1/Views" -> """{"Items":[{"Id":"lib-1","Name":"Movies","CollectionType":"movies","ImageTags":{"Primary":"lib-p"}}],"TotalRecordCount":1}"""
            path == "/Users/user-1/Suggestions" -> """{"Items":[{"Id":"movie-1","Name":"Suggested Movie","Type":"Movie"}],"TotalRecordCount":1}"""
            path == "/Persons" -> """{"Items":[{"Id":"person-1","Name":"Actor One","Type":"Person","Overview":"Bio","ImageTags":{"Primary":"p-1"}}],"TotalRecordCount":1}"""
            path.startsWith("/Persons/") -> """{"Id":"person-1","Name":"Actor One","Type":"Person","Overview":"Bio","ProviderIds":{"Tmdb":"17419"},"ImageTags":{"Primary":"p-1"}}"""
            path == "/Shows/series-1/Seasons" -> """{"Items":[{"Id":"season-1","Name":"Season 1","Type":"Season","IndexNumber":1,"ImageTags":{"Primary":"s1-p"}}],"TotalRecordCount":1}"""
            path == "/Shows/series-1/Episodes" -> """{"Items":[{"Id":"episode-1","Name":"Pilot","Type":"Episode","ParentIndexNumber":1,"IndexNumber":1,"RunTimeTicks":34800000000,"ImageTags":{"Primary":"ep1-p"},"UserData":{"PlaybackPositionTicks":6000000000,"Played":false,"PlayCount":0}}],"TotalRecordCount":1}"""
            path == "/Users/user-1/Items" && url.parameters["Ids"] == "series-1" -> """{"Items":[{"Id":"series-1","Name":"Example Series","Type":"Series","ProductionYear":2020}],"TotalRecordCount":1}"""
            path == "/Users/user-1/Items/Resume" -> """{"Items":[{"Id":"movie-1","Name":"Movie 1","Type":"Movie","ImageTags":{"Primary":"m1-p"}}],"TotalRecordCount":1}"""
            else -> """{"Items":[{"Id":"movie-1","Name":"Movie 1","Type":"Movie","Overview":"Hero overview","ImageTags":{"Primary":"m1-p"}}],"TotalRecordCount":1}"""
        }
    }

    private fun datasourceWith(responseForUrl: (Url) -> String): EmbyDatasource = EmbyDatasource(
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
                                content = responseForUrl(request.url),
                                status = HttpStatusCode.OK,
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
        serverId = serverId,
        serverUrl = "https://example.test",
        user = DatasourceUser(UserId("user-1"), "Demo"),
        authState = DatasourceAuthState.Authenticated,
        accessToken = "token-1",
    )
}
