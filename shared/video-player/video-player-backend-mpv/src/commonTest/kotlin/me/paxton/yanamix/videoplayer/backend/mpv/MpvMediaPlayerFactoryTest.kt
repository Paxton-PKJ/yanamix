package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerAudioCodec
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaContainer
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerRenderPath
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerStreamingProtocol
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleDelivery
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleFormat
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerVideoDecoder

class MpvMediaPlayerFactoryTest {
    @Test
    fun windowsProfileUsesPaxtonPkjLgplArtifactAndWindowIdSurface() {
        val profile = windowsMpvRuntimeProfile()
        val capabilities = mpvPlayerCapabilities(profile)

        assertEquals(MpvNativeArtifact.PaxtonPkjLibmpvWindowsLgpl, profile.nativeArtifact)
        assertEquals(MpvDesktopRenderBinding.WindowId, profile.desktopRenderBinding)
        assertTrue(capabilities.supportsSurfaceBinding)
        assertEquals(setOf(PlayerSurfaceHost.DesktopChildWindow), capabilities.surfaceCapabilities.supportedHosts)
        assertEquals(setOf(PlayerRenderPath.DesktopChildWindow), capabilities.surfaceCapabilities.renderPaths)
        assertTrue(PlayerStreamingProtocol.Hls in capabilities.playbackProfile.network.protocols)
        assertTrue(capabilities.playbackProfile.network.supportsCustomHttpHeaders)
    }

    @Test
    fun androidProfileUsesPaxtonPkjGpuNextArtifactAndAndroidSurface() {
        val profile = androidMpvRuntimeProfile()
        val capabilities = mpvPlayerCapabilities(profile)

        assertEquals(MpvNativeArtifact.PaxtonPkjLibmpvAndroidLgplGpuNext, profile.nativeArtifact)
        assertTrue(capabilities.supportsSurfaceBinding)
        assertEquals(setOf(PlayerSurfaceHost.AndroidSurface), capabilities.surfaceCapabilities.supportedHosts)
        assertEquals(setOf(PlayerRenderPath.PlatformSurface), capabilities.surfaceCapabilities.renderPaths)
    }

    @Test
    fun mpvProfileDeclaresEmbySubtitleMatrixAsNativeRendered() {
        val subtitles = mpvPlayerCapabilities(androidMpvRuntimeProfile()).playbackProfile.subtitles.profiles

        setOf(
            PlayerSubtitleFormat.Srt,
            PlayerSubtitleFormat.WebVtt,
            PlayerSubtitleFormat.Ass,
            PlayerSubtitleFormat.Ssa,
            PlayerSubtitleFormat.Pgs,
            PlayerSubtitleFormat.VobSub,
            PlayerSubtitleFormat.DvdSub,
            PlayerSubtitleFormat.DvbSub,
        ).forEach { format ->
            assertTrue(
                subtitles.any { profile ->
                    profile.format == format &&
                        PlayerSubtitleDelivery.Embedded in profile.deliveries &&
                        PlayerSubtitleDelivery.BurnInRequired !in profile.deliveries
                },
            )
        }
    }

    @Test
    fun mpvProfileDeclaresDecodeMatrixBroadEnoughForDirectPlaybackNegotiation() {
        val playbackProfile = mpvPlayerCapabilities(windowsMpvRuntimeProfile()).playbackProfile

        assertEquals(
            setOf(
                PlayerMediaContainer.Mkv,
                PlayerMediaContainer.Mka,
                PlayerMediaContainer.Mp4,
                PlayerMediaContainer.M4v,
                PlayerMediaContainer.Mov,
                PlayerMediaContainer.MpegTs,
                PlayerMediaContainer.M2ts,
                PlayerMediaContainer.WebM,
                PlayerMediaContainer.Avi,
                PlayerMediaContainer.Flv,
                PlayerMediaContainer.Asf,
            ),
            playbackProfile.containers,
        )
        assertTrue(PlayerVideoDecoder.Hevc10Bit in playbackProfile.video.decoders)
        assertTrue(PlayerVideoDecoder.Vp9 in playbackProfile.video.decoders)
        assertTrue(PlayerVideoDecoder.Av1 in playbackProfile.video.decoders)
        assertTrue(PlayerVideoDecoder.Vc1 in playbackProfile.video.decoders)
        assertTrue(PlayerAudioCodec.Dts in playbackProfile.audio.decoders)
        assertTrue(PlayerAudioCodec.Flac in playbackProfile.audio.decoders)
        assertTrue(PlayerAudioCodec.Alac in playbackProfile.audio.decoders)
        assertTrue(PlayerAudioCodec.TrueHd in playbackProfile.audio.decoders)
        assertTrue(playbackProfile.audio.passthrough.isEmpty())
    }

