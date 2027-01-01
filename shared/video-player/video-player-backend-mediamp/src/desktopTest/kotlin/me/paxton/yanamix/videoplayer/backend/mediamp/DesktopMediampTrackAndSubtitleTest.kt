package me.paxton.yanamix.videoplayer.backend.mediamp

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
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
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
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

class DesktopMediampTrackAndSubtitleTest {

    @Test
    fun preloadedExternalSubtitlesSwitchBySidWithoutDuplicateSubAdd() = runBlocking {
        val fake = TrackTestMediampPlayer()
        // Simulate 1 embedded subtitle (sid=1) already present in mpv track-list.
        fake.mpv.seedTracks(
            MpvFakeTrack(type = "video", id = "1"),
            MpvFakeTrack(type = "audio", id = "1"),
            MpvFakeTrack(type = "sub", id = "1"),
        )
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        val firstFrameReceived = CompletableDeferred<Unit>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            player.events.collect { event ->
                if (event is PlayerEvent.FirstFrameRendered) {
                    firstFrameReceived.complete(Unit)
                }
            }
        }
        try {
            val embeddedSub = PlayerSubtitleTrack(id = "4", language = "chi")
            val ext1 = PlayerSubtitleTrack(
                id = "ext-1",
                language = "eng",
                displayName = "English",
                url = "https://example.test/ext1.ass",
                isExternal = true,
            )
            val ext2 = PlayerSubtitleTrack(
                id = "ext-2",
                language = "jpn",
                displayName = "Japanese",
                url = "https://example.test/ext2.srt",
                isExternal = false, // Classified as external via url != null
            )
            val source = PlayerMediaSource(
                id = "s1",
                uri = "https://example.test/video.mkv",
                tracks = PlayerTracks(subtitles = listOf(embeddedSub, ext1)),
                selectedTracks = SelectedTrackState(sourceId = "s1", subtitleTrackId = "ext-1"),
            )
            val media = PlayerMedia(
                id = "m1",
                duration = 120.seconds,
                sources = listOf(source),
                tracks = PlayerTracks(subtitles = listOf(ext2)),
            )

            assertIs<PlayerResult.Success<Unit>>(player.load(media, startPosition = null))

            // Trigger first position tick -> emits FirstFrameRendered then preloads ext-1 (sid=2) and ext-2 (sid=3).
            fake.positionFlow.value = 100L
            withTimeout(5_000) { firstFrameReceived.await() }
            withTimeout(5_000) {
                while (fake.mpv.subAddCommands().size < 2) {
                    delay(10)
                }
            }
            // Wait briefly for sid recording to complete after the second sub-add.
            delay(50)

            assertEquals(2, fake.mpv.subAddCommands().size, "Preload should run sub-add once per external subtitle")
            fake.mpv.setPropertyCalls.clear()

            // Switch to ext-2 -> must set sid=3 directly without calling sub-add again.
            assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack("ext-2"))
            assertEquals(2, fake.mpv.subAddCommands().size, "Selecting preloaded ext-2 must not re-run sub-add")
            assertEquals(listOf("sid" to "3"), fake.mpv.setPropertyCalls.filter { it.first == "sid" })

