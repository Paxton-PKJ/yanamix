package me.paxton.yanamix.domain

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.first
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.server.ServerProfile

class DomainContractTest {
    @Test
    fun valueClassIdsKeepDifferentDomainMeanings() {
        val serverId = ServerId("server-1")
        val mediaId = MediaId("media-1")

        assertEquals("server-1", serverId.value)
        assertEquals("media-1", mediaId.value)
    }

    @Test
    fun mediaRefBindsServerAndMediaIdentity() {
        val ref = MediaRef(serverId = ServerId("server-1"), mediaId = MediaId("media-1"))
        assertEquals("server-1", ref.serverId.value)
        assertEquals("media-1", ref.mediaId.value)
    }

    @Test
    fun mediaAndPlaybackModelsCanBeConstructed() {
        val ref = MediaRef(serverId = ServerId("server-1"), mediaId = MediaId("media-1"))

        val item = MediaItem(
            ref = ref,
            title = "Example Movie",
            type = MediaType.Movie,
            runtime = 90.minutes,
            productionYear = 2024,
        )
        val detail = MediaDetail(
            ref = ref,
            title = item.title,
            type = item.type,
            runtime = item.runtime,
            productionYear = item.productionYear,
            externalIds = mapOf(ExternalIdSource.TMDB to "12345"),
        )
        val position = PlaybackPosition(
            position = 10.minutes,
            duration = detail.runtime,
        )

        assertEquals("Example Movie", detail.title)
        assertEquals(10.minutes, position.position)
        assertEquals("12345", detail.externalIds[ExternalIdSource.TMDB])
    }

    @Test
    fun serverProfileCustomTagsDefaultEmptyAndPreserveUserOrder() {
        val profile = ServerProfile(
            id = ServerId("server-1"),
            name = "Server",
            baseUrl = "https://example.test",
        )

        assertEquals(emptyList(), profile.customTags)
        assertEquals(null, profile.serverVersion)
        val tagged = profile.copy(
            customTags = listOf("家庭", "4K", "儿童"),
            serverVersion = "4.8.11.0",
        )
        assertEquals(listOf("家庭", "4K", "儿童"), tagged.customTags)
        assertEquals("4.8.11.0", tagged.serverVersion)
    }

    @Test
    fun mediaCollectionCountsPreserveMissingFieldsAsUnknown() {
        val counts = MediaCollectionCounts(
            movieCount = 0,
            seriesCount = null,
            episodeCount = null,
            artistCount = null,
            programCount = null,
            trailerCount = null,
            songCount = null,
            albumCount = null,
            musicVideoCount = null,
            boxSetCount = null,
            bookCount = null,
            itemCount = null,
        )

        assertEquals(0, counts.movieCount)
        assertEquals(null, counts.seriesCount)
    }

    @Test
    fun mediaRepositoryDefaultsCollectionCountsToUnsupported() {
        val result = runSuspend { FakeMediaRepository().collectionCounts(ServerId("server-1")) }

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<DomainError.Unsupported>(failure.error)
    }

    @Test
    fun mediaRepositoryDefaultsReactiveGenresToUnsupportedWithoutFabricatedState() {
        val resource = runSuspend {
            FakeMediaRepository().observeGenres(
                GenreQuery(ServerId("server-1"), LibraryId("library-1")),
            ).first()
        }

        assertEquals(null, resource.value)
        assertEquals(Resource.Origin.None, resource.origin)
        assertEquals(null, resource.lastLoadedAt)
        assertFalse(resource.isRevalidating)
        assertIs<DomainError.Unsupported>(resource.lastFailure)
    }

    @Test
    fun mediaRepositoryDefaultsReactiveLibrariesToUnsupportedWithoutFabricatedState() {
        val resource = runSuspend {
            FakeMediaRepository().observeLibraries(LibraryQuery(ServerId("server-1"))).first()
        }

        assertEquals(null, resource.value)
        assertEquals(Resource.Origin.None, resource.origin)
        assertEquals(null, resource.lastLoadedAt)
        assertFalse(resource.isRevalidating)
        assertIs<DomainError.Unsupported>(resource.lastFailure)
    }