    @Test
    fun linuxProfileIsRecordedButDoesNotExposeRuntimeCapabilities() {
        val profile = linuxMpvRuntimeProfile()
        val capabilities = mpvPlayerCapabilities(profile)

        assertEquals(MpvNativeArtifact.NotProvided, profile.nativeArtifact)
        assertEquals(MpvDesktopRenderBinding.NotApplicable, profile.desktopRenderBinding)
        assertEquals(false, profile.nativeRuntimeProvided)
        assertEquals(false, capabilities.supportsSurfaceBinding)
        assertTrue(capabilities.playbackProfile.containers.isEmpty())
    }

    @Test
    fun unavailableNativeRuntimeReturnsExplicitBackendFailure() = runTest {
        val player = MpvMediaPlayerFactory(
            engineFactory = UnavailableMpvEngineFactory(
                runtimeProfile = windowsMpvRuntimeProfile(),
                reason = "test runtime missing",
            ),
        ).createPlayer()

        val result = player.load(fakeMedia())

        val failure = assertIs<PlayerResult.Failure>(result)
        assertIs<PlayerError.BackendFailure>(failure.error)
        assertEquals(PlayerState.Error, player.state.value)
    }

    @Test
    fun factoryCreatesPlayerWithInjectedEngineFactory() = runTest {
        val engineFactory = RecordingMpvEngineFactory(windowsMpvRuntimeProfile())
        val factory = MpvMediaPlayerFactory(engineFactory)
        val player = factory.createPlayer()

        val result = player.load(fakeMedia())

        assertIs<PlayerResult.Success<Unit>>(result)
        assertEquals(PlayerState.Ready, player.state.value)
        assertEquals(
            listOf(MpvEngineOperation.Initialize, MpvEngineOperation.Load),
            engineFactory.engine.operations,
        )
    }

    private fun fakeMedia(): PlayerMedia = PlayerMedia(
        id = "media-1",
        title = "Test",
        duration = 60.seconds,
        sources = listOf(
            PlayerMediaSource(
                id = "source-1",
                uri = "https://example.invalid/video.mp4",
                requiredHttpHeaders = mapOf("Authorization" to "MediaBrowser Token=test"),
            ),
        ),
    )

    private class RecordingMpvEngineFactory(
        override val runtimeProfile: MpvRuntimeProfile,
    ) : MpvEngineFactory {
        val engine = RecordingMpvEngine()

        override fun createEngine(settings: me.paxton.yanamix.videoplayer.api.PlayerEngineSettings): MpvEngine = engine
    }

    private class RecordingMpvEngine : MpvEngine {
        override val events: Flow<MpvEngineEvent> = emptyFlow()
        val operations = mutableListOf<MpvEngineOperation>()

        override suspend fun initialize(): MpvEngineResult<Unit> = record(MpvEngineOperation.Initialize)
        override suspend fun load(request: MpvLoadRequest): MpvEngineResult<Unit> = record(MpvEngineOperation.Load)
        override suspend fun play(): MpvEngineResult<Unit> = record(MpvEngineOperation.Play)
        override suspend fun pause(): MpvEngineResult<Unit> = record(MpvEngineOperation.Pause)
        override suspend fun stop(): MpvEngineResult<Unit> = record(MpvEngineOperation.Stop)
        override suspend fun seek(request: MpvSeekRequest): MpvEngineResult<Unit> =
            record(MpvEngineOperation.Seek)
        override suspend fun selectAudioTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> =
            record(MpvEngineOperation.SelectAudioTrack)
        override suspend fun selectSubtitleTrack(selection: MpvSubtitleSelection): MpvEngineResult<Unit> =
            record(MpvEngineOperation.SelectSubtitleTrack)
        override suspend fun selectVideoTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> =
            record(MpvEngineOperation.SelectVideoTrack)
        override suspend fun selectSource(selection: MpvSourceSelection): MpvEngineResult<Unit> =
            record(MpvEngineOperation.SelectSource)
        override suspend fun setPlaybackSpeed(speed: me.paxton.yanamix.videoplayer.api.PlaybackSpeed): MpvEngineResult<Unit> =
            record(MpvEngineOperation.SetPlaybackSpeed)
        override suspend fun toggleStatsOverlay(): MpvEngineResult<Unit> =
            record(MpvEngineOperation.ToggleStatsOverlay)
        override suspend fun bindSurface(
            request: me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest,
        ): MpvEngineResult<me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle> {
            operations += MpvEngineOperation.BindSurface
            return MpvEngineResult.Success(me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle("surface-1"))
        }
        override suspend fun unbindSurface(
            handle: me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle,
        ): MpvEngineResult<Unit> = record(MpvEngineOperation.UnbindSurface)
        override suspend fun release(): MpvEngineResult<Unit> = record(MpvEngineOperation.Release)

        private fun record(operation: MpvEngineOperation): MpvEngineResult<Unit> {
            operations += operation
            return MpvEngineResult.Success(Unit)
        }
    }
}
