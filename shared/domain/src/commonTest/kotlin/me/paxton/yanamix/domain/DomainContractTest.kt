package me.paxton.yanamix.domain

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.repository.MediaRepository

class DomainContractTest {
    @Test
    fun valueClassIdsKeepDifferentDomainMeanings() {
        val serverId = ServerId("server-1")
        val mediaId = MediaId("media-1")

        assertEquals("server-1", serverId.value)
        assertEquals("media-1", mediaId.value)
    }

    @Test
    fun mediaAndPlaybackModelsCanBeConstructed() {
        val serverId = ServerId("server-1")
        val mediaId = MediaId("media-1")

        val item = MediaItem(
            id = mediaId,
            serverId = serverId,
            title = "Example Movie",
            type = MediaType.Movie,
            runtime = 90.minutes,
        )
        val detail = MediaDetail(
            id = mediaId,
            serverId = serverId,
            title = item.title,
            type = item.type,
            runtime = item.runtime,
        )
        val position = PlaybackPosition(
            position = 10.minutes,
            duration = detail.runtime,
        )

        assertEquals("Example Movie", detail.title)
        assertEquals(10.minutes, position.position)
    }

    @Test
    fun repositoryContractsCanBeImplementedByFake() {
        val repository = FakeMediaRepository()
        val result = runSuspend {
            repository.details(ServerId("server-1"), MediaId("media-1"))
        }

        assertIs<DomainResult.Success<MediaDetail>>(result)
        assertEquals("Fake Movie", result.value.title)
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

        override suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(emptyList())

        override suspend fun details(serverId: ServerId, mediaId: MediaId): DomainResult<MediaDetail> =
            DomainResult.Success(
                MediaDetail(
                    id = mediaId,
                    serverId = serverId,
                    title = "Fake Movie",
                    type = MediaType.Movie,
                ),
            )
    }
}