            // Turn subtitles off, then switch back to ext-1 and ext-2 -> zero new sub-add calls.
            assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack(null))
            assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack("ext-1"))
            assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack("ext-2"))
            assertEquals(2, fake.mpv.subAddCommands().size, "Toggling away and back must not duplicate sub-add")
            assertEquals(
                listOf("sid" to "3", "sid" to "no", "sid" to "2", "sid" to "3"),
                fake.mpv.setPropertyCalls.filter { it.first == "sid" },
            )
        } finally {
            collector.cancel()
            player.release()
            fake.shutdown()
        }
    }

    @Test
    fun onDemandExternalSubtitleFallbackRecordsSidForSubsequentSelections() = runBlocking {
        val fake = TrackTestMediampPlayer()
        fake.mpv.seedTracks(
            MpvFakeTrack(type = "video", id = "1"),
            MpvFakeTrack(type = "audio", id = "1"),
        )
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        try {
            val ext1 = PlayerSubtitleTrack(
                id = "ext-1",
                language = "eng",
                url = "https://example.test/ext1.srt",
                isExternal = true,
            )
            val source = PlayerMediaSource(
                id = "s1",
                uri = "https://example.test/video.mkv",
                tracks = PlayerTracks(subtitles = listOf(ext1)),
            )
            val media = PlayerMedia(id = "m1", duration = 60.seconds, sources = listOf(source))

            assertIs<PlayerResult.Success<Unit>>(player.load(media, startPosition = null))

            // Select external subtitle before first-frame preload has run: falls back to sub-add and records sid=1.
            assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack("ext-1"))
            assertEquals(1, fake.mpv.subAddCommands().size)

            fake.mpv.setPropertyCalls.clear()
            assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack(null))
            assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack("ext-1"))

            assertEquals(1, fake.mpv.subAddCommands().size, "Second selection must reuse recorded sid")
            assertEquals(
                listOf("sid" to "no", "sid" to "1"),
                fake.mpv.setPropertyCalls.filter { it.first == "sid" },
            )
        } finally {
            player.release()
            fake.shutdown()
        }
    }

    @Test
    fun transcodedSingleGroupRejectsNonNegotiatedVideoAndAudioSwitches() = runBlocking {
        val fake = TrackTestMediampPlayer()
        fake.mpv.seedTracks(
            MpvFakeTrack(type = "video", id = "1"),
            MpvFakeTrack(type = "audio", id = "1"),
        )
        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        try {
            val source = PlayerMediaSource(
                id = "s1",
                uri = "https://example.test/transcoded.m3u8",
                delivery = PlayerMediaDelivery.Transcoded,
                tracks = PlayerTracks(
                    video = listOf(PlayerVideoTrack("0"), PlayerVideoTrack("1")),
                    audio = listOf(PlayerAudioTrack("2"), PlayerAudioTrack("17")),
                ),
                selectedTracks = SelectedTrackState(sourceId = "s1", videoTrackId = "1", audioTrackId = "17"),
            )
            val media = PlayerMedia(id = "m1", duration = 60.seconds, sources = listOf(source))
            assertIs<PlayerResult.Success<Unit>>(player.load(media, startPosition = null))
            fake.mpv.setPropertyCalls.clear()

            // Non-negotiated switches are rejected with UnsupportedOperation without touching mpv.
            val audioReject = assertIs<PlayerResult.Failure>(player.selectAudioTrack("2"))
            assertIs<PlayerError.UnsupportedOperation>(audioReject.error)
            val videoReject = assertIs<PlayerResult.Failure>(player.selectVideoTrack("0"))
            assertIs<PlayerError.UnsupportedOperation>(videoReject.error)
            assertTrue(fake.mpv.setPropertyCalls.isEmpty(), "Rejected transcoded switches must not write aid/vid")

            // Re-selecting the negotiated tracks succeeds and targets the single native track ("1").
            assertIs<PlayerResult.Success<Unit>>(player.selectAudioTrack("17"))
            assertIs<PlayerResult.Success<Unit>>(player.selectVideoTrack("1"))
            assertEquals(listOf("aid" to "1", "vid" to "1"), fake.mpv.setPropertyCalls)
        } finally {
            player.release()
            fake.shutdown()
        }
    }

    @Test
    fun firstFrameRenderedIsEmittedBeforeExternalSubtitleSubAddRuns() = runBlocking {
        val fake = TrackTestMediampPlayer()
        val subAddStarted = CompletableDeferred<Unit>()
        val firstFrameSeenBeforeSubAdd = CompletableDeferred<Boolean>()
        val firstFrameFlag = AtomicInteger(0)

        fake.mpv.onSubAdd = {
            subAddStarted.complete(Unit)
            firstFrameSeenBeforeSubAdd.complete(firstFrameFlag.get() > 0)
        }

        val player = DesktopMediampMediaPlayer(fake, mediampWindowsCapabilities())
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            player.events.collect { event ->
                if (event is PlayerEvent.FirstFrameRendered) {
                    firstFrameFlag.incrementAndGet()
                }
            }
        }
        try {
            val ext = PlayerSubtitleTrack(
                id = "ext-1",
                url = "https://example.test/ext1.ass",
                isExternal = true,
            )
            val source = PlayerMediaSource(
                id = "s1",
                uri = "https://example.test/video.mkv",
                tracks = PlayerTracks(subtitles = listOf(ext)),
            )
            val media = PlayerMedia(id = "m1", duration = 60.seconds, sources = listOf(source))

            assertIs<PlayerResult.Success<Unit>>(player.load(media, startPosition = null))
            fake.positionFlow.value = 200L

            withTimeout(5_000) { subAddStarted.await() }
            assertTrue(
                withTimeout(5_000) { firstFrameSeenBeforeSubAdd.await() },
                "FirstFrameRendered must be emitted before sub-add executes",
            )
        } finally {
            collector.cancel()
            player.release()
            fake.shutdown()
        }
    }
}

