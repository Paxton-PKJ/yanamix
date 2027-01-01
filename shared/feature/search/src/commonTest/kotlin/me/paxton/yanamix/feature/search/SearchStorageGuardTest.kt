package me.paxton.yanamix.feature.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle

@OptIn(ExperimentalCoroutinesApi::class)
class SearchStorageGuardTest {

    private val serverId = ServerId("server-1")

    private data class FailFastScope(
        val scope: CoroutineScope,
        val uncaught: MutableList<Throwable>,
    )

    private fun TestScope.failFastHolderScope(): FailFastScope {
        val job = SupervisorJob()
        val uncaught = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, failure ->
            if (failure !is CancellationException) {
                job.cancel(CancellationException("Holder failed", failure))
                uncaught += failure
            }
        }
        return FailFastScope(
            scope = CoroutineScope(StandardTestDispatcher(testScheduler) + job + handler),
            uncaught = uncaught,
        )
    }

    @Test
    fun readSettingFailureFallsBackToDefaultDoesNotWriteBackAndKeepsScopeActive() = runTest {
        val failFast = failFastHolderScope()
        val readErrors = mutableListOf<Pair<String, Throwable>>()
        val writeErrors = mutableListOf<Pair<String, Throwable>>()
        var writeCount = 0

        val holder = SearchStateHolder(
            mediaRepo = StubSearchMediaRepository(serverId),
            categoryPreferenceRepo = EmptyCategoryPreferenceRepo(),
            serverId = serverId,
            scope = failFast.scope,
            readSetting = { throw IllegalArgumentException("corrupt /tmp/settings.properties") },
            writeSetting = { _, _ -> writeCount++ },
            onSettingsReadFailure = { op, error -> readErrors += op to error },
            onSettingsWriteFailure = { op, error -> writeErrors += op to error },
        )

        advanceUntilIdle()

        assertEquals(MediaCardDisplayStyle.List, holder.state.value.displayStyle)
        assertEquals(listOf("readSearchDisplayStyle"), readErrors.map { it.first })
        assertTrue(writeErrors.isEmpty())
        assertEquals(0, writeCount)
        assertTrue(failFast.uncaught.isEmpty())
        assertTrue(failFast.scope.isActive)

        // Subsequent search still executes on the active scope.
        holder.updateQuery("Matrix")
        holder.search()
        advanceUntilIdle()

        val content = assertIs<SearchUiState.Content>(holder.state.value)
        assertEquals("Matrix", content.query)
        assertEquals(1, content.rawResults.size)
        failFast.scope.cancel()
    }

    @Test
    fun writeSettingFailuresInUpdateAndResetReportErrorsAndKeepScopeActive() = runTest {
        val failFast = failFastHolderScope()
        val writeErrors = mutableListOf<Pair<String, Throwable>>()

        val holder = SearchStateHolder(
            mediaRepo = StubSearchMediaRepository(serverId),
            categoryPreferenceRepo = EmptyCategoryPreferenceRepo(),
            serverId = serverId,
            scope = failFast.scope,
            readSetting = { null },
            writeSetting = { _, _ -> throw IllegalStateException("read-only /tmp/settings.properties") },
            onSettingsWriteFailure = { op, error -> writeErrors += op to error },
        )

        advanceUntilIdle()

        holder.updateDisplayStyle(MediaCardDisplayStyle.PosterGrid)
        advanceUntilIdle()
        assertEquals(MediaCardDisplayStyle.PosterGrid, holder.state.value.displayStyle)

        holder.resetResultPreferences()
        advanceUntilIdle()
        assertEquals(MediaCardDisplayStyle.List, holder.state.value.displayStyle)

        assertEquals(
            listOf("writeSearchDisplayStyle", "resetSearchResultPreferences"),
            writeErrors.map { it.first },
        )
        assertTrue(failFast.uncaught.isEmpty())
        assertTrue(failFast.scope.isActive)

        // Subsequent search still works after write failures.
        holder.updateQuery("Dune")
        holder.search()
        advanceUntilIdle()
        assertIs<SearchUiState.Content>(holder.state.value)
        failFast.scope.cancel()
    }

    @Test
    fun cancellationExceptionPropagatesWithoutReportingStorageFailure() = runTest {
        val failFast = failFastHolderScope()
        val readErrors = mutableListOf<Pair<String, Throwable>>()
        val writeErrors = mutableListOf<Pair<String, Throwable>>()

        val holder = SearchStateHolder(
            mediaRepo = StubSearchMediaRepository(serverId),
            categoryPreferenceRepo = EmptyCategoryPreferenceRepo(),
            serverId = serverId,
            scope = failFast.scope,
            readSetting = { throw CancellationException("read cancelled") },
            writeSetting = { _, _ -> throw CancellationException("write cancelled") },
            onSettingsReadFailure = { op, error -> readErrors += op to error },
            onSettingsWriteFailure = { op, error -> writeErrors += op to error },
        )

        advanceUntilIdle()
        holder.updateDisplayStyle(MediaCardDisplayStyle.BackdropCards)
        holder.resetResultPreferences()
        advanceUntilIdle()

        assertTrue(readErrors.isEmpty())
        assertTrue(writeErrors.isEmpty())
        assertTrue(failFast.uncaught.isEmpty())
        assertTrue(failFast.scope.isActive)
        failFast.scope.cancel()
    }

    private class StubSearchMediaRepository(
        private val serverId: ServerId,
    ) : MediaRepository {
        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(emptyList())

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> =
            DomainResult.Success(emptyList())

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> =
            DomainResult.Success(
                listOf(
                    SearchResult.Media(
                        MediaItem(
                            ref = MediaRef(serverId, MediaId("m-1")),
                            title = query.keyword,
                            type = MediaType.Movie,
                        ),
                    ),
                ),
            )

        override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> =
            DomainResult.Success(listOf(SearchSuggestion(text = "Matrix")))

        override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> =
            DomainResult.Success(SearchFilterOptions())

        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
            DomainResult.Success(MediaDetail(ref = ref, title = "Movie", type = MediaType.Movie))

        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> =
            DomainResult.Success(PersonDetail(ref = ref, name = ref.name))

        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
            DomainResult.Success(Unit)
    }

    private class EmptyCategoryPreferenceRepo : LibraryCategoryPreferenceRepository {
        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(LibraryCategoryPreference.Empty)

        override suspend fun set(serverId: ServerId, preference: LibraryCategoryPreference): DomainResult<Unit> =
            DomainResult.Success(Unit)
    }
}
