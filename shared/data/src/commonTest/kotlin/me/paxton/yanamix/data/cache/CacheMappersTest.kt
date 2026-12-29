package me.paxton.yanamix.data.cache

import kotlin.test.Test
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
}
