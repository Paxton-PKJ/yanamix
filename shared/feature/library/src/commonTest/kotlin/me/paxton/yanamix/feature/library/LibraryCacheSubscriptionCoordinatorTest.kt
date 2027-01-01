package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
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
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryCacheSubscriptionCoordinatorTest {
    private val serverId = ServerId("srv-1")
    private val libA = LibrarySummary(LibraryId("a"), serverId, "Movies")
    private val libB = LibrarySummary(LibraryId("b"), serverId, "Shows")
    private val libC = LibrarySummary(LibraryId("c"), serverId, "Anime")

    @Test
    fun syncSectionSubscriptionsReusesUnchangedCancelsRemovedAndAddsNew() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val subscribedCounts = mutableMapOf<LibraryId, Int>()
        val cancelledIds = mutableListOf<LibraryId>()
        val repo = object : StubMediaRepo() {
            override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> {
                val id = requireNotNull(query.libraryId)
                subscribedCounts[id] = (subscribedCounts[id] ?: 0) + 1
                val flow = MutableSharedFlow<Resource<List<MediaItem>>>()
                return flow {
                    try {
                        flow.collect { emit(it) }
                    } finally {
                        cancelledIds += id
                    }
                }
            }
        }
        val state = MutableStateFlow<LibraryUiState>(LibraryUiState.Loading)
        val sessionGuard = LibrarySessionGuard(repo, serverId)
        val attributionResolver = LibraryAttributionResolver(repo, serverId)
        val categoryEditor = LibraryCategoryEditor(StubPrefRepo(), serverId, scope)
        val coordinator = LibraryCacheSubscriptionCoordinator(
            mediaRepo = repo,
            categoryPreferenceRepo = StubPrefRepo(),
            serverId = serverId,
            scope = scope,
            state = state,
            sessionGuard = sessionGuard,
            attributionResolver = attributionResolver,
            categoryEditor = categoryEditor,
            diagnostics = null,
            isCurrentGeneration = { true },
            currentLoadGeneration = { 1L },
            onGenerationSuperseded = { _, _ -> },
            getAllSections = { emptyList() },
            setAllSections = {},
            setAllWatchHistory = {},
            onWatchHistoryReloaded = {},
            rebuildRecommendationDraft = {},
            buildContentState = { LibraryUiState.Empty },
            watchHistoryQuery = { MediaQuery(serverId, cachePolicy = it) },
            sectionQuery = { id, policy -> MediaQuery(serverId, libraryId = id, cachePolicy = policy) },
        )

        val session = coordinator.beginSession()
        session.commit()

        coordinator.syncSectionSubscriptions(session, listOf(libA, libB), generation = 1L)
        scope.runCurrent()
        assertEquals(mapOf(libA.id to 1, libB.id to 1), subscribedCounts)

        // Rename libA, remove libB, add libC -> libA reused, libB cancelled, libC added.
        coordinator.syncSectionSubscriptions(
            session,
            listOf(libA.copy(name = "Films"), libC),
            generation = 1L,
        )
        scope.runCurrent()
        assertEquals(mapOf(libA.id to 1, libB.id to 1, libC.id to 1), subscribedCounts)
        assertEquals(listOf(libB.id), cancelledIds)

        coordinator.cancelAll()
        scope.runCurrent()
    }

    @Test
    fun reactiveSectionFailureDeduplicatesByLibraryIdAndClearsToContent() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = StubMediaRepo()
        val item = MediaItem(MediaRef(serverId, MediaId("m1")), "Movie", MediaType.Movie, libraryId = libA.id)
        var sections = listOf(LibrarySection(libA, listOf(item)))
        val state = MutableStateFlow<LibraryUiState>(
            LibraryUiState.Content(
                latestItems = listOf(item),
                watchHistoryItems = emptyList(),
                sections = sections,
            ),
        )
        val coordinator = LibraryCacheSubscriptionCoordinator(
            mediaRepo = repo,
            categoryPreferenceRepo = StubPrefRepo(),
            serverId = serverId,
            scope = scope,
            state = state,
            sessionGuard = LibrarySessionGuard(repo, serverId),
            attributionResolver = LibraryAttributionResolver(repo, serverId),
            categoryEditor = LibraryCategoryEditor(StubPrefRepo(), serverId, scope),
            diagnostics = null,
            isCurrentGeneration = { true },
            currentLoadGeneration = { 1L },
            onGenerationSuperseded = { _, _ -> },
            getAllSections = { sections },
            setAllSections = { sections = it },
            setAllWatchHistory = {},
            onWatchHistoryReloaded = {},
            rebuildRecommendationDraft = {},
            buildContentState = {
                LibraryUiState.Content(
                    latestItems = listOf(item),
                    watchHistoryItems = emptyList(),
                    sections = sections,
                )
            },
            watchHistoryQuery = { MediaQuery(serverId, cachePolicy = it) },
            sectionQuery = { id, policy -> MediaQuery(serverId, libraryId = id, cachePolicy = policy) },
        )

        coordinator.updateSection(
            generation = 1L,
            libraryId = libA.id,
            sectionResource = Resource(
                value = listOf(item),
                origin = Resource.Origin.Cache,
                lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                isRevalidating = false,
                lastFailure = DomainError.NetworkFailure("first error"),
            ),
            observedRevalidation = true,
        )
        val partial1 = assertIs<LibraryUiState.Partial>(state.value)
        assertEquals(1, partial1.errors.size)

        // Rename library and fail again -> replaces single error entry by libraryId.
        sections = listOf(LibrarySection(libA.copy(name = "Renamed Movies"), listOf(item)))
        coordinator.updateSection(
            generation = 1L,
            libraryId = libA.id,
            sectionResource = Resource(
                value = listOf(item),
                origin = Resource.Origin.Cache,
                lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(2_000L),
                isRevalidating = false,
                lastFailure = DomainError.NetworkFailure("second error"),
            ),
            observedRevalidation = true,
        )
        val partial2 = assertIs<LibraryUiState.Partial>(state.value)
        assertEquals(1, partial2.errors.size)
        assertEquals("Renamed Movies", partial2.errors.single().libraryName)

        // Successful revalidation clears Partial back to Content.
        coordinator.updateSection(
            generation = 1L,
            libraryId = libA.id,
            sectionResource = Resource(
                value = listOf(item),
                origin = Resource.Origin.Server,
                lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(3_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
            observedRevalidation = true,
        )
        assertIs<LibraryUiState.Content>(state.value)
    }

    private open class StubMediaRepo : MediaRepository {
        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = error("unused")
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = error("unused")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("unused")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("unused")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = error("unused")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("unused")
        override suspend fun resolveItemLibraryIds(
            serverId: ServerId,
            itemIds: Set<MediaId>,
        ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> = error("unused")
    }

    private class StubPrefRepo : LibraryCategoryPreferenceRepository {
        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(LibraryCategoryPreference.Empty)
        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> = DomainResult.Success(Unit)
    }
}
