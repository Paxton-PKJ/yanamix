package me.paxton.yanamix.data.aggregation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.data.aggregation.ServerResourceUpdate
import me.paxton.yanamix.domain.aggregation.ServerPartition
import kotlinx.coroutines.flow.collect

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

    /**
     * BR.2-F1：本地 Resource 的统一构造——固定 `origin = Cache`、`lastLoadedAt = null`
     * （本地值没有「上次成功回源时刻」可言），两个易变轴由各用例显式给定，避免默认值替用例
     * 决定「这次发射是新是旧、有没有失败」。
     */
    private fun <T> localResource(
        value: T,
        isRevalidating: Boolean,
        lastFailure: DomainError? = null,
    ): Resource<T> = Resource(
        value = value,
        origin = Resource.Origin.Cache,
        lastLoadedAt = null,
        isRevalidating = isRevalidating,
        lastFailure = lastFailure,
    )

    /**
     * BR.2-F1：收集一条**有限** `observeFavorites` 订阅上的全部 Updated。
     *
     * 外层 [DomainResult.Failure] 一律 [fail] 显式暴露，不用 `mapNotNull` 之类静默过滤掉：
     * 被吞掉的外层失败会让「连参与聚合的服务器清单都取不到」读成「没有 Updated」，断言随之假绿。
     * 订阅有限的前提是替身发射有限序列（见 [FakeMediaRepo.favoritesResourcesByServer]）。
     */
    private suspend fun favoriteUpdates(
        useCase: RealAggregateContentUseCase,
        cachePolicy: CachePolicy,
        mediaTypes: Set<MediaType> = setOf(MediaType.Movie),
        favoritePeople: Boolean = false,
    ): List<ServerResourceUpdate.Updated<SearchResult>> {
        val updated = mutableListOf<ServerResourceUpdate.Updated<SearchResult>>()
        useCase.observeFavorites(
            mediaTypes = mediaTypes,
            favoritePeople = favoritePeople,
            cachePolicy = cachePolicy,
        ).collect { emission ->
            when (emission) {
                is DomainResult.Success -> when (val update = emission.value) {
                    is ServerResourceUpdate.Initialized -> Unit
                    is ServerResourceUpdate.Updated -> updated += update
                }
                is DomainResult.Failure -> fail("聚合收藏外层不得失败，实际: ${emission.error}")
            }
        }
        return updated
    }

    /**
     * BR.2-F1（真机缺陷：聚合收藏已取得本地结果，却在隐藏分类过滤时因联网读库清单整次失败）。
     *
     * 主查询按外层 [CachePolicy.ForceRefresh] 拿到两份本地 Resource（陈旧值 + 终态失败），
     * 隐藏分类过滤读库清单**固定 CacheOnly**：库清单表只在 ForceRefresh 上注入失败，
     * 但外层只给了 ForceRefresh ⇒ 过滤能读到本地库清单，两份发射各自的 value 都保留下来，
     * 各自的 `isRevalidating` / `lastFailure` 也原样透传。
     *
     * 修复前必红：过滤读库清单跟着外层走 ForceRefresh ⇒ 联网失败把两份发射都改成
     * `value = null`（本地收藏整批丢掉），且库清单读真的发起了 ForceRefresh。
     */
    @Test
    fun favoritesForceRefreshKeepsLocalItemsWhenLibraryNetworkFails() = runTest {
        val localItems = listOf(SearchResult.Media(movieVisible), SearchResult.Media(movieHidden))
        val favoritesOffline = DomainError.NetworkFailure("favorites offline")
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            favoritesResourcesByServer = mapOf(
                serverId to listOf(
                    localResource(localItems, isRevalidating = true),
                    localResource(localItems, isRevalidating = false, lastFailure = favoritesOffline),
                ),
            ),
            libraryFailures = mapOf(
                (serverId to CachePolicy.ForceRefresh) to
                    DomainError.NetworkFailure("library network must not be used"),
            ),
        )
        val useCase = useCase(repo, hiddenSeriesPreference())

        val updated = favoriteUpdates(useCase, CachePolicy.ForceRefresh)

        assertEquals(2, updated.size)
        // 两份发射都只保留可见库条目：隐藏库条目被本地过滤掉，不是因为发射本身没了 value。
        assertEquals(listOf(SearchResult.Media(movieVisible)), updated[0].resource.value)
        assertTrue(updated[0].resource.isRevalidating, "陈旧发射的在飞标记必须原样保留")
        assertNull(updated[0].resource.lastFailure)
        assertEquals(listOf(SearchResult.Media(movieVisible)), updated[1].resource.value)
        assertEquals(favoritesOffline, updated[1].resource.lastFailure, "收藏刷新失败必须原样保留")
        assertEquals(listOf(CachePolicy.ForceRefresh), repo.favoriteQueries.map { it.cachePolicy })
        assertTrue(repo.libraryQueries.isNotEmpty(), "隐藏分类过滤必须真的读过库清单")
        assertTrue(
            repo.libraryQueries.all { it.cachePolicy == CachePolicy.CacheOnly },
            "库清单读必须固定 CacheOnly，实际: ${repo.libraryQueries.map { it.cachePolicy }}",
        )
    }

    /**
     * BR.2-F1：聚合收藏的**一次性**读（`favoritesPartition`）也必须把「隐藏分类过滤读库清单」
     * 与「收藏主查询」解耦。
     *
     * 主查询按外层 ForceRefresh 走完终态：本地有值但刷新失败 ⇒ `awaitOnce` 按 ForceRefresh
     * 语义报 Failure（不得把旧内容冒充刷新成功）。这份失败必须是**收藏刷新自己的**失败，
     * 不能变成辅助的库清单联网失败——否则用户看到的错误身份是假的，且分区语义被辅助读改写。
     */
    @Test
    fun favoritesPartitionUsesLocalLibrariesWithoutClaimingRefreshSuccess() = runTest {
        val favoritesRefreshFailed = DomainError.NetworkFailure("favorites refresh failed")
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            favoritesResourcesByServer = mapOf(
                serverId to listOf(
                    localResource(listOf(SearchResult.Media(movieVisible)), isRevalidating = true),
                    localResource(
                        listOf(SearchResult.Media(movieVisible)),
                        isRevalidating = false,
                        lastFailure = favoritesRefreshFailed,
                    ),
                ),
            ),
            libraryFailures = mapOf(
                (serverId to CachePolicy.ForceRefresh) to DomainError.NetworkFailure("wrong library network"),
            ),
        )
        val useCase = useCase(repo, hiddenSeriesPreference())

        val partition = useCase.favoritesPartition(
            server = server,
            mediaTypes = setOf(MediaType.Movie),
            favoritePeople = false,
            cachePolicy = CachePolicy.ForceRefresh,
        )

        // ForceRefresh 终态带失败 ⇒ 分区降级、不带条目（旧内容不得冒充刷新成功）。
        assertEquals(emptyList(), partition.items)
        val degraded = assertIs<PartitionStatus.Degraded>(partition.status)
        assertEquals(favoritesRefreshFailed, degraded.error, "降级原因必须是收藏刷新失败本身")
        assertEquals(listOf(CachePolicy.ForceRefresh), repo.favoriteQueries.map { it.cachePolicy })
        assertTrue(repo.libraryQueries.isNotEmpty(), "隐藏分类过滤必须真的读过库清单")
        assertTrue(
            repo.libraryQueries.all { it.cachePolicy == CachePolicy.CacheOnly },
            "库清单读必须固定 CacheOnly，实际: ${repo.libraryQueries.map { it.cachePolicy }}",
        )
    }

    /**
     * BR.2-F1：主查询刷新成功时，隐藏分类过滤仍按本地库清单生效——过滤没有被「读本地」削成空转，
     * 隐藏库条目依旧被剔除、顺序不变。
     */
    @Test
    fun favoritesPartitionFiltersWithLocalLibrariesAfterSuccessfulRefresh() = runTest {
        val terminal = listOf(SearchResult.Media(movieVisible), SearchResult.Media(movieHidden))
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            favoritesResourcesByServer = mapOf(
                serverId to listOf(localResource(terminal, isRevalidating = false)),
            ),
            libraryFailures = mapOf(
                (serverId to CachePolicy.ForceRefresh) to DomainError.NetworkFailure("wrong library network"),
            ),
        )
        val useCase = useCase(repo, hiddenSeriesPreference())

        val partition = useCase.favoritesPartition(
            server = server,
            mediaTypes = setOf(MediaType.Movie),
            favoritePeople = false,
            cachePolicy = CachePolicy.ForceRefresh,
        )

        assertEquals(PartitionStatus.Success, partition.status)
        assertEquals(listOf(SearchResult.Media(movieVisible)), partition.items)
        assertEquals(listOf(CachePolicy.ForceRefresh), repo.favoriteQueries.map { it.cachePolicy })
        assertTrue(repo.libraryQueries.isNotEmpty(), "隐藏分类过滤必须真的读过库清单")
        assertTrue(
            repo.libraryQueries.all { it.cachePolicy == CachePolicy.CacheOnly },
            "库清单读必须固定 CacheOnly，实际: ${repo.libraryQueries.map { it.cachePolicy }}",
        )
    }

    /**
     * BR.2-F1：本地库清单缺失时**不得**降级成「过滤跳过」或「空列表成功」——隐藏库会因此泄漏，
     * 或者用户会看到「收藏是空的」这种假成功。过滤读库清单固定 CacheOnly 后，失败身份就是
     * 本地库清单的缺失（[DomainError.NotFound]），而不是辅助联网的失败。
     *
     * 修复前必红：库清单读跟着外层 ForceRefresh 联网，失败身份变成 `wrong library network`。
     */
    @Test
    fun favoritesMissingLocalLibraryContextRemainsExplicitFailure() = runTest {
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            favoritesResourcesByServer = mapOf(
                serverId to listOf(localResource(listOf(SearchResult.Media(movieVisible)), isRevalidating = false)),
            ),
            libraryFailures = mapOf(
                (serverId to CachePolicy.CacheOnly) to DomainError.NotFound("local libraries missing"),
                (serverId to CachePolicy.ForceRefresh) to DomainError.NetworkFailure("wrong library network"),
            ),
        )
        val useCase = useCase(repo, hiddenSeriesPreference())

        val updated = favoriteUpdates(useCase, CachePolicy.ForceRefresh)

        assertEquals(1, updated.size)
        val resource = updated.single().resource
        assertNull(resource.value, "库清单缺失不得放行未过滤的列表")
        assertEquals(DomainError.NotFound("local libraries missing"), resource.lastFailure)
    }

    /**
     * BR.2-F1：过滤失败**只**降级它自己那台服务器的分区。
     *
     * 两台服务器各发自己那份非空本地收藏；s1 的本地库清单缺失（过滤失败），s2 正常。
     * s2 必须照样输出自己的条目——一台服务器的辅助读失败不得牵连另一台。
     *
     * 修复前必红：两台都跟着外层 ForceRefresh 读库清单联网失败，s2 的本地条目也一起丢。
     */
    @Test
    fun favoritesFilteringFailureIsIsolatedToItsServer() = runTest {
        val secondServerId = ServerId("s2")
        val secondServer = server.copy(id = secondServerId, name = "S2")
        val secondVisible = movieVisible.copy(ref = MediaRef(secondServerId, MediaId("s2-visible")))
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            favoritesResourcesByServer = mapOf(
                serverId to listOf(localResource(listOf(SearchResult.Media(movieVisible)), isRevalidating = false)),
                secondServerId to listOf(localResource(listOf(SearchResult.Media(secondVisible)), isRevalidating = false)),
            ),
            libraryFailures = mapOf(
                (serverId to CachePolicy.CacheOnly) to DomainError.NotFound("local libraries missing"),
                (serverId to CachePolicy.ForceRefresh) to DomainError.NetworkFailure("wrong library network"),
                (secondServerId to CachePolicy.ForceRefresh) to DomainError.NetworkFailure("wrong library network"),
            ),
        )
        val useCase = RealAggregateContentUseCase(
            mediaRepository = repo,
            serverRepository = FakeServerRepo(listOf(server, secondServer)),
            categoryPreferenceRepo = FakePrefRepo(hiddenSeriesPreference()),
        )

        val updated = favoriteUpdates(useCase, CachePolicy.ForceRefresh)

        // 按服务器取最后一发，不依赖两台服务器的发射顺序。
        val byServer = updated.associateBy { it.server.id }
        assertEquals(2, byServer.size)
        val first = assertNotNull(byServer[serverId])
        assertNull(first.resource.value)
        assertEquals(DomainError.NotFound("local libraries missing"), first.resource.lastFailure)
        val second = assertNotNull(byServer[secondServerId])
        assertEquals(listOf(SearchResult.Media(secondVisible)), second.resource.value)
        assertNull(second.resource.lastFailure)
    }

    /**
     * BR.2-F1：同一次订阅里连续到来的本地 Resource（本地收藏变化由 SQL 派生推出时就是这个形状）
     * 必须逐份加工：顺序保留、隐藏库条目全程不出现，中间那份**成功空列表**与失败可区分
     * （`value = emptyList()` 且 `lastFailure = null`，不是 `value = null` 的失败）。
     *
     * 本用例只证明聚合层对连续 Resource 的处理；「本地写入真的会推出新 Resource」由
     * `CachingMediaRepositoryTest.aggregateFavoritesReflectOfflineLocalWritesThroughRealFiltering`
     * 在真实 SQL 派生 + 真实队列上证明，两者不互相冒充。
     */
    @Test
    fun favoritesLocalResourceChangesPreserveOrderAndHiddenFiltering() = runTest {
        val repo = FakeMediaRepo(
            libraries = librarySummaries(),
            favoritesResourcesByServer = mapOf(
                serverId to listOf(
                    localResource(
                        listOf(SearchResult.Media(movieVisible), SearchResult.Media(movieHidden)),
                        isRevalidating = false,
                    ),
                    localResource(listOf(SearchResult.Media(movieHidden)), isRevalidating = false),
                    localResource(
                        listOf(SearchResult.Media(movieHidden), SearchResult.Media(movieVisible)),
                        isRevalidating = false,
                    ),
                ),
            ),
            libraryFailures = mapOf(
                (serverId to CachePolicy.ForceRefresh) to DomainError.NetworkFailure("wrong library network"),
            ),
        )
        val useCase = useCase(repo, hiddenSeriesPreference())

        val updated = favoriteUpdates(useCase, CachePolicy.ForceRefresh)

        assertEquals(3, updated.size)
        assertEquals(listOf(SearchResult.Media(movieVisible)), updated[0].resource.value)
        assertEquals(emptyList(), updated[1].resource.value, "全隐藏时是成功空列表")
        assertNull(updated[1].resource.lastFailure, "空列表不是失败")
        assertEquals(listOf(SearchResult.Media(movieVisible)), updated[2].resource.value)
        updated.forEach { update ->
            val value = assertNotNull(update.resource.value, "隐藏过滤不得把发射降成无值")
            assertTrue(
                value.none { result -> (result as? SearchResult.Media)?.item?.ref == movieHidden.ref },
                "隐藏库条目不得出现在任何一发里",
            )
        }
    }

    private suspend fun collectContinueWatchingItems(
        useCase: RealAggregateContentUseCase,
    ): List<MediaItem> {
        // P7.1b：suspend 扇出 favorites()/continueWatching() 已删，助手改走响应式扇出
        // （observeContinueWatching）。收敛规则：先取骨架（Initialized 得服务器集），
        // 随后对每台服务器取其**首个 !isRevalidating 的 Updated**，集齐即停——
        // 替身是单发射 Resource（isRevalidating=false），首个 Updated 即终值。
        val updates = useCase.observeContinueWatching(CachePolicy.Default)
        var partitions: List<ServerPartition<MediaItem>>? = null
        val perServer = mutableMapOf<ServerId, ServerPartition<MediaItem>>()
        updates.collect { result ->
            val update = (result as? DomainResult.Success)?.value ?: return@collect
            when (update) {
                is ServerResourceUpdate.Initialized ->
                    partitions = update.servers.map { ServerPartition(it, emptyList(), PartitionStatus.Loading) }
                is ServerResourceUpdate.Updated ->
                    if (!update.resource.isRevalidating) {
                        perServer[update.server.id] = update.resource.value?.let { items ->
                            ServerPartition(update.server, items, PartitionStatus.Success)
                        } ?: ServerPartition(
                            update.server,
                            emptyList(),
                            PartitionStatus.Degraded(update.resource.lastFailure ?: DomainError.NotFound("no value")),
                        )
                    }
            }
        }
        return (partitions ?: emptyList()).map { perServer[it.server.id] ?: it }.flatMap { it.items }
    }

    private suspend fun collectFavoriteItems(
        useCase: RealAggregateContentUseCase,
    ): List<SearchResult> {
        // P7.1b：同 collectContinueWatchingItems。
        val updates = useCase.observeFavorites(
            mediaTypes = setOf(MediaType.Movie),
            favoritePeople = true,
            cachePolicy = CachePolicy.Default,
        )
        var partitions: List<ServerPartition<SearchResult>>? = null
        val perServer = mutableMapOf<ServerId, ServerPartition<SearchResult>>()
        updates.collect { result ->
            val update = (result as? DomainResult.Success)?.value ?: return@collect
            when (update) {
                is ServerResourceUpdate.Initialized ->
                    partitions = update.servers.map { ServerPartition(it, emptyList(), PartitionStatus.Loading) }
                is ServerResourceUpdate.Updated ->
                    if (!update.resource.isRevalidating) {
                        perServer[update.server.id] = update.resource.value?.let { items ->
                            ServerPartition(update.server, items, PartitionStatus.Success)
                        } ?: ServerPartition(
                            update.server,
                            emptyList(),
                            PartitionStatus.Degraded(update.resource.lastFailure ?: DomainError.NotFound("no value")),
                        )
                    }
            }
        }
        return (partitions ?: emptyList()).map { perServer[it.server.id] ?: it }.flatMap { it.items }
    }

    private class FakeMediaRepo(
        private val watchHistory: List<MediaItem> = emptyList(),
        private val libraries: List<LibrarySummary>,
        private val attribution: Map<MediaId, LibraryId> = emptyMap(),
        private val favorites: List<SearchResult> = emptyList(),
        private val searchResults: List<SearchResult> = emptyList(),
        private val attributionFailures: Set<MediaId> = emptySet(),
        // BR.2-F1：按服务器脚本化的收藏 Resource 序列（缺省时沿用原单发射 [favorites]）。只为让
        // 「同一次订阅里先后到来的多份本地 Resource（陈旧值 / 终态值）」可被构造；默认值不改变
        // 任何既有用例的行为。
        private val favoritesResourcesByServer: Map<ServerId, List<Resource<List<SearchResult>>>> = emptyMap(),
        // BR.2-F1：按（服务器, **实际传入**的读库清单策略）注入失败。键取实际入参而非期望值，
        // 于是「库清单读用了哪个策略」由本表命中与否直接暴露，替身自己不做任何策略判断。
        private val libraryFailures: Map<Pair<ServerId, CachePolicy>, DomainError> = emptyMap(),
    ) : MediaRepository {
        val attributionRequests = mutableListOf<MediaRef>()

        // BR.2-F1：记录两类读的实际入参（含 cachePolicy），供「主查询沿用外层策略、库清单固定
        // CacheOnly」这类断言直接核对，而不是从替身返回值反推。
        val favoriteQueries = mutableListOf<MediaQuery>()
        val libraryQueries = mutableListOf<LibraryQuery>()

        // P7.1b：suspend watchHistory/favorites 已从接口删除；替身改实现 observe 系。
        // 单发射 Resource（isRevalidating=false）语义同原 Success(list)——awaitOnce /
        // collect 助手取首个终态即得同一值。
        override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = flow {
            emit(
                Resource(
                    value = watchHistory.filter { query.mediaTypes.isEmpty() || it.type in query.mediaTypes },
                    origin = Resource.Origin.Cache,
                    lastLoadedAt = null,
                    isRevalidating = false,
                    lastFailure = null,
                ),
            )
        }

        override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> {
            favoriteQueries += query
            val scripted = favoritesResourcesByServer[query.serverId]
            return flow {
                if (scripted != null) {
                    // 按列表顺序原样发射，不合并、不去重、不 delay、不起后台任务：用例要断言的
                    // 正是「聚合层逐份加工连续 Resource」这件事本身。
                    scripted.forEach { emit(it) }
                    return@flow
                }
                emit(
                    Resource(
                        value = favorites,
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )
            }
        }

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> {
            libraryQueries += query
            val failure = libraryFailures[query.serverId to query.cachePolicy]
            return if (failure == null) DomainResult.Success(libraries) else DomainResult.Failure(failure)
        }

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

    @Test
    fun aggregateFilteringUsesSingleBatchAttributionCallPerServerAndFailsClosed() = runTest {
        val libVisible = LibraryId("lib-visible")
        val libHidden = LibraryId("lib-hidden")
        val subFolder = LibraryId("subfolder-1")
        val items = listOf(
            MediaItem(MediaRef(serverId, MediaId("m-direct")), "Direct", MediaType.Movie, libraryId = libVisible),
            MediaItem(MediaRef(serverId, MediaId("m-sub-vis")), "Sub Vis", MediaType.Movie, libraryId = subFolder),
            MediaItem(MediaRef(serverId, MediaId("m-sub-hid")), "Sub Hid", MediaType.Movie, libraryId = subFolder),
            MediaItem(
                ref = MediaRef(serverId, MediaId("ep-vis-1")),
                title = "Ep Vis 1",
                type = MediaType.Episode,
                libraryId = libVisible,
                seriesRef = MediaRef(serverId, MediaId("series-vis")),
            ),
            MediaItem(
                ref = MediaRef(serverId, MediaId("ep-vis-2")),
                title = "Ep Vis 2",
                type = MediaType.Episode,
                libraryId = subFolder,
                seriesRef = MediaRef(serverId, MediaId("series-vis")),
            ),
            MediaItem(
                ref = MediaRef(serverId, MediaId("ep-hid")),
                title = "Ep Hid",
                type = MediaType.Episode,
                libraryId = libVisible,
                seriesRef = MediaRef(serverId, MediaId("series-hid")),
            ),
            MediaItem(MediaRef(serverId, MediaId("m-null")), "Null", MediaType.Movie, libraryId = null),
        )
        val pref = LibraryCategoryPreference(
            entries = listOf(
                LibraryCategoryVisibility(libVisible, visible = true),
                LibraryCategoryVisibility(libHidden, visible = false),
            ),
        )

        val repo = BatchAggregateMediaRepo(
            libraries = listOf(
                LibrarySummary(libVisible, serverId, "Visible", setOf(MediaType.Movie, MediaType.Series)),
                LibrarySummary(libHidden, serverId, "Hidden", setOf(MediaType.Movie, MediaType.Series)),
            ),
            watchHistory = items,
            attribution = mapOf(
                MediaId("m-sub-vis") to DomainResult.Success(libVisible),
                MediaId("m-sub-hid") to DomainResult.Success(libHidden),
                MediaId("series-vis") to DomainResult.Success(libVisible),
                MediaId("series-hid") to DomainResult.Success(libHidden),
                MediaId("m-null") to DomainResult.Success(null),
            ),
        )
        val useCase = RealAggregateContentUseCase(
            mediaRepository = repo,
            serverRepository = FakeServerRepo(listOf(server)),
            categoryPreferenceRepo = FakePrefRepo(pref),
        )
        val partition = useCase.continueWatchingPartition(server, CachePolicy.Default)
        assertEquals(
            listOf("m-direct", "m-sub-vis", "ep-vis-1", "ep-vis-2", "m-null"),
            partition.items.map { it.ref.mediaId.value },
        )
        assertEquals(0, repo.singleResolveCalls, "Aggregation must not call sequential resolveItemLibraryId")
        assertEquals(
            listOf(setOf(MediaId("m-sub-vis"), MediaId("m-sub-hid"), MediaId("series-vis"), MediaId("series-hid"), MediaId("m-null"))),
            repo.batchResolveCalls,
        )

        // Outer failure must fail-closed.
        val outerFailRepo = BatchAggregateMediaRepo(
            libraries = listOf(
                LibrarySummary(libVisible, serverId, "Visible", setOf(MediaType.Movie, MediaType.Series)),
                LibrarySummary(libHidden, serverId, "Hidden", setOf(MediaType.Movie, MediaType.Series)),
            ),
            watchHistory = items,
            outerFailure = DomainError.StorageFailure("batch storage failed"),
        )
        val outerUseCase = RealAggregateContentUseCase(
            mediaRepository = outerFailRepo,
            serverRepository = FakeServerRepo(listOf(server)),
            categoryPreferenceRepo = FakePrefRepo(pref),
        )
        val outerPartition = outerUseCase.continueWatchingPartition(server, CachePolicy.Default)
        val degraded = assertIs<me.paxton.yanamix.domain.aggregation.PartitionStatus.Degraded>(outerPartition.status)
        assertEquals("batch storage failed", degraded.error.message)
        assertEquals(emptyList(), outerPartition.items)
        assertEquals(0, outerFailRepo.singleResolveCalls)
        assertEquals(1, outerFailRepo.batchResolveCalls.size)
    }

    private class BatchAggregateMediaRepo(
        private val libraries: List<LibrarySummary>,
        private val watchHistory: List<MediaItem>,
        private val attribution: Map<MediaId, DomainResult<LibraryId?>> = emptyMap(),
        private val outerFailure: DomainError? = null,
    ) : MediaRepository {
        var singleResolveCalls = 0
        val batchResolveCalls = mutableListOf<Set<MediaId>>()

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(libraries)

        override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = flow {
            emit(
                Resource(
                    value = watchHistory,
                    origin = Resource.Origin.Cache,
                    lastLoadedAt = null,
                    isRevalidating = false,
                    lastFailure = null,
                ),
            )
        }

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
            singleResolveCalls++
            return attribution[ref.mediaId] ?: DomainResult.Success(null)
        }

        override suspend fun resolveItemLibraryIds(
            serverId: ServerId,
            itemIds: Set<MediaId>,
        ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
            batchResolveCalls += itemIds.toSet()
            outerFailure?.let { return DomainResult.Failure(it) }
            return DomainResult.Success(itemIds.associateWith { attribution[it] ?: DomainResult.Success(null) })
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
