package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.PlaybackSpeed
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import me.paxton.yanamix.videoplayer.api.TrackChangeOrigin

class MpvMediaLoadingAndControlTest {
    @Test
    fun loadSendsCurrentSourceHeadersDeliveryAndExternalSubtitlesToMpvEngine() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = mpvPlayer(engine)
        val media = fakeMedia()

        val result = player.load(media)

        assertIs<PlayerResult.Success<Unit>>(result)
        val request = engine.loadRequests.single()
        assertEquals("media-1", request.mediaId)
        assertEquals("direct", request.sourceId)
        assertEquals("https://media.example.invalid/movie.mkv", request.uri)
        assertEquals(PlayerMediaDelivery.Direct, request.delivery)
        assertEquals("mkv", request.container)
        assertEquals("video/x-matroska", request.mimeType)
        assertEquals(directHeaders, request.httpHeaders)
        assertEquals(listOf("v-main"), request.tracks.video.map { it.id })
        assertEquals(listOf("a-eng", "a-jpn"), request.tracks.audio.map { it.id })

        val subtitle = request.externalSubtitles.single()
        assertEquals("s-ext-forced", subtitle.trackId)
        assertEquals("https://media.example.invalid/subtitles/forced.srt", subtitle.url)
        assertEquals("eng", subtitle.language)
        assertEquals("Forced English", subtitle.displayName)
        assertEquals(true, subtitle.isForced)
        assertEquals(true, subtitle.isExternal)
        assertEquals(directHeaders, subtitle.httpHeaders)

