package me.paxton.yanamix.appshell.diagnostics

import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.map
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.DomainError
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
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

/** No user profile, credentials or server; the UI and Holder consume real query-shaped flows. */
internal class LibraryInteractionFixture(distinctImages: Boolean = false) : AutoCloseable {
    val serverId = ServerId("startup-replay-server")
    val server = ServerProfile(serverId, "回放服务器", "https://replay.invalid", loggedIn = true)
    val imageDirectory: Path = Files.createTempDirectory("yanamix-library-interaction-")
    // Declared synthetic fixture dimensions; not claimed to match the user's actual images.
    val imageFile: Path = imageDirectory.resolve("synthetic-backdrop.png").also { path ->
        val image = BufferedImage(960, 540, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until image.height) for (x in 0 until image.width) {
            image.setRGB(x, y, ((x * 255 / image.width) shl 16) or ((y * 255 / image.height) shl 8) or 0x60)
        }
        check(ImageIO.write(image, "png", path.toFile()))
    }
    // The optional load case gives the existing 45 rail + 2 history items distinct cache identities.
    // Pixel dimensions stay explicit and synthetic; this is not the user's image distribution.
    private val distinctImageFiles = if (distinctImages) ((0 until 45).toList() + listOf(100, 101)).associateWith { index ->
        imageDirectory.resolve("synthetic-$index.png").also { path ->
            val image = BufferedImage(960, 540, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until image.height) for (x in 0 until image.width) {
                image.setRGB(x, y, (((x * 255 / image.width + index * 17) % 256) shl 16) or
                    (((y * 255 / image.height + index * 29) % 256) shl 8) or ((index * 31) % 256))
            }
            check(ImageIO.write(image, "png", path.toFile()))
        }
    } else emptyMap()
    val libraries = List(3) { index ->
        LibrarySummary(LibraryId("replay-library-$index"), serverId, "回放分区 $index")
    }
    private fun item(index: Int, library: LibraryId, type: MediaType = MediaType.Movie) = MediaItem(
        ref = MediaRef(serverId, MediaId("replay-media-$index")),
        title = "回放影片 $index",
        type = type,
        libraryId = library,
        productionYear = 2020 + index % 5,
        genres = listOf("动作", "科幻"),
        communityRating = 7.0 + index % 3 / 10.0,
        images = listOf(MediaImage(url = (distinctImageFiles[index] ?: imageFile).toUri().toString(), kind = MediaImageKind.Backdrop)),
    )
    val sections = libraries.mapIndexed { section, library ->
        List(15) { index -> item(section * 15 + index, library.id) }
    }
    // Episode is present so a Movie-only fake cannot silently pass the real continuing query.
    val continuing = listOf(item(100, libraries[0].id), item(101, libraries[1].id, MediaType.Episode))
    val repository = ReplayRepository()
    val preferences = ReplayPreferences()
    val bus = object : DataChangeBus {
        private val source = MutableSharedFlow<DataChangeEvent>()
        override val events: SharedFlow<DataChangeEvent> = source
        override fun emit(event: DataChangeEvent) { check(source.tryEmit(event)) }
    }

    fun releaseInitialData() {
        repository.history.value = resource(continuing, 1_000)
        repository.browse.values.forEachIndexed { index, flow -> flow.value = resource(sections[index], 1_000) }
    }

    fun emitUpdatedSection(): String {
        val title = "回放更新影片"
        val updated = sections[0].mapIndexed { i, item -> if (i == 0) item.copy(title = title) else item }
        repository.browse.getValue(libraries[0].id).value = resource(updated, 2_000)
        return title
    }

    fun emitMetadataFailure() {
        val current = repository.browse.getValue(libraries[0].id)
        current.value = current.value.copy(isRevalidating = false, lastFailure = DomainError.NetworkFailure("回放网络失败"))
    }

    fun beginMetadataRevalidation() {
        val current = repository.browse.getValue(libraries[0].id)
        current.value = current.value.copy(isRevalidating = true)
    }

    fun clearMetadataFailure() {
        val current = repository.browse.getValue(libraries[0].id)
        current.value = current.value.copy(lastFailure = null, isRevalidating = false, lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(3_000))
    }

    inner class ReplayRepository : MediaRepository {
        val libraryFlow = MutableStateFlow(resource(libraries, 1_000))
        val history = MutableStateFlow<Resource<List<MediaItem>>>(pending())
        val browse = libraries.associate { it.id to MutableStateFlow<Resource<List<MediaItem>>>(pending()) }
        val queries = ConcurrentLinkedQueue<MediaQuery>()
        val collectionStarts = AtomicInteger()
        val activeCollectors = AtomicInteger()

        private fun <T> observed(source: Flow<Resource<T>>): Flow<Resource<T>> = kotlinx.coroutines.flow.flow {
            collectionStarts.incrementAndGet()
            activeCollectors.incrementAndGet()
            try { source.collect { emit(it) } } finally { activeCollectors.decrementAndGet() }
        }

        override fun observeLibraries(query: LibraryQuery) = observed(libraryFlow)
        override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> {
            queries += query
            return observed(history.map { r -> r.copy(value = r.value?.filter { it.type in query.mediaTypes }) })
        }
        override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> {
            queries += query
            return observed(browse.getValue(requireNotNull(query.libraryId)).map { r ->
                r.copy(value = r.value?.filter { it.type in query.mediaTypes })
            })
        }
        override suspend fun libraries(query: LibraryQuery) = DomainResult.Success(libraries)
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = error("Unexpected genres request")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("Unexpected search request")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("Unexpected detail request")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = error("Unexpected person request")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("Unexpected mutation")
    }

    class ReplayPreferences : LibraryCategoryPreferenceRepository {
        var value = LibraryCategoryPreference.Empty
        val writes = AtomicInteger()
        override suspend fun get(serverId: ServerId) = DomainResult.Success(value)
        override suspend fun set(serverId: ServerId, preference: LibraryCategoryPreference): DomainResult<Unit> {
            value = preference
            writes.incrementAndGet()
            return DomainResult.Success(Unit)
        }
    }

    override fun close() {
        check(repository.activeCollectors.get() == 0) { "Holder collectors must finish before fixture cleanup" }
        distinctImageFiles.values.forEach(Files::delete)
        Files.delete(imageFile)
        Files.delete(imageDirectory)
    }

    private fun <T> resource(value: T, timestamp: Long) = Resource(
        value = value, origin = Resource.Origin.Cache,
        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(timestamp), isRevalidating = false, lastFailure = null,
    )
    private fun <T> pending(): Resource<T> = Resource(value = null, origin = Resource.Origin.None, lastLoadedAt = null, isRevalidating = true, lastFailure = null)
}
