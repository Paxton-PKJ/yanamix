package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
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
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

/**
 * [LibraryStateHolder] 的延迟应用 + 本地重组 + 按可见性过滤（ADR-0035）测试。
 *
 * 推荐区（本提案 / Stage Change Proposal「本地推算 + 定稿池」）覆盖：
 * - 无继续观看 → 伪随机精选（确定性，同集合多次加载结果稳定）
 * - 有继续观看 → 完全由继续观看推算：聚焦候选（在看库 + 命中在看题材）优先入选
 * - 屏蔽某库 → 该库推荐条目就地剔除并从定稿池补满 10，不重新推算
 * - 同一加载后续屏蔽切换不重算（推荐序列不因屏蔽而洗牌重排）
 * - 推荐不含正在继续观看项，页数硬上限 10
 * - 推荐过滤权威键为分区 browse 的 sourceLibraryId：item.libraryId 缺失/子文件夹时仍按所属分区屏蔽
 *
 * 继续观看过滤：电影按自身 libraryId（平库可信）或经 Ancestors 归属（parentId 不可靠时）、剧集经 seriesId 归属映射；未解析保留
 */
class LibraryStateHolderTest {
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun initialAndLaterResourcesUseOneProducerAcrossAttributionCommitGate() = runTest {
        val owner = TestScope(StandardTestDispatcher(testScheduler))
        val library = lib("lib-a", "电影")
        val attributionEntered = CompletableDeferred<Unit>()
        val attributionRelease = CompletableDeferred<Unit>()
        val starts = mutableMapOf<String, Int>()
        val policies = mutableListOf<CachePolicy>()
        val base = ReactiveLibraryRepository(
            libraries = reactiveResource(listOf(library)),
            watchHistory = reactiveResource(emptyList()),
            sections = mutableMapOf(),
        )
        val repo = object : MediaRepository by base {
            override fun observeLibraries(query: LibraryQuery): Flow<Resource<List<LibrarySummary>>> = flow {
                starts["libraries"] = (starts["libraries"] ?: 0) + 1
                emit(reactiveResource(listOf(library), isRevalidating = true))
                emit(reactiveResource(listOf(library.copy(name = "renamed"))))
            }
            override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = flow {
                starts["history"] = (starts["history"] ?: 0) + 1
                emit(reactiveResource(listOf(episode("old", "series")), isRevalidating = true))
                emit(reactiveResource(listOf(movie("new-history", library.id.value))))
            }
            override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> = flow {
                starts["browse"] = (starts["browse"] ?: 0) + 1
                policies += query.cachePolicy
                emit(reactiveResource(listOf(movie("old-rail", library.id.value)), isRevalidating = true))
                emit(reactiveResource(listOf(movie("new-rail", library.id.value))))
                emit(reactiveResource(
                    listOf(movie("new-rail", library.id.value)),
                    failure = me.paxton.yanamix.domain.error.DomainError.ExternalFailure("later failure"),
                ))
            }
            override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> {
                attributionEntered.complete(Unit)
                attributionRelease.await()
                return DomainResult.Success(library.id)
            }
            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> =
                DomainResult.Success(itemIds.associateWith { resolveItemLibraryId(MediaRef(serverId, it)) })
        }
        try {
            val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, owner, TestDataChangeBus())
            owner.runCurrent()
            assertTrue(attributionEntered.isCompleted)
            assertIs<LibraryUiState.Loading>(holder.state.value)
            assertTrue(holder.categories.value.isEmpty(), "uncommitted producers must not mutate category snapshots")
            assertEquals(mapOf("libraries" to 1, "history" to 1, "browse" to 1), starts)
            attributionRelease.complete(Unit)
            owner.advanceUntilIdle()
            assertEquals(mapOf("libraries" to 1, "history" to 1, "browse" to 1), starts)
            val partial = assertIs<LibraryUiState.Partial>(holder.state.value)
            assertEquals("new-rail", partial.sections.single().items.single().ref.mediaId.value)
            assertEquals("new-history", partial.watchHistoryItems.single().ref.mediaId.value)
            assertEquals("renamed", partial.sections.single().library.name)
            assertEquals("later failure", partial.errors.single().error?.message)
            holder.forceRefresh()
            owner.advanceUntilIdle()
            assertEquals(mapOf("libraries" to 2, "history" to 2, "browse" to 2), starts)
            assertEquals(listOf(CachePolicy.Default, CachePolicy.ForceRefresh), policies)
            assertFalse(assertIs<LibraryUiState.Partial>(holder.state.value).isRefreshing)
        } finally {
            owner.coroutineContext[Job]?.cancel()
            owner.advanceUntilIdle()
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun neverLoadedAndLoadedEmptyLibraryProduceDifferentUi() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val library = lib("lib-a", "电影")
        val repo = ReactiveLibraryRepository(
            libraries = reactiveResource(value = null, isRevalidating = true),
            watchHistory = reactiveResource(value = emptyList(), loadedAt = 1_000L),
            sections = mutableMapOf(
                library.id to MutableStateFlow(reactiveResource(value = null, isRevalidating = true)),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        assertIs<LibraryUiState.Loading>(holder.state.value)

        repo.libraries.value = reactiveResource(value = listOf(library), loadedAt = 1_000L)
        scope.runCurrent()
        repo.sections.getValue(library.id).value = reactiveResource(value = emptyList(), loadedAt = 1_000L)
        scope.advanceUntilIdle()

        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(emptyList(), content.sections.single().items)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun databaseEmissionUpdatesRailWithoutSettingUserRefreshing() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val library = lib("lib-a", "电影")
        val section = MutableStateFlow(
            reactiveResource(
                value = listOf(movie("cached", library.id.value)),
                loadedAt = 1_000L,
                isRevalidating = true,
            ),
        )
        val repo = ReactiveLibraryRepository(
            libraries = reactiveResource(
                value = listOf(library),
                loadedAt = 1_000L,
                isRevalidating = true,
            ),
            watchHistory = reactiveResource(
                value = emptyList(),
                loadedAt = 1_000L,
                isRevalidating = true,
            ),
            sections = mutableMapOf(library.id to section),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)

        section.value = reactiveResource(
            value = listOf(movie("updated", library.id.value)),
            loadedAt = 2_000L,
            isRevalidating = true,
        )
        scope.advanceUntilIdle()

        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf("updated"), content.sections.single().items.map { it.ref.mediaId.value })
        assertEquals(listOf("updated"), content.latestItems.map { it.ref.mediaId.value })
        assertFalse(content.isRefreshing)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun libraryListEmissionAddsAndObservesANewRail() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val first = lib("lib-a", "电影")
        val second = lib("lib-b", "剧集")
        val sections = mutableMapOf(
            first.id to MutableStateFlow(
                reactiveResource(value = listOf(movie("m-a", first.id.value)), loadedAt = 1_000L),
            ),
            second.id to MutableStateFlow(
                reactiveResource(value = listOf(movie("m-b", second.id.value)), loadedAt = 2_000L),
            ),
        )
        val repo = ReactiveLibraryRepository(
            libraries = reactiveResource(value = listOf(first), loadedAt = 1_000L),
            watchHistory = reactiveResource(value = emptyList(), loadedAt = 1_000L),
            sections = sections,
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertEquals(listOf(first.id), assertIs<LibraryUiState.Content>(holder.state.value).sections.map { it.library.id })

        repo.libraries.value = reactiveResource(value = listOf(first, second), loadedAt = 2_000L)
        scope.advanceUntilIdle()

        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf(first.id, second.id), content.sections.map { it.library.id })
        assertEquals(listOf("m-b"), content.sections[1].items.map { it.ref.mediaId.value })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun libraryListEmissionRemovingTheLastLibraryClearsOldContent() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val library = lib("lib-a", "电影")
        val repo = ReactiveLibraryRepository(
            libraries = reactiveResource(value = listOf(library), loadedAt = 1_000L),
            watchHistory = reactiveResource(value = emptyList(), loadedAt = 1_000L),
            sections = mutableMapOf(
                library.id to MutableStateFlow(
                    reactiveResource(value = listOf(movie("m-a", library.id.value)), loadedAt = 1_000L),
                ),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)

        repo.libraries.value = reactiveResource(value = emptyList(), loadedAt = 2_000L)
        scope.advanceUntilIdle()

        assertIs<LibraryUiState.Empty>(holder.state.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun railContentSurvivesRevalidationFailureAsDegradedPartial() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val library = lib("lib-a", "电影")
        val cached = listOf(movie("cached", library.id.value))
        val repo = ReactiveLibraryRepository(
            libraries = reactiveResource(value = listOf(library), loadedAt = 1_000L),
            watchHistory = reactiveResource(value = emptyList(), loadedAt = 1_000L),
            sections = mutableMapOf(
                library.id to MutableStateFlow(
                    reactiveResource(
                        value = cached,
                        loadedAt = 1_000L,
                        failure = me.paxton.yanamix.domain.error.DomainError.ExternalFailure("offline"),
                    ),
                ),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        val partial = assertIs<LibraryUiState.Partial>(holder.state.value)
        assertEquals(cached, partial.sections.single().items)
        assertIs<SectionStatus.Degraded>(partial.sections.single().status)
        assertFalse(partial.isRefreshing)
    }
    private val serverId = ServerId("s1")

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun initiallyEmptyLibrariesKeepTheirProducerForLaterMembership() = runTest {
        val owner = TestScope(StandardTestDispatcher(testScheduler))
        val library = lib("lib-a", "电影")
        val repo = ReactiveLibraryRepository(
            libraries = reactiveResource(emptyList()),
            watchHistory = reactiveResource(emptyList()),
            sections = mutableMapOf(library.id to MutableStateFlow(reactiveResource(listOf(movie("new", library.id.value))))),
        )
        try {
            val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, owner, TestDataChangeBus())
            owner.advanceUntilIdle()
            assertIs<LibraryUiState.Empty>(holder.state.value)
            repo.libraries.value = reactiveResource(listOf(library))
            owner.advanceUntilIdle()
            assertEquals("new", assertIs<LibraryUiState.Content>(holder.state.value).sections.single().items.single().ref.mediaId.value)
            repo.libraries.value = reactiveResource(emptyList())
            owner.advanceUntilIdle()
            assertIs<LibraryUiState.Empty>(holder.state.value)
            repo.libraries.value = reactiveResource(listOf(library))
            owner.advanceUntilIdle()
            assertEquals("new", assertIs<LibraryUiState.Content>(holder.state.value).sections.single().items.single().ref.mediaId.value)
        } finally {
            owner.coroutineContext[Job]?.cancel()
            owner.advanceUntilIdle()
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun revalidationTerminalFailureAndRecoveryFollowTheInitialResourceForEverySource() = runTest {
        val owner = TestScope(StandardTestDispatcher(testScheduler))
        val library = lib("lib-a", "电影")
        val cached = listOf(movie("cached", library.id.value))
        val section = MutableStateFlow(reactiveResource(cached, isRevalidating = true))
        val repo = ReactiveLibraryRepository(
            libraries = reactiveResource(listOf(library), isRevalidating = true),
            watchHistory = reactiveResource(cached, isRevalidating = true),
            sections = mutableMapOf(library.id to section),
        )
        try {
            val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, owner, TestDataChangeBus())
            owner.advanceUntilIdle()
            assertIs<LibraryUiState.Content>(holder.state.value)
            val failure = me.paxton.yanamix.domain.error.DomainError.ExternalFailure("offline")
            section.value = reactiveResource(null, failure = failure)
            repo.watchHistory.value = reactiveResource(null, failure = failure)
            repo.libraries.value = reactiveResource(null, failure = failure)
            owner.advanceUntilIdle()
            val partial = assertIs<LibraryUiState.Partial>(holder.state.value)
            assertEquals(3, partial.errors.size)
            assertEquals(cached, partial.sections.single().items)
            assertEquals(cached, partial.watchHistoryItems)
            assertIs<SectionStatus.Degraded>(partial.sections.single().status)
            // The initial true was observed in this producer: a terminal success clears each error
            // without needing a second artificial revalidating emission after the commit.
            section.value = reactiveResource(cached)
            repo.watchHistory.value = reactiveResource(cached)
            repo.libraries.value = reactiveResource(listOf(library))
            owner.advanceUntilIdle()
            assertIs<LibraryUiState.Content>(holder.state.value)
            assertIs<SectionStatus.Loaded>(assertIs<LibraryUiState.Content>(holder.state.value).sections.single().status)
        } finally {
            owner.coroutineContext[Job]?.cancel()
            owner.advanceUntilIdle()
        }
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun initialLoadStartsWatchHistoryAndLibrariesConcurrently() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        val watchGate = CompletableDeferred<Unit>()
        val librariesGate = CompletableDeferred<Unit>()
        repo.watchHistoryGate = watchGate
        repo.gate = librariesGate

        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        runCurrent()

        assertTrue(repo.watchHistoryStarted.isCompleted)
        assertTrue(repo.librariesStarted.isCompleted)

        watchGate.complete(Unit)
        librariesGate.complete(Unit)
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun libraryChainReachesBrowseWhileWatchHistoryIsStillPending() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val library = lib("lib-a", "电影")
        val repo = FakeMediaRepository(
            libraries = listOf(library),
            sectionsByLibrary = mapOf(library.id to listOf(movie("m-a", library.id.value))),
        )
        val watchGate = CompletableDeferred<Unit>()
        repo.watchHistoryGate = watchGate

        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        runCurrent()

        assertTrue(repo.browseStarted(library.id).isCompleted)
        assertIs<LibraryUiState.Loading>(holder.state.value)

        watchGate.complete(Unit)
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun initialLoadStartsAllLibraryBrowsesConcurrentlyAndKeepsLibraryOrder() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libraries = listOf(
            lib("lib-a", "电影"),
            lib("lib-b", "剧集"),
            lib("lib-c", "纪录片"),
        )
        val repo = FakeMediaRepository(
            libraries = libraries,
            sectionsByLibrary = libraries.associate { library ->
                library.id to listOf(movie("m-${library.id.value}", library.id.value))
            },
        )
        val gates = libraries.associate { it.id to repo.gateBrowse(it.id) }
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())

        runCurrent()

        libraries.forEach { library ->
            assertTrue(repo.browseStarted(library.id).isCompleted, "${library.id.value} browse 应已启动")
        }

        gates.getValue(LibraryId("lib-c")).complete(Unit)
        runCurrent()
        gates.getValue(LibraryId("lib-a")).complete(Unit)
        runCurrent()
        gates.getValue(LibraryId("lib-b")).complete(Unit)
        scope.advanceUntilIdle()

        assertEquals(
            libraries.map { it.id },
            assertIs<LibraryUiState.Content>(holder.state.value).sections.map { it.library.id },
        )
        val recommendationsAfterReverseCompletion =
            assertIs<LibraryUiState.Content>(holder.state.value).latestItems.map { it.ref.mediaId }

        repo.clearBrowseGates()
        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals(
            recommendationsAfterReverseCompletion,
            assertIs<LibraryUiState.Content>(holder.state.value).latestItems.map { it.ref.mediaId },
            "browse 完成顺序不得改变推荐定稿顺序",
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun concurrentBrowseFailuresKeepLibraryOrderInPartialErrors() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libraries = listOf(
            lib("lib-a", "电影"),
            lib("lib-b", "剧集"),
            lib("lib-c", "纪录片"),
        )
        val repo = FakeMediaRepository(
            libraries = libraries,
            sectionsByLibrary = mapOf(
                libraries[1].id to listOf(movie("m-b", libraries[1].id.value)),
            ),
            failBrowseForLibraries = setOf(libraries[0].id, libraries[2].id),
        )
        val gates = libraries.associate { it.id to repo.gateBrowse(it.id) }
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        runCurrent()

        gates.getValue(libraries[2].id).complete(Unit)
        gates.getValue(libraries[1].id).complete(Unit)
        gates.getValue(libraries[0].id).complete(Unit)
        scope.advanceUntilIdle()

        val partial = assertIs<LibraryUiState.Partial>(holder.state.value)
        // ADR-0062：失败分区不再从 sections 里消失——它带 Degraded 入列（首屏无旧内容故 items 为空），
        // 保持偏好顺序。这样 allSections 不会被残缺集合覆盖，UI 也能就地渲染等高失败占位。
        assertEquals(libraries.map { it.id }, partial.sections.map { it.library.id })
        assertEquals(
            listOf(true, false, true),
            partial.sections.map { it.status is SectionStatus.Degraded },
        )
        assertEquals(listOf("m-b"), partial.sections[1].items.map { it.ref.mediaId.value })
        assertEquals(listOf("电影", "纪录片"), partial.errors.map { it.libraryName })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededBrowseFanOutCannotCommitOrContinueIntoAttribution() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集"))
        val repo = FakeMediaRepository(
            libraries = libraries,
            watchHistory = listOf(episode("ep-stale", seriesId = "series-stale")),
            sectionsByLibrary = libraries.associate { library ->
                library.id to listOf(movie("old-${library.id.value}", library.id.value))
            },
            itemLibrary = mapOf(MediaId("series-stale") to LibraryId("lib-b")),
        )
        val staleGates = libraries.associate { it.id to repo.gateBrowse(it.id) }
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        runCurrent()
        libraries.forEach { assertTrue(repo.browseStarted(it.id).isCompleted) }

        repo.clearBrowseGates()
        repo.watchHistoryOverride = listOf(movie("m-fresh", "lib-a"))
        repo.sectionsOverride = libraries.associate { library ->
            library.id to listOf(movie("fresh-${library.id.value}", library.id.value))
        }
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val fresh = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf("fresh-lib-a", "fresh-lib-b"), fresh.sections.flatMap { it.items }.map { it.ref.mediaId.value })
        assertEquals(0, repo.resolveItemLibraryIdCallCount)

        staleGates.values.forEach { it.complete(Unit) }
        scope.advanceUntilIdle()

        assertEquals(
            listOf("fresh-lib-a", "fresh-lib-b"),
            assertIs<LibraryUiState.Content>(holder.state.value).sections.flatMap { it.items }.map { it.ref.mediaId.value },
        )
        assertEquals(0, repo.resolveItemLibraryIdCallCount, "旧代 fan-out 完成后不得继续启动 attribution")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededAttributionCannotPopulateSharedOwnershipMap() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集"))
        val episode = episode("ep-stale", seriesId = "series-shared")
        val repo = FakeMediaRepository(
            libraries = libraries,
            watchHistory = listOf(episode),
            sectionsByLibrary = libraries.associate { library ->
                library.id to listOf(movie("m-${library.id.value}", library.id.value))
            },
            itemLibrary = mapOf(MediaId("series-shared") to libraries[1].id),
        )
        val staleAttributionGate = CompletableDeferred<Unit>()
        repo.attributionGate = staleAttributionGate
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        runCurrent()
        assertEquals(1, repo.resolveItemLibraryIdCallCount)

        repo.attributionGate = null
        repo.watchHistoryOverride = listOf(movie("fresh-history", libraries[0].id.value))
        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)

        staleAttributionGate.complete(Unit)
        scope.advanceUntilIdle()
        assertEquals(1, repo.resolveItemLibraryIdCallCount)

        repo.itemLibraryOverride = mapOf(MediaId("series-shared") to libraries[0].id)
        repo.watchHistoryOverride = listOf(episode)
        holder.forceRefresh()
        scope.advanceUntilIdle()

        assertEquals(2, repo.resolveItemLibraryIdCallCount, "旧代迟到归属不得写入共享 map 并阻止新代重新解析")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededAttributionCannotReplaceCategorySnapshotBeforeContentCommit() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libraryA = lib("lib-a", "电影")
        val libraryB = lib("lib-b", "剧集")
        val repo = FakeMediaRepository(
            libraries = listOf(libraryB),
            watchHistory = listOf(episode("ep-b", seriesId = "series-b")),
            sectionsByLibrary = mapOf(libraryB.id to listOf(series("series-b", libraryB.id.value))),
            itemLibrary = mapOf(MediaId("series-b") to libraryB.id),
        )
        val staleAttributionGate = CompletableDeferred<Unit>()
        repo.attributionGate = staleAttributionGate
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        runCurrent()

        assertTrue(holder.categories.value.isEmpty(), "尚未提交内容的旧代不得提前替换分类快照")

        repo.attributionGate = null
        repo.librariesOverride = listOf(libraryA)
        repo.sectionsOverride = mapOf(libraryA.id to listOf(movie("m-a", libraryA.id.value)))
        repo.watchHistoryOverride = emptyList()
        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals(listOf(libraryA.id), holder.categories.value.map { it.library.id })

        staleAttributionGate.complete(Unit)
        scope.advanceUntilIdle()
        assertEquals(listOf(libraryA.id), holder.categories.value.map { it.library.id })
        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf(libraryA.id), content.sections.map { it.library.id })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun ownerCancellationDuringInitialAttributionPreventsLateSnapshotCommit() = runTest {
        val owner = TestScope(StandardTestDispatcher(testScheduler))
        val library = lib("lib-a", "电影")
        val repo = FakeMediaRepository(
            libraries = listOf(library),
            watchHistory = listOf(episode("late", "series")),
            sectionsByLibrary = mapOf(library.id to listOf(movie("rail", library.id.value))),
            itemLibrary = mapOf(MediaId("series") to library.id),
        )
        val release = CompletableDeferred<Unit>()
        repo.attributionGate = release
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, owner, TestDataChangeBus())
        owner.runCurrent()
        assertEquals(1, repo.resolveItemLibraryIdCallCount)
        assertIs<LibraryUiState.Loading>(holder.state.value)
        owner.coroutineContext[Job]?.cancel()
        release.complete(Unit)
        owner.advanceUntilIdle()
        assertTrue(holder.categories.value.isEmpty())
        assertIs<LibraryUiState.Loading>(holder.state.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun resolveAttributionUsesSingleBatchCallSkipsKnownIdsAndIgnoresFailures() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libVisible = lib("lib-visible", "电影")
        val libHidden = lib("lib-hidden", "番剧")
        val watchHistory = listOf(
            movie("m-direct", libVisible.id.value),
            episode("ep-vis-1", seriesId = "series-vis"),
            episode("ep-vis-2", seriesId = "series-vis"),
            episode("ep-hid", seriesId = "series-hid"),
            episode("ep-fail", seriesId = "series-fail"),
            movie("m-sub-hid", libraryId = "subfolder-1"),
        )
        var singleCalls = 0
        val batchCalls = mutableListOf<Set<MediaId>>()
        val base = FakeMediaRepository(
            libraries = listOf(libVisible, libHidden),
            watchHistory = watchHistory,
            sectionsByLibrary = mapOf(
                libVisible.id to listOf(movie("rail-v", libVisible.id.value)),
                libHidden.id to listOf(movie("rail-h", libHidden.id.value)),
            ),
        )
        val repo = object : MediaRepository by base {
            override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> {
                singleCalls++
                return DomainResult.Success(null)
            }

            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                batchCalls += itemIds.toSet()
                return DomainResult.Success(
                    itemIds.associateWith { id ->
                        when (id.value) {
                            "series-vis" -> DomainResult.Success(libVisible.id)
                            "series-hid", "m-sub-hid" -> DomainResult.Success(libHidden.id)
                            "series-fail" -> DomainResult.Failure(
                                me.paxton.yanamix.domain.error.DomainError.ExternalFailure("attribution failed"),
                            )
                            else -> DomainResult.Success(null)
                        }
                    },
                )
            }
        }
        val prefRepo = MemoryCategoryPreferenceRepository(
            mapOf(
                serverId to LibraryCategoryPreference(
                    entries = listOf(
                        me.paxton.yanamix.domain.settings.LibraryCategoryVisibility(libVisible.id, visible = true),
                        me.paxton.yanamix.domain.settings.LibraryCategoryVisibility(libHidden.id, visible = false),
                    ),
                ),
            ),
        )
        val holder = LibraryStateHolder(repo, prefRepo, serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(
            listOf("m-direct", "ep-vis-1", "ep-vis-2", "ep-fail"),
            content.watchHistoryItems.map { it.ref.mediaId.value },
        )
        assertEquals(0, singleCalls, "LibraryStateHolder must not call sequential resolveItemLibraryId")
        assertEquals(
            listOf(setOf(MediaId("series-vis"), MediaId("series-hid"), MediaId("series-fail"), MediaId("m-sub-hid"))),
            batchCalls,
        )

        // Second refresh with same items plus one new series: already-attributed IDs in itemLibraryById are skipped.
        base.watchHistoryOverride = watchHistory + episode("ep-new", seriesId = "series-new")
        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals(0, singleCalls)
        assertEquals(
            listOf(
                setOf(MediaId("series-vis"), MediaId("series-hid"), MediaId("series-fail"), MediaId("m-sub-hid")),
                setOf(MediaId("series-fail"), MediaId("series-new")),
            ),
            batchCalls,
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededBatchAttributionOnWatchHistoryReloadDoesNotCommitAccountAOrOverwriteAccountB() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val visibleLib = lib("lib-visible", "电影")
        val hiddenLib = lib("lib-hidden", "隐藏")
        val epA = episode("ep-only-a", seriesId = "series-only-a")
        val epB = episode("ep-only-b", seriesId = "series-only-b")
        var activeAccount = "A"
        var initialLoaded = false
        val accountAEntered = CompletableDeferred<Unit>()
        val releaseAccountA = CompletableDeferred<Unit>()

        val base = FakeMediaRepository(
            libraries = listOf(visibleLib, hiddenLib),
            watchHistory = emptyList(),
            sectionsByLibrary = mapOf(
                visibleLib.id to listOf(movie("m-vis", visibleLib.id.value)),
                hiddenLib.id to listOf(movie("m-hid", hiddenLib.id.value)),
            ),
        )
        val repo = object : MediaRepository by base {
            override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = flow {
                val items = when {
                    !initialLoaded -> emptyList()
                    activeAccount == "A" -> listOf(epA)
                    else -> listOf(epB)
                }
                emit(
                    Resource(
                        value = items,
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )
            }

            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                val originAccount = activeAccount
                if (originAccount == "A" && MediaId("series-only-a") in itemIds) {
                    accountAEntered.complete(Unit)
                    releaseAccountA.await()
                }
                if (originAccount != activeAccount) {
                    return DomainResult.Failure(
                        me.paxton.yanamix.domain.error.DomainError.ExternalFailure("会话已切换", superseded = true),
                    )
                }
                return DomainResult.Success(itemIds.associateWith { DomainResult.Success(visibleLib.id) })
            }
        }
        val bus = TestDataChangeBus()
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, bus)
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)
        initialLoaded = true

        // 1. Account A triggers reloadWatchHistory() via onVisible(); attribution suspends.
        bus.emit(DataChangeEvent.WatchedChanged(epA.ref, watched = true))
        scope.testScheduler.runCurrent()
        holder.onVisible()
        scope.testScheduler.runCurrent()
        assertTrue(accountAEntered.isCompleted)

        // 2. Switch same server to Account B (note loadGeneration does NOT increment!).
        activeAccount = "B"
        bus.emit(DataChangeEvent.WatchedChanged(epB.ref, watched = true))
        scope.testScheduler.runCurrent()
        holder.onVisible()
        scope.advanceUntilIdle()
        val bContent = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf(epB.ref.mediaId), bContent.watchHistoryItems.map { it.ref.mediaId })

        // 3. Release Account A; superseded failure must NOT overwrite B's watchHistoryItems.
        releaseAccountA.complete(Unit)
        scope.advanceUntilIdle()
        val afterRelease = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(
            listOf(epB.ref.mediaId),
            afterRelease.watchHistoryItems.map { it.ref.mediaId },
            "Superseded Account A watch history reload must not overwrite Account B's watch history",
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededBatchAttributionOnInitialLoadDoesNotCommitAccountAContent() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val visibleLib = lib("lib-visible", "电影")
        val epA = episode("ep-init-a", seriesId = "series-init-a")
        val epB = episode("ep-init-b", seriesId = "series-init-b")
        var activeAccount = "A"
        val accountAEntered = CompletableDeferred<Unit>()
        val releaseAccountA = CompletableDeferred<Unit>()

        val base = FakeMediaRepository(
            libraries = listOf(visibleLib),
            watchHistory = listOf(epA),
            sectionsByLibrary = mapOf(visibleLib.id to listOf(movie("section-a", visibleLib.id.value))),
        )
        val repo = object : MediaRepository by base {
            override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = flow {
                val items = if (activeAccount == "A") listOf(epA) else listOf(epB)
                emit(
                    Resource(
                        value = items,
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )
            }

            override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> = flow {
                val item = if (activeAccount == "A") {
                    movie("section-a", visibleLib.id.value)
                } else {
                    movie("section-b", visibleLib.id.value)
                }
                emit(
                    Resource(
                        value = listOf(item),
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )
            }

            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                val originAccount = activeAccount
                if (originAccount == "A" && MediaId("series-init-a") in itemIds) {
                    accountAEntered.complete(Unit)
                    releaseAccountA.await()
                }
                if (originAccount != activeAccount) {
                    return DomainResult.Failure(
                        me.paxton.yanamix.domain.error.DomainError.ExternalFailure("会话已切换", superseded = true),
                    )
                }
                return DomainResult.Success(itemIds.associateWith { DomainResult.Success(visibleLib.id) })
            }
        }

        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.testScheduler.runCurrent()
        assertTrue(accountAEntered.isCompleted)

        // Same-server switch from A to B WITHOUT incrementing loadGeneration.
        activeAccount = "B"
        releaseAccountA.complete(Unit)
        scope.advanceUntilIdle()
        assertFalse(
            holder.state.value is LibraryUiState.Content,
            "Superseded Account A initial load must not commit stale Account A content",
        )
        assertFalse(
            holder.state.value is LibraryUiState.Loading,
            "Superseded Account A initial load must not stay stuck in Loading when Account B has not refreshed yet",
        )
        assertIs<LibraryUiState.Error>(holder.state.value)

        // Subsequent forceRefresh as Account B commits B's content cleanly.
        holder.forceRefresh()
        scope.advanceUntilIdle()
        val bContent = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf(epB.ref.mediaId), bContent.watchHistoryItems.map { it.ref.mediaId })
        assertEquals(listOf(MediaId("section-b")), bContent.sections.flatMap { it.items }.map { it.ref.mediaId })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forceRefreshSupersededWithoutAccountBRequestEndsRefreshingClearsAccountAAndRecoversSubscriptions() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val visibleLib = lib("lib-visible", "电影")
        val epA = episode("ep-a", seriesId = "series-a")
        val epB = episode("ep-b", seriesId = "series-b")
        val epBReactive = episode("ep-b-reactive", seriesId = "series-b-reactive")
        val movieA = movie("movie-a", visibleLib.id.value)
        val movieB = movie("movie-b", visibleLib.id.value)
        var activeAccount = "A"
        var pauseNextAttributionForA = false
        val attributionEntered = CompletableDeferred<Unit>()
        val releaseAccountA = CompletableDeferred<Unit>()
        val bWatchHistoryFlow = kotlinx.coroutines.flow.MutableStateFlow(
            Resource(
                value = listOf(epB),
                origin = Resource.Origin.Cache,
                lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(2_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )

        val base = FakeMediaRepository(
            libraries = listOf(visibleLib),
            watchHistory = listOf(epA),
            sectionsByLibrary = mapOf(visibleLib.id to listOf(movieA)),
        )
        val repo = object : MediaRepository by base {
            override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
                if (activeAccount == "A") {
                    kotlinx.coroutines.flow.flowOf(
                        Resource(
                            value = listOf(epA),
                            origin = Resource.Origin.Cache,
                            lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                            isRevalidating = false,
                            lastFailure = null,
                        ),
                    )
                } else {
                    bWatchHistoryFlow
                }

            override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
                kotlinx.coroutines.flow.flowOf(
                    Resource(
                        value = listOf(if (activeAccount == "A") movieA else movieB),
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )

            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                val originAccount = activeAccount
                if (originAccount == "A" && pauseNextAttributionForA && !attributionEntered.isCompleted) {
                    attributionEntered.complete(Unit)
                    releaseAccountA.await()
                }
                if (originAccount != activeAccount) {
                    return DomainResult.Failure(
                        me.paxton.yanamix.domain.error.DomainError.ExternalFailure("会话已切换", superseded = true),
                    )
                }
                return DomainResult.Success(itemIds.associateWith { DomainResult.Success(visibleLib.id) })
            }
        }

        // 1. Account A loads initial Content cleanly.
        var aRefreshRound = 0
        val epA3 = episode("ep-a-3", seriesId = "series-a-3")
        val gatedRepo = object : MediaRepository by repo {
            override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
                if (activeAccount == "A") {
                    val item = if (aRefreshRound == 0) epA else epA3
                    kotlinx.coroutines.flow.flowOf(
                        Resource(
                            value = listOf(item),
                            origin = Resource.Origin.Cache,
                            lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                            isRevalidating = false,
                            lastFailure = null,
                        ),
                    )
                } else {
                    bWatchHistoryFlow
                }
        }
        val targetHolder = LibraryStateHolder(gatedRepo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        val aContent = assertIs<LibraryUiState.Content>(targetHolder.state.value)
        assertEquals(listOf(epA.ref.mediaId), aContent.watchHistoryItems.map { it.ref.mediaId })

        // 2. Account A triggers forceRefresh (isRefreshing = true), suspends in attribution.
        aRefreshRound = 1
        pauseNextAttributionForA = true
        targetHolder.forceRefresh()
        scope.testScheduler.runCurrent()
        assertTrue(attributionEntered.isCompleted)
        assertTrue((targetHolder.state.value as LibraryUiState.Content).isRefreshing)

        // 3. Switch same server to Account B and release A WITHOUT B issuing any request.
        activeAccount = "B"
        releaseAccountA.complete(Unit)
        scope.advanceUntilIdle()

        // Must have ended refreshing, cleared Account A content, and not be stuck in Loading.
        val afterSuperseded = targetHolder.state.value
        assertFalse(afterSuperseded is LibraryUiState.Loading, "Superseded forceRefresh must not stay in Loading")
        assertFalse(afterSuperseded is LibraryUiState.Content, "Superseded forceRefresh must not keep Account A Content")
        assertFalse(afterSuperseded is LibraryUiState.Partial, "Superseded forceRefresh must not keep Account A Partial")
        assertIs<LibraryUiState.Error>(afterSuperseded)

        // 4. Account B can now forceRefresh normally AND reactive subscriptions are restored.
        targetHolder.forceRefresh()
        scope.advanceUntilIdle()
        val bContent = assertIs<LibraryUiState.Content>(targetHolder.state.value)
        assertFalse(bContent.isRefreshing)
        assertEquals(listOf(epB.ref.mediaId), bContent.watchHistoryItems.map { it.ref.mediaId })
        assertEquals(listOf(movieB.ref.mediaId), bContent.sections.flatMap { it.items }.map { it.ref.mediaId })

        // Verify reactive subscription for B is alive.
        bWatchHistoryFlow.value = Resource(
            value = listOf(epBReactive),
            origin = Resource.Origin.Cache,
            lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(3_000L),
            isRevalidating = false,
            lastFailure = null,
        )
        scope.advanceUntilIdle()
        val bUpdated = assertIs<LibraryUiState.Content>(targetHolder.state.value)
        assertEquals(
            listOf(epBReactive.ref.mediaId),
            bUpdated.watchHistoryItems.map { it.ref.mediaId },
            "Reactive watch history subscription must recover after Account B refreshes",
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededForceRefreshDoesNotClearAccountBInFlightRefreshingFlagOrOverwriteB() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val visibleLib = lib("lib-visible", "电影")
        val epA = episode("ep-succ-a", seriesId = "series-succ-a")
        val epARefresh = episode("ep-succ-a-refresh", seriesId = "series-succ-a-refresh")
        val epB = episode("ep-succ-b", seriesId = "series-succ-b")
        var activeAccount = "A"
        var pauseA = false
        var pauseB = false
        val aEntered = CompletableDeferred<Unit>()
        val releaseA = CompletableDeferred<Unit>()
        val bEntered = CompletableDeferred<Unit>()
        val releaseB = CompletableDeferred<Unit>()

        val base = FakeMediaRepository(
            libraries = listOf(visibleLib),
            watchHistory = listOf(epA),
            sectionsByLibrary = mapOf(visibleLib.id to listOf(movie("m-succ", visibleLib.id.value))),
        )
        val repo = object : MediaRepository by base {
            override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<me.paxton.yanamix.domain.repository.SessionIdentity> =
                DomainResult.Success(me.paxton.yanamix.domain.repository.SessionIdentity.Active("session-$activeAccount"))

            override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
                kotlinx.coroutines.flow.flowOf(
                    Resource(
                        value = listOf(
                            when {
                                activeAccount == "A" && pauseA -> epARefresh
                                activeAccount == "A" -> epA
                                else -> epB
                            },
                        ),
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )

            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                val originAccount = activeAccount
                if (originAccount == "A" && pauseA && !aEntered.isCompleted) {
                    aEntered.complete(Unit)
                    releaseA.await()
                }
                if (originAccount == "B" && pauseB && !bEntered.isCompleted) {
                    bEntered.complete(Unit)
                    releaseB.await()
                }
                if (originAccount != activeAccount) {
                    return DomainResult.Failure(
                        me.paxton.yanamix.domain.error.DomainError.ExternalFailure("会话已切换", superseded = true),
                    )
                }
                return DomainResult.Success(itemIds.associateWith { DomainResult.Success(visibleLib.id) })
            }
        }

        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)

        // 1. Account A starts forceRefresh (pauses in attribution).
        pauseA = true
        holder.forceRefresh()
        scope.testScheduler.runCurrent()
        assertTrue(aEntered.isCompleted)

        // 2. Switch to Account B and Account B starts a fresh load (pauses in attribution).
        activeAccount = "B"
        pauseB = true
        // Wait: Account A's forceRefresh is currently isRefreshing=true, so let's also test the
        // successor path from Loading/Error (or after A exits) where B is in-flight and A resumes late.
        // First, let's test when B is in-flight via initial load -> B forceRefresh:
        // Actually here A is in forceRefresh with isRefreshing=true; if we release A, A exits to Error,
        // then B starts forceRefresh; even better, test when A is in initial load (Loading),
        // B calls forceRefresh (takes over as generation 2 and pauses in Loading), THEN A resumes!
        releaseA.complete(Unit)
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Error>(holder.state.value)

        // Now test overlapping successor: Account B starts forceRefresh (gen 3), pauses;
        // then trigger a second overlapping generation (gen 4) via a fresh holder in Loading state.
        holder.forceRefresh()
        scope.testScheduler.runCurrent()
        assertTrue(bEntered.isCompleted)
        assertIs<LibraryUiState.Loading>(holder.state.value)
        releaseB.complete(Unit)
        scope.advanceUntilIdle()
        val bContent = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf(epB.ref.mediaId), bContent.watchHistoryItems.map { it.ref.mediaId })

        // Dedicated overlapping successor check: A's initial load is paused, B takes over via forceRefresh
        // (and pauses in Loading), then A's superseded result resumes — must NOT overwrite B's Loading!
        var active2 = "A"
        val a2Entered = CompletableDeferred<Unit>()
        val releaseA2 = CompletableDeferred<Unit>()
        val b2Entered = CompletableDeferred<Unit>()
        val releaseB2 = CompletableDeferred<Unit>()
        val repo2 = object : MediaRepository by base {
            override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<me.paxton.yanamix.domain.repository.SessionIdentity> =
                DomainResult.Success(me.paxton.yanamix.domain.repository.SessionIdentity.Active("session-$active2"))
            override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
                kotlinx.coroutines.flow.flowOf(
                    Resource(
                        value = listOf(if (active2 == "A") epA else epB),
                        origin = Resource.Origin.Cache,
                        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )
            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                val origin = active2
                if (origin == "A") {
                    a2Entered.complete(Unit)
                    try {
                        releaseA2.await()
                    } catch (_: kotlinx.coroutines.CancellationException) {
                        // Simulate non-cancellable late return with superseded error
                        return DomainResult.Failure(
                            me.paxton.yanamix.domain.error.DomainError.ExternalFailure("会话已切换", superseded = true),
                        )
                    }
                } else {
                    b2Entered.complete(Unit)
                    releaseB2.await()
                }
                return DomainResult.Success(itemIds.associateWith { DomainResult.Success(visibleLib.id) })
            }
        }
        val holder2 = LibraryStateHolder(repo2, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.testScheduler.runCurrent()
        assertTrue(a2Entered.isCompleted)

        active2 = "B"
        holder2.forceRefresh()
        scope.testScheduler.runCurrent()
        assertTrue(b2Entered.isCompleted)
        releaseA2.complete(Unit)
        scope.testScheduler.runCurrent()
        assertIs<LibraryUiState.Loading>(
            holder2.state.value,
            "Superseded Account A must not overwrite Account B's in-flight Loading state",
        )
        releaseB2.complete(Unit)
        scope.advanceUntilIdle()
        val b2Content = assertIs<LibraryUiState.Content>(holder2.state.value)
        assertEquals(listOf(epB.ref.mediaId), b2Content.watchHistoryItems.map { it.ref.mediaId })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun sameMediaIdWithDifferentAttributionAcrossAccountsClearsItemLibraryByIdOnReuse() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val visibleLib = lib("lib-visible", "电影")
        val hiddenLib = lib("lib-hidden", "隐藏")
        val sharedEpisode = episode("ep-shared", seriesId = "shared-series")
        var activeAccount = "A"
        val resolvedCalls = mutableListOf<Pair<String, Set<MediaId>>>()

        val base = FakeMediaRepository(
            libraries = listOf(visibleLib, hiddenLib),
            watchHistory = listOf(sharedEpisode),
            sectionsByLibrary = mapOf(
                visibleLib.id to listOf(movie("m-vis", visibleLib.id.value)),
                hiddenLib.id to listOf(movie("m-hid", hiddenLib.id.value)),
            ),
        )
        val repo = object : MediaRepository by base {
            override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<me.paxton.yanamix.domain.repository.SessionIdentity> =
                DomainResult.Success(me.paxton.yanamix.domain.repository.SessionIdentity.Active("session-$activeAccount"))

            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                resolvedCalls += activeAccount to itemIds.toSet()
                val targetLib = if (activeAccount == "A") visibleLib.id else hiddenLib.id
                return DomainResult.Success(itemIds.associateWith { DomainResult.Success(targetLib) })
            }
        }
        val prefRepo = MemoryCategoryPreferenceRepository(
            mapOf(
                serverId to LibraryCategoryPreference(
                    entries = listOf(
                        me.paxton.yanamix.domain.settings.LibraryCategoryVisibility(visibleLib.id, visible = true),
                        me.paxton.yanamix.domain.settings.LibraryCategoryVisibility(hiddenLib.id, visible = false),
                    ),
                ),
            ),
        )

        // 1. Account A loads: shared-series -> visibleLib, so ep-shared is visible and cached in itemLibraryById.
        val holder = LibraryStateHolder(repo, prefRepo, serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        val contentA = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf(sharedEpisode.ref.mediaId), contentA.watchHistoryItems.map { it.ref.mediaId })
        assertEquals(listOf("A" to setOf(MediaId("shared-series"))), resolvedCalls)

        // 2. Same-server switch to Account B on reused holder: shared-series -> hiddenLib.
        activeAccount = "B"
        holder.forceRefresh()
        scope.advanceUntilIdle()
        val contentB = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(
            emptyList<MediaId>(),
            contentB.watchHistoryItems.map { it.ref.mediaId },
            "Reused holder must clear Account A's itemLibraryById and re-attribute shared-series for Account B",
        )
        assertEquals(
            listOf("A" to setOf(MediaId("shared-series")), "B" to setOf(MediaId("shared-series"))),
            resolvedCalls,
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reviewSessionIdentityFailureOnInitialLoadForceRefreshAndReactiveUpdateEndsCleanlyAndIsRetryable() = runTest {
        val uncaught = mutableListOf<Throwable>()
        val handler = kotlinx.coroutines.CoroutineExceptionHandler { _, error -> uncaught += error }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + dispatcher + handler)
        val visibleLib = lib("lib-visible", "电影")
        val ep1 = episode("ep-1", seriesId = "series-1")
        val epReactive = episode("ep-reactive", seriesId = "series-reactive")
        val watchHistoryFlow = MutableStateFlow(
            Resource(
                value = listOf(ep1),
                origin = Resource.Origin.Cache,
                lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
        val base = FakeMediaRepository(
            libraries = listOf(visibleLib),
            watchHistory = listOf(ep1),
            sectionsByLibrary = mapOf(visibleLib.id to listOf(movie("m-1", visibleLib.id.value))),
        )
        var failMode: String? = "failure"
        val repo = object : MediaRepository by base {
            override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<me.paxton.yanamix.domain.repository.SessionIdentity> =
                when (failMode) {
                    "failure" -> DomainResult.Failure(
                        me.paxton.yanamix.domain.error.DomainError.StorageFailure("raw {\"secret\":\"lib-raw-fail\"}"),
                    )
                    "throw" -> throw IllegalStateException("raw {\"secret\":\"lib-raw-throw\"}")
                    else -> DomainResult.Success(
                        me.paxton.yanamix.domain.repository.SessionIdentity.Active("session-A"),
                    )
                }

            override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = watchHistoryFlow
        }

        // 1. Initial load fails cleanly without uncaught exception or raw config leak.
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        testScheduler.advanceUntilIdle()
        assertEquals(0, uncaught.size, "Initial load session failure must not escape: $uncaught")
        val initialError = assertIs<LibraryUiState.Error>(holder.state.value)
        assertFalse("lib-raw-fail" in (initialError.error?.message ?: ""), "Initial error must not leak raw config")

        // 2. Retry succeeds once storage recovers.
        failMode = null
        holder.retry()
        testScheduler.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)

        // 3. Reactive update while session identity throws must not crash or commit unverified data.
        failMode = "throw"
        watchHistoryFlow.value = Resource(
            value = listOf(epReactive),
            origin = Resource.Origin.Cache,
            lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(2_000L),
            isRevalidating = false,
            lastFailure = null,
        )
        testScheduler.advanceUntilIdle()
        assertEquals(0, uncaught.size, "Reactive subscription session failure must not escape: $uncaught")
        val afterReactive = assertIs<LibraryUiState.Partial>(holder.state.value)
        assertEquals(listOf(ep1.ref.mediaId), afterReactive.watchHistoryItems.map { it.ref.mediaId })
        assertTrue(afterReactive.errors.isNotEmpty())
        assertTrue(afterReactive.errors.none { "lib-raw-throw" in (it.error?.message ?: "") })

        // 4. Manual forceRefresh when session identity throws must end isRefreshing=false, not leak raw config, and stay retryable.
        holder.forceRefresh()
        testScheduler.advanceUntilIdle()
        assertEquals(0, uncaught.size, "forceRefresh session failure must not escape: $uncaught")
        val afterRefresh = assertIs<LibraryUiState.Partial>(holder.state.value)
        assertFalse(afterRefresh.isRefreshing, "forceRefresh must end with isRefreshing=false on session failure")
        assertTrue(afterRefresh.errors.isNotEmpty())
        assertTrue(afterRefresh.errors.none { "lib-raw-throw" in (it.error?.message ?: "") })

        // 5. Retryable once storage recovers.
        failMode = null
        holder.forceRefresh()
        testScheduler.advanceUntilIdle()
        val recovered = assertIs<LibraryUiState.Content>(holder.state.value)
        assertFalse(recovered.isRefreshing)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reviewOlderSessionIdentityFailureDoesNotOverwriteNewerSuccessor() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val visibleLib = lib("lib-visible", "电影")
        val ep1 = episode("ep-1", seriesId = "series-1")
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        var loadAttempt = 0
        val base = FakeMediaRepository(
            libraries = listOf(visibleLib),
            watchHistory = listOf(ep1),
            sectionsByLibrary = mapOf(visibleLib.id to listOf(movie("m-1", visibleLib.id.value))),
        )
        val repo = object : MediaRepository by base {
            override suspend fun currentSessionIdentity(serverId: ServerId): DomainResult<me.paxton.yanamix.domain.repository.SessionIdentity> {
                val attempt = ++loadAttempt
                if (attempt == 1) {
                    firstEntered.complete(Unit)
                    try {
                        releaseFirst.await()
                    } catch (_: kotlinx.coroutines.CancellationException) {
                        // Simulate non-cancellable late failure return after successor started
                    }
                    return DomainResult.Failure(me.paxton.yanamix.domain.error.DomainError.StorageFailure("late failure"))
                }
                if (attempt == 2) {
                    secondEntered.complete(Unit)
                    releaseSecond.await()
                }
                return DomainResult.Success(me.paxton.yanamix.domain.repository.SessionIdentity.Active("session-A"))
            }
        }
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.testScheduler.runCurrent()
        assertTrue(firstEntered.isCompleted)

        holder.forceRefresh()
        scope.testScheduler.runCurrent()
        assertTrue(secondEntered.isCompleted)

        releaseFirst.complete(Unit)
        scope.testScheduler.runCurrent()
        assertIs<LibraryUiState.Loading>(holder.state.value, "Older failed load must not overwrite successor Loading")

        releaseSecond.complete(Unit)
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun sameSessionOuterAttributionFailureStillPreservesWatchHistoryItems() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val visibleLib = lib("lib-visible", "电影")
        val epKeep = episode("ep-keep", seriesId = "series-keep")
        val base = FakeMediaRepository(
            libraries = listOf(visibleLib),
            watchHistory = listOf(epKeep),
            sectionsByLibrary = mapOf(visibleLib.id to listOf(movie("m-vis", visibleLib.id.value))),
        )
        val repo = object : MediaRepository by base {
            override suspend fun resolveItemLibraryIds(
                serverId: ServerId,
                itemIds: Set<MediaId>,
            ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> =
                DomainResult.Failure(
                    me.paxton.yanamix.domain.error.DomainError.ExternalFailure(
                        message = "Item library attribution result was superseded before commit.",
                        superseded = false,
                    ),
                )
        }
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf(epKeep.ref.mediaId), content.watchHistoryItems.map { it.ref.mediaId })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun benchmarkLibraryAttributionPhaseBeforeAndAfterFor100WarmAnd100ColdItems() = runTest {
        val libA = lib("lib-a", "电影")
        val libB = lib("lib-b", "剧集")
        val items = (1..100).map { idx -> episode("ep-$idx", seriesId = "series-$idx") }

        suspend fun runAttributionPhase(
            coldDelayMs: Long,
            boundedParallelConcurrency: Int?,
        ): Triple<Long, Int, Int> {
            val scope = TestScope(StandardTestDispatcher(testScheduler))
            var inFlight = 0
            var peak = 0
            var batchCalls = 0
            val base = FakeMediaRepository(
                libraries = listOf(libA, libB),
                watchHistory = items,
                sectionsByLibrary = mapOf(
                    libA.id to listOf(movie("rail-a", libA.id.value)),
                    libB.id to listOf(movie("rail-b", libB.id.value)),
                ),
            )
            val repo = object : MediaRepository by base {
                override suspend fun resolveItemLibraryIds(
                    serverId: ServerId,
                    itemIds: Set<MediaId>,
                ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> {
                    batchCalls++
                    if (coldDelayMs == 0L) {
                        return DomainResult.Success(itemIds.associateWith { DomainResult.Success(libA.id) })
                    }
                    val concurrency = boundedParallelConcurrency ?: 1
                    val semaphore = Semaphore(concurrency)
                    val entries = coroutineScope {
                        itemIds.map { id ->
                            async {
                                semaphore.withPermit {
                                    inFlight++
                                    if (inFlight > peak) peak = inFlight
                                    try {
                                        delay(coldDelayMs)
                                        id to DomainResult.Success<LibraryId?>(libA.id)
                                    } finally {
                                        inFlight--
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    return DomainResult.Success(entries.toMap())
                }
            }
            var attributionPhaseDurationMs = -1L
            val diagnostics = LibraryWorkloadDiagnostics(
                clock = { testScheduler.currentTime },
                sink = { phase, start, end ->
                    if (phase == LibraryWorkloadPhases.Attribution) {
                        attributionPhaseDurationMs = end - start
                    }
                },
            )
            try {
                LibraryStateHolder(
                    mediaRepo = repo,
                    categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
                    serverId = serverId,
                    scope = scope,
                    dataChangeBus = TestDataChangeBus(),
                    diagnostics = diagnostics,
                )
                scope.advanceUntilIdle()
            } finally {
                scope.coroutineContext[Job]?.cancel()
                scope.advanceUntilIdle()
            }
            return Triple(attributionPhaseDurationMs, peak, batchCalls)
        }

        val (warmMs, warmPeak, warmBatchCalls) = runAttributionPhase(coldDelayMs = 0L, boundedParallelConcurrency = 8)
        val (coldSeqMs, coldSeqPeak, coldSeqBatchCalls) = runAttributionPhase(coldDelayMs = 10L, boundedParallelConcurrency = 1)
        val (coldBatchMs, coldBatchPeak, coldBatchCalls) = runAttributionPhase(coldDelayMs = 10L, boundedParallelConcurrency = 8)

        println(
            "LIBRARY_ATTRIBUTION_BENCHMARK warm_ms=$warmMs warm_batch_calls=$warmBatchCalls " +
                "cold_seq_ms=$coldSeqMs cold_seq_peak=$coldSeqPeak cold_batch_ms=$coldBatchMs " +
                "cold_batch_peak=$coldBatchPeak cold_batch_calls=$coldBatchCalls",
        )

        assertEquals(0L, warmMs)
        assertEquals(0, warmPeak)
        assertEquals(1, warmBatchCalls)
        assertEquals(1, coldSeqBatchCalls)
        assertEquals(1, coldBatchCalls)
        assertEquals(1, coldSeqPeak)
        assertEquals(8, coldBatchPeak)
        assertEquals(1000L, coldSeqMs)
        assertEquals(130L, coldBatchMs)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun failedLibrarySectionKeepsSuccessfulSectionsAndExposesPartialState() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val first = lib("lib-a", "电影")
        val second = lib("lib-b", "剧集")
        val repo = FakeMediaRepository(
            libraries = listOf(first, second),
            sectionsByLibrary = mapOf(
                first.id to listOf(movie("m-a", first.id.value)),
                second.id to listOf(movie("m-b", second.id.value)),
            ),
            failBrowseFor = second.id,
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())

        scope.advanceUntilIdle()

        val partial = assertIs<LibraryUiState.Partial>(holder.state.value)
        // 首屏：失败库无旧内容可保留，故以「空 items + Degraded」入列而非从 sections 消失（ADR-0062）。
        assertEquals(listOf(first.id, second.id), partial.sections.map { it.library.id })
        assertEquals(listOf("m-a"), partial.sections[0].items.map { it.ref.mediaId.value })
        assertEquals(SectionStatus.Loaded, partial.sections[0].status)
        assertTrue(partial.sections[1].items.isEmpty())
        assertIs<SectionStatus.Degraded>(partial.sections[1].status)
        assertEquals(1, partial.errors.size)
        assertEquals(LibraryLoadFailureSource.LibrarySection, partial.errors.single().source)
        assertEquals("剧集", partial.errors.single().libraryName)

        holder.forceRefresh()
        scope.advanceUntilIdle()
        val afterRefresh = assertIs<LibraryUiState.Partial>(holder.state.value)
        assertEquals(listOf(first.id, second.id), afterRefresh.sections.map { it.library.id })
        assertEquals(listOf("m-a"), afterRefresh.sections[0].items.map { it.ref.mediaId.value })
        assertFalse(afterRefresh.isRefreshing)
    }

    /**
     * ADR-0062 的核心回归：已有内容后手动刷新，某个库失败**不得**让该 rail 消失。
     * 旧行为下失败分区被 `return@forEach` 丢弃、`allSections` 被残缺集合覆盖，本地缓存内容随之被抹掉。
     */
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun refreshFailureKeepsPreviousSectionItemsAndMarksDegraded() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val first = lib("lib-a", "电影")
        val second = lib("lib-b", "剧集")
        val repo = FakeMediaRepository(
            libraries = listOf(first, second),
            sectionsByLibrary = mapOf(
                first.id to listOf(movie("m-a", first.id.value)),
                second.id to listOf(movie("m-b", second.id.value)),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()

        // 首屏两库都成功。
        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf("m-b"), content.sections[1].items.map { it.ref.mediaId.value })

        // 刷新时第二个库失败：它必须保留首屏取得的 m-b，并标记 Degraded。
        repo.failBrowseFor = second.id
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val partial = assertIs<LibraryUiState.Partial>(holder.state.value)
        assertEquals(listOf(first.id, second.id), partial.sections.map { it.library.id })
        assertEquals(listOf("m-b"), partial.sections[1].items.map { it.ref.mediaId.value })
        assertIs<SectionStatus.Degraded>(partial.sections[1].status)
        assertFalse(partial.isRefreshing)
    }

    /**
     * ADR-0062 v1.1（缺陷四）：继续观看脏重读失败必须可见。
     * 原先直接 `Unit` 会让「已知别处改过观看状态、重读却失败」完全无声：用户看到的是旧数据，
     * 却没有任何迹象表明它没刷上。
     */
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun dirtyWatchHistoryReloadFailureSurfacesAsPartial() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val bus = TestDataChangeBus()
        val library = lib("lib-a", "电影")
        val repo = FakeMediaRepository(
            libraries = listOf(library),
            sectionsByLibrary = mapOf(library.id to listOf(movie("m-a", library.id.value))),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, bus)
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)

        // 别处改了观看状态 → 置脏；可见时重读，但重读失败。
        bus.emit(DataChangeEvent.WatchedChanged(MediaRef(serverId, MediaId("m-a")), watched = true))
        scope.advanceUntilIdle()
        repo.failWatchHistory = true
        holder.onVisible()
        scope.advanceUntilIdle()

        val partial = assertIs<LibraryUiState.Partial>(holder.state.value)
        assertEquals(LibraryLoadFailureSource.WatchHistory, partial.errors.single().source)
        // 旧内容仍在：失败不清空分区，也不覆盖为整页 Error（ADR-0041 §4.5）。
        assertEquals(listOf("m-a"), partial.sections.single().items.map { it.ref.mediaId.value })
    }

    /**
     * 缺陷四的对称面：继续观看重读**成功**后必须撤掉该来源的错误项，否则一次失败会永久钉住胶囊提示。
     *
     * 本路径有权撤销，因为它走 `ForceRefresh`（服务器真值）；走 `CacheOnly` 的静默缓存重读没有这个权限
     * （见 [silentCacheReloadKeepsPartialErrorsWhileRefreshingContent]）。
     */
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun successfulWatchHistoryReloadClearsOnlyWatchHistoryError() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val bus = TestDataChangeBus()
        val library = lib("lib-a", "电影")
        val repo = FakeMediaRepository(
            libraries = listOf(library),
            sectionsByLibrary = mapOf(library.id to listOf(movie("m-a", library.id.value))),
            failWatchHistory = true,
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, bus)
        scope.advanceUntilIdle()
        val before = assertIs<LibraryUiState.Partial>(holder.state.value)
        assertEquals(LibraryLoadFailureSource.WatchHistory, before.errors.single().source)

        // 继续观看恢复可用，脏重读成功 → 该来源不再有失败，且没有其它来源的失败，故降回 Content。
        bus.emit(DataChangeEvent.WatchedChanged(MediaRef(serverId, MediaId("m-a")), watched = true))
        scope.advanceUntilIdle()
        repo.failWatchHistory = false
        holder.onVisible()
        scope.advanceUntilIdle()

        assertIs<LibraryUiState.Content>(holder.state.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun failedWatchHistoryKeepsLibrarySectionsAndExposesPartialState() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val library = lib("lib-a", "电影")
        val repo = FakeMediaRepository(
            libraries = listOf(library),
            sectionsByLibrary = mapOf(library.id to listOf(movie("m-a", library.id.value))),
            failWatchHistory = true,
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())

        scope.advanceUntilIdle()

        val partial = assertIs<LibraryUiState.Partial>(holder.state.value)
        assertEquals(listOf("m-a"), partial.sections.single().items.map { it.ref.mediaId.value })
        assertEquals(LibraryLoadFailureSource.WatchHistory, partial.errors.single().source)
    }

    // region request ownership（.trellis/spec/frontend/request-ownership.md）

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededLoadCannotOverwriteNewerIntent() = runTest {
        // §6：用「抗取消」的 fake 让旧请求在新请求之后才完成，断言旧结果无法覆盖新意图。
        // 门闩把首次加载挂在 libraries() 上；随后 forceRefresh 取代它并以新数据完成；
        // 最后才放开旧门闩——旧加载的迟到结果必须被 loadGeneration 拦掉。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-stale", "lib-a"))),
        )
        val staleGate = CompletableDeferred<Unit>()
        repo.gate = staleGate
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        // 首次加载仍挂在门闩上：还没有内容。
        assertIs<LibraryUiState.Loading>(holder.state.value)

        // 新意图：forceRefresh 取代首次加载，并以新数据完成。
        repo.gate = null
        repo.sectionsOverride = mapOf(LibraryId("lib-a") to listOf(movie("m-fresh", "lib-a")))
        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertEquals(
            listOf("m-fresh"),
            assertIs<LibraryUiState.Content>(holder.state.value).sections.single().items.map { it.ref.mediaId.value },
        )

        // 放开旧门闩：旧加载即使忽略取消也不得提交（它读到的 sectionsOverride 虽同为 m-fresh，
        // 但 browse 调用次数是可观测的证据——旧代不应再发任何请求）。
        val browseCallsAfterFresh = repo.browseCallCount
        staleGate.complete(Unit)
        scope.advanceUntilIdle()

        assertEquals(
            listOf("m-fresh"),
            assertIs<LibraryUiState.Content>(holder.state.value).sections.single().items.map { it.ref.mediaId.value },
            "旧代加载的迟到结果不得覆盖新意图",
        )
        assertEquals(browseCallsAfterFresh, repo.browseCallCount, "旧代加载被取代后不应继续拉取分区")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededLoadFailureCannotOverwriteNewerContentWithError() = runTest {
        // 旧代加载失败时同样不得提交：否则「旧请求的失败」会把新意图已呈现的内容打成 Error。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        val staleGate = CompletableDeferred<Unit>()
        repo.gate = staleGate
        repo.failNext = true
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Loading>(holder.state.value)

        // 新意图成功并呈现内容。
        repo.gate = null
        repo.failNext = false
        holder.forceRefresh()
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)

        // 旧代的失败迟到：必须被拦掉，不得覆盖为 Error。
        staleGate.complete(Unit)
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun supersededDirtyWatchHistoryReloadKeepsDirtyFlagInsteadOfCommitting() = runTest {
        // 脏标记重读被主加载取代时：不提交、且**不清脏**（脏契约是「只有成功取得真值才清」）。
        // 证法——取代后放开旧门闩，再次 onVisible 必须仍会发起一次重读（说明脏位没被静默清掉）。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        val bus = TestDataChangeBus()
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, bus)
        scope.advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)

        // 别处改了观看状态 → 置脏；onVisible 发起重读并把它挂在门闩上。
        bus.emit(DataChangeEvent.WatchedChanged(MediaRef(serverId, MediaId("m-a")), watched = true))
        scope.advanceUntilIdle()
        val watchGate = CompletableDeferred<Unit>()
        repo.watchHistoryGate = watchGate
        holder.onVisible()
        scope.advanceUntilIdle()

        // 主加载取代它。
        repo.watchHistoryGate = null
        holder.forceRefresh()
        scope.advanceUntilIdle()

        // 放开旧门闩：迟到的脏重读不提交、不清脏。
        watchGate.complete(Unit)
        scope.advanceUntilIdle()

        val callsBeforeSecondVisible = repo.watchHistoryCallCount
        holder.onVisible()
        scope.advanceUntilIdle()
        assertTrue(
            repo.watchHistoryCallCount > callsBeforeSecondVisible,
            "被取代的脏重读不得清脏：下次可见仍应重试",
        )
    }

    // endregion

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
    fun preferenceReadFailureShowsDefaultsButNeverWritesBack() = runTest {
        // 读失败时以空偏好展示（不阻断页面），但空偏好对任何非空库列表都会判 changed；
        // 若此时写回，一次读失败就会永久覆盖存储里用户的隐藏与排序。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
            ),
        )
        val prefRepo = FailingReadCategoryPreferenceRepository()
        val holder = LibraryStateHolder(repo, prefRepo, serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        assertEquals(
            listOf("lib-a", "lib-b"),
            assertIs<LibraryUiState.Content>(holder.state.value).sections.map { it.library.id.value },
        )
        assertTrue(prefRepo.getCount > 0, "the failing read must actually be reached")
        assertEquals(0, prefRepo.setCount)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationFiltersBySectionSourceLibraryEvenWhenItemLibraryIdMissing() = runTest {
        // 推荐候选取自分区 browse：过滤权威键是 section.library.id，不是 item.libraryId。
        // 真实 Emby 条目 libraryId 可能缺失/指向子文件夹；若仍用 isItemVisible 的「无归属保留」，
        // 被屏蔽库分区里的内容会漏进推荐区——本测锁定该回归。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            watchHistory = emptyList(),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(
                    movie("m-a", "lib-a"),
                    // 可见库分区内 libraryId 缺失：仍应按 section 归属保留。
                    movie("m-a-null", libraryId = null),
                ),
                LibraryId("lib-b") to listOf(
                    series("se-b", "lib-b"),
                    // 被屏蔽库分区内 libraryId 缺失 / 指向非顶层：必须剔除，不得因「无归属保留」漏出。
                    movie("m-b-null", libraryId = null),
                    movie("m-b-sub", "sub-x"),
                ),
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
        assertTrue("m-a-null" in latestIds, "可见库分区内 libraryId 缺失项应按 section 归属保留")
        assertFalse("se-b" in latestIds, "隐藏库的推荐项应就地剔除")
        assertFalse("m-b-null" in latestIds, "隐藏库分区内 libraryId 缺失项不得漏进推荐")
        assertFalse("m-b-sub" in latestIds, "隐藏库分区内 libraryId 指向子文件夹的项不得漏进推荐")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationInferByAffinityWhenWatchHistoryHasSignal() = runTest {
        // 有继续观看 -> 完全由继续观看推算：命中在看题材的候选即使评分更低也应排前。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            watchHistory = listOf(
                movieWith("w-1", "lib-a", genres = listOf("科幻"), rating = null),
            ),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(
                    movieWith("c-drama", "lib-a", genres = listOf("剧情"), rating = 9.0),
                    movieWith("c-scifi", "lib-a", genres = listOf("科幻"), rating = 5.0),
                ),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        val ids = content.latestItems.map { it.ref.mediaId.value }
        // 尽管 c-drama 评分更高，但在看题材是「科幻」，c-scifi 命中题材权重应排前。
        assertEquals(listOf("c-scifi", "c-drama"), ids, "亲和度：命中在看题材的候选应优先")
        // 在看条目本身不应出现在推荐中（已从候选剔除）。
        assertFalse("w-1" in ids, "正在继续观看的条目不应重复出现在推荐区")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationPseudoRandomWhenNoWatchHistory() = runTest {
        // 无继续观看 -> 伪随机精选：结果集等于全部可见候选（去重）、不重复，且确定性复现。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val candidates = listOf(
            movieWith("a-hi", "lib-a", rating = 9.0),
            movieWith("a-lo", "lib-a", rating = 1.0),
            movieWith("b-hi", "lib-b", rating = 8.0),
        )
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            watchHistory = emptyList(),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(candidates[0], candidates[1]),
                LibraryId("lib-b") to listOf(candidates[2]),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        val ids = assertIs<LibraryUiState.Content>(holder.state.value).latestItems.map { it.ref.mediaId.value }
        // 伪随机只换顺序，候选全集不变、不重复。
        assertEquals(setOf("a-hi", "a-lo", "b-hi"), ids.toSet(), "伪随机应覆盖全部候选且不重复")

        // 确定性：同一候选集合再次真加载（forceRefresh）后序列必须与上次一致。
        holder.forceRefresh()
        advanceUntilIdle()
        val ids2 = assertIs<LibraryUiState.Content>(holder.state.value).latestItems.map { it.ref.mediaId.value }
        assertEquals(ids, ids2, "伪随机为确定性：同集合多次加载结果稳定")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationCapsAtTenPagesAcrossSources() = runTest {
        // 页数硬上限：即便可见分区候选很多，推荐区也不超过 10 页。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val many = (1..25).map { movieWith("c-$it", "lib-a", rating = it.toDouble()) }
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            watchHistory = emptyList(),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to many),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        val count = assertIs<LibraryUiState.Content>(holder.state.value).latestItems.size
        assertEquals(10, count, "推荐区页数硬上限为 10")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationEmptyWhenNoCandidates() = runTest {
        // 可见分区无可推荐媒体：推荐列表为空（UI 侧渲染空态占位，推荐区仍存在）。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            watchHistory = emptyList(),
            sectionsByLibrary = mapOf(
                // lib-a 有分区但无条目；lib-b 隐藏后不参与候选。
                LibraryId("lib-a") to emptyList(),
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
        assertTrue(content.latestItems.isEmpty(), "无候选时推荐列表为空")
        // 分区 lib-a 仍可见（有分区节点，只是无条目）——推荐空不影响分区展示。
        assertTrue(content.sections.any { it.library.id.value == "lib-a" })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationBlockRemovesFromListAndBackfillsFromPoolWithoutRecompute() = runTest {
        // 屏蔽某库：被屏蔽库条目就地从推荐剔除，并从定稿池剩余可见项补满 10，不重新推算（定稿池不重生）。
        // 关键不变式：屏蔽切换不重算。证法——记录初始序列，屏蔽 lib-b 后剔除其条目并从 lib-a 剩余项补满 10；
        // 再把 lib-b 切回可见，恢复后序列必须**逐项等于**初始序列（若屏蔽时重算了，恢复后的序列就会变化）。
        // lib-a 给 ≥10 项使「剔除 lib-b 后仍能从 lib-a 补满 10」真正发生；lib-b 给若干项确保初始序列中混有 b- 项。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libA = (1..12).map { movieWith("a-$it", "lib-a", rating = (13 - it).toDouble()) }
        val libB = (1..6).map { movieWith("b-$it", "lib-b", rating = (6 - it).toDouble()) }
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "电影")),
            watchHistory = emptyList(),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to libA,
                LibraryId("lib-b") to libB,
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        val before = assertIs<LibraryUiState.Content>(holder.state.value)
        val beforeIds = before.latestItems.map { it.ref.mediaId.value }
        assertEquals(10, beforeIds.size, "初始推荐补满 10")
        // 初始应由两库混合（伪随机定稿后取前 10）；若全为 a- 则无法验证剔除路径，断言混合以使测试有效。
        assertTrue(beforeIds.any { it.startsWith("a-") } && beforeIds.any { it.startsWith("b-") },
            "初始应含两库条目以验证剔除路径")

        // 屏蔽 lib-b：剔除 lib-b 条目，从 lib-a 剩余项按定稿序补满 10。
        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-b"), visible = false)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        val after = assertIs<LibraryUiState.Content>(holder.state.value)
        val afterIds = after.latestItems.map { it.ref.mediaId.value }
        assertEquals(10, afterIds.size, "屏蔽后仍从定稿池补满 10")
        assertTrue(afterIds.all { it.startsWith("a-") }, "被屏蔽库条目应全部从推荐剔除")

        // 把 lib-b 切回可见、关闭弹窗并推进——若屏蔽时未重算定稿池，恢复后必须与初始序列逐项一致。
        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-b"), visible = true)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        val restored = assertIs<LibraryUiState.Content>(holder.state.value)
        val restoredIds = restored.latestItems.map { it.ref.mediaId.value }
        assertEquals(beforeIds, restoredIds, "屏蔽切换不重算：恢复可见后序列与初始一致")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationPrefersWatchHistoryLibraryAndSignalMatchesBeforeOthers() = runTest {
        // 有口味信号：聚焦候选（继续观看所属库分类 + 命中在看 genres/tags）应先于其他可见分区候选入选。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "电影")),
            watchHistory = listOf(
                movieWith("w-1", "lib-a", genres = listOf("科幻")),
            ),
            sectionsByLibrary = mapOf(
                // lib-a 内：c-focal 命中题材（聚焦），c-other 不命中（全量回退才到）。
                LibraryId("lib-a") to listOf(
                    movieWith("c-other", "lib-a", genres = listOf("剧情"), rating = 9.0),
                    movieWith("c-focal", "lib-a", genres = listOf("科幻"), rating = 1.0),
                ),
                // lib-b 不属在看库：c-b-hi 评分更高，但应排在聚焦候选之后。
                LibraryId("lib-b") to listOf(
                    movieWith("c-b-hi", "lib-b", genres = listOf("科幻"), rating = 10.0),
                ),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        val ids = assertIs<LibraryUiState.Content>(holder.state.value).latestItems.map { it.ref.mediaId.value }
        // 聚焦候选 c-focal 命中 lib-a+科幻 → 必先入选；其他两项随后（全量亲和排序补齐）。
        assertEquals("c-focal", ids.first(), "聚焦候选（在看库 + 命中题材）应最先入选")
        assertFalse("w-1" in ids, "正在继续观看的条目不应重复出现在推荐区")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationUsesEpisodeSeriesAttributionForLibraryAffinity() = runTest {
        // 证明 Holder 把 itemLibraryById（祖先链归属）作为输入传给推荐纯入口：在看剧集经 seriesRef
        // 归属到 lib-b 后，lib-b 获得库亲和权重，其候选应凭亲和排前。
        // 若归属未传入（空 attribution），两条候选同分（score 全 0）会退化为原序 [c-a, c-b]——本测据此区分。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            watchHistory = listOf(episode("ep-w", seriesId = "se-w")),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("c-a", "lib-a")),
                LibraryId("lib-b") to listOf(movie("c-b", "lib-b")),
            ),
            itemLibrary = mapOf(MediaId("se-w") to LibraryId("lib-b")),
        )
        // 该用例自持作用域承载 Holder 的长期 collector；finally 里显式取消并推进，避免新增
        // 无限 collector 泄漏（不依赖测试框架收尾）。
        try {
            val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
            advanceUntilIdle()

            val ids = assertIs<LibraryUiState.Content>(holder.state.value).latestItems.map { it.ref.mediaId.value }
            assertEquals(
                listOf("c-b", "c-a"),
                ids,
                "在看剧集经 seriesRef 归属到 lib-b 后，lib-b 候选应凭库亲和排前（证明 Holder 传递了 attribution）",
            )
        } finally {
            scope.coroutineContext[Job]?.cancel()
            advanceUntilIdle()
        }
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
    fun forceRefreshWhileAlreadyRefreshingDoesNotRestartTheSameLoad() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        val gate = CompletableDeferred<Unit>()
        repo.gate = gate
        holder.forceRefresh()
        advanceUntilIdle()
        val callsAfterFirstRefresh = repo.librariesCallCount

        holder.forceRefresh()
        advanceUntilIdle()
        assertEquals(callsAfterFirstRefresh, repo.librariesCallCount, "刷新进行中再次触发不得取消并重启同一加载")

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(assertIs<LibraryUiState.Content>(holder.state.value).isRefreshing)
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

        // ADR-0062 v1.1（缺陷四）：落到 Partial 而非裸 Content——保留旧内容的同时**带上本次失败**，
        // 否则刷新失败后胶囊没有任何提示，用户会以为刷新成功了。
        // ADR-0062 已取代 ADR-0043 的「静默」条款：既然部分失败要提示，全部失败更该提示。
        val after = assertIs<LibraryUiState.Partial>(holder.state.value)
        assertFalse(after.isRefreshing)
        assertEquals(
            before.sections.map { it.library.id.value },
            after.sections.map { it.library.id.value },
        )
        assertEquals(LibraryLoadFailureSource.LibrarySection, after.errors.single().source)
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

    private fun movieWith(
        id: String,
        libraryId: String?,
        genres: List<String> = emptyList(),
        tags: List<String> = emptyList(),
        rating: Double? = null,
    ) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Movie,
        libraryId = libraryId?.let { LibraryId(it) },
        genres = genres,
        tags = tags,
        communityRating = rating,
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

    private fun <T> reactiveResource(
        value: T?,
        loadedAt: Long? = null,
        isRevalidating: Boolean = false,
        failure: me.paxton.yanamix.domain.error.DomainError? = null,
    ) = Resource(
        value = value,
        origin = if (value == null) Resource.Origin.None else Resource.Origin.Cache,
        lastLoadedAt = loadedAt?.let(kotlin.time.Instant::fromEpochMilliseconds),
        isRevalidating = isRevalidating,
        lastFailure = failure,
    )

    private class ReactiveLibraryRepository(
        libraries: Resource<List<LibrarySummary>>,
        watchHistory: Resource<List<MediaItem>>,
        val sections: MutableMap<LibraryId, MutableStateFlow<Resource<List<MediaItem>>>>,
    ) : MediaRepository {
        val libraries = MutableStateFlow(libraries)
        val watchHistory = MutableStateFlow(watchHistory)

        override fun observeLibraries(query: LibraryQuery): Flow<Resource<List<LibrarySummary>>> = libraries
        override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = watchHistory
        override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
            sections.getValue(requireNotNull(query.libraryId))

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = error("not used")
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = error("not used")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("not used")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("not used")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = error("not used")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not used")
    }

    private class FakeMediaRepository(
        private val libraries: List<LibrarySummary>,
        private val watchHistory: List<MediaItem> = emptyList(),
        private val sectionsByLibrary: Map<LibraryId, List<MediaItem>> = emptyMap(),
        private val itemLibrary: Map<MediaId, LibraryId> = emptyMap(),
        // var：ADR-0062 的刷新失败回归需要「首屏成功、刷新时才失败」，故要能在运行中翻转。
        var failBrowseFor: LibraryId? = null,
        private val failBrowseForLibraries: Set<LibraryId> = emptySet(),
        // var：同 failBrowseFor——ADR-0062 v1.1 需要「先失败留下错误、再成功撤销错误」这一序列。
        var failWatchHistory: Boolean = false,
    ) : MediaRepository {
        var librariesCallCount: Int = 0
            private set
        var browseCallCount: Int = 0
            private set

        // 模拟「后台 SWR 刷新已把新快照写进本地缓存」：置上它，后续 browse 就返回新内容。
        var sectionsOverride: Map<LibraryId, List<MediaItem>>? = null
        var librariesOverride: List<LibrarySummary>? = null
        var watchHistoryOverride: List<MediaItem>? = null
        var itemLibraryOverride: Map<MediaId, LibraryId>? = null
        var lastBrowseCachePolicy: CachePolicy? = null
            private set
        var watchHistoryCallCount: Int = 0
            private set
        var lastWatchHistoryCachePolicy: CachePolicy? = null
            private set

        // forceRefresh 手动刷新用（ADR-0043）：
        // - gate 非空时 libraries() 挂起等待，暴露刷新进行中的中间态（isRefreshing==true）。
        // - failNext 为真时下一次 libraries() 返回失败，验证「保留旧内容、仅清刷新态」（ADR-0041 §4.5）。
        // - lastLibrariesCachePolicy 记录最近一次 libraries() 携带的缓存策略，验证 forceRefresh 走 ForceRefresh。
        var gate: CompletableDeferred<Unit>? = null
        var failNext: Boolean = false
        var lastLibrariesCachePolicy: CachePolicy? = null
            private set
        val librariesStarted = CompletableDeferred<Unit>()
        val watchHistoryStarted = CompletableDeferred<Unit>()

        // request-ownership 门闩：browse()/watchHistory()/libraries() 各自可被挂起，
        // 让「旧请求在新请求之后才完成」这一竞态可确定性复现。返回值在**进入时**读取，
        // 期间 sectionsOverride 被改写不影响已挂起的调用（模拟旧请求拿到的是旧快照）。
        var browseGate: CompletableDeferred<Unit>? = null
        var watchHistoryGate: CompletableDeferred<Unit>? = null

        // CacheOnly 未命中（ADR-0062 v1.1 缺陷三）：真实 CachingMediaRepository 在 CacheOnly 读不到
        // 本地快照时返回 Failure。只对 CacheOnly 生效，故 ForceRefresh 主加载不受影响——
        // 这正是「刷新失败的库往往就是缓存里没有快照的那个」这一场景的复现条件。
        val cacheOnlyMissFor: MutableSet<LibraryId> = mutableSetOf()
        var cacheOnlyMissWatchHistory: Boolean = false
        private val browseGatesByLibrary = mutableMapOf<LibraryId, CompletableDeferred<Unit>>()
        private val browseStartedByLibrary = mutableMapOf<LibraryId, CompletableDeferred<Unit>>()
        var resolveItemLibraryIdCallCount: Int = 0
            private set
        var attributionGate: CompletableDeferred<Unit>? = null

        fun gateBrowse(libraryId: LibraryId): CompletableDeferred<Unit> =
            CompletableDeferred<Unit>().also { browseGatesByLibrary[libraryId] = it }

        fun browseStarted(libraryId: LibraryId): CompletableDeferred<Unit> =
            browseStartedByLibrary.getOrPut(libraryId) { CompletableDeferred() }

        fun clearBrowseGates() {
            browseGatesByLibrary.clear()
        }

        /**
         * spec §6 要求 fake「抗取消」：旧请求必须能在新请求之后完成。
         * 若 fake 响应取消，被 [LibraryStateHolder] cancel 掉的旧加载会在下一个悬挂点直接抛
         * CancellationException 而停下——那样即使删掉 loadGeneration 校验，测试也会假绿。
         * 用 NonCancellable 让旧加载一路跑到提交点，把「谁能提交」完全交给代号校验裁决。
         */
        private suspend fun <T> resistingCancellation(block: suspend () -> T): T =
            withContext(NonCancellable) { block() }

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            resistingCancellation {
                librariesStarted.complete(Unit)
                librariesCallCount++
                lastLibrariesCachePolicy = query.cachePolicy
                // failNext 在**进入时**捕获：被门闩挂住的旧请求应保留它启动那一刻的成败意图。
                // 否则「旧请求失败、新请求成功」这个竞态在同一个 fake 上无法表达。
                val shouldFail = failNext
                val source = librariesOverride ?: libraries
                gate?.await()
                if (shouldFail) {
                    DomainResult.Failure(me.paxton.yanamix.domain.error.DomainError.ExternalFailure("refresh failed"))
                } else {
                    DomainResult.Success(source)
                }
            }

        override fun observeLibraries(query: LibraryQuery): Flow<Resource<List<LibrarySummary>>> =
            if (query.cachePolicy == CachePolicy.CacheOnly) {
                flowOf(successResource(librariesOverride ?: libraries))
            } else {
                observeSuspend { libraries(query) }
            }

        // P7.1b（ADR-0070 §6 判据 1）：接口的 suspend watchHistory 已删除；本实现只服务
        // observeWatchHistory 的 observeSuspend { watchHistory(query) }，随之下沉为 private。
        private suspend fun watchHistory(query: MediaQuery): DomainResult<List<MediaItem>> =
            resistingCancellation {
                watchHistoryStarted.complete(Unit)
                watchHistoryCallCount++
                lastWatchHistoryCachePolicy = query.cachePolicy
                val source = watchHistoryOverride ?: watchHistory
                watchHistoryGate?.await()
                // 同 browse：CacheOnly 未命中只影响静默重读，与网络失败分开表达。
                if (query.cachePolicy == CachePolicy.CacheOnly && cacheOnlyMissWatchHistory) {
                    return@resistingCancellation DomainResult.Failure(
                        me.paxton.yanamix.domain.error.DomainError.ExternalFailure("cache miss"),
                    )
                }
                if (failWatchHistory) {
                    DomainResult.Failure(me.paxton.yanamix.domain.error.DomainError.ExternalFailure("watch history failed"))
                } else {
                    DomainResult.Success(source)
                }
            }

        override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
            if (query.cachePolicy == CachePolicy.CacheOnly) {
                when {
                    cacheOnlyMissWatchHistory -> flowOf(failureResource("cache miss"))
                    failWatchHistory -> flowOf(failureResource("watch history failed"))
                    else -> flowOf(successResource(watchHistoryOverride ?: watchHistory))
                }
            } else {
                observeSuspend { watchHistory(query) }
            }

        // P7.1（ADR-0070 §6 判据 1）：接口的 suspend browse 已删除；本实现只服务
        // observeBrowse 的 observeSuspend { browse(query) }，随之下沉为 private。
        private suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> =
            resistingCancellation {
                browseCallCount++
                lastBrowseCachePolicy = query.cachePolicy
                query.libraryId?.let { browseStarted(it).complete(Unit) }
                query.libraryId?.let { browseGatesByLibrary[it]?.await() }
                browseGate?.await()
                // CacheOnly 未命中先判：它与「网络失败」是两件事，且只影响静默重读那条路径。
                if (query.cachePolicy == CachePolicy.CacheOnly && query.libraryId in cacheOnlyMissFor) {
                    return@resistingCancellation DomainResult.Failure(
                        me.paxton.yanamix.domain.error.DomainError.ExternalFailure("cache miss"),
                    )
                }
                if (query.libraryId == failBrowseFor || query.libraryId in failBrowseForLibraries) {
                    return@resistingCancellation DomainResult.Failure(
                        me.paxton.yanamix.domain.error.DomainError.ExternalFailure("browse failed"),
                    )
                }
                val source = sectionsOverride ?: sectionsByLibrary
                DomainResult.Success(source[query.libraryId].orEmpty())
            }

        override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
            if (query.cachePolicy == CachePolicy.CacheOnly) {
                when {
                    query.libraryId in cacheOnlyMissFor -> flowOf(failureResource("cache miss"))
                    query.libraryId == failBrowseFor || query.libraryId in failBrowseForLibraries ->
                        flowOf(failureResource("browse failed"))
                    else -> flowOf(successResource((sectionsOverride ?: sectionsByLibrary)[query.libraryId].orEmpty()))
                }
            } else {
                observeSuspend { browse(query) }
            }

        override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> =
            resistingCancellation {
                resolveItemLibraryIdCallCount++
                val source = itemLibraryOverride ?: itemLibrary
                val gate = attributionGate
                gate?.await()
                DomainResult.Success(source[ref.mediaId])
            }

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = unsupported()
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = unsupported()
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = unsupported()
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = unsupported()
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = unsupported()

        private fun <T> observeSuspend(load: suspend () -> DomainResult<T>): Flow<Resource<T>> = flow {
            emit(
                when (val result = load()) {
                    is DomainResult.Success -> successResource(result.value)
                    is DomainResult.Failure -> Resource(
                        value = null,
                        origin = Resource.Origin.None,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = result.error,
                    )
                },
            )
        }

        private fun <T> successResource(value: T): Resource<T> = Resource(
            value = value,
            origin = Resource.Origin.Cache,
            lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
            isRevalidating = false,
            lastFailure = null,
        )

        private fun <T> failureResource(message: String): Resource<T> = Resource(
            value = null,
            origin = Resource.Origin.None,
            lastLoadedAt = null,
            isRevalidating = false,
            lastFailure = me.paxton.yanamix.domain.error.DomainError.ExternalFailure(message),
        )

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

    /** 读取恒失败（存储里有用户偏好但解不出），记录读写次数。 */
    private class FailingReadCategoryPreferenceRepository : LibraryCategoryPreferenceRepository {
        var getCount: Int = 0
            private set
        var setCount: Int = 0
            private set

        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> {
            getCount++
            return DomainResult.Failure(
                me.paxton.yanamix.domain.error.DomainError.ExternalFailure("preference storage unreadable"),
            )
        }

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> {
            setCount++
            return DomainResult.Success(Unit)
        }
    }

    /** 测试用数据变更总线：本套用例不发事件，仅满足 Holder 构造依赖。 */
    private class TestDataChangeBus : DataChangeBus {
        // extraBufferCapacity 与生产 RealDataChangeBus 一致（ADR-0041 §2）：0 缓冲时 tryEmit 会静默丢事件，
        // 订阅方永远收不到，测试会假绿。
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 64)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }

    // endregion
}
