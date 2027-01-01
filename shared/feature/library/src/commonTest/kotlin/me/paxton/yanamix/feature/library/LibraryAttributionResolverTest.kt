package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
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
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.MediaRepository

class LibraryAttributionResolverTest {
    private val serverId = ServerId("srv-1")
    private val moviesLib = LibraryId("lib-movies")
    private val showsLib = LibraryId("lib-shows")

    @Test
    fun skipsTrustedTopLevelMoviesAndCachesResolvedSeriesAttribution() = runTest {
        val calls = mutableListOf<Set<MediaId>>()
        val repo = FakeAttributionRepo { ids ->
            calls += ids
            DomainResult.Success(
                ids.associateWith { DomainResult.Success(showsLib) },
            )
        }
        val resolver = LibraryAttributionResolver(repo, serverId)
        resolver.knownLibraryIds = setOf(moviesLib, showsLib)

        val trustedMovie = MediaItem(
            ref = MediaRef(serverId, MediaId("m1")),
            title = "Movie 1",
            type = MediaType.Movie,
            libraryId = moviesLib,
        )
        val ep1 = MediaItem(
            ref = MediaRef(serverId, MediaId("ep1")),
            title = "Ep 1",
            type = MediaType.Episode,
            seriesRef = MediaRef(serverId, MediaId("series-1")),
        )
        val ep2 = MediaItem(
            ref = MediaRef(serverId, MediaId("ep2")),
            title = "Ep 2",
            type = MediaType.Episode,
            seriesRef = MediaRef(serverId, MediaId("series-1")),
        )

        val first = assertIs<LibraryAttributionResolution.Resolved>(
            resolver.resolve(listOf(trustedMovie, ep1, ep2)),
        )
        assertEquals(listOf(setOf(MediaId("series-1"))), calls)
        assertEquals(mapOf(MediaId("series-1") to showsLib), first.entries)

        resolver.commitResolved(first.entries)
        assertTrue(resolver.isItemVisible(ep1, setOf(showsLib)))
        assertFalse(resolver.isItemVisible(ep1, setOf(moviesLib)))

        // Second resolve hits cache with zero repo calls.
        val second = assertIs<LibraryAttributionResolution.Resolved>(resolver.resolve(listOf(ep2)))
        assertEquals(emptyMap(), second.entries)
        assertEquals(1, calls.size)
    }

    @Test
    fun propagatesSupersededErrorAndPreservesItemsOnNonSupersededFailure() = runTest {
        var nextResult: DomainResult<Map<MediaId, DomainResult<LibraryId?>>> =
            DomainResult.Failure(DomainError.ExternalFailure("switched", superseded = true))
        val resolver = LibraryAttributionResolver(FakeAttributionRepo { nextResult }, serverId)
        val orphanMovie = MediaItem(
            ref = MediaRef(serverId, MediaId("m-orphan")),
            title = "Orphan",
            type = MediaType.Movie,
            libraryId = null,
        )

        assertEquals(LibraryAttributionResolution.Superseded, resolver.resolve(listOf(orphanMovie)))

        nextResult = DomainResult.Failure(DomainError.NetworkFailure("offline"))
        val fallback = assertIs<LibraryAttributionResolution.Resolved>(resolver.resolve(listOf(orphanMovie)))
        assertEquals(emptyMap(), fallback.entries)
        // Unresolved items are kept visible so transient failures do not hide watch history.
        assertTrue(resolver.isItemVisible(orphanMovie, setOf(moviesLib)))
    }

    private class FakeAttributionRepo(
        private val onResolve: (Set<MediaId>) -> DomainResult<Map<MediaId, DomainResult<LibraryId?>>>,
    ) : MediaRepository {
        override suspend fun resolveItemLibraryIds(
            serverId: ServerId,
            itemIds: Set<MediaId>,
        ): DomainResult<Map<MediaId, DomainResult<LibraryId?>>> = onResolve(itemIds)

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = error("unused")
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = error("unused")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("unused")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("unused")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = error("unused")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("unused")
    }
}
