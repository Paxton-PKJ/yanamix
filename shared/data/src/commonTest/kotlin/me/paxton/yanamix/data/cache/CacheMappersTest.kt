package me.paxton.yanamix.data.cache

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CacheMappersTest {
    @Test
    fun unknownSupportedLibraryTypeRejectsTheCachedRow() {
        val row = CachedLibrary(
            cache_key = "libraries:v1",
            server_id = "server-1",
            user_id = "user-1",
            library_id = "library-1",
            name = "Movies",
            supported_types = "Movie,FutureType",
            cached_at_epoch_ms = 1L,
        )

        assertNull(row.toDomain(emptyList()))
    }

    @Test
    fun decodePendingProgressOverlayReturnsNullForNullMalformedOrEmptyPayload() {
        assertNull(decodePendingProgressOverlay(null))
        assertNull(decodePendingProgressOverlay("{corrupt json"))
        assertNull(
            decodePendingProgressOverlay(
                """{"positionMs":null,"durationMs":null,"lastPlayedEpochMs":null}""",
            ),
        )
    }

    @Test
    fun decodePendingProgressOverlayDecodesValidPayload() {
        val decoded = decodePendingProgressOverlay(
            """{"positionMs":12000,"durationMs":60000,"lastPlayedEpochMs":1700000000000}""",
        )

        assertEquals(12_000L, decoded?.positionMs)
        assertEquals(60_000L, decoded?.durationMs)
        assertEquals(1_700_000_000_000L, decoded?.lastPlayedEpochMs)
    }
}
