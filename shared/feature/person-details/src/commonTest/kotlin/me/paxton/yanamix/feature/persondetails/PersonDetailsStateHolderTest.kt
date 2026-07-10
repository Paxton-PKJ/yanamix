package me.paxton.yanamix.feature.persondetails

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import me.paxton.yanamix.domain.repository.MediaRepository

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
        assertEquals("boom", error.message)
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
        var failNext: Boolean = failFirstLoad
        var gate: CompletableDeferred<Unit>? = null
        var personDetailsCount: Int = 0
        override suspend fun libraries(query: me.paxton.yanamix.domain.media.LibraryQuery) = error("not needed")
        override suspend fun latest(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
        override suspend fun browse(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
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
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not needed")
    }

    private class FakePersonRepository(
        var next: DomainResult<PersonDetail>,
    ) : MediaRepository {
        override suspend fun libraries(query: me.paxton.yanamix.domain.media.LibraryQuery) = error("not needed")
        override suspend fun latest(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
        override suspend fun browse(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery) = error("not needed")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("not needed")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("not needed")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = next
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not needed")
    }
}
