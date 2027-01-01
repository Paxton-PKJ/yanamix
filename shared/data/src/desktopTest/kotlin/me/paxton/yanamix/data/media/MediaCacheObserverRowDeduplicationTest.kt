package me.paxton.yanamix.data.media

import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.cache.CacheRead
import me.paxton.yanamix.data.cache.CacheScope
import me.paxton.yanamix.data.cache.CachedImageOwnerKind
import me.paxton.yanamix.data.cache.CachedMediaAggregateVersion
import me.paxton.yanamix.data.cache.CachedMediaDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonDetailPayload
import me.paxton.yanamix.data.cache.CachedPersonListPayload
import me.paxton.yanamix.data.cache.SqlCacheLifecycle
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.data.cache.cachedMediaJson
import me.paxton.yanamix.data.cache.createDesktopCacheDriver
import me.paxton.yanamix.data.cache.toPayload
import me.paxton.yanamix.data.cache.toPersonListPayload
import me.paxton.yanamix.data.sync.PendingOperationInput
import me.paxton.yanamix.data.sync.PendingOperationKind
import me.paxton.yanamix.data.sync.PendingOperationStore
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonId
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.PersonSearchItem
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.playback.WatchedState
import me.paxton.yanamix.platform.api.logging.AppLogger

@OptIn(ExperimentalCoroutinesApi::class)
class MediaCacheObserverRowDeduplicationTest {

