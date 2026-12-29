package me.paxton.yanamix.feature.librarybrowser

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource

/**
 * 钉住进库页各页签的**订阅建立次数**有上界（沿用 `LibrarySubscriptionRebuildTest` 的范式）。
 *
 * ## 为什么这条路径需要这类断言
 *
 * `LibraryStateHolder` 的重订阅-刷新闭环在 1593 个测试全绿的情况下活了五个提交，因为既有断言
 * 全是「读出来的值对不对」，**没有一条数订阅次数**。本 holder 与它同属响应式读消费点，且
 * 结构上有两个重复建立订阅的入口：
 *
 * - **页签切换**（[LibraryBrowserStateHolder.selectTab]）：每次切换都 `itemObservationJob?.cancel()`
 *   后新建。切回已看过的条目页签会**再建立一次订阅**——这是有界的（每次用户操作 1 次），
 *   但若某次改动让它按上游发射重建，就会变成无界。
 * - **`observeItemTab` 的 collect 内向 `ItemLibraryAttribution` 写入**（`:183` → `:286`）：
 *   写在自己的 collect 里，形状上具备「写触发读」的一半。已核实该表**不在**
 *   `CachedQueryResult.sq:selectReactiveSnapshotByKey` 的五张 JOIN 表内（metadata / result /
 *   item / user_state / image），故它不会重新触发本订阅的 query listener，**不成环**。
 *   本测试把这一点钉成回归断言：反复发射条目值不得让订阅次数增长。
 *
 * ## 断言形状
 *
 * 数 `onSubscription` 次数，断言**不增长**；对已知有界常量显式命名并写出它的来源，
 * 而不是笼统写一个数字。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryBrowserSubscriptionCountTest {
    private val serverId = ServerId("server-1")
    private val libraryId = LibraryId("library-1")

    @Test
    fun repeatedItemEmissionsDoNotRebuildTheTabSubscription() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = CountingBrowserRepository()

        LibraryBrowserStateHolder(repo, serverId, libraryId, "Library", scope)
        scope.advanceUntilIdle()

        // 初始页签 All 建立恰好 1 次订阅：init 只调一次 startTabLoad，没有预读那一路。
        assertEquals(1, repo.browseSubscriptions, "初始页签应只建立 1 次 observeBrowse 订阅")

        // 反复发射条目值。每次发射都会走 collect 里的 cacheSeriesAttribution 写入
        // （tab == All 时才写），若该写入回头触发本订阅的 listener，此处就会增长。
        repeat(3) { index ->
            repo.browse.value = itemsResource(listOf(series("series-$index")))
            scope.advanceUntilIdle()
        }

        assertEquals(
            1,
            repo.browseSubscriptions,
            "上游反复发射不得重建页签订阅（collect 内的归属写入不参与快照 JOIN，不成环）",
        )
    }

    @Test
    fun switchingTabsSubscribesOncePerSwitchAndNotPerEmission() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = CountingBrowserRepository()

        val holder = LibraryBrowserStateHolder(repo, serverId, libraryId, "Library", scope)
        scope.advanceUntilIdle()
        assertEquals(1, repo.browseSubscriptions)

        // 切到「继续观看」：这是另一条 Flow（observeWatchHistory），browse 不应再被订阅。
        holder.selectTab(LibraryBrowserTab.ContinueWatching)
        scope.advanceUntilIdle()
        assertEquals(1, repo.browseSubscriptions, "切到继续观看页签不应重新订阅 browse")
        assertEquals(1, repo.watchHistorySubscriptions, "继续观看页签应建立 1 次订阅")

        // 在继续观看页签上反复发射：两条 Flow 的订阅数都不得增长。
        repeat(3) {
            repo.watchHistory.value = itemsResource(listOf(series("cw-$it")))
            scope.advanceUntilIdle()
        }
        assertEquals(1, repo.browseSubscriptions)
        assertEquals(1, repo.watchHistorySubscriptions, "上游反复发射不得重建继续观看订阅")

        // 切回 All：**每次用户切换新建一次订阅是既有设计**（`startTabLoad` 取消旧 job 后新建），
        // 故这里是 2 而不是 1。它有界——由用户操作次数决定，不随上游发射增长；
        // 下一段就断言「切回后再发射仍是 2」，把「有界」与「无界」分开钉住。
        holder.selectTab(LibraryBrowserTab.All)
        scope.advanceUntilIdle()
        assertEquals(2, repo.browseSubscriptions, "切回条目页签按既有设计重新订阅一次")

        repeat(3) {
            repo.browse.value = itemsResource(listOf(series("again-$it")))
            scope.advanceUntilIdle()
        }
        assertEquals(
            2,
            repo.browseSubscriptions,
            "切回后再发射不得继续增长（增长即说明订阅被上游发射重建）",
        )
    }

    @Test
    fun forceRefreshSubscribesOncePerUserActionOnly() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = CountingBrowserRepository()

        val holder = LibraryBrowserStateHolder(repo, serverId, libraryId, "Library", scope)
        scope.advanceUntilIdle()
        repo.browse.value = itemsResource(listOf(series("initial")))
        scope.advanceUntilIdle()
        assertEquals(1, repo.browseSubscriptions)

        // 手动刷新走 ForceRefresh，是另一条 Flow：一次用户操作 = 一次订阅。
        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals(1, repo.forceBrowseSubscriptions, "一次手动刷新应只建立 1 次 ForceRefresh 订阅")

        repeat(3) {
            repo.forceBrowse.value = itemsResource(listOf(series("refreshed-$it")))
            scope.advanceUntilIdle()
        }
        assertEquals(
            1,
            repo.forceBrowseSubscriptions,
            "刷新后的反复发射不得重建订阅",
        )
        assertEquals(1, repo.browseSubscriptions, "手动刷新不应额外建立 Default 订阅")
    }

    // ── 测试替身 ──

    /** 只计**订阅建立次数**（`onSubscription`），不计发射次数。 */
    private class CountingBrowserRepository : MediaRepository {
        val browse = MutableStateFlow(neverLoaded())
        val forceBrowse = MutableStateFlow(neverLoaded())
        val watchHistory = MutableStateFlow(neverLoaded())
        val favorites = MutableStateFlow(neverLoaded())

        var browseSubscriptions = 0
            private set
        var forceBrowseSubscriptions = 0
            private set
        var watchHistorySubscriptions = 0
            private set
        var favoritesSubscriptions = 0
            private set

        override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
            if (query.cachePolicy == CachePolicy.ForceRefresh) {
                forceBrowse.onSubscription { forceBrowseSubscriptions++ }
            } else {
                browse.onSubscription { browseSubscriptions++ }
            }

        override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
            watchHistory.onSubscription { watchHistorySubscriptions++ }

        override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> =
            favorites
                .onSubscription { favoritesSubscriptions++ }
                .map { resource ->
                    Resource(
                        value = resource.value?.map(SearchResult::Media),
                        origin = resource.origin,
                        lastLoadedAt = resource.lastLoadedAt,
                        isRevalidating = resource.isRevalidating,
                        lastFailure = resource.lastFailure,
                    )
                }

        /** 归属写入：本测试只需它不抛异常，写入本身不参与快照 JOIN（见类 KDoc）。 */
        override suspend fun cacheItemLibraryAttribution(
            serverId: ServerId,
            entries: Map<MediaId, LibraryId>,
        ) = Unit

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = unsupported()
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = unsupported()
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = unsupported()
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = unsupported()
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = unsupported()
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = unsupported()

        private fun <T> unsupported(): DomainResult<T> =
            DomainResult.Failure(DomainError.Unsupported("Not used by this test"))
    }

    private fun series(id: String) = MediaItem(
        ref = MediaRef(ServerId("server-1"), MediaId(id)),
        title = id,
        type = MediaType.Series,
    )

    private fun itemsResource(value: List<MediaItem>) = Resource(
        value = value,
        origin = Resource.Origin.Cache,
        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
        isRevalidating = false,
        lastFailure = null,
    )
}

private fun neverLoaded() = Resource<List<MediaItem>>(
    value = null,
    origin = Resource.Origin.None,
    lastLoadedAt = null,
    isRevalidating = true,
    lastFailure = null,
)
