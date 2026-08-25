package me.paxton.yanamix.data.aggregation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonSearchItem
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 回归测试（bug：聚合历史错误展示被屏蔽媒体库的继续观看内容）。
 *
 * 聚合历史（`continueWatching`）与单服务器媒体库页 / 搜索页一致，按每服务器「被屏蔽媒体库分类」偏好
 * （ADR-0034/0035）过滤继续观看条目：被屏蔽库的条目不进聚合历史；归属无法解析者保留（不误伤）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AggregateContinueWatchingBlocklistTest {

    private val serverId = ServerId("s1")
    private val server = ServerProfile(
        id = serverId,
        name = "S1",
        baseUrl = "https://s1.example.test",
        participatesInAggregation = true,
    )

    private val libMovies = LibraryId("lib-movies")
    private val libSeries = LibraryId("lib-series")

    private val movieVisible = MediaItem(
        ref = MediaRef(serverId, MediaId("m-visible")),
        title = "Visible Movie",
        type = MediaType.Movie,
        libraryId = libMovies,
    )
    private val episodeHidden = MediaItem(
        ref = MediaRef(serverId, MediaId("ep-hidden")),
        title = "Hidden Episode",
        type = MediaType.Episode,
        // 剧集自身 libraryId 是季/子文件夹（非顶层库），归属经 seriesRef -> resolveItemLibraryId 解析。
        seriesRef = MediaRef(serverId, MediaId("series-hidden")),
    )
    private val movieHidden = MediaItem(
        ref = MediaRef(serverId, MediaId("m-hidden")),
        title = "Hidden Movie",
        type = MediaType.Movie,
        libraryId = libSeries,
    )

    @Test
    fun continueWatchingHidesItemsFromBlockedLibraries() = runTest {
        val useCase = RealAggregateContentUseCase(
            mediaRepository = FakeMediaRepo(
                watchHistory = listOf(movieVisible, episodeHidden, movieHidden),
                libraries = listOf(
                    LibrarySummary(libMovies, serverId, "Movies", setOf(MediaType.Movie)),
                    LibrarySummary(libSeries, serverId, "Series", setOf(MediaType.Series)),
                ),
                // 剧集顶层库归属解析：series-hidden -> libSeries（被屏蔽库）。
                attribution = mapOf(MediaId("series-hidden") to libSeries),
            ),
            serverRepository = FakeServerRepo(listOf(server)),
            // 屏蔽「Series」库：libSeries 不可见。
            categoryPreferenceRepo = FakePrefRepo(
                LibraryCategoryPreference(
                    entries = listOf(
                        LibraryCategoryVisibility(libMovies, visible = true),
                        LibraryCategoryVisibility(libSeries, visible = false),
                    ),
                ),
            ),
        )

        val items = collectContinueWatchingItems(useCase)

        // 被屏蔽库（libSeries）的电影与剧集都被剔除，只保留可见库电影。
        assertEquals(listOf(movieVisible.ref), items.map { it.ref })
    }

    @Test
    fun continueWatchingKeepsAllItemsWhenNoLibraryBlocked() = runTest {
        val useCase = RealAggregateContentUseCase(
            mediaRepository = FakeMediaRepo(
                watchHistory = listOf(movieVisible, movieHidden),
                libraries = listOf(
                    LibrarySummary(libMovies, serverId, "Movies", setOf(MediaType.Movie)),
                    LibrarySummary(libSeries, serverId, "Series", setOf(MediaType.Series)),
                ),
                attribution = emptyMap(),
            ),
            serverRepository = FakeServerRepo(listOf(server)),
            // 无隐藏分类：不过滤。
            categoryPreferenceRepo = FakePrefRepo(LibraryCategoryPreference.Empty),
        )

        val items = collectContinueWatchingItems(useCase)

        assertEquals(listOf(movieVisible.ref, movieHidden.ref), items.map { it.ref })
    }

    @Test
    fun continueWatchingPreservesItemWhenAttributionUnresolved() = runTest {
        val orphanEpisode = MediaItem(
            ref = MediaRef(serverId, MediaId("ep-orphan")),
            title = "Orphan Episode",
            type = MediaType.Episode,
            seriesRef = MediaRef(serverId, MediaId("series-orphan")),
        )
        val useCase = RealAggregateContentUseCase(
            mediaRepository = FakeMediaRepo(
                watchHistory = listOf(orphanEpisode),
                libraries = listOf(
                    LibrarySummary(libSeries, serverId, "Series", setOf(MediaType.Series)),
                ),
                // series-orphan 无归属映射 -> resolveItemLibraryId 返回 null -> 保留（不误伤）。
                attribution = emptyMap(),
            ),
            serverRepository = FakeServerRepo(listOf(server)),
            categoryPreferenceRepo = FakePrefRepo(
                LibraryCategoryPreference(
                    entries = listOf(LibraryCategoryVisibility(libSeries, visible = false)),
                ),
            ),
        )

        val items = collectContinueWatchingItems(useCase)

        assertTrue(orphanEpisode.ref in items.map { it.ref })
    }

    @Test
    fun favoritesInitialFanOutHidesBlockedMediaAndKeepsPeople() = runTest {
        val person = SearchResult.Person(
            PersonSearchItem(
                ref = PersonRef(serverId, PersonId("person-1"), "Visible Person"),
                name = "Visible Person",
            ),
        )
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            favorites = listOf(
                SearchResult.Media(movieVisible),
                SearchResult.Media(movieHidden),
                person,
            ),
        )
        val useCase = useCase(repo, hiddenSeriesPreference())

        val items = collectFavoriteItems(useCase)

        assertEquals(listOf(SearchResult.Media(movieVisible), person), items)
    }

    @Test
    fun favoritesPartitionUsesSeriesRefForEpisodesAndResolvesDuplicateRefOnce() = runTest {
        val seriesRef = MediaRef(serverId, MediaId("series-hidden"))
        val episodes = listOf("ep-1", "ep-2").map { id ->
            SearchResult.Media(
                MediaItem(
                    ref = MediaRef(serverId, MediaId(id)),
                    title = id,
                    type = MediaType.Episode,
                    // Episode 的直接 libraryId 不能覆盖 seriesRef 的顶层归属。
                    libraryId = libMovies,
                    seriesRef = seriesRef,
                ),
            )
        }
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            favorites = episodes,
            attribution = mapOf(seriesRef.mediaId to libSeries),
        )
        val useCase = useCase(repo, hiddenSeriesPreference())

        val partition = useCase.favoritesPartition(server, setOf(MediaType.Episode), favoritePeople = false, cachePolicy = CachePolicy.Default)

        assertEquals(emptyList(), partition.items)
        assertEquals(listOf(seriesRef), repo.attributionRequests)
    }

    @Test
    fun favoritesPartitionKeepsUnresolvedAttribution() = runTest {
        val orphan = SearchResult.Media(
            MediaItem(
                ref = MediaRef(serverId, MediaId("orphan")),
                title = "Orphan",
                type = MediaType.Movie,
            ),
        )
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            favorites = listOf(orphan),
        )
        val useCase = useCase(repo, hiddenSeriesPreference())

        val partition = useCase.favoritesPartition(server, setOf(MediaType.Movie), favoritePeople = false, cachePolicy = CachePolicy.Default)

        assertEquals(listOf(orphan), partition.items)
        assertEquals(PartitionStatus.Success, partition.status)
    }

    @Test
    fun favoritesPartitionDegradesWhenAttributionFails() = runTest {
        val ref = MediaRef(serverId, MediaId("unattributed"))
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            favorites = listOf(
                SearchResult.Media(MediaItem(ref, "Unattributed", MediaType.Movie)),
            ),
            attributionFailures = setOf(ref.mediaId),
        )
        val useCase = useCase(repo, hiddenSeriesPreference())

        val partition = useCase.favoritesPartition(server, setOf(MediaType.Movie), favoritePeople = false, cachePolicy = CachePolicy.Default)

        assertTrue(partition.items.isEmpty())
        assertIs<PartitionStatus.Degraded>(partition.status)
    }

    @Test
    fun favoritesWithNoHiddenLibrariesPreservesOrderAndSkipsAttribution() = runTest {
        val first = SearchResult.Media(movieVisible.copy(libraryId = null))
        val second = SearchResult.Media(movieHidden.copy(libraryId = null))
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            favorites = listOf(first, second),
        )
        val useCase = useCase(repo, LibraryCategoryPreference.Empty)

        val partition = useCase.favoritesPartition(server, setOf(MediaType.Movie), favoritePeople = false, cachePolicy = CachePolicy.Default)

        assertEquals(listOf(first, second), partition.items)
        assertTrue(repo.attributionRequests.isEmpty())
    }

    @Test
    fun aggregateSearchUsesTheSameHiddenLibraryFilter() = runTest {
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            searchResults = listOf(SearchResult.Media(movieVisible), SearchResult.Media(movieHidden)),
        )
        val useCase = useCase(repo, hiddenSeriesPreference())

        val partition = useCase.searchPartition(
            server = server,
            keyword = "movie",
            mediaTypes = setOf(MediaType.Movie),
            includePeople = false,
        )

        assertEquals(listOf(SearchResult.Media(movieVisible)), partition.items)
    }

    @Test
    fun favoritesPartitionDegradesWhenPreferenceReadFails() = runTest {
        val useCase = RealAggregateContentUseCase(
            mediaRepository = FakeMediaRepo(
                libraries = librarySummaries(),
                favorites = listOf(SearchResult.Media(movieVisible)),
            ),
            serverRepository = FakeServerRepo(listOf(server)),
            categoryPreferenceRepo = FailingPrefRepo(),
        )

        val partition = useCase.favoritesPartition(server, setOf(MediaType.Movie), favoritePeople = false, cachePolicy = CachePolicy.Default)

        assertTrue(partition.items.isEmpty())
        assertIs<PartitionStatus.Degraded>(partition.status)
    }

    private fun useCase(
        mediaRepo: FakeMediaRepo,
        preference: LibraryCategoryPreference,
    ) = RealAggregateContentUseCase(
        mediaRepository = mediaRepo,
        serverRepository = FakeServerRepo(listOf(server)),
        categoryPreferenceRepo = FakePrefRepo(preference),
    )

    private fun librarySummaries(): List<LibrarySummary> = listOf(
        LibrarySummary(libMovies, serverId, "Movies", setOf(MediaType.Movie)),
        LibrarySummary(libSeries, serverId, "Series", setOf(MediaType.Series)),
    )

    private fun hiddenSeriesPreference() = LibraryCategoryPreference(
        entries = listOf(
            LibraryCategoryVisibility(libMovies, visible = true),
            LibraryCategoryVisibility(libSeries, visible = false),
        ),
    )

    private suspend fun collectContinueWatchingItems(
        useCase: RealAggregateContentUseCase,
    ): List<MediaItem> {
        val updates = useCase.continueWatching(CachePolicy.Default).toList()
        // 收敛所有分区更新到最终快照：先取骨架，再套用每个 Updated。
        var partitions = updates.mapNotNull { result ->
            (result as? DomainResult.Success)?.value
        }.filterIsInstance<ServerPartitionUpdate.Initialized<MediaItem>>()
            .first().value.partitions
        for (result in updates) {
            val update = (result as? DomainResult.Success)?.value
            if (update is ServerPartitionUpdate.Updated<MediaItem>) {
                partitions = partitions.map {
                    if (it.server.id == update.partition.server.id) update.partition else it
                }
            }
        }
        return partitions.flatMap { it.items }
    }

    private suspend fun collectFavoriteItems(
        useCase: RealAggregateContentUseCase,
    ): List<SearchResult> {
        val updates = useCase.favorites(
            mediaTypes = setOf(MediaType.Movie),
            favoritePeople = true,
            cachePolicy = CachePolicy.Default,
        ).toList()
        var partitions = updates.mapNotNull { result ->
            (result as? DomainResult.Success)?.value
        }.filterIsInstance<ServerPartitionUpdate.Initialized<SearchResult>>()
            .first().value.partitions
        for (result in updates) {
            val update = (result as? DomainResult.Success)?.value
            if (update is ServerPartitionUpdate.Updated<SearchResult>) {
                partitions = partitions.map {
                    if (it.server.id == update.partition.server.id) update.partition else it
                }
            }
        }
        return partitions.flatMap { it.items }
    }

    private class FakeMediaRepo(
        private val watchHistory: List<MediaItem> = emptyList(),
        private val libraries: List<LibrarySummary>,
        private val attribution: Map<MediaId, LibraryId> = emptyMap(),
        private val favorites: List<SearchResult> = emptyList(),
        private val searchResults: List<SearchResult> = emptyList(),
        private val attributionFailures: Set<MediaId> = emptySet(),
    ) : MediaRepository {
        val attributionRequests = mutableListOf<MediaRef>()

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(libraries)

        override suspend fun latest(query: MediaQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun watchHistory(query: MediaQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(
                watchHistory.filter { query.mediaTypes.isEmpty() || it.type in query.mediaTypes },
            )

        override suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun favorites(query: MediaQuery): DomainResult<List<SearchResult>> =
            DomainResult.Success(favorites)

        override suspend fun searchResults(
            query: me.paxton.yanamix.domain.media.SearchQuery,
        ): DomainResult<List<SearchResult>> = DomainResult.Success(searchResults)

        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery) =
            DomainResult.Success(emptyList<me.paxton.yanamix.domain.media.Genre>())

        override suspend fun search(query: me.paxton.yanamix.domain.media.SearchQuery) =
            DomainResult.Success(emptyList<MediaItem>())

        override suspend fun details(ref: MediaRef) =
            DomainResult.Failure(DomainError.NotFound("not used"))

        override suspend fun personDetails(ref: me.paxton.yanamix.domain.id.PersonRef) =
            DomainResult.Failure(DomainError.NotFound("not used"))

        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean) =
            DomainResult.Success(Unit)

        override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> {
            attributionRequests += ref
            return if (ref.mediaId in attributionFailures) {
                DomainResult.Failure(DomainError.ExternalFailure("attribution failed"))
            } else {
                DomainResult.Success(attribution[ref.mediaId])
            }
        }
    }

    private class FakeServerRepo(
        private val servers: List<ServerProfile>,
    ) : ServerRepository {
        override suspend fun servers(): DomainResult<List<ServerProfile>> = DomainResult.Success(servers)
        override suspend fun server(id: ServerId): DomainResult<ServerProfile> =
            servers.firstOrNull { it.id == id }?.let { DomainResult.Success(it) }
                ?: DomainResult.Failure(DomainError.NotFound("not found"))
        override suspend fun activeServer(): DomainResult<ServerProfile?> =
            DomainResult.Success(servers.firstOrNull())
        override suspend fun sidebarServers(): DomainResult<List<ServerProfile>> = DomainResult.Success(emptyList())
        override suspend fun updateServerPinnedToSidebar(serverId: ServerId, pinned: Boolean) = DomainResult.Success(Unit)
        override suspend fun reorderSidebarServers(serverIds: List<ServerId>) = DomainResult.Success(Unit)
        override suspend fun activateServer(serverId: ServerId) = DomainResult.Success(Unit)
        override suspend fun currentUser(serverId: ServerId): DomainResult<me.paxton.yanamix.domain.server.AuthenticatedUser?> =
            DomainResult.Success(null)
        override suspend fun testConnection(serverUrl: String) = DomainResult.Success(Unit)
        override suspend fun login(request: me.paxton.yanamix.domain.repository.ServerLoginRequest) =
            DomainResult.Failure(DomainError.Unsupported("not used"))
        override suspend fun logout(serverId: ServerId) = DomainResult.Success(Unit)
        override suspend fun deleteServer(serverId: ServerId) = DomainResult.Success(Unit)
        override suspend fun reorderServers(serverIds: List<ServerId>) = DomainResult.Success(Unit)
        override suspend fun updateServerCustomIcon(serverId: ServerId, icon: me.paxton.yanamix.domain.icon.ServerCustomIcon?) =
            DomainResult.Success(Unit)
        override suspend fun updateServerCustomTags(serverId: ServerId, tags: List<String>) = DomainResult.Success(Unit)
        override suspend fun updateServerParticipatesInAggregation(serverId: ServerId, participates: Boolean) =
            DomainResult.Success(Unit)
    }

    private class FakePrefRepo(
        private val preference: LibraryCategoryPreference,
    ) : LibraryCategoryPreferenceRepository {
        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(preference)
        override suspend fun set(serverId: ServerId, preference: LibraryCategoryPreference): DomainResult<Unit> =
            DomainResult.Success(Unit)
    }

    private class FailingPrefRepo : LibraryCategoryPreferenceRepository {
        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Failure(DomainError.ExternalFailure("preference failed"))

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> = DomainResult.Success(Unit)
    }
}
