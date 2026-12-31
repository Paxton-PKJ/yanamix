package me.paxton.yanamix.videoplayer.backend.mediamp

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.MpvOption
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerVolumeState
import me.paxton.yanamix.videoplayer.api.PlayerVolumeSupport
import me.paxton.yanamix.videoplayer.api.extractMpvOptionsForBackend
import org.openani.mediamp.InternalForInheritanceMediampApi
import org.openani.mediamp.MediaStatus
import org.openani.mediamp.MediampPlayer
import org.openani.mediamp.PlaybackEvent
import org.openani.mediamp.PlaybackState
import org.openani.mediamp.PlayerState as MediampState
import org.openani.mediamp.features.PlayerFeatures
import org.openani.mediamp.features.buildPlayerFeatures
import org.openani.mediamp.metadata.MediaProperties
import org.openani.mediamp.source.MediaData

class DesktopMediampVolumeSupportTest {

    @Test(timeout = 20_000)
    fun readsInitialStateClampsVolumeAndUpdatesHandleProperties() = runBlocking {
        val fake = VolumeFakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(
            mediamp = fake,
            capabilities = mediampWindowsCapabilities(),
            initialVolumeState = PlayerVolumeState(volumePercent = 42, isMuted = true),
        )
        try {
            val support = assertIs<PlayerVolumeSupport>(player)
            assertEquals(PlayerVolumeState(volumePercent = 42, isMuted = true), support.volumeState.value)

            assertIs<PlayerResult.Success<Unit>>(support.setVolumePercent(150))
            assertEquals("100", fake.fakeHandle.properties["volume"])
            assertEquals(PlayerVolumeState(volumePercent = 100, isMuted = true), support.volumeState.value)

            assertIs<PlayerResult.Success<Unit>>(support.setVolumePercent(-20))
            assertEquals("0", fake.fakeHandle.properties["volume"])
            assertEquals(PlayerVolumeState(volumePercent = 0, isMuted = true), support.volumeState.value)

            assertIs<PlayerResult.Success<Unit>>(support.setMuted(false))
            assertEquals("no", fake.fakeHandle.properties["mute"])
            assertEquals(PlayerVolumeState(volumePercent = 0, isMuted = false), support.volumeState.value)
        } finally {
            player.release()
            fake.shutdown()
        }
    }

    @Test(timeout = 20_000)
    fun propertyFailureIsActionLevelDoesNotEnterErrorAndPropagatesCancellation() = runBlocking {
        val fake = VolumeFakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(
            mediamp = fake,
            capabilities = mediampWindowsCapabilities(),
            initialVolumeState = PlayerVolumeState(volumePercent = 75, isMuted = false),
        )
        val collectedEvents = CopyOnWriteArrayList<PlayerEvent>()
        val eventJob = launch {
            player.events.collect { collectedEvents += it }
        }
        try {
            fake.fakeHandle.onSetProperty = { name, _ ->
                if (name == "volume") false else throw IllegalStateException("mute failed")
            }

            val volumeFailure = assertIs<PlayerResult.Failure>(player.setVolumePercent(30))
            assertIs<PlayerError.BackendFailure>(volumeFailure.error)
            assertEquals(75, player.volumeState.value.volumePercent)
            assertEquals(PlayerState.Idle, player.state.value)

            val muteFailure = assertIs<PlayerResult.Failure>(player.setMuted(true))
            assertIs<PlayerError.BackendFailure>(muteFailure.error)
            assertFalse(player.volumeState.value.isMuted)
            assertEquals(PlayerState.Idle, player.state.value)
            assertTrue(collectedEvents.none { it is PlayerEvent.ErrorOccurred })

            val cancellation = CancellationException("cancelled volume write")
            fake.fakeHandle.onSetProperty = { _, _ -> throw cancellation }
            val thrown = assertFailsWith<CancellationException> {
                player.setVolumePercent(50)
            }
            assertEquals(cancellation.message, thrown.message)
        } finally {
            fake.fakeHandle.onSetProperty = null
            eventJob.cancel()
            player.release()
            fake.shutdown()
        }
    }

    @Test(timeout = 20_000)
    fun concurrentVolumeAndMuteUpdatesDuringSuspendedLoadNeverBlockOnCommandMutex() = runBlocking {
        val fake = VolumeFakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        val loadEntered = CompletableDeferred<Unit>()
        val releaseLoad = CompletableDeferred<Unit>()
        fake.onSetMediaData = { _, _, _ ->
            loadEntered.complete(Unit)
            releaseLoad.await()
        }
        val loadJob = launch {
            player.load(sampleMedia(), null)
        }
        try {
            withTimeout(5_000) { loadEntered.await() }
            assertIs<PlayerResult.Success<Unit>>(withTimeout(2_000) { player.setVolumePercent(35) })
            assertIs<PlayerResult.Success<Unit>>(withTimeout(2_000) { player.setMuted(true) })
            assertEquals(PlayerVolumeState(volumePercent = 35, isMuted = true), player.volumeState.value)
            assertEquals("35", fake.fakeHandle.properties["volume"])
            assertEquals("yes", fake.fakeHandle.properties["mute"])
        } finally {
            releaseLoad.complete(Unit)
            loadJob.cancel()
            player.release()
            fake.shutdown()
        }
    }