        val events = player.events.take(4).toList()
        assertTrue(events.contains(PlayerEvent.SourceChanged("direct")))
        val tracksChanged = events.filterIsInstance<PlayerEvent.TracksChanged>().single()
        assertEquals("direct", tracksChanged.selected.sourceId)
    }

    @Test
    fun selectSourceSendsTranscodedSourceUriHeadersAndTracks() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = mpvPlayer(engine)

        assertIs<PlayerResult.Success<Unit>>(player.load(fakeMedia()))
        val result = player.selectSource("transcode")

        assertIs<PlayerResult.Success<Unit>>(result)
        val selection = engine.sourceSelections.single()
        assertEquals("transcode", selection.request.sourceId)
        assertEquals("https://media.example.invalid/transcode/master.m3u8", selection.request.uri)
        assertEquals(PlayerMediaDelivery.Transcoded, selection.request.delivery)
        assertEquals("application/vnd.apple.mpegurl", selection.request.mimeType)
        assertEquals(transcodeHeaders, selection.request.httpHeaders)
        assertEquals(listOf("v-transcoded"), selection.request.tracks.video.map { it.id })
        assertEquals("transcode", selection.request.selectedTracks.sourceId)
    }

    @Test
    fun trackSelectionCommandsSendMpvRequestsAndUpdateSelectedTrackState() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = mpvPlayer(engine)

        assertIs<PlayerResult.Success<Unit>>(player.load(fakeMedia()))
        assertIs<PlayerResult.Success<Unit>>(player.selectAudioTrack("a-jpn"))
        assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack("s-ext-forced"))
        assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack(null))
        assertIs<PlayerResult.Success<Unit>>(player.selectVideoTrack("v-main"))

        assertEquals(listOf(MpvTrackSelection("a-jpn")), engine.audioSelections)
        assertEquals(
            listOf(
                MpvSubtitleSelection(
                    trackId = null,
                    externalSubtitle = MpvExternalSubtitle(
                        trackId = "s-ext-forced",
                        url = "https://media.example.invalid/subtitles/forced.srt",
                        language = "eng",
                        displayName = "Forced English",
                        isForced = true,
                        isExternal = true,
                        httpHeaders = directHeaders,
                    ),
                ),
                MpvSubtitleSelection(trackId = null, externalSubtitle = null),
            ),
            engine.subtitleSelections,
        )
        assertEquals(listOf(MpvTrackSelection("v-main")), engine.videoSelections)

        val trackEvents = player.events.take(8).toList().filterIsInstance<PlayerEvent.TracksChanged>()
        assertEquals("a-jpn", trackEvents[1].selected.audioTrackId)
        assertEquals("s-ext-forced", trackEvents[2].selected.subtitleTrackId)
        assertEquals(null, trackEvents[3].selected.subtitleTrackId)
        assertEquals("v-main", trackEvents[4].selected.videoTrackId)
    }

    @Test
    fun loadKeepsDatasourceTrackIdsAndDerivesMpvOrdinalMapsForNumericStreamIndexes() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = mpvPlayer(engine)

        assertIs<PlayerResult.Success<Unit>>(player.load(fakeNumericStreamIndexMedia()))
        val request = engine.loadRequests.single()

        // Tracks and selection keep their datasource (Emby stream index) ids; ordinal translation is a
        // separate per-type map applied only when the engine sets aid/vid/sid.
        assertEquals(listOf("0"), request.tracks.video.map { it.id })
        assertEquals(listOf("3", "1"), request.tracks.audio.map { it.id })
        assertEquals(listOf("6", "4", "7"), request.tracks.subtitles.map { it.id })
        assertEquals("7", request.externalSubtitles.single().trackId)
        assertEquals("3", request.selectedTracks.audioTrackId)
        assertEquals("4", request.selectedTracks.subtitleTrackId)
        // datasource id -> mpv 1-based ordinal, sorted by numeric stream index.
        assertEquals(mapOf("3" to "2", "1" to "1"), request.audioDatasourceToMpvId)
        assertEquals(mapOf("6" to "2", "4" to "1"), request.subtitleDatasourceToMpvId)

        // The player accepts datasource ids; the engine receives the translated mpv ordinal (embedded)
        // or the external datasource id unchanged (sub-add path).
        assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack("6"))
        assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack("7"))

        assertEquals(
            listOf(
                MpvSubtitleSelection(trackId = "2", externalSubtitle = null),
                MpvSubtitleSelection(
                    trackId = null,
                    externalSubtitle = MpvExternalSubtitle(
                        trackId = "7",
                        url = "https://media.example.invalid/subtitles/external.srt",
                        language = "eng",
                        displayName = "External English",
                        isForced = false,
                        isExternal = true,
                        httpHeaders = directHeaders,
                    ),
                ),
            ),
            engine.subtitleSelections,
        )
    }

    @Test
    fun unsupportedCapabilitiesReturnUnsupportedOperationBeforeCallingEngine() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = MpvMediaPlayer(
            engine = engine,
            capabilities = PlayerCapabilities(
                supportsSeek = false,
                supportsMultipleAudioTracks = false,
                supportsMultipleSubtitleTracks = false,
                supportsExternalSubtitles = false,
                supportsVideoTrackSelection = false,
                supportsSourceSelection = false,
                supportsPlaybackSpeedChange = false,
            ),
        )

        assertIs<PlayerResult.Success<Unit>>(player.load(fakeMedia()))

        assertIs<PlayerError.UnsupportedOperation>(
            assertIs<PlayerResult.Failure>(player.selectAudioTrack("a-jpn")).error,
        )
        assertIs<PlayerError.UnsupportedOperation>(
            assertIs<PlayerResult.Failure>(player.selectSubtitleTrack("s-ext-forced")).error,
        )
        assertIs<PlayerError.UnsupportedOperation>(
            assertIs<PlayerResult.Failure>(player.selectVideoTrack("v-main")).error,
        )
        assertIs<PlayerError.UnsupportedOperation>(
            assertIs<PlayerResult.Failure>(player.selectSource("transcode")).error,
        )
        assertIs<PlayerError.UnsupportedOperation>(
            assertIs<PlayerResult.Failure>(player.seek(PlayerPosition(20.seconds))).error,
        )
        assertIs<PlayerError.UnsupportedOperation>(
            assertIs<PlayerResult.Failure>(player.setPlaybackSpeed(PlaybackSpeed(1.25f))).error,
        )

        assertEquals(emptyList(), engine.audioSelections)
        assertEquals(emptyList(), engine.subtitleSelections)
        assertEquals(emptyList(), engine.videoSelections)
        assertEquals(emptyList(), engine.sourceSelections)
        assertEquals(emptyList(), engine.seekRequests)
        assertEquals(emptyList(), engine.playbackSpeeds)
    }

    @Test
    fun transcodeSeekSendsCurrentDeliveryAndEmitsExplicitSeekEvents() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = mpvPlayer(engine)
        val seekPosition = PlayerPosition(position = 42.seconds, duration = 600.seconds)

        assertIs<PlayerResult.Success<Unit>>(player.load(fakeMedia()))
        assertIs<PlayerResult.Success<Unit>>(player.selectSource("transcode"))
        val result = player.seek(seekPosition)

        assertIs<PlayerResult.Success<Unit>>(result)
        assertEquals(
            listOf(
                MpvSeekRequest(
                    position = seekPosition,
                    sourceId = "transcode",
                    delivery = PlayerMediaDelivery.Transcoded,
                ),
            ),
            engine.seekRequests,
        )
        val events = player.events.take(8).toList()
        assertTrue(events.contains(PlayerEvent.PositionChanged(seekPosition)))
        assertTrue(events.contains(PlayerEvent.SeekCompleted(seekPosition)))
    }

    @Test
    fun setPlaybackSpeedUsesPlaybackSpeedValueWithoutAdditionalRangeChecks() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = mpvPlayer(engine)
        val speed = PlaybackSpeed(2.5f)

        val result = player.setPlaybackSpeed(speed)

        assertIs<PlayerResult.Success<Unit>>(result)
        assertEquals(listOf(speed), engine.playbackSpeeds)
    }

    @Test
    fun toggleStatsOverlaySendsMpvScriptBindingAfterMediaIsLoaded() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = mpvPlayer(engine)

        assertIs<PlayerResult.Success<Unit>>(player.load(fakeMedia()))
        val result = player.toggleStatsOverlay()

        assertIs<PlayerResult.Success<Unit>>(result)
        assertEquals(1, engine.statsToggleCount)
    }

    @Test
    fun toggleStatsOverlayBeforeLoadFailsWithoutCallingEngine() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = mpvPlayer(engine)

        val result = player.toggleStatsOverlay()

        assertIs<PlayerError.InvalidState>(assertIs<PlayerResult.Failure>(result).error)
        assertEquals(0, engine.statsToggleCount)
    }

    @Test
    fun toggleStatsOverlayUnsupportedReturnsUnsupportedOperationBeforeCallingEngine() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = MpvMediaPlayer(
            engine = engine,
            capabilities = PlayerCapabilities(supportsStatsOverlay = false),
        )

        assertIs<PlayerResult.Success<Unit>>(player.load(fakeMedia()))
        val result = player.toggleStatsOverlay()

        assertIs<PlayerError.UnsupportedOperation>(assertIs<PlayerResult.Failure>(result).error)
        assertEquals(0, engine.statsToggleCount)
    }

    @Test
    fun loadWithoutSourcesFailsAsMediaLoadFailedBeforeEngineLoad() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = mpvPlayer(engine)

        val result = player.load(PlayerMedia(id = "empty", sources = emptyList()))

        val failure = assertIs<PlayerResult.Failure>(result)
        assertIs<PlayerError.MediaLoadFailed>(failure.error)
        assertEquals(emptyList(), engine.loadRequests)
    }

    @Test
    fun trackMapperMapsMpvTrackListAndSelectionToPlayerTracks() {
        val mapper = MpvTrackMapper()

        val mapped = mapper.map(
            tracks = listOf(
                MpvObservedTrack(
                    id = "v1",
                    type = MpvObservedTrackType.Video,
                    codec = "h264",
                    language = "und",
                    width = 1920,
                    height = 1080,
                    bitrate = 8_000_000,
                    displayName = "Main video",
                ),
                MpvObservedTrack(
                    id = "a1",
                    type = MpvObservedTrackType.Audio,
                    codec = "aac",
                    language = "eng",
                    displayName = "English",
                    isDefault = true,
                ),
                MpvObservedTrack(
                    id = "s1",
                    type = MpvObservedTrackType.Subtitle,
                    codec = "srt",
                    language = "eng",
                    displayName = "English forced",
                    isForced = true,
                    externalUrl = "https://media.example.invalid/subtitles/forced.srt",
                ),
            ),
            selected = MpvObservedTrackSelection(
                videoTrackId = "v1",
                audioTrackId = "a1",
                subtitleTrackId = "s1",
                sourceId = "direct",
            ),
        )

        assertEquals(listOf("v1"), mapped.tracks.video.map { it.id })
        assertEquals(1920, mapped.tracks.video.single().width)
        assertEquals(true, mapped.tracks.audio.single().isDefault)
        assertEquals(true, mapped.tracks.subtitles.single().isForced)
        assertEquals(true, mapped.tracks.subtitles.single().isExternal)
        assertEquals("direct", mapped.selected.sourceId)
        assertEquals("s1", mapped.selected.subtitleTrackId)
    }

    @Test
    fun trackSelectionEventsCarryUserOriginAndDatasourceIds() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = mpvPlayer(engine)

        assertIs<PlayerResult.Success<Unit>>(player.load(fakeNumericStreamIndexMedia()))
        // The UI selects by datasource id "3"; the engine receives the derived mpv ordinal "2".
        assertIs<PlayerResult.Success<Unit>>(player.selectAudioTrack("3"))
        assertEquals(listOf(MpvTrackSelection("2")), engine.audioSelections)

        // load() emits System TracksChanged; selectAudioTrack emits the User one after it. Filter to
        // TracksChanged so intervening StateChanged/SourceChanged events don't shift the indices.
        val trackEvents = player.events.filterIsInstance<PlayerEvent.TracksChanged>().take(2).toList()
        // Initial load event = System origin, selection carries the datasource id "3".
        assertEquals(TrackChangeOrigin.System, trackEvents[0].origin)
        assertEquals("3", trackEvents[0].selected.audioTrackId)
        // User selection event = User origin, selection still the datasource id "3".
        assertEquals(TrackChangeOrigin.User, trackEvents[1].origin)
        assertEquals("3", trackEvents[1].selected.audioTrackId)
    }

    @Test
    fun engineSourcedTrackEventKeepsDatasourceSelectionUnchanged() = runTest {
        val upstream = MutableSharedFlow<MpvEngineEvent>(replay = 1)
        val player = MpvMediaPlayer(
            engine = ReplayEventEngine(upstream),
            capabilities = mpvPlayerCapabilities(windowsMpvRuntimeProfile()),
        )
        assertIs<PlayerResult.Success<Unit>>(player.load(fakeNumericStreamIndexMedia()))

        // The engine builds Tracks events from the load request, so the selection is already a
        // datasource id; the adapter forwards it verbatim as a System-origin TracksChanged.
        upstream.emit(
            MpvEngineEvent.Tracks(
                tracks = PlayerTracks(),
                selected = SelectedTrackState(audioTrackId = "3", sourceId = "direct"),
            ),
        )
        val engineTrackEvent = player.events
            .filterIsInstance<PlayerEvent.TracksChanged>()
            .first { it.origin == TrackChangeOrigin.System && it.selected.audioTrackId == "3" }

        assertEquals("3", engineTrackEvent.selected.audioTrackId)
    }

    @Test
    fun loadEventTracksAndSelectionShareDatasourceIdSpaceSoOverlayHighlightMatches() = runTest {
        val engine = RecordingPlaybackEngine()
        val player = mpvPlayer(engine)

        assertIs<PlayerResult.Success<Unit>>(player.load(fakeNumericStreamIndexMedia()))

        val tracksChanged = player.events.filterIsInstance<PlayerEvent.TracksChanged>().first()
        // The overlay highlights a track when `selected.<type>TrackId == track.id`. That only holds if
        // both sides are the same id space. Selected audio "3" and subtitle "4" must each be present in
        // the emitted track list by the same id (the bug was tracks=ordinal, selected=datasource).
        assertEquals("3", tracksChanged.selected.audioTrackId)
        assertEquals("4", tracksChanged.selected.subtitleTrackId)
        assertTrue(tracksChanged.tracks.audio.any { it.id == tracksChanged.selected.audioTrackId })
        assertTrue(tracksChanged.tracks.subtitles.any { it.id == tracksChanged.selected.subtitleTrackId })
    }

    private fun mpvPlayer(engine: RecordingPlaybackEngine): MpvMediaPlayer = MpvMediaPlayer(
        engine = engine,
        capabilities = mpvPlayerCapabilities(windowsMpvRuntimeProfile()),
    )

    private class RecordingPlaybackEngine : MpvEngine {
        override val events: Flow<MpvEngineEvent> = emptyFlow()
        val loadRequests = mutableListOf<MpvLoadRequest>()
        val seekRequests = mutableListOf<MpvSeekRequest>()
        val audioSelections = mutableListOf<MpvTrackSelection>()
        val subtitleSelections = mutableListOf<MpvSubtitleSelection>()
        val videoSelections = mutableListOf<MpvTrackSelection>()
        val sourceSelections = mutableListOf<MpvSourceSelection>()
        val playbackSpeeds = mutableListOf<PlaybackSpeed>()
        var statsToggleCount = 0
            private set

        override suspend fun initialize(): MpvEngineResult<Unit> = success()

        override suspend fun load(request: MpvLoadRequest): MpvEngineResult<Unit> {
            loadRequests += request
            return success()
        }

        override suspend fun play(): MpvEngineResult<Unit> = success()
        override suspend fun pause(): MpvEngineResult<Unit> = success()
        override suspend fun stop(): MpvEngineResult<Unit> = success()

        override suspend fun seek(request: MpvSeekRequest): MpvEngineResult<Unit> {
            seekRequests += request
            return success()
        }

        override suspend fun selectAudioTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> {
            audioSelections += selection
            return success()
        }

        override suspend fun selectSubtitleTrack(selection: MpvSubtitleSelection): MpvEngineResult<Unit> {
            subtitleSelections += selection
            return success()
        }

        override suspend fun selectVideoTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> {
            videoSelections += selection
            return success()
        }

        override suspend fun selectSource(selection: MpvSourceSelection): MpvEngineResult<Unit> {
            sourceSelections += selection
            return success()
        }

        override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): MpvEngineResult<Unit> {
            playbackSpeeds += speed
            return success()
        }

        override suspend fun toggleStatsOverlay(): MpvEngineResult<Unit> {
            statsToggleCount += 1
            return success()
        }

        override suspend fun bindSurface(request: PlayerSurfaceRequest): MpvEngineResult<PlayerSurfaceHandle> =
            MpvEngineResult.Success(PlayerSurfaceHandle("playback-test-surface"))

        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): MpvEngineResult<Unit> = success()
        override suspend fun release(): MpvEngineResult<Unit> = success()

        private fun success(): MpvEngineResult.Success<Unit> = MpvEngineResult.Success(Unit)
    }

    // Engine whose events flow forwards an injected upstream, so engine-sourced MpvEngineEvent.Tracks
    // exercise the reverse-mapping path in MpvEventAdapter.
    private class ReplayEventEngine(
        override val events: Flow<MpvEngineEvent>,
    ) : MpvEngine {
        override suspend fun initialize(): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun load(request: MpvLoadRequest): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun play(): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun pause(): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun stop(): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun seek(request: MpvSeekRequest): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun selectAudioTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun selectSubtitleTrack(selection: MpvSubtitleSelection): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun selectVideoTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun selectSource(selection: MpvSourceSelection): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun setPlaybackSpeed(speed: PlaybackSpeed): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun toggleStatsOverlay(): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun bindSurface(request: PlayerSurfaceRequest): MpvEngineResult<PlayerSurfaceHandle> =
            MpvEngineResult.Success(PlayerSurfaceHandle("replay-surface"))
        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
        override suspend fun release(): MpvEngineResult<Unit> = MpvEngineResult.Success(Unit)
    }

    private companion object {
        val directHeaders = mapOf(
            "Authorization" to "MediaBrowser Token=direct-token",
            "X-Emby-Authorization" to "direct-auth",
        )
        val transcodeHeaders = mapOf(
            "Authorization" to "MediaBrowser Token=transcode-token",
            "X-Emby-Authorization" to "transcode-auth",
        )

        fun fakeMedia(): PlayerMedia = PlayerMedia(
            id = "media-1",
            title = "Stage 6 Test",
            duration = 600.seconds,
            sources = listOf(
                PlayerMediaSource(
                    id = "direct",
                    uri = "https://media.example.invalid/movie.mkv",
                    delivery = PlayerMediaDelivery.Direct,
                    container = "mkv",
                    mimeType = "video/x-matroska",
                    tracks = directTracks(),
                    requiredHttpHeaders = directHeaders,
                ),
                PlayerMediaSource(
                    id = "transcode",
                    uri = "https://media.example.invalid/transcode/master.m3u8",
                    delivery = PlayerMediaDelivery.Transcoded,
                    container = "ts",
                    mimeType = "application/vnd.apple.mpegurl",
                    tracks = transcodeTracks(),
                    requiredHttpHeaders = transcodeHeaders,
                ),
            ),
            tracks = directTracks(),
        )

        fun directTracks(): PlayerTracks = PlayerTracks(
            video = listOf(
                PlayerVideoTrack(
                    id = "v-main",
                    codec = "h264",
                    language = "und",
                    width = 1920,
                    height = 1080,
                    displayName = "Main",
                ),
            ),
            audio = listOf(
                PlayerAudioTrack(
                    id = "a-eng",
                    codec = "aac",
                    language = "eng",
                    displayName = "English",
                    isDefault = true,
                ),
                PlayerAudioTrack(
                    id = "a-jpn",
                    codec = "aac",
                    language = "jpn",
                    displayName = "Japanese",
                ),
            ),
            subtitles = listOf(
                PlayerSubtitleTrack(
                    id = "s-embedded",
                    codec = "ass",
                    language = "eng",
                    displayName = "English",
                ),
                PlayerSubtitleTrack(
                    id = "s-ext-forced",
                    codec = "srt",
                    language = "eng",
                    displayName = "Forced English",
                    url = "https://media.example.invalid/subtitles/forced.srt",
                    isForced = true,
                    isExternal = true,
                ),
            ),
        )

        fun transcodeTracks(): PlayerTracks = PlayerTracks(
            video = listOf(
                PlayerVideoTrack(
                    id = "v-transcoded",
                    codec = "h264",
                    width = 1280,
                    height = 720,
                    displayName = "HLS 720p",
                ),
            ),
            audio = listOf(
                PlayerAudioTrack(
                    id = "a-transcoded",
                    codec = "aac",
                    language = "eng",
                    displayName = "HLS English",
                    isDefault = true,
                ),
            ),
            subtitles = emptyList(),
        )

        fun fakeNumericStreamIndexMedia(): PlayerMedia = PlayerMedia(
            id = "numeric-media",
            title = "Numeric Stream Index Test",
            duration = 600.seconds,
            sources = listOf(
                PlayerMediaSource(
                    id = "direct",
                    uri = "https://media.example.invalid/movie.mkv",
                    delivery = PlayerMediaDelivery.Direct,
                    container = "mkv",
                    mimeType = "video/x-matroska",
                    tracks = PlayerTracks(
                        video = listOf(
                            PlayerVideoTrack(
                                id = "0",
                                codec = "hevc",
                                width = 3840,
                                height = 2160,
                                displayName = "Main",
                            ),
                        ),
                        audio = listOf(
                            PlayerAudioTrack(
                                id = "3",
                                codec = "truehd",
                                language = "eng",
                                displayName = "English TrueHD",
                            ),
                            PlayerAudioTrack(
                                id = "1",
                                codec = "dts",
                                language = "jpn",
                                displayName = "Japanese DTS",
                            ),
                        ),
                        subtitles = listOf(
                            PlayerSubtitleTrack(
                                id = "6",
                                codec = "pgs",
                                language = "zho",
                                displayName = "Chinese PGS",
                            ),
                            PlayerSubtitleTrack(
                                id = "4",
                                codec = "pgs",
                                language = "eng",
                                displayName = "English PGS",
                            ),
                            PlayerSubtitleTrack(
                                id = "7",
                                codec = "srt",
                                language = "eng",
                                displayName = "External English",
                                url = "https://media.example.invalid/subtitles/external.srt",
                                isExternal = true,
                            ),
                        ),
                    ),
                    selectedTracks = SelectedTrackState(
                        audioTrackId = "3",
                        subtitleTrackId = "4",
                        sourceId = "direct",
                    ),
                    requiredHttpHeaders = directHeaders,
                ),
            ),
            tracks = PlayerTracks(),
        )
    }
}