    @Test
    fun mediaRepositoryDefaultsReactiveBrowseToUnsupportedWithoutFabricatedState() {
        val resource = runSuspend {
            FakeMediaRepository().observeBrowse(MediaQuery(ServerId("server-1"))).first()
        }

        assertEquals(null, resource.value)
        assertEquals(Resource.Origin.None, resource.origin)
        assertEquals(null, resource.lastLoadedAt)
        assertFalse(resource.isRevalidating)
        assertIs<DomainError.Unsupported>(resource.lastFailure)
    }

    @Test
    fun mediaRepositoryDefaultsReactiveWatchHistoryToUnsupportedWithoutFabricatedState() {
        val resource = runSuspend {
            FakeMediaRepository().observeWatchHistory(MediaQuery(ServerId("server-1"))).first()
        }

        assertEquals(null, resource.value)
        assertEquals(Resource.Origin.None, resource.origin)
        assertEquals(null, resource.lastLoadedAt)
        assertFalse(resource.isRevalidating)
        assertIs<DomainError.Unsupported>(resource.lastFailure)
    }

    @Test
    fun mediaRepositoryDefaultsReactiveFavoritesToUnsupportedWithoutFabricatedState() {
        val resource = runSuspend {
            FakeMediaRepository().observeFavorites(MediaQuery(ServerId("server-1"))).first()
        }

        assertEquals(null, resource.value)
        assertEquals(Resource.Origin.None, resource.origin)
        assertEquals(null, resource.lastLoadedAt)
        assertFalse(resource.isRevalidating)
        assertIs<DomainError.Unsupported>(resource.lastFailure)
    }

    @Test
    fun mediaRepositoryDefaultsReactiveDetailsToUnsupportedWithoutFabricatedState() {
        val ref = MediaRef(serverId = ServerId("server-1"), mediaId = MediaId("media-1"))

        val resource = runSuspend { FakeMediaRepository().observeDetails(ref).first() }

        assertEquals(null, resource.value)
        assertEquals(Resource.Origin.None, resource.origin)
        assertEquals(null, resource.lastLoadedAt)
        assertFalse(resource.isRevalidating)
        assertIs<DomainError.Unsupported>(resource.lastFailure)
    }

    @Test
    fun mediaRepositoryDefaultsReactivePersonDetailsToUnsupportedWithoutFabricatedState() {
        val ref = PersonRef(ServerId("server-1"), PersonId("person-1"), "Fake Person")

        val resource = runSuspend { FakeMediaRepository().observePersonDetails(ref).first() }

        assertEquals(null, resource.value)
        assertEquals(Resource.Origin.None, resource.origin)
        assertEquals(null, resource.lastLoadedAt)
        assertFalse(resource.isRevalidating)
        assertIs<DomainError.Unsupported>(resource.lastFailure)
    }

    @Test
    fun repositoryContractsCanBeImplementedByFake() {
        val repository = FakeMediaRepository()
        val ref = MediaRef(serverId = ServerId("server-1"), mediaId = MediaId("media-1"))
        val result = runSuspend {
            repository.details(ref)
        }

        assertIs<DomainResult.Success<MediaDetail>>(result)
        assertEquals("Fake Movie", result.value.title)
        assertEquals(ref, result.value.ref)
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(
            object : Continuation<T> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(result: Result<T>) {
                    outcome = result
                }
            },
        )
        return outcome!!.getOrThrow()
    }

    private class FakeMediaRepository : MediaRepository {
        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(emptyList())

        override suspend fun genres(query: me.paxton.yanamix.domain.media.GenreQuery): DomainResult<List<me.paxton.yanamix.domain.media.Genre>> =
            DomainResult.Success(emptyList())

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> =
            DomainResult.Success(
                MediaDetail(
                    ref = ref,
                    title = "Fake Movie",
                    type = MediaType.Movie,
                    externalIds = mapOf(ExternalIdSource.TMDB to "12345"),
                ),
            )

        override suspend fun personDetails(ref: me.paxton.yanamix.domain.id.PersonRef): DomainResult<me.paxton.yanamix.domain.media.PersonDetail> =
            DomainResult.Success(me.paxton.yanamix.domain.media.PersonDetail(ref = ref, name = ref.name))

        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> =
            DomainResult.Success(Unit)
    }
}
