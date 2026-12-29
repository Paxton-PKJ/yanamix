package me.paxton.yanamix.feature.favorites

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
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
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

/**
 * 钉住收藏页**每个页签的订阅建立次数**有上界（沿用 `LibrarySubscriptionRebuildTest` 的范式）。
 *
 * ## 为什么这条路径需要这类断言
 *
 * `FavoritesStateHolder` 按页签持有各自的长期订阅（`tabJobs`），且有**四个重新建立订阅的入口**：
 * `selectTab` / `onVisible`（脏位重读）/ `retry` / `forceRefresh`。每个入口都
 * `tabJobs.remove(tab)?.cancel()` 后新建。这些都是「一次用户操作 = 一次订阅」的有界形状，
 * 但既有断言全在验证「读出来的值对不对」，**没有一条数订阅次数**——这正是
 * `LibraryStateHolder` 的重订阅闭环能活过五个提交的原因。
 *
 * 另一处结构性风险：`applyResource` 会回写 `_state`，而 `selectTab` 读 `_state.value.tabStates`
 * 决定要不要 `startLoad`。若哪天让状态回写去驱动重载，就会形成「读触发写、写触发读」。
 * 本测试断言上游反复发射时订阅数不增长，把那条路堵住。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FavoritesSubscriptionCountTest {
    private val serverId = ServerId("server-1")

    @Test
    fun repeatedEmissionsDoNotRebuildTheTabSubscription() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = CountingFavoritesRepository()

        holder(repo, scope)
        scope.advanceUntilIdle()

        // 首个页签建立恰好 1 次订阅：init 只调一次 startLoad，本路径没有预读那一路
        // （对比 `LibraryStateHolder` 的常量 2——那里 `load()` 另有一次 `awaitObserved` 预读）。
        assertEquals(1, repo.defaultSubscriptions, "首个页签应只建立 1 次 observeFavorites 订阅")

        repeat(3) { index ->
            repo.default.value = loaded(listOf(media("fav-$index")))
            scope.advanceUntilIdle()
        }

        assertEquals(
            1,
            repo.defaultSubscriptions,
            "上游反复发射不得重建页签订阅（状态回写不得回头驱动重载）",
        )
    }

    @Test
    fun eachTabSubscribesOnceAndSwitchingBackReusesNothingUnbounded() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = CountingFavoritesRepository()

        val holder = holder(repo, scope)
        scope.advanceUntilIdle()
        assertEquals(1, repo.defaultSubscriptions)

        // 切到「剧集」：该页签此前没加载过 ⇒ 新建一次订阅。
        holder.selectTab(FavoritesTab.Series)
        scope.advanceUntilIdle()
        assertEquals(2, repo.defaultSubscriptions, "新页签首次进入应新建 1 次订阅")

        // 切回「电影」：该页签**本次访问内已加载过且未标脏** ⇒ 按既有设计**不重读**
        // （`selectTab` 只在 `tabStates[tab] == null` 或标脏时才 startLoad）。
        // 故总数仍是 2，这是本路径与进库页的实质差别，显式钉住。
        holder.selectTab(FavoritesTab.Movies)
        scope.advanceUntilIdle()
        assertEquals(
            2,
            repo.defaultSubscriptions,
            "切回已加载且未标脏的页签不应重新订阅（本次访问内复用缓存）",
        )

        repeat(3) {
            repo.default.value = loaded(listOf(media("more-$it")))
            scope.advanceUntilIdle()
        }
        assertEquals(2, repo.defaultSubscriptions, "反复发射不得让任一页签订阅增长")
    }

    @Test
    fun forceRefreshSubscribesOncePerUserAction() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = CountingFavoritesRepository()

        val holder = holder(repo, scope)
        scope.advanceUntilIdle()
        repo.default.value = loaded(listOf(media("cached")))
        scope.advanceUntilIdle()

        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals(1, repo.forceSubscriptions, "一次手动刷新应只建立 1 次 ForceRefresh 订阅")

        // 刷新后的反复发射：若这里增长，说明刷新订阅被上游发射重建 —— 那是环的形状。
        repeat(3) {
            repo.force.value = loaded(listOf(media("refreshed-$it")))
            scope.advanceUntilIdle()
        }
        assertEquals(1, repo.forceSubscriptions, "刷新后的反复发射不得重建订阅")

        // 刷新期间不得额外建立 Default 订阅（首个页签那 1 次之外）。
        assertEquals(1, repo.defaultSubscriptions, "手动刷新不应额外建立 Default 订阅")
    }

    // ── 测试替身 ──

    private fun holder(repo: CountingFavoritesRepository, scope: TestScope) = FavoritesStateHolder(
        mediaRepo = repo,
        serverId = serverId,
        scope = scope,
        dataChangeBus = NoopBus(),
        categoryPreferenceRepo = PassthroughCategoryPreferenceRepository(),
    )

    /** 只计**订阅建立次数**（`onSubscription`），不计发射次数。 */
    private class CountingFavoritesRepository : MediaRepository {
        val default = MutableStateFlow(neverLoaded())
        val force = MutableStateFlow(neverLoaded())

        var defaultSubscriptions = 0
            private set
        var forceSubscriptions = 0
            private set

        override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> =
            if (query.cachePolicy == CachePolicy.ForceRefresh) {
                force.onSubscription { forceSubscriptions++ }
            } else {
                default.onSubscription { defaultSubscriptions++ }
            }

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(emptyList())
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = unsupported()
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = unsupported()
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = unsupported()
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = unsupported()
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = unsupported()

        private fun <T> unsupported(): DomainResult<T> =
            DomainResult.Failure(DomainError.Unsupported("Not used by this test"))
    }

    /** 本套用例不发事件，仅满足 Holder 构造依赖。缓冲容量与生产一致（ADR-0041 §2）。 */
    private class NoopBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 64)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }

    /** 可见分类偏好：本套用例不过滤，返回空偏好即「全部可见」。 */
    private class PassthroughCategoryPreferenceRepository : LibraryCategoryPreferenceRepository {
        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(LibraryCategoryPreference.Empty)

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> = DomainResult.Success(Unit)
    }

    private fun media(id: String): SearchResult = SearchResult.Media(
        MediaItem(
            ref = MediaRef(serverId, MediaId(id)),
            title = id,
            type = MediaType.Movie,
        ),
    )

    private fun loaded(value: List<SearchResult>) = Resource(
        value = value,
        origin = Resource.Origin.Cache,
        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
        isRevalidating = false,
        lastFailure = null,
    )
}

private fun neverLoaded() = Resource<List<SearchResult>>(
    value = null,
    origin = Resource.Origin.None,
    lastLoadedAt = null,
    isRevalidating = true,
    lastFailure = null,
)
