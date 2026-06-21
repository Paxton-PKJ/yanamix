package me.paxton.yanamix.feature.persondetails

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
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

    private class FakePersonRepository(
        var next: DomainResult<PersonDetail>,
    ) : MediaRepository {
        override suspend fun libraries(query: me.paxton.yanamix.domain.media.LibraryQuery) = error("not needed")
        override suspend fun latest(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
        override suspend fun browse(query: me.paxton.yanamix.domain.media.MediaQuery) = error("not needed")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("not needed")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("not needed")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = next
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not needed")
    }
}