    @Test
    fun observeCachedDetailIgnoresUnrelatedWritesAndEmitsRealUpdates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        withFixture(dispatcher) { fixture ->
            val watchedRef = MediaRef(SCOPE.serverId, MediaId("movie-watched"))
            fixture.cache.transaction {
                fixture.seedMovieDetail(SCOPE, "movie-watched", title = "Watched Movie", cachedAtEpochMs = 1_000L)
            }

            val emissions = mutableListOf<CacheRead<MediaDetail>>()
            val job = backgroundScope.launch(dispatcher) {
                fixture.snapshots.observeCachedDetail(SCOPE, watchedRef).collect { emissions += it }
            }
            try {
                testScheduler.runCurrent()
                val initial = assertIs<CacheRead.Hit<MediaDetail>>(emissions.last())
                assertEquals("Watched Movie", initial.value.title)
                assertEquals(false, initial.value.isFavorite)

                val beforeCount = emissions.size
                fixture.driver.reset()
                repeat(UNRELATED_WRITES) { index ->
                    fixture.cache.transaction {
                        fixture.seedMovieDetail(
                            SCOPE,
                            "movie-other-$index",
                            title = "Other Movie $index",
                            cachedAtEpochMs = 2_000L + index,
                            includeUserState = false,
                        )
                    }
                    testScheduler.runCurrent()
                }

                val effectiveUserSelects = fixture.driver.countSelects { "CachedMediaUserState" in it }
                val listenerAdds = fixture.driver.listenerAdds.get()
                val listenerRemoves = fixture.driver.listenerRemoves.get()
                val extraEmissions = emissions.size - beforeCount
                println(
                    "OBSERVER_DEDUP observer=observeCachedDetail unrelated_writes=$UNRELATED_WRITES " +
                        "effective_user_selects=$effectiveUserSelects listener_adds=$listenerAdds " +
                        "listener_removes=$listenerRemoves extra_emissions=$extraEmissions",
                )
                assertEquals(0, effectiveUserSelects, "Unrelated CachedMediaDetail writes must not re-query user states")
                assertEquals(0, listenerAdds, "Unrelated CachedMediaDetail writes must not re-subscribe inner flows")
                assertEquals(0, listenerRemoves, "Unrelated CachedMediaDetail writes must not cancel inner flows")
                assertEquals(0, extraEmissions)

                // Direct CachedMediaUserState update still emits.
                fixture.cache.transaction {
                    fixture.seedUserState(SCOPE, "movie-watched", WatchStatus.Watched, isFavorite = true)
                }
                testScheduler.runCurrent()
                assertEquals(true, assertIs<CacheRead.Hit<MediaDetail>>(emissions.last()).value.isFavorite)

                // PendingOperation overlay still emits.
                fixture.pendingOperationStore.enqueue(
                    PendingOperationInput(
                        serverId = SCOPE.serverId.value,
                        userId = SCOPE.userId.value,
                        entityId = "movie-watched",
                        kind = PendingOperationKind.SetFavorite,
                        payload = "false",
                    ),
                )
                testScheduler.runCurrent()
                assertEquals(false, assertIs<CacheRead.Hit<MediaDetail>>(emissions.last()).value.isFavorite)

                // Watched row update still emits.
                fixture.cache.transaction {
                    fixture.seedMovieDetail(SCOPE, "movie-watched", title = "Watched Movie v2", cachedAtEpochMs = 5_000L)
                }
                testScheduler.runCurrent()
                assertEquals("Watched Movie v2", assertIs<CacheRead.Hit<MediaDetail>>(emissions.last()).value.title)

                // Corrupt payload still emits CacheRead.Corrupt.
                fixture.cache.transaction {
                    fixture.cache.cachedMediaDetailQueries.insertOrReplace(
                        server_id = SCOPE.serverId.value,
                        user_id = SCOPE.userId.value,
                        media_id = "movie-watched",
                        payload = "{corrupt-json",
                        payload_version = CachedMediaDetailPayload.VERSION,
                        cached_at_epoch_ms = 6_000L,
                    )
                }
                testScheduler.runCurrent()
                assertIs<CacheRead.Corrupt>(emissions.last())

                // Deletion still emits CacheRead.Miss.
                fixture.cache.transaction {
                    fixture.cache.cachedMediaDetailQueries.deleteById(
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                        "movie-watched",
                    )
                }
                testScheduler.runCurrent()
                assertEquals(CacheRead.Miss, emissions.last())
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun observeCachedPersonDetailIgnoresUnrelatedWritesAndEmitsRealUpdates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        withFixture(dispatcher) { fixture ->
            val watchedRef = PersonRef(SCOPE.serverId, PersonId("person-watched"), "Watched Person")
            fixture.cache.transaction {
                fixture.seedPersonDetail(
                    scope = SCOPE,
                    personId = "person-watched",
                    name = "Watched Person",
                    movieId = "person-movie-1",
                    cachedAtEpochMs = 1_000L,
                )
            }

            val emissions = mutableListOf<CacheRead<PersonDetail>>()
            val job = backgroundScope.launch(dispatcher) {
                fixture.snapshots.observeCachedPersonDetail(SCOPE, watchedRef).collect { emissions += it }
            }
            try {
                testScheduler.runCurrent()
                val initial = assertIs<CacheRead.Hit<PersonDetail>>(emissions.last())
                assertEquals("Watched Person", initial.value.name)
                assertEquals(false, initial.value.movies.single().isFavorite)

                val beforeCount = emissions.size
                fixture.driver.reset()
                repeat(UNRELATED_WRITES) { index ->
                    fixture.cache.transaction {
                        fixture.seedPersonDetail(
                            scope = SCOPE,
                            personId = "person-other-$index",
                            name = "Other Person $index",
                            movieId = "other-person-movie-$index",
                            cachedAtEpochMs = 2_000L + index,
                            includeUserState = false,
                        )
                    }
                    testScheduler.runCurrent()
                }

                val effectiveUserSelects = fixture.driver.countSelects { "CachedMediaUserState" in it }
                val listenerAdds = fixture.driver.listenerAdds.get()
                val listenerRemoves = fixture.driver.listenerRemoves.get()
                val extraEmissions = emissions.size - beforeCount
                println(
                    "OBSERVER_DEDUP observer=observeCachedPersonDetail unrelated_writes=$UNRELATED_WRITES " +
                        "effective_user_selects=$effectiveUserSelects listener_adds=$listenerAdds " +
                        "listener_removes=$listenerRemoves extra_emissions=$extraEmissions",
                )
                assertEquals(0, effectiveUserSelects, "Unrelated CachedPersonDetail writes must not re-query user states")
                assertEquals(0, listenerAdds, "Unrelated CachedPersonDetail writes must not re-subscribe inner flows")
                assertEquals(0, listenerRemoves, "Unrelated CachedPersonDetail writes must not cancel inner flows")
                assertEquals(0, extraEmissions)

                // Direct CachedMediaUserState update on a filmography movie still emits.
                fixture.cache.transaction {
                    fixture.seedUserState(SCOPE, "person-movie-1", WatchStatus.Unwatched, isFavorite = true)
                }
                testScheduler.runCurrent()
                assertEquals(
                    true,
                    assertIs<CacheRead.Hit<PersonDetail>>(emissions.last()).value.movies.single().isFavorite,
                )

                // PendingOperation overlay on a filmography movie still emits.
                fixture.pendingOperationStore.enqueue(
                    PendingOperationInput(
                        serverId = SCOPE.serverId.value,
                        userId = SCOPE.userId.value,
                        entityId = "person-movie-1",
                        kind = PendingOperationKind.SetFavorite,
                        payload = "false",
                    ),
                )
                testScheduler.runCurrent()
                assertEquals(
                    false,
                    assertIs<CacheRead.Hit<PersonDetail>>(emissions.last()).value.movies.single().isFavorite,
                )

                // Watched row update still emits.
                fixture.cache.transaction {
                    fixture.seedPersonDetail(
                        scope = SCOPE,
                        personId = "person-watched",
                        name = "Watched Person Updated",
                        movieId = "person-movie-1",
                        cachedAtEpochMs = 5_000L,
                    )
                }
                testScheduler.runCurrent()
                assertEquals(
                    "Watched Person Updated",
                    assertIs<CacheRead.Hit<PersonDetail>>(emissions.last()).value.name,
                )

                // Corrupt payload still emits CacheRead.Corrupt.
                fixture.cache.transaction {
                    fixture.cache.cachedPersonDetailQueries.insertOrReplace(
                        server_id = SCOPE.serverId.value,
                        user_id = SCOPE.userId.value,
                        person_id = "person-watched",
                        payload = "{corrupt-person",
                        payload_version = CachedPersonDetailPayload.VERSION,
                        cached_at_epoch_ms = 6_000L,
                    )
                }
                testScheduler.runCurrent()
                assertIs<CacheRead.Corrupt>(emissions.last())

                // Deletion still emits CacheRead.Miss.
                fixture.cache.transaction {
                    fixture.cache.cachedPersonDetailQueries.deleteById(
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                        "person-watched",
                    )
                }
                testScheduler.runCurrent()
                assertEquals(CacheRead.Miss, emissions.last())
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun observeCachedMediaSummaryIgnoresUnrelatedWritesAndEmitsRealUpdates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        withFixture(dispatcher) { fixture ->
            val watchedRef = MediaRef(SCOPE.serverId, MediaId("media-watched"))
            fixture.cache.transaction {
                fixture.seedMediaSummaryItem(SCOPE, "media-watched", title = "Watched Summary")
            }

            val emissions = mutableListOf<CacheRead<MediaItem>>()
            val job = backgroundScope.launch(dispatcher) {
                fixture.snapshots.observeCachedMediaSummary(SCOPE, watchedRef).collect { emissions += it }
            }
            try {
                testScheduler.runCurrent()
                val initial = assertIs<CacheRead.Hit<MediaItem>>(emissions.last())
                assertEquals("Watched Summary", initial.value.title)
                assertEquals(false, initial.value.isFavorite)

                val beforeCount = emissions.size
                fixture.driver.reset()
                repeat(UNRELATED_WRITES) { index ->
                    fixture.cache.transaction {
                        fixture.seedMediaItemRowOnly(SCOPE, "media-other-$index", title = "Other Summary $index")
                    }
                    testScheduler.runCurrent()
                }

                val imageSelects = fixture.driver.countSelects { "CachedMediaImage" in it }
                val effectiveUserSelects = fixture.driver.countSelects { "CachedMediaUserState" in it }
                val listenerAdds = fixture.driver.listenerAdds.get()
                val listenerRemoves = fixture.driver.listenerRemoves.get()
                val extraEmissions = emissions.size - beforeCount
                println(
                    "OBSERVER_DEDUP observer=observeCachedMediaSummary unrelated_writes=$UNRELATED_WRITES " +
                        "image_selects=$imageSelects effective_user_selects=$effectiveUserSelects " +
                        "listener_adds=$listenerAdds listener_removes=$listenerRemoves extra_emissions=$extraEmissions",
                )
                assertEquals(0, imageSelects, "Unrelated CachedMediaItem writes must not re-query images")
                assertEquals(0, effectiveUserSelects, "Unrelated CachedMediaItem writes must not re-query user states")
                assertEquals(0, listenerAdds, "Unrelated CachedMediaItem writes must not re-subscribe inner flows")
                assertEquals(0, listenerRemoves, "Unrelated CachedMediaItem writes must not cancel inner flows")
                assertEquals(0, extraEmissions)

                // Watched image update still emits.
                fixture.cache.transaction {
                    fixture.cache.cachedMediaImageQueries.insertOrReplace(
                        server_id = SCOPE.serverId.value,
                        user_id = SCOPE.userId.value,
                        owner_kind = CachedImageOwnerKind.Media.name,
                        owner_id = "media-watched",
                        source_key = "summary-source",
                        source_kind = "Browse",
                        url = "https://example.test/media-watched/updated",
                        full_size_url = "https://example.test/media-watched/updated-full",
                        kind = MediaImageKind.Primary.name,
                        cached_at_epoch_ms = 3_000L,
                    )
                }
                testScheduler.runCurrent()
                assertEquals(
                    "https://example.test/media-watched/updated",
                    assertIs<CacheRead.Hit<MediaItem>>(emissions.last()).value.images.single().url,
                )

                // Direct CachedMediaUserState update still emits.
                fixture.cache.transaction {
                    fixture.seedUserState(SCOPE, "media-watched", WatchStatus.Unwatched, isFavorite = true)
                }
                testScheduler.runCurrent()
                assertEquals(true, assertIs<CacheRead.Hit<MediaItem>>(emissions.last()).value.isFavorite)

                // PendingOperation overlay still emits.
                fixture.pendingOperationStore.enqueue(
                    PendingOperationInput(
                        serverId = SCOPE.serverId.value,
                        userId = SCOPE.userId.value,
                        entityId = "media-watched",
                        kind = PendingOperationKind.SetFavorite,
                        payload = "false",
                    ),
                )
                testScheduler.runCurrent()
                assertEquals(false, assertIs<CacheRead.Hit<MediaItem>>(emissions.last()).value.isFavorite)

                // Watched CachedMediaItem row update still emits.
                fixture.cache.transaction {
                    fixture.seedMediaItemRowOnly(SCOPE, "media-watched", title = "Watched Summary v2")
                }
                testScheduler.runCurrent()
                assertEquals("Watched Summary v2", assertIs<CacheRead.Hit<MediaItem>>(emissions.last()).value.title)

                // Deletion still emits CacheRead.Miss.
                fixture.cache.transaction {
                    fixture.cache.cachedMediaItemQueries.deleteByMediaId(
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                        "media-watched",
                    )
                }
                testScheduler.runCurrent()
                assertEquals(CacheRead.Miss, emissions.last())
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun observeCachedPersonListIgnoresUnrelatedWritesAndEmitsRealUpdates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        withFixture(dispatcher) { fixture ->
            fixture.cache.transaction {
                fixture.seedPersonList(SCOPE, "person-list-watched", listOf("person-1"), cachedAtEpochMs = 1_000L)
            }

            val emissions = mutableListOf<CacheRead<List<PersonSearchItem>>>()
            val job = backgroundScope.launch(dispatcher) {
                fixture.snapshots.observeCachedPersonList(SCOPE, "person-list-watched").collect { emissions += it }
            }
            try {
                testScheduler.runCurrent()
                val initial = assertIs<CacheRead.Hit<List<PersonSearchItem>>>(emissions.last())
                assertEquals(listOf("person-1"), initial.value.map { it.ref.personId.value })

                val beforeCount = emissions.size
                repeat(UNRELATED_WRITES) { index ->
                    fixture.cache.transaction {
                        fixture.seedPersonList(
                            SCOPE,
                            "person-list-other-$index",
                            listOf("other-person-$index"),
                            cachedAtEpochMs = 2_000L + index,
                        )
                    }
                    testScheduler.runCurrent()
                }

                // observeCachedPersonList has no trailing distinctUntilChanged, so each emission
                // directly reflects a readCachedPersonList / JSON decode invocation.
                val extraEmissions = emissions.size - beforeCount
                println(
                    "OBSERVER_DEDUP observer=observeCachedPersonList unrelated_writes=$UNRELATED_WRITES " +
                        "redundant_decodes_and_emissions=$extraEmissions",
                )
                assertEquals(0, extraEmissions, "Unrelated CachedPersonList writes must not re-decode watched list")

                // Watched row update still emits.
                fixture.cache.transaction {
                    fixture.seedPersonList(
                        SCOPE,
                        "person-list-watched",
                        listOf("person-1", "person-2"),
                        cachedAtEpochMs = 5_000L,
                    )
                }
                testScheduler.runCurrent()
                assertEquals(
                    listOf("person-1", "person-2"),
                    assertIs<CacheRead.Hit<List<PersonSearchItem>>>(emissions.last()).value.map { it.ref.personId.value },
                )

                // Corrupt payload still emits CacheRead.Corrupt.
                fixture.cache.transaction {
                    fixture.cache.cachedPersonListQueries.insertOrReplace(
                        server_id = SCOPE.serverId.value,
                        user_id = SCOPE.userId.value,
                        cache_key = "person-list-watched",
                        payload = "{corrupt-list",
                        payload_version = CachedPersonListPayload.VERSION,
                        cached_at_epoch_ms = 6_000L,
                    )
                }
                testScheduler.runCurrent()
                assertIs<CacheRead.Corrupt>(emissions.last())

                // Deletion still emits CacheRead.Miss.
                fixture.cache.transaction {
                    fixture.cache.cachedPersonListQueries.deleteByCacheKeys(
                        SCOPE.serverId.value,
                        SCOPE.userId.value,
                        listOf("person-list-watched"),
                    )
                }
                testScheduler.runCurrent()
                assertEquals(CacheRead.Miss, emissions.last())
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun observeCachedLibrariesIgnoresUnrelatedImageAndLibraryWritesAndEmitsRealUpdates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        withFixture(dispatcher) { fixture ->
            fixture.cache.transaction {
                fixture.seedLibrarySnapshot(
                    scope = SCOPE,
                    cacheKey = "libs-watched",
                    libraryId = "lib-1",
                    name = "Movies",
                    imageUrl = "https://example.test/lib-1/v1",
                    lastRefreshEpochMs = 1_000L,
                )
            }

            val emissions = mutableListOf<CacheRead<List<LibrarySummary>>>()
            val job = backgroundScope.launch(dispatcher) {
                fixture.snapshots.observeCachedLibraries(SCOPE, "libs-watched").collect { emissions += it }
            }
            try {
                testScheduler.runCurrent()
                val initial = assertIs<CacheRead.Hit<List<LibrarySummary>>>(emissions.last())
                assertEquals("Movies", initial.value.single().name)
                assertEquals("https://example.test/lib-1/v1", initial.value.single().images.single().url)

                val beforeCount = emissions.size
                repeat(UNRELATED_WRITES) { index ->
                    fixture.cache.transaction {
                        // Unrelated CachedMediaImage write (e.g. a media item poster).
                        fixture.cache.cachedMediaImageQueries.insertOrReplace(
                            server_id = SCOPE.serverId.value,
                            user_id = SCOPE.userId.value,
                            owner_kind = CachedImageOwnerKind.Media.name,
                            owner_id = "unrelated-media-$index",
                            source_key = "browse-source",
                            source_kind = "Browse",
                            url = "https://example.test/unrelated-$index",
                            full_size_url = "https://example.test/unrelated-$index-full",
                            kind = MediaImageKind.Primary.name,
                            cached_at_epoch_ms = 2_000L + index,
                        )
                    }
                    testScheduler.runCurrent()
                }
                fixture.cache.transaction {
                    fixture.seedLibrarySnapshot(
                        scope = SCOPE,
                        cacheKey = "libs-other",
                        libraryId = "lib-other",
                        name = "Other Library",
                        imageUrl = "https://example.test/lib-other/v1",
                        lastRefreshEpochMs = 3_000L,
                    )
                }
                testScheduler.runCurrent()

                // observeCachedLibraries has no trailing distinctUntilChanged, so each emission
                // directly reflects a readCachedLibraries remapping pass.
                val extraEmissions = emissions.size - beforeCount
                println(
                    "OBSERVER_DEDUP observer=observeCachedLibraries unrelated_writes=${UNRELATED_WRITES + 1} " +
                        "redundant_remaps_and_emissions=$extraEmissions",
                )
                assertEquals(0, extraEmissions, "Unrelated CachedMediaImage/CachedLibrary writes must not remap libraries")

                // Joined CachedMediaImage update for watched library still emits.
                fixture.cache.transaction {
                    fixture.cache.cachedMediaImageQueries.insertOrReplace(
                        server_id = SCOPE.serverId.value,
                        user_id = SCOPE.userId.value,
                        owner_kind = CachedImageOwnerKind.Library.name,
                        owner_id = "lib-1",
                        source_key = "libs-watched",
                        source_kind = "Libraries",
                        url = "https://example.test/lib-1/v2",
                        full_size_url = "https://example.test/lib-1/v2-full",
                        kind = MediaImageKind.Primary.name,
                        cached_at_epoch_ms = 4_000L,
                    )
                }
                testScheduler.runCurrent()
                assertEquals(
                    "https://example.test/lib-1/v2",
                    assertIs<CacheRead.Hit<List<LibrarySummary>>>(emissions.last()).value.single().images.single().url,
                )

                // Watched CachedLibrary update still emits.
                fixture.cache.transaction {
                    fixture.seedLibrarySnapshot(
                        scope = SCOPE,
                        cacheKey = "libs-watched",
                        libraryId = "lib-1",
                        name = "Movies Updated",
                        imageUrl = "https://example.test/lib-1/v2",
                        lastRefreshEpochMs = 5_000L,
                    )
                }
                testScheduler.runCurrent()
                assertEquals(
                    "Movies Updated",
                    assertIs<CacheRead.Hit<List<LibrarySummary>>>(emissions.last()).value.single().name,
                )

                // Deletion still emits CacheRead.Miss.
                fixture.cache.transaction {
                    fixture.cache.cachedLibraryQueries.deleteByCacheKey("libs-watched", SCOPE.serverId.value, SCOPE.userId.value)
                    fixture.cache.cacheMetadataQueries.deleteByUser(SCOPE.serverId.value, SCOPE.userId.value)
                }
                testScheduler.runCurrent()
                assertEquals(CacheRead.Miss, emissions.last())
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    private suspend inline fun withFixture(
        storageContext: kotlin.coroutines.CoroutineContext,
        block: (Fixture) -> Unit,
    ) {
        val directory: Path = Files.createTempDirectory("observer-row-dedup-")
        var rawDriver: SqlDriver? = null
        try {
            rawDriver = createDesktopCacheDriver(directory.toString(), silentLogger())
            val measuringDriver = MeasuringDriver(rawDriver)
            val cache = YanamixCache(measuringDriver)
            val lifecycle = SqlCacheLifecycle(cache)
            val snapshots = MediaCacheSnapshots(lifecycle, storageContext)
            val pendingStore = PendingOperationStore(cache, { 20_000L })
            block(Fixture(cache, snapshots, pendingStore, measuringDriver))
        } finally {
            rawDriver?.close()
            Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }
    }

    private class Fixture(
        val cache: YanamixCache,
        val snapshots: MediaCacheSnapshots,
        val pendingOperationStore: PendingOperationStore,
        val driver: MeasuringDriver,
    ) {
        fun seedUserState(
            scope: CacheScope,
            mediaId: String,
            status: WatchStatus,
            isFavorite: Boolean = false,
        ) {
            cache.cachedMediaUserStateQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = mediaId,
                watched_status = status.name,
                playback_position_ms = null,
                playback_duration_ms = null,
                last_played_epoch_ms = null,
                is_favorite = if (isFavorite) 1L else 0L,
                unplayed_item_count = null,
                cached_at_epoch_ms = 1_000L,
            )
        }

        fun seedMovieDetail(
            scope: CacheScope,
            movieId: String,
            title: String,
            cachedAtEpochMs: Long,
            includeUserState: Boolean = true,
        ) {
            val detail = MediaDetail(
                ref = MediaRef(scope.serverId, MediaId(movieId)),
                title = title,
                type = MediaType.Movie,
                libraryId = LIBRARY_ID,
                overview = "Overview for $movieId",
                watchedState = WatchedState(scope.serverId, scope.userId, MediaId(movieId), WatchStatus.Unwatched),
                isFavorite = false,
            )
            cache.cachedMediaDetailQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = movieId,
                payload = cachedMediaJson.encodeToString(detail.toPayload()),
                payload_version = CachedMediaDetailPayload.VERSION,
                cached_at_epoch_ms = cachedAtEpochMs,
            )
            if (includeUserState) {
                seedUserState(scope, movieId, WatchStatus.Unwatched, isFavorite = false)
            }
        }

        fun seedPersonDetail(
            scope: CacheScope,
            personId: String,
            name: String,
            movieId: String,
            cachedAtEpochMs: Long,
            includeUserState: Boolean = true,
        ) {
            val movie = MediaItem(
                ref = MediaRef(scope.serverId, MediaId(movieId)),
                title = "Movie $movieId",
                type = MediaType.Movie,
                libraryId = LIBRARY_ID,
                isFavorite = false,
            )
            val detail = PersonDetail(
                ref = PersonRef(scope.serverId, PersonId(personId), name),
                name = name,
                overview = "Bio for $name",
                movies = listOf(movie),
            )
            cache.cachedPersonDetailQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                person_id = personId,
                payload = cachedMediaJson.encodeToString(detail.toPayload()),
                payload_version = CachedPersonDetailPayload.VERSION,
                cached_at_epoch_ms = cachedAtEpochMs,
            )
            if (includeUserState) {
                seedUserState(scope, movieId, WatchStatus.Unwatched, isFavorite = false)
            }
        }

        fun seedMediaItemRowOnly(scope: CacheScope, mediaId: String, title: String) {
            cache.cachedMediaItemQueries.insertOrReplaceProjected(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                media_id = mediaId,
                title = title,
                type = MediaType.Movie.name,
                library_id = LIBRARY_ID.value,
                overview = "Overview $mediaId",
                runtime_ms = 3_600_000L,
                production_year = 2024L,
                production_end_year = null,
                episode_count = null,
                community_rating = 8.0,
                genres = null,
                content_rating = null,
                tags = null,
                series_id = null,
                series_title = null,
                season_number = null,
                episode_number = null,
                aggregate_version = CachedMediaAggregateVersion,
                projected_commit_id = 1L,
                cached_at_epoch_ms = 1_000L,
            )
        }

        fun seedMediaSummaryItem(scope: CacheScope, mediaId: String, title: String) {
            seedMediaItemRowOnly(scope, mediaId, title)
            cache.cachedMediaImageQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                owner_kind = CachedImageOwnerKind.Media.name,
                owner_id = mediaId,
                source_key = "summary-source",
                source_kind = "Browse",
                url = "https://example.test/$mediaId/primary",
                full_size_url = "https://example.test/$mediaId/primary-full",
                kind = MediaImageKind.Primary.name,
                cached_at_epoch_ms = 1_000L,
            )
            seedUserState(scope, mediaId, WatchStatus.Unwatched, isFavorite = false)
        }

        fun seedPersonList(scope: CacheScope, cacheKey: String, personIds: List<String>, cachedAtEpochMs: Long) {
            val people = personIds.map { id ->
                PersonSearchItem(
                    ref = PersonRef(scope.serverId, PersonId(id), "Name $id"),
                    name = "Name $id",
                    overview = "Bio $id",
                    images = listOf(MediaImage("https://example.test/$id.jpg", kind = MediaImageKind.Primary)),
                )
            }
            cache.cachedPersonListQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                cache_key = cacheKey,
                payload = cachedMediaJson.encodeToString(people.toPersonListPayload()),
                payload_version = CachedPersonListPayload.VERSION,
                cached_at_epoch_ms = cachedAtEpochMs,
            )
        }

        fun seedLibrarySnapshot(
            scope: CacheScope,
            cacheKey: String,
            libraryId: String,
            name: String,
            imageUrl: String,
            lastRefreshEpochMs: Long,
        ) {
            cache.cacheMetadataQueries.upsert(
                cache_key = cacheKey,
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                family_key = "libraries",
                last_refresh_epoch_ms = lastRefreshEpochMs,
            )
            cache.cachedLibraryQueries.insertOrReplace(
                cache_key = cacheKey,
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                library_id = libraryId,
                name = name,
                supported_types = MediaType.Movie.name,
                cached_at_epoch_ms = lastRefreshEpochMs,
            )
            cache.cachedMediaImageQueries.insertOrReplace(
                server_id = scope.serverId.value,
                user_id = scope.userId.value,
                owner_kind = CachedImageOwnerKind.Library.name,
                owner_id = libraryId,
                source_key = cacheKey,
                source_kind = "Libraries",
                url = imageUrl,
                full_size_url = "$imageUrl-full",
                kind = MediaImageKind.Primary.name,
                cached_at_epoch_ms = lastRefreshEpochMs,
            )
        }
    }

    private class MeasuringDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        val selectSqls = CopyOnWriteArrayList<String>()
        val listenerAdds = AtomicInteger(0)
        val listenerRemoves = AtomicInteger(0)

        fun reset() {
            selectSqls.clear()
            listenerAdds.set(0)
            listenerRemoves.set(0)
        }

        fun countSelects(predicate: (String) -> Boolean): Int = selectSqls.count(predicate)

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            val trimmed = sql.trimStart()
            if (trimmed.startsWith("SELECT", ignoreCase = true) || trimmed.startsWith("WITH", ignoreCase = true)) {
                selectSqls += sql
            }
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }

        override fun addListener(vararg queryKeys: String, listener: Query.Listener) {
            listenerAdds.incrementAndGet()
            delegate.addListener(*queryKeys, listener = listener)
        }

        override fun removeListener(vararg queryKeys: String, listener: Query.Listener) {
            listenerRemoves.incrementAndGet()
            delegate.removeListener(*queryKeys, listener = listener)
        }
    }

    private fun silentLogger(): AppLogger =
        Proxy.newProxyInstance(AppLogger::class.java.classLoader, arrayOf(AppLogger::class.java)) { _, _, _ -> null } as AppLogger

    private companion object {
        val SCOPE = CacheScope(ServerId("server-dedup"), UserId("user-dedup"))
        val LIBRARY_ID = LibraryId("lib-1")
        const val UNRELATED_WRITES = 5
    }
}
