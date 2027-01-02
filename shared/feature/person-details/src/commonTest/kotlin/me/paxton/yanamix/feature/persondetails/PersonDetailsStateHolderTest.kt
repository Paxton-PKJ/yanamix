package me.paxton.yanamix.feature.persondetails

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.CachedMediaSummarySource
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource

@OptIn(ExperimentalCoroutinesApi::class)
class PersonDetailsStateHolderTest {
    private val ref = PersonRef(ServerId("server-1"), PersonId("p-1"), "Bryan Cranston")

    @Test
    fun loadSuccessProducesContent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = PersonDetail(ref = ref, name = "Bryan Cranston", overview = "bio")
        val holder = PersonDetailsStateHolder(FakePersonRepository(DomainResult.Success(detail)), ref, scope)

        scope.advanceUntilIdle()

        val content = assertIs<PersonDetailsUiState.Content>(holder.state.value)
        assertEquals("Bryan Cranston", content.detail.name)
        assertEquals("bio", content.detail.overview)
    }

    @Test
    fun loadFailureProducesError() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val holder = PersonDetailsStateHolder(
            FakePersonRepository(DomainResult.Failure(DomainError.ExternalFailure("boom"))),
            ref,
            scope,
        )

        scope.advanceUntilIdle()

        val error = assertIs<PersonDetailsUiState.Error>(holder.state.value)
        assertEquals(DomainError.ExternalFailure("boom"), error.error)
    }

    @Test
    fun retryReloads() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = FakePersonRepository(DomainResult.Failure(DomainError.NotFound("missing")))
        val holder = PersonDetailsStateHolder(repo, ref, scope)
        scope.advanceUntilIdle()
        assertIs<PersonDetailsUiState.Error>(holder.state.value)

        repo.next = DomainResult.Success(PersonDetail(ref = ref, name = "Bryan Cranston"))
        holder.retry()
        scope.advanceUntilIdle()

        assertIs<PersonDetailsUiState.Content>(holder.state.value)
    }

    @Test
    fun externalLinkUrlsBuiltFromProviderIds() {
        val detail = PersonDetail(
            ref = ref,
            name = "Bryan Cranston",
            externalIds = mapOf(ExternalIdSource.TMDB to "17419", ExternalIdSource.IMDB to "nm0186505"),
        )
        assertEquals("https://www.themoviedb.org/person/17419", detail.tmdbUrl())
        assertEquals("https://www.imdb.com/name/nm0186505/", detail.imdbUrl())
    }

    @Test
    fun missingProviderIdYieldsNullUrl() {
        val detail = PersonDetail(
            ref = ref,
            name = "Bryan Cranston",
            externalIds = mapOf(ExternalIdSource.TMDB to "17419"),
        )
        assertEquals("https://www.themoviedb.org/person/17419", detail.tmdbUrl())
        assertNull(detail.imdbUrl())
    }

    @Test
    fun forceRefreshShowsRefreshingWhileReloadingThenClearsOnSuccess() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutablePersonRepository(PersonDetail(ref = ref, name = "Bryan Cranston"))
        val holder = PersonDetailsStateHolder(repo, ref, scope)
        scope.advanceUntilIdle()
        assertIs<PersonDetailsUiState.Content>(holder.state.value)
        val callsBefore = repo.personDetailsCount

        // 门闩挂住重读，观察刷新进行中：Content 保留、isRefreshing 置真、不闪 Loading。
        val gate = CompletableDeferred<Unit>()
        repo.gate = gate
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val mid = assertIs<PersonDetailsUiState.Content>(holder.state.value)
        assertTrue(mid.isRefreshing)
        assertEquals(callsBefore + 1, repo.personDetailsCount)

        gate.complete(Unit)
        scope.advanceUntilIdle()

        val done = assertIs<PersonDetailsUiState.Content>(holder.state.value)
        assertFalse(done.isRefreshing)
    }

    @Test
    fun forceRefreshFailureKeepsOldContentAndClearsRefreshing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutablePersonRepository(PersonDetail(ref = ref, name = "Bryan Cranston", overview = "bio"))
        val holder = PersonDetailsStateHolder(repo, ref, scope)
        scope.advanceUntilIdle()
        val before = assertIs<PersonDetailsUiState.Content>(holder.state.value)

        // ADR-0041 §4.5：重读失败保留旧内容、仅清 isRefreshing，不覆盖为 Error、不伪造成功。
        repo.failNext = true
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val after = assertIs<PersonDetailsUiState.Content>(holder.state.value)
        assertFalse(after.isRefreshing)
        assertEquals(before.detail.name, after.detail.name)
        assertEquals(before.detail.overview, after.detail.overview)
    }

    @Test
    fun forceRefreshFromErrorStateFallsBackToFullLoad() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutablePersonRepository(PersonDetail(ref = ref, name = "Bryan Cranston"), failFirstLoad = true)
        val holder = PersonDetailsStateHolder(repo, ref, scope)
        scope.advanceUntilIdle()
        assertIs<PersonDetailsUiState.Error>(holder.state.value)

        // 非 Content 态（Error）退化为整页 load，可从错误恢复到 Content。
        repo.failNext = false
        holder.forceRefresh()
        scope.advanceUntilIdle()

        assertIs<PersonDetailsUiState.Content>(holder.state.value)
    }

    // region ADR-0059 人物详情 cache-first

    @Test
    fun cachedDetailIsPaintedOnTheFirstFrameSoThePageNeverShowsLoading() = runTest {
        // ADR-0059 §6 的核心断言：缓存命中时首屏**直接是内容**，绝不经过 Loading。
        // 这条正是 ADR-0057 缺失的那类 holder 级测试（该 ADR「已知未覆盖」1），本轮不重复那个缺口。
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val cached = PersonDetail(ref = ref, name = "Bryan Cranston", overview = "cached bio")
        val server = PersonDetail(ref = ref, name = "Bryan Cranston", overview = "server bio")
        val repo = MutablePersonRepository(server)
        repo.cachedDetail = cached
        // 门闩挡住回源，暴露「缓存已画、服务器还没到」这个中间态——否则两次提交会在同一次
        // advanceUntilIdle 里塌成一个，测不到首帧到底是什么。
        repo.gate = CompletableDeferred()
        val states = mutableListOf<PersonDetailsUiState>()

        val holder = PersonDetailsStateHolder(repo, ref, scope, FakeCachedPersonSource(cached))
        val collectJob = scope.launch { holder.state.collect { states += it } }
        scope.advanceUntilIdle()

        val first = assertIs<PersonDetailsUiState.Content>(holder.state.value)
        assertEquals("cached bio", first.detail.overview, "首屏必须来自缓存")

        repo.gate?.complete(Unit)
        scope.advanceUntilIdle()

        val second = assertIs<PersonDetailsUiState.Content>(holder.state.value)
        assertEquals("server bio", second.detail.overview, "回源到达后必须原子替换")
        assertTrue(
            states.none { it is PersonDetailsUiState.Loading },
            "缓存命中的整条路径上不得出现 Loading——出现即意味着用户仍会看到转圈",
        )
        collectJob.cancel()
    }

    @Test
    fun cacheEmissionAfterServerContentDoesNotDowngradeVisibleUi() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val detail = PersonDetail(ref = ref, name = "Bryan Cranston", overview = "server bio")
        val resources = MutableStateFlow(
            Resource(
                value = detail,
                origin = Resource.Origin.Server,
                lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(2_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
        val holder = PersonDetailsStateHolder(ReactivePersonRepository(resources), ref, scope)
        scope.advanceUntilIdle()
        assertEquals("server bio", assertIs<PersonDetailsUiState.Content>(holder.state.value).detail.overview)

        resources.value = Resource(
            value = detail,
            origin = Resource.Origin.Cache,
            lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(2_000L),
            isRevalidating = false,
            lastFailure = null,
        )
        scope.advanceUntilIdle()

        val content = assertIs<PersonDetailsUiState.Content>(holder.state.value)
        assertEquals("server bio", content.detail.overview)
        assertFalse(content.isRefreshing)
    }

    @Test
    fun cacheMissStillGoesThroughLoadingBecauseThereIsGenuinelyNothingToShow() = runTest {
        // 未命中不伪造内容：本地确实没有，照旧走加载态（cache-first 这条线一贯如此）。
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutablePersonRepository(PersonDetail(ref = ref, name = "Bryan Cranston"))
        repo.gate = CompletableDeferred()

        val holder = PersonDetailsStateHolder(repo, ref, scope, FakeCachedPersonSource(null))
        scope.advanceUntilIdle()

        assertIs<PersonDetailsUiState.Loading>(holder.state.value)
        repo.gate?.complete(Unit)
        scope.advanceUntilIdle()
        assertIs<PersonDetailsUiState.Content>(holder.state.value)
    }

    @Test
    fun networkFailureKeepsTheCachedContentInsteadOfBlankingThePage() = runTest {
        // ADR-0059 §6：缓存已经画出内容后回源失败，把它换成整页红字是错的
        // ——用户看着有内容却被清空。首次进入（无缓存）失败仍进 Error，见下一例。
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val cached = PersonDetail(ref = ref, name = "Bryan Cranston", overview = "cached bio")
        val repo = MutablePersonRepository(cached, failFirstLoad = true)
        repo.cachedDetail = cached

        val holder = PersonDetailsStateHolder(repo, ref, scope, FakeCachedPersonSource(cached))
        scope.advanceUntilIdle()

        val content = assertIs<PersonDetailsUiState.Content>(holder.state.value)
        assertEquals("cached bio", content.detail.overview)
        assertFalse(content.isRefreshing)
    }

    @Test
    fun cacheMissAndNetworkFailureStillProducesErrorBecauseNothingCanBeShown() = runTest {
        // 与上一例配对：没有缓存可保留时必须暴露真实错误，不得伪造成功或空内容（AGENTS.md 错误处理原则）。
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = MutablePersonRepository(PersonDetail(ref = ref, name = "Bryan Cranston"), failFirstLoad = true)

        val holder = PersonDetailsStateHolder(repo, ref, scope, FakeCachedPersonSource(null))
        scope.advanceUntilIdle()

        assertIs<PersonDetailsUiState.Error>(holder.state.value)
    }

    @Test
    fun forceRefreshDoesNotLetTheCacheOverwriteContentItAlreadyHas() = runTest {
        // ADR-0058 「在同一目标上永不倒退」的纪律推广到本页：forceRefresh 手里已经有服务器真值，
        // 用缓存去盖它就是倒退。故缓存首屏只在「没有内容可显示」时垫。
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val cached = PersonDetail(ref = ref, name = "Bryan Cranston", overview = "stale cached bio")
        val server = PersonDetail(ref = ref, name = "Bryan Cranston", overview = "server bio")
        val repo = MutablePersonRepository(server)
        repo.cachedDetail = cached
        val cacheSource = FakeCachedPersonSource(cached)
        val holder = PersonDetailsStateHolder(repo, ref, scope, cacheSource)
        scope.advanceUntilIdle()
        assertEquals("server bio", assertIs<PersonDetailsUiState.Content>(holder.state.value).detail.overview)

        val observationsBefore = repo.observationCount
        repo.gate = CompletableDeferred()
        holder.forceRefresh()
        scope.advanceUntilIdle()

        val during = assertIs<PersonDetailsUiState.Content>(holder.state.value)
        assertTrue(during.isRefreshing, "手动刷新期间应点亮刷新指示")
        assertEquals("server bio", during.detail.overview, "刷新期间不得被陈旧缓存盖回去")
        assertEquals(observationsBefore + 1, repo.observationCount, "forceRefresh 应建立一条新的响应式加载订阅")

        repo.gate?.complete(Unit)
        scope.advanceUntilIdle()
    }

    // endregion

    /** 人物详情缓存的测试替身。[detail] 为 null 即「本地没有」（未命中 / 版本不匹 / 损坏都归此）。 */
    private class FakeCachedPersonSource(
        private val detail: PersonDetail?,
    ) : CachedMediaSummarySource {
        var reads: Int = 0
            private set

        override suspend fun cachedSummary(ref: MediaRef): DomainResult<MediaItem> = error("not needed")

        override suspend fun cachedDetail(ref: MediaRef): DomainResult<MediaDetail> = error("not needed")

        override suspend fun cachedPersonDetail(ref: PersonRef): DomainResult<PersonDetail> {
            reads++
            return detail?.let { DomainResult.Success(it) }
                ?: DomainResult.Failure(DomainError.NotFound("no cached person"))
        }
    }

    /**
     * 可门闩 / 可失败的人物仓库：用于 forceRefresh 手动刷新测试。
     * - [gate] 非空时 personDetails 会挂起等待，暴露刷新进行中的中间态（isRefreshing==true）。
     * - [failNext] 为真时下一次 personDetails 返回失败，验证「保留旧内容、仅清刷新态」（ADR-0041 §4.5）。
     * - [personDetailsCount] 记录重读实际发生的次数。
     */
    private class MutablePersonRepository(
        private val detail: PersonDetail,
        failFirstLoad: Boolean = false,
    ) : MediaRepository {
        var cachedDetail: PersonDetail? = null
        var failNext: Boolean = failFirstLoad
        var gate: CompletableDeferred<Unit>? = null
        var personDetailsCount: Int = 0
        var observationCount: Int = 0
        override suspend fun libraries(query: me.paxton.yanamix.domain.media.LibraryQuery) = error("not needed")
        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery) = error("not needed")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("not needed")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("not needed")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> {
            personDetailsCount++
            gate?.await()
            return if (failNext) {
                DomainResult.Failure(DomainError.ExternalFailure("refresh failed"))
            } else {
                DomainResult.Success(detail)
            }
        }
        override fun observePersonDetails(ref: PersonRef): Flow<Resource<PersonDetail>> = flow {
            observationCount++
            val cached = cachedDetail
            emit(
                Resource(
                    value = cached,
                    origin = if (cached == null) Resource.Origin.None else Resource.Origin.Cache,
                    lastLoadedAt = null,
                    isRevalidating = true,
                    lastFailure = null,
                ),
            )
            when (val result = personDetails(ref)) {
                is DomainResult.Success -> emit(
                    Resource(
                        value = result.value,
                        origin = Resource.Origin.Server,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = null,
                    ),
                )
                is DomainResult.Failure -> emit(
                    Resource(
                        value = cached,
                        origin = if (cached == null) Resource.Origin.None else Resource.Origin.Cache,
                        lastLoadedAt = null,
                        isRevalidating = false,
                        lastFailure = result.error,
                    ),
                )
            }
        }
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not needed")
    }

    private class ReactivePersonRepository(
        private val resources: Flow<Resource<PersonDetail>>,
    ) : MediaRepository {
        override fun observePersonDetails(ref: PersonRef): Flow<Resource<PersonDetail>> = resources
        override suspend fun libraries(query: me.paxton.yanamix.domain.media.LibraryQuery) = error("not needed")
        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery) = error("not needed")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("not needed")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("not needed")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = error("not needed")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not needed")
    }

    private class FakePersonRepository(
        var next: DomainResult<PersonDetail>,
    ) : MediaRepository {
        override suspend fun libraries(query: me.paxton.yanamix.domain.media.LibraryQuery) = error("not needed")
        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery) = error("not needed")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("not needed")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("not needed")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = next
        override fun observePersonDetails(ref: PersonRef): Flow<Resource<PersonDetail>> = flow {
            emit(
                when (val result = personDetails(ref)) {
                    is DomainResult.Success -> Resource(result.value, Resource.Origin.Server, null, false, null)
                    is DomainResult.Failure -> Resource(null, Resource.Origin.None, null, false, result.error)
                },
            )
        }
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not needed")
    }
}
