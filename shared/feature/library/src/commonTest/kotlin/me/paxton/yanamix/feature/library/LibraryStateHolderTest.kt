package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

/**
 * [LibraryStateHolder] 的延迟应用 + 本地重组 + 按可见性过滤（ADR-0035）测试。
 *
 * 覆盖：
 * - 退出弹窗有净变化 -> 持久化一次 + 本地重组（不重新加载网络）
 * - 退出弹窗无净变化 -> 完全跳过（不持久化、不重组）
 * - 弹窗内勾选/排序仅缓冲（退出前不持久化、不改变已显示页面）
 * - 推荐（latest）按可见性过滤，无归属项保留
 * - 继续观看过滤：电影按自身 libraryId（平库可信）或经 Ancestors 归属（parentId 不可靠时）、剧集经 seriesId 归属映射；未解析保留
 */
class LibraryStateHolderTest {
    private val serverId = ServerId("s1")

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun dismissWithNetChangePersistsOnceAndReflowsLocally() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
            ),
        )
        val prefRepo = MemoryCategoryPreferenceRepository()
        val holder = LibraryStateHolder(repo, prefRepo, serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        // 初始两库都可见。
        val before = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf("lib-a", "lib-b"), before.sections.map { it.library.id.value })
        val loadsAfterInitial = repo.browseCallCount

        // 打开弹窗、隐藏 lib-a、退出。
        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-a"), visible = false)
        advanceUntilIdle()
        // 弹窗内勾选期间不重组页面：仍显示两个分区。
        assertEquals(
            listOf("lib-a", "lib-b"),
            assertIs<LibraryUiState.Content>(holder.state.value).sections.map { it.library.id.value },
        )

        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        // 退出后本地重组：仅剩 lib-b。
        val after = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf("lib-b"), after.sections.map { it.library.id.value })
        // 未触发任何新的 browse 网络加载（纯本地重组）。
        assertEquals(loadsAfterInitial, repo.browseCallCount)
        // 持久化一次。
        val persisted = assertIs<DomainResult.Success<LibraryCategoryPreference>>(prefRepo.get(serverId)).value
        assertEquals(false, persisted.isVisible(LibraryId("lib-a")))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun dismissWithoutNetChangeSkipsEverything() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        val prefRepo = RecordingCategoryPreferenceRepository()
        val holder = LibraryStateHolder(repo, prefRepo, serverId, scope, TestDataChangeBus())
        advanceUntilIdle()
        val setCountAfterInitial = prefRepo.setCount
        val loadsAfterInitial = repo.browseCallCount

        // 打开弹窗但不做任何改动，直接退出。
        holder.onCategorySheetOpen()
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        // 无净变化：不持久化、不重组（无新增 browse）。
        assertEquals(setCountAfterInitial, prefRepo.setCount)
        assertEquals(loadsAfterInitial, repo.browseCallCount)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun toggleThenToggleBackIsNoNetChange() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
            ),
        )
        val prefRepo = RecordingCategoryPreferenceRepository()
        val holder = LibraryStateHolder(repo, prefRepo, serverId, scope, TestDataChangeBus())
        advanceUntilIdle()
        val setCountAfterInitial = prefRepo.setCount

        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-a"), visible = false)
        holder.setCategoryVisible(LibraryId("lib-a"), visible = true)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        // 净效果为零：不应持久化。
        assertEquals(setCountAfterInitial, prefRepo.setCount)
        assertEquals(
            listOf("lib-a", "lib-b"),
            assertIs<LibraryUiState.Content>(holder.state.value).sections.map { it.library.id.value },
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reorderOnDismissReflowsSectionsInNewOrder() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集"), lib("lib-c", "音乐")),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
                LibraryId("lib-c") to listOf(movie("m-c", "lib-c")),
            ),
        )
        val prefRepo = MemoryCategoryPreferenceRepository()
        val holder = LibraryStateHolder(repo, prefRepo, serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        holder.onCategorySheetOpen()
        holder.reorderCategories(listOf(LibraryId("lib-c"), LibraryId("lib-a"), LibraryId("lib-b")))
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        assertEquals(
            listOf("lib-c", "lib-a", "lib-b"),
            assertIs<LibraryUiState.Content>(holder.state.value).sections.map { it.library.id.value },
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationFiltersByVisibilityAndPreservesUnattributed() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            latest = listOf(
                movie("m-a", "lib-a"),
                series("se-b", "lib-b"),
                movie("m-x", libraryId = null), // 无归属 -> 保留
            ),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-b"), visible = false)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        val latestIds = content.latestItems.map { it.ref.mediaId.value }
        assertTrue("m-a" in latestIds, "可见库的推荐项应保留")
        assertFalse("se-b" in latestIds, "隐藏库的推荐项应过滤")
        assertTrue("m-x" in latestIds, "无归属推荐项应保留（不误伤）")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun continueWatchingFiltersMoviesAndEpisodesAndPreservesUnresolved() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val episodeInB = episode("ep-b", seriesId = "se-b")
        val episodeUnresolved = episode("ep-u", seriesId = "se-u")
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            watchHistory = listOf(
                movie("m-a", "lib-a"),
                movie("m-b", "lib-b"),
                episodeInB,
                episodeUnresolved,
            ),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
            ),
            // se-b 归属 lib-b；se-u 无归属（返回 null）-> 保留。
            itemLibrary = mapOf(MediaId("se-b") to LibraryId("lib-b")),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-b"), visible = false)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        val watch = assertIs<LibraryUiState.Content>(holder.state.value).watchHistoryItems
            .map { it.ref.mediaId.value }
        assertTrue("m-a" in watch, "可见库电影应保留")
        assertFalse("m-b" in watch, "隐藏库电影应过滤")
        assertFalse("ep-b" in watch, "隐藏库剧集应过滤")
        assertTrue("ep-u" in watch, "未解析归属的剧集应保留（不误伤）")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun continueWatchingResolvesMovieWithUnreliableParentViaAttribution() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        // 真实 Emby 电影的 parentId(→libraryId) 不可靠：可能指向子文件夹（非顶层库）或缺失。
        // 此时不能直接采信自身 libraryId，须经归属解析（Ancestors 兜底，此处由 fake 提供）归到顶层库。
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            watchHistory = listOf(
                movie("m-a", "lib-a"),           // 平库可信：libraryId 即已知顶层库
                movie("m-sub", "sub-x"),          // libraryId 指向非顶层库节点 -> 走归属解析
                movie("m-null", libraryId = null), // libraryId 缺失 -> 走归属解析
            ),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
            ),
            // m-sub 经归属解析归到 lib-b（将被隐藏）；m-null 无归属（返回 null）-> 保留。
            itemLibrary = mapOf(MediaId("m-sub") to LibraryId("lib-b")),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-b"), visible = false)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        val watch = assertIs<LibraryUiState.Content>(holder.state.value).watchHistoryItems
            .map { it.ref.mediaId.value }
        assertTrue("m-a" in watch, "可见库电影应保留")
        assertFalse("m-sub" in watch, "parentId 不可靠、经 Ancestors 归属到隐藏库的电影应过滤")
        assertTrue("m-null" in watch, "归属无法解析的电影应保留（不误伤）")
    }

    // region forceRefresh 手动刷新（ADR-0043 / ADR-0041 §5）

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forceRefreshShowsRefreshingWhileReloadingThenClearsOnSuccessWithForceCachePolicy() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)

        // 门闩挂住重读，观察刷新进行中：Content 保留、isRefreshing 置真、不闪 Loading。
        val gate = CompletableDeferred<Unit>()
        repo.gate = gate
        holder.forceRefresh()
        advanceUntilIdle()

        val mid = assertIs<LibraryUiState.Content>(holder.state.value)
        assertTrue(mid.isRefreshing)

        gate.complete(Unit)
        advanceUntilIdle()

        val done = assertIs<LibraryUiState.Content>(holder.state.value)
        assertFalse(done.isRefreshing)
        // 缓存端点手动刷新须走 ForceRefresh 绕过缓存（区别于 onVisible 的 Default）。
        assertEquals(CachePolicy.ForceRefresh, repo.lastLibrariesCachePolicy)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forceRefreshFailureKeepsOldContentAndClearsRefreshing() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()
        val before = assertIs<LibraryUiState.Content>(holder.state.value)

        // ADR-0041 §4.5：重读失败保留旧内容、仅清 isRefreshing，不覆盖为 Error、不伪造成功。
        repo.failNext = true
        holder.forceRefresh()
        advanceUntilIdle()

        val after = assertIs<LibraryUiState.Content>(holder.state.value)
        assertFalse(after.isRefreshing)
        assertEquals(
            before.sections.map { it.library.id.value },
            after.sections.map { it.library.id.value },
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forceRefreshFromErrorStateFallsBackToFullLoad() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        repo.failNext = true
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()
        assertIs<LibraryUiState.Error>(holder.state.value)

        // 非 Content 态（Error）退化为整页 load，可从错误恢复到 Content。
        repo.failNext = false
        holder.forceRefresh()
        advanceUntilIdle()

        assertIs<LibraryUiState.Content>(holder.state.value)
    }

    // endregion

    // region test doubles / helpers

    private fun lib(id: String, name: String) = LibrarySummary(
        id = LibraryId(id),
        serverId = serverId,
        name = name,
    )

    private fun movie(id: String, libraryId: String?) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Movie,
        libraryId = libraryId?.let { LibraryId(it) },
    )

    private fun series(id: String, libraryId: String) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Series,
        libraryId = LibraryId(libraryId),
    )

    private fun episode(id: String, seriesId: String) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Episode,
        seriesRef = MediaRef(serverId, MediaId(seriesId)),
    )

    private class FakeMediaRepository(
        private val libraries: List<LibrarySummary>,
        private val latest: List<MediaItem> = emptyList(),
        private val watchHistory: List<MediaItem> = emptyList(),
        private val sectionsByLibrary: Map<LibraryId, List<MediaItem>> = emptyMap(),
        private val itemLibrary: Map<MediaId, LibraryId> = emptyMap(),
    ) : MediaRepository {
        var browseCallCount: Int = 0
            private set

        // forceRefresh 手动刷新用（ADR-0043）：
        // - gate 非空时 libraries() 挂起等待，暴露刷新进行中的中间态（isRefreshing==true）。
        // - failNext 为真时下一次 libraries() 返回失败，验证「保留旧内容、仅清刷新态」（ADR-0041 §4.5）。
        // - lastLibrariesCachePolicy 记录最近一次 libraries() 携带的缓存策略，验证 forceRefresh 走 ForceRefresh。
        var gate: CompletableDeferred<Unit>? = null
        var failNext: Boolean = false
        var lastLibrariesCachePolicy: CachePolicy? = null
            private set

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> {
            lastLibrariesCachePolicy = query.cachePolicy
            gate?.await()
            return if (failNext) {
                DomainResult.Failure(me.paxton.yanamix.domain.error.DomainError.ExternalFailure("refresh failed"))
            } else {
                DomainResult.Success(libraries)
            }
        }

        override suspend fun latest(query: MediaQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(latest)

        override suspend fun watchHistory(query: MediaQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(watchHistory)

        override suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> {
            browseCallCount++
            return DomainResult.Success(sectionsByLibrary[query.libraryId].orEmpty())
        }

        override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> =
            DomainResult.Success(itemLibrary[ref.mediaId])

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = unsupported()
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = unsupported()
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = unsupported()
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = unsupported()
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = unsupported()

        private fun unsupported(): Nothing = error("not needed for this test")
    }

    private open class MemoryCategoryPreferenceRepository(
        initial: Map<ServerId, LibraryCategoryPreference> = emptyMap(),
    ) : LibraryCategoryPreferenceRepository {
        private val store = initial.toMutableMap()

        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(store[serverId] ?: LibraryCategoryPreference.Empty)

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> {
            store[serverId] = preference
            return DomainResult.Success(Unit)
        }
    }

    /** 记录 [set] 调用次数，用于验证「无净变化 -> 不持久化」。 */
    private class RecordingCategoryPreferenceRepository :
        MemoryCategoryPreferenceRepository() {
        var setCount: Int = 0
            private set

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> {
            setCount++
            return super.set(serverId, preference)
        }
    }

    /** 测试用数据变更总线：本套用例不发事件，仅满足 Holder 构造依赖。 */
    private class TestDataChangeBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>()
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }

    // endregion
}