    @Test(timeout = 20_000)
    fun releaseGatePreventsPostReleaseHandleWritesAndReturnsInvalidState() = runBlocking {
        val fake = VolumeFakeMediampPlayer()
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        val closed = AtomicBoolean(false)
        val postCloseWrites = CopyOnWriteArrayList<Pair<String, String>>()
        fake.onClose = { closed.set(true) }
        fake.fakeHandle.onSetProperty = { name, value ->
            if (closed.get()) {
                postCloseWrites += name to value
            }
            true
        }

        try {
            val writers = List(4) { worker ->
                launch {
                    repeat(50) { step ->
                        player.setVolumePercent((worker * 10 + step) % 101)
                        player.setMuted(step % 2 == 0)
                    }
                }
            }
            assertIs<PlayerResult.Success<Unit>>(withTimeout(5_000) { player.release() })
            writers.forEach { it.join() }

            assertTrue(postCloseWrites.isEmpty(), "release gate must prevent any handle write after close()")

            val volAfterRelease = assertIs<PlayerResult.Failure>(player.setVolumePercent(50))
            assertIs<PlayerError.InvalidState>(volAfterRelease.error)
            val muteAfterRelease = assertIs<PlayerResult.Failure>(player.setMuted(true))
            assertIs<PlayerError.InvalidState>(muteAfterRelease.error)
            assertTrue(postCloseWrites.isEmpty())
        } finally {
            fake.shutdown()
        }
    }

    @Test
    fun initialVolumeMpvOptionsAppliesSavedValuesUnlessCustomOptionsOverride() {
        val saved = PlayerVolumeState(volumePercent = 65, isMuted = true)

        assertEquals(
            listOf(MpvOption("volume", "65"), MpvOption("mute", "yes")),
            initialVolumeMpvOptions(saved, extractMpvOptionsForBackend("hwdec=auto-safe")),
        )
        assertEquals(
            listOf(MpvOption("mute", "yes")),
            initialVolumeMpvOptions(saved, extractMpvOptionsForBackend("volume=42")),
        )
        assertEquals(
            listOf(MpvOption("volume", "65")),
            initialVolumeMpvOptions(saved, extractMpvOptionsForBackend("mute=no")),
        )
        assertEquals(
            emptyList(),
            initialVolumeMpvOptions(saved, extractMpvOptionsForBackend("volume=42\nmute=no")),
        )
        assertEquals(
            emptyList(),
            initialVolumeMpvOptions(null, emptyList()),
        )
    }

    private fun sampleMedia(): PlayerMedia = PlayerMedia(
        id = "ep-vol",
        title = "Episode Volume",
        sources = listOf(PlayerMediaSource(id = "s1", uri = "https://example.com/video.mkv")),
    )
}

private class VolumeFakeMpvHandle(
    initialProperties: Map<String, String> = emptyMap(),
) : DesktopMpvHandle {
    val properties = ConcurrentHashMap(initialProperties)

    @Volatile
    var onSetProperty: ((String, String) -> Boolean)? = null

    override fun getPropertyString(name: String): String? = properties[name]

    override fun setPropertyString(name: String, value: String): Boolean {
        val accepted = onSetProperty?.invoke(name, value) ?: true
        if (accepted) {
            properties[name] = value
        }
        return accepted
    }

    override fun command(vararg args: String): Boolean = true
}

@OptIn(InternalForInheritanceMediampApi::class)
private class VolumeFakeMediampPlayer(
    initialProperties: Map<String, String> = emptyMap(),
) : MediampPlayer {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "volume-fake-mediamp-${System.nanoTime()}").apply { isDaemon = true }
    }
    override val mainDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    val fakeHandle = VolumeFakeMpvHandle(initialProperties)
    override val impl: Any get() = fakeHandle

    override val state: StateFlow<MediampState> =
        MutableStateFlow(MediampState(MediaStatus.Idle, playWhenReady = false, isBuffering = false)).asStateFlow()
    override val events: SharedFlow<PlaybackEvent> = MutableSharedFlow<PlaybackEvent>(extraBufferCapacity = 8).asSharedFlow()
    override val mediaData: StateFlow<MediaData?> = MutableStateFlow<MediaData?>(null).asStateFlow()
    override val mediaProperties: StateFlow<MediaProperties?> = MutableStateFlow<MediaProperties?>(null).asStateFlow()
    override val currentPositionMillis: StateFlow<Long> = MutableStateFlow(0L).asStateFlow()
    override val playbackProgress: Flow<Float> = emptyFlow()
    override val features: PlayerFeatures = buildPlayerFeatures {}

    @Suppress("DEPRECATION")
    @Deprecated("Legacy state")
    override val playbackState: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.CREATED)

    @Volatile
    var onSetMediaData: suspend (MediaData, Boolean, Long) -> Unit = { _, _, _ -> Unit }

    @Volatile
    var onClose: () -> Unit = {}

    override suspend fun setMediaData(data: MediaData, playWhenReady: Boolean, startPositionMillis: Long) {
        onSetMediaData(data, playWhenReady, startPositionMillis)
    }

    override fun play() = Unit
    override fun pause() = Unit
    override fun stopPlayback() = Unit
    override fun seekTo(positionMillis: Long) = Unit
    override fun close() {
        onClose()
    }

    fun shutdown() {
        executor.shutdownNow()
    }
}