private data class MpvFakeTrack(
    val type: String,
    val id: String,
)

private class TrackTestMpvHandle : DesktopMpvHandle {
    private val tracks = CopyOnWriteArrayList<MpvFakeTrack>()
    val properties = ConcurrentHashMap<String, String>()
    val setPropertyCalls = CopyOnWriteArrayList<Pair<String, String>>()
    val commandCalls = CopyOnWriteArrayList<List<String>>()

    @Volatile
    var onSubAdd: (() -> Unit)? = null

    fun seedTracks(vararg seeded: MpvFakeTrack) {
        tracks.clear()
        tracks.addAll(seeded)
    }

    fun subAddCommands(): List<List<String>> = commandCalls.filter { it.firstOrNull() == "sub-add" }

    override fun getPropertyString(name: String): String? {
        if (name == "track-list/count") return tracks.size.toString()
        if (name.startsWith("track-list/")) {
            val parts = name.split("/")
            val index = parts.getOrNull(1)?.toIntOrNull()
            val field = parts.getOrNull(2)
            if (index != null && index in tracks.indices) {
                val track = tracks[index]
                return when (field) {
                    "type" -> track.type
                    "id" -> track.id
                    else -> null
                }
            }
        }
        return properties[name]
    }

    override fun setPropertyString(name: String, value: String): Boolean {
        setPropertyCalls.add(name to value)
        properties[name] = value
        return true
    }

    override fun command(vararg args: String): Boolean {
        val list = args.toList()
        commandCalls.add(list)
        if (list.firstOrNull() == "sub-add") {
            onSubAdd?.invoke()
            val nextSubId = (tracks.filter { it.type == "sub" }.mapNotNull { it.id.toIntOrNull() }.maxOrNull() ?: 0) + 1
            tracks.add(MpvFakeTrack(type = "sub", id = nextSubId.toString()))
            if (list.getOrNull(2) == "select") {
                properties["sid"] = nextSubId.toString()
            }
        }
        return true
    }
}

@OptIn(InternalForInheritanceMediampApi::class)
private class TrackTestMediampPlayer : MediampPlayer {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "track-test-mediamp-machine").apply { isDaemon = true }
    }
    override val mainDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    val mpv = TrackTestMpvHandle()
    override val impl: Any get() = mpv

    val stateFlow = MutableStateFlow(MediampState(MediaStatus.Idle, playWhenReady = false, isBuffering = false))
    override val state: StateFlow<MediampState> = stateFlow.asStateFlow()

    val eventsFlow = MutableSharedFlow<PlaybackEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<PlaybackEvent> = eventsFlow.asSharedFlow()

    val mediaDataFlow = MutableStateFlow<MediaData?>(null)
    override val mediaData: StateFlow<MediaData?> = mediaDataFlow.asStateFlow()

    val mediaPropertiesFlow = MutableStateFlow<MediaProperties?>(null)
    override val mediaProperties: StateFlow<MediaProperties?> = mediaPropertiesFlow.asStateFlow()

    val positionFlow = MutableStateFlow(0L)
    override val currentPositionMillis: StateFlow<Long> = positionFlow.asStateFlow()

    override val playbackProgress: Flow<Float> = emptyFlow()
    override val features: PlayerFeatures = buildPlayerFeatures {}

    @Suppress("DEPRECATION")
    @Deprecated("Legacy state")
    override val playbackState: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.CREATED)

    override suspend fun setMediaData(data: MediaData, playWhenReady: Boolean, startPositionMillis: Long) {
        mediaDataFlow.value = data
        stateFlow.value = MediampState(MediaStatus.Ready, playWhenReady = playWhenReady, isBuffering = false)
    }

    override fun play() = Unit
    override fun pause() = Unit
    override fun stopPlayback() {
        stateFlow.value = MediampState(MediaStatus.Idle, playWhenReady = false, isBuffering = false)
    }
    override fun seekTo(positionMillis: Long) = Unit
    override fun close() = Unit

    fun shutdown() {
        executor.shutdownNow()
    }
}
