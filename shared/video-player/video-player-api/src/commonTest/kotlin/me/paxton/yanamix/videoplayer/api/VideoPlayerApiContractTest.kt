package me.paxton.yanamix.videoplayer.api

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class VideoPlayerApiContractTest {
    @Test
    fun factoryCreatesPlayerWithCapabilities() {
        val factory = FakeMediaPlayerFactory()
        val player = runSuspend { factory.createPlayer() }

        assertEquals(factory.capabilities, player.capabilities)
        assertEquals(PlayerState.Idle, player.state.value)
    }

    @Test
    fun playerStateTransitionsThroughLifecycle() {
        val player = FakeMediaPlayer()
        val media = fakeMedia()

        assertIs<PlayerResult.Success<Unit>>(runSuspend { player.load(media) })
        assertEquals(PlayerState.Ready, player.state.value)

        assertIs<PlayerResult.Success<Unit>>(runSuspend { player.play() })
        assertEquals(PlayerState.Playing, player.state.value)

        assertIs<PlayerResult.Success<Unit>>(runSuspend { player.pause() })
        assertEquals(PlayerState.Paused, player.state.value)

        assertIs<PlayerResult.Success<Unit>>(runSuspend { player.stop() })
        assertEquals(PlayerState.Stopped, player.state.value)

        assertIs<PlayerResult.Success<Unit>>(runSuspend { player.release() })
        assertEquals(PlayerState.Released, player.state.value)
    }

    @Test
    fun seekUpdatesPositionAndEmitsEvent() {
        val player = FakeMediaPlayer()
        runSuspend { player.load(fakeMedia()) }

        val result = runSuspend { player.seek(PlayerPosition(position = 30.seconds)) }

        assertIs<PlayerResult.Success<Unit>>(result)
        assertEquals(30.seconds, player.currentPosition.position)
        assertIs<PlayerEvent.PositionChanged>(player.emittedEvents.last())
    }

    @Test
    fun trackAndSourceSelectionEmitEvents() {
        val player = FakeMediaPlayer()
        runSuspend { player.load(fakeMedia()) }

        assertIs<PlayerResult.Success<Unit>>(runSuspend { player.selectAudioTrack("audio-1") })
        assertIs<PlayerEvent.TracksChanged>(player.emittedEvents.last())
        assertEquals("audio-1", player.selected.audioTrackId)

        assertIs<PlayerResult.Success<Unit>>(runSuspend { player.selectSubtitleTrack(null) })
        assertIs<PlayerEvent.TracksChanged>(player.emittedEvents.last())
        assertEquals(null, player.selected.subtitleTrackId)

        assertIs<PlayerResult.Success<Unit>>(runSuspend { player.selectVideoTrack("video-1") })
        assertIs<PlayerEvent.TracksChanged>(player.emittedEvents.last())
        assertEquals("video-1", player.selected.videoTrackId)

        assertIs<PlayerResult.Success<Unit>>(runSuspend { player.selectSource("source-1") })
        assertIs<PlayerEvent.SourceChanged>(player.emittedEvents.last())
        assertEquals("source-1", player.selected.sourceId)
    }

    @Test
    fun surfaceBindingReturnsHandleAndCanUnbind() {
        val player = FakeMediaPlayer()
        val bindResult = runSuspend {
            player.bindSurface(PlayerSurfaceRequest(FakePlayerSurface(), PlayerSurfaceSize(1920, 1080)))
        }

        assertIs<PlayerResult.Success<PlayerSurfaceHandle>>(bindResult)
        assertEquals(PlayerSurfaceHandle("surface-1"), bindResult.value)
        assertIs<PlayerEvent.SurfaceChanged>(player.emittedEvents.last())

        assertIs<PlayerResult.Success<Unit>>(runSuspend { player.unbindSurface(bindResult.value) })
        val event = assertIs<PlayerEvent.SurfaceChanged>(player.emittedEvents.last())
        assertEquals(null, event.handle)
    }

    @Test
    fun commandsBeforeLoadReturnInvalidStateFailure() {
        val player = FakeMediaPlayer()

        val playResult = runSuspend { player.play() }
        val seekResult = runSuspend { player.seek(PlayerPosition(10.seconds)) }

        assertIs<PlayerError.InvalidState>(assertIs<PlayerResult.Failure>(playResult).error)
        assertIs<PlayerError.InvalidState>(assertIs<PlayerResult.Failure>(seekResult).error)
    }

    @Test
    fun playerCommandModelCanRepresentSupportedCommands() {
        val media = fakeMedia()
        val surfaceRequest = PlayerSurfaceRequest(FakePlayerSurface())
        val commands = listOf(
            PlayerCommand.Load(media),
            PlayerCommand.Play,
            PlayerCommand.Pause,
            PlayerCommand.Stop,
            PlayerCommand.Seek(PlayerPosition(15.seconds)),
            PlayerCommand.SelectAudioTrack("audio-1"),
            PlayerCommand.SelectSubtitleTrack(null),
            PlayerCommand.SelectVideoTrack("video-1"),
            PlayerCommand.SelectSource("source-1"),
            PlayerCommand.SetPlaybackSpeed(PlaybackSpeed.Normal),
            PlayerCommand.BindSurface(surfaceRequest),
            PlayerCommand.UnbindSurface(PlayerSurfaceHandle("surface-1")),
            PlayerCommand.Release,
        )

        assertEquals(13, commands.size)
    }

    @Test
    fun mediaSourceCarriesRequiredHttpHeaders() {
        val source = fakeMedia().sources.single()

        assertEquals(mapOf("X-Test-Header" to "required"), source.requiredHttpHeaders)
    }

    @Test
    fun capabilitiesCanRepresentStageSixPlaybackProfile() {
        val capabilities = PlayerCapabilities(
            supportsSeek = true,
            supportsMultipleAudioTracks = true,
            supportsMultipleSubtitleTracks = true,
            supportsExternalSubtitles = true,
            supportsSourceSelection = true,
            supportsSurfaceBinding = true,
            playbackProfile = PlayerPlaybackProfile(
                containers = setOf(PlayerMediaContainer.Mkv, PlayerMediaContainer.Mp4, PlayerMediaContainer.MpegTs),
                video = PlayerVideoCapabilities(
                    decoders = setOf(PlayerVideoDecoder.H264, PlayerVideoDecoder.Hevc10Bit),
                    hardwareAcceleration = setOf(PlayerHardwareAcceleration.WindowsD3d11va),
                ),
                audio = PlayerAudioCapabilities(
                    decoders = setOf(
                        PlayerAudioCodec.Aac,
                        PlayerAudioCodec.Eac3,
                        PlayerAudioCodec.Dts,
                        PlayerAudioCodec.Flac,
                        PlayerAudioCodec.Opus,
                    ),
                    passthrough = emptySet(),
                ),
                subtitles = PlayerSubtitleCapabilities(
                    profiles = setOf(
                        PlayerSubtitleProfile(
                            PlayerSubtitleFormat.Ass,
                            setOf(PlayerSubtitleDelivery.Embedded, PlayerSubtitleDelivery.ExternalUrl),
                        ),
                        PlayerSubtitleProfile(
                            PlayerSubtitleFormat.Pgs,
                            setOf(PlayerSubtitleDelivery.Embedded),
                        ),
                    ),
                ),
                network = PlayerNetworkCapabilities(
                    protocols = setOf(PlayerStreamingProtocol.Http, PlayerStreamingProtocol.Https, PlayerStreamingProtocol.Hls),
                    supportsCustomHttpHeaders = true,
                    supportsRangeSeek = true,
                ),
            ),
            surfaceCapabilities = PlayerSurfaceCapabilities(
                supportedHosts = setOf(PlayerSurfaceHost.DesktopChildWindow),
                renderPaths = setOf(PlayerRenderPath.DesktopChildWindow),
            ),
            eventCapabilities = PlayerEventCapabilities(
                supportsBufferingChanged = true,
                supportsTracksChanged = true,
                supportsSurfaceChanged = true,
                supportsSeekCompleted = true,
                supportsPauseCheckpoint = true,
            ),
        )

        assertEquals(true, capabilities.playbackProfile.network.supportsCustomHttpHeaders)
        assertEquals(true, capabilities.playbackProfile.network.supportsRangeSeek)
        assertEquals(emptySet(), capabilities.playbackProfile.audio.passthrough)
        assertEquals(setOf(PlayerSurfaceHost.DesktopChildWindow), capabilities.surfaceCapabilities.supportedHosts)
        assertEquals(true, capabilities.eventCapabilities.supportsSeekCompleted)
        assertEquals(true, capabilities.eventCapabilities.supportsPauseCheckpoint)
    }

    @Test
    fun surfaceAndEventContractsCanRepresentDesktopHostSeekAndPause() {
        val surface = FakePlayerSurface()
        val position = PlayerPosition(42.seconds)
        val events = listOf(
            PlayerEvent.SeekCompleted(position),
            PlayerEvent.PauseCheckpoint(position),
        )

        assertEquals(PlayerSurfacePlatform.Test, surface.descriptor.platform)
        assertEquals(PlayerSurfaceHost.TestSurface, surface.descriptor.host)
        assertIs<PlayerEvent.SeekCompleted>(events[0])
        assertIs<PlayerEvent.PauseCheckpoint>(events[1])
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

    private fun fakeMedia(): PlayerMedia {
        val tracks = PlayerTracks(
            video = listOf(PlayerVideoTrack(id = "video-1", width = 1920, height = 1080)),
            audio = listOf(PlayerAudioTrack(id = "audio-1", language = "ja", displayName = "Japanese")),
            subtitles = listOf(PlayerSubtitleTrack(id = "subtitle-1", language = "zh", displayName = "Chinese")),
        )
        return PlayerMedia(
            id = "media-1",
            title = "Fake Movie",
            duration = 90.minutes,
            tracks = tracks,
            sources = listOf(
                PlayerMediaSource(
                    id = "source-1",
                    uri = "https://example.invalid/video.mp4",
                    container = "mp4",
                    mimeType = "video/mp4",
                    tracks = tracks,
                    requiredHttpHeaders = mapOf("X-Test-Header" to "required"),
                ),
            ),
        )
    }

    private class FakeMediaPlayerFactory : MediaPlayerFactory {
        override val capabilities: PlayerCapabilities = PlayerCapabilities(
            supportsMultipleAudioTracks = true,
            supportsMultipleSubtitleTracks = true,
            supportsExternalSubtitles = true,
            supportsVideoTrackSelection = true,
            supportsSourceSelection = true,
            supportsPlaybackSpeedChange = true,
        )

        override suspend fun createPlayer(): MediaPlayer = FakeMediaPlayer(capabilities)
    }

    private class FakeMediaPlayer(
        override val capabilities: PlayerCapabilities = PlayerCapabilities(
            supportsMultipleAudioTracks = true,
            supportsMultipleSubtitleTracks = true,
            supportsVideoTrackSelection = true,
            supportsSourceSelection = true,
            supportsPlaybackSpeedChange = true,
        ),
    ) : MediaPlayer {
        private val _state = MutableStateFlow(PlayerState.Idle)
        private val _events = MutableSharedFlow<PlayerEvent>(replay = 32)

        override val state: StateFlow<PlayerState> = _state
        override val events: Flow<PlayerEvent> = _events

        val emittedEvents = mutableListOf<PlayerEvent>()
        var currentPosition = PlayerPosition(0.seconds)
            private set
        var selected = SelectedTrackState()
            private set

        private var loadedMedia: PlayerMedia? = null
        private var currentTracks = PlayerTracks()

        override suspend fun load(media: PlayerMedia, startPosition: PlayerPosition?): PlayerResult<Unit> {
            loadedMedia = media
            currentTracks = media.tracks
            currentPosition = PlayerPosition(position = startPosition?.position ?: 0.seconds, duration = media.duration)
            transitionTo(PlayerState.Loading)
            transitionTo(PlayerState.Ready)
            publish(PlayerEvent.TracksChanged(currentTracks, selected))
            return success()
        }

        override suspend fun play(): PlayerResult<Unit> {
            val invalid = requireLoaded()
            if (invalid != null) return invalid
            transitionTo(PlayerState.Playing)
            publish(PlayerEvent.PositionChanged(currentPosition))
            return success()
        }

        override suspend fun pause(): PlayerResult<Unit> {
            val invalid = requireLoaded()
            if (invalid != null) return invalid
            transitionTo(PlayerState.Paused)
            return success()
        }

        override suspend fun stop(): PlayerResult<Unit> {
            val invalid = requireLoaded()
            if (invalid != null) return invalid
            transitionTo(PlayerState.Stopped)
            return success()
        }

        override suspend fun seek(position: PlayerPosition): PlayerResult<Unit> {
            val invalid = requireLoaded()
            if (invalid != null) return invalid
            currentPosition = position
            publish(PlayerEvent.PositionChanged(position))
            return success()
        }

        override suspend fun selectAudioTrack(trackId: String): PlayerResult<Unit> {
            val invalid = requireLoaded()
            if (invalid != null) return invalid
            selected = selected.copy(audioTrackId = trackId)
            publish(PlayerEvent.TracksChanged(currentTracks, selected))
            return success()
        }

        override suspend fun selectSubtitleTrack(trackId: String?): PlayerResult<Unit> {
            val invalid = requireLoaded()
            if (invalid != null) return invalid
            selected = selected.copy(subtitleTrackId = trackId)
            publish(PlayerEvent.TracksChanged(currentTracks, selected))
            return success()
        }

        override suspend fun selectVideoTrack(trackId: String): PlayerResult<Unit> {
            val invalid = requireLoaded()
            if (invalid != null) return invalid
            selected = selected.copy(videoTrackId = trackId)
            publish(PlayerEvent.TracksChanged(currentTracks, selected))
            return success()
        }

        override suspend fun selectSource(sourceId: String): PlayerResult<Unit> {
            val invalid = requireLoaded()
            if (invalid != null) return invalid
            selected = selected.copy(sourceId = sourceId)
            publish(PlayerEvent.SourceChanged(sourceId))
            return success()
        }

        override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): PlayerResult<Unit> {
            val invalid = requireLoaded()
            if (invalid != null) return invalid
            return success()
        }

        override suspend fun toggleStatsOverlay(): PlayerResult<Unit> {
            val invalid = requireLoaded()
            if (invalid != null) return invalid
            return success()
        }

        override suspend fun bindSurface(request: PlayerSurfaceRequest): PlayerResult<PlayerSurfaceHandle> {
            val handle = PlayerSurfaceHandle("surface-1")
            publish(PlayerEvent.SurfaceChanged(handle))
            return PlayerResult.Success(handle)
        }

        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): PlayerResult<Unit> {
            publish(PlayerEvent.SurfaceChanged(null))
            return success()
        }

        override suspend fun release(): PlayerResult<Unit> {
            loadedMedia = null
            transitionTo(PlayerState.Released)
            return success()
        }

        private suspend fun transitionTo(next: PlayerState) {
            val previous = _state.value
            _state.value = next
            publish(PlayerEvent.StateChanged(previous, next))
        }

        private suspend fun publish(event: PlayerEvent) {
            emittedEvents += event
            _events.emit(event)
        }

        private fun requireLoaded(): PlayerResult.Failure? = if (loadedMedia == null) {
            PlayerResult.Failure(PlayerError.InvalidState("No media has been loaded."))
        } else {
            null
        }

        private fun success(): PlayerResult.Success<Unit> = PlayerResult.Success(Unit)
    }

    private class FakePlayerSurface : PlayerSurface {
        override val descriptor: PlayerSurfaceDescriptor = PlayerSurfaceDescriptor(
            platform = PlayerSurfacePlatform.Test,
            host = PlayerSurfaceHost.TestSurface,
        )
    }
}
