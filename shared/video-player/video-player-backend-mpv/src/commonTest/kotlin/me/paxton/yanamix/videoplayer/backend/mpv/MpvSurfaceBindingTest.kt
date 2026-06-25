package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSurface
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceDescriptor
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceHost
import me.paxton.yanamix.videoplayer.api.PlayerSurfacePlatform
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceSize

class MpvSurfaceBindingTest {
    @Test
    fun androidSurfaceCanBindAndUnbindThroughMpvPlayer() = runTest {
        val engine = RecordingSurfaceEngine()
        val player = MpvMediaPlayer(
            engine = engine,
            capabilities = mpvPlayerCapabilities(androidMpvRuntimeProfile()),
        )
        val surface = DescriptorSurface(PlayerSurfacePlatform.Android, PlayerSurfaceHost.AndroidSurface)

        val bindResult = player.bindSurface(PlayerSurfaceRequest(surface, PlayerSurfaceSize(1920, 1080)))
        val handle = assertIs<PlayerResult.Success<PlayerSurfaceHandle>>(bindResult).value
        val unbindResult = player.unbindSurface(handle)

        assertIs<PlayerResult.Success<Unit>>(unbindResult)
        assertEquals(
            listOf(MpvEngineOperation.BindSurface, MpvEngineOperation.UnbindSurface),
            engine.operations,
        )
    }

    @Test
    fun desktopChildWindowSurfaceCanBindAndUnbindThroughMpvPlayer() = runTest {
        val engine = RecordingSurfaceEngine()
        val player = MpvMediaPlayer(
            engine = engine,
            capabilities = mpvPlayerCapabilities(windowsMpvRuntimeProfile()),
        )
        val surface = DescriptorSurface(PlayerSurfacePlatform.Desktop, PlayerSurfaceHost.DesktopChildWindow)

        val bindResult = player.bindSurface(PlayerSurfaceRequest(surface, PlayerSurfaceSize(1280, 720)))
        val handle = assertIs<PlayerResult.Success<PlayerSurfaceHandle>>(bindResult).value
        val unbindResult = player.unbindSurface(handle)

        assertIs<PlayerResult.Success<Unit>>(unbindResult)
        assertEquals(
            listOf(MpvEngineOperation.BindSurface, MpvEngineOperation.UnbindSurface),
            engine.operations,
        )
    }

    @Test
    fun unsupportedSurfaceHostFailsBeforeCallingEngine() = runTest {
        val engine = RecordingSurfaceEngine()
        val player = MpvMediaPlayer(
            engine = engine,
            capabilities = mpvPlayerCapabilities(androidMpvRuntimeProfile()),
        )
        val desktopSurface = DescriptorSurface(PlayerSurfacePlatform.Desktop, PlayerSurfaceHost.DesktopChildWindow)

        val result = player.bindSurface(PlayerSurfaceRequest(desktopSurface))

        val failure = assertIs<PlayerResult.Failure>(result)
        assertIs<PlayerError.SurfaceBindingFailed>(failure.error)
        assertEquals(PlayerState.Error, player.state.value)
        assertEquals(emptyList(), engine.operations)
    }

    @Test
    fun unknownSurfaceDescriptorFailsBeforeCallingEngine() = runTest {
        val engine = RecordingSurfaceEngine()
        val player = MpvMediaPlayer(
            engine = engine,
            capabilities = mpvPlayerCapabilities(windowsMpvRuntimeProfile()),
        )

        val result = player.bindSurface(PlayerSurfaceRequest(object : PlayerSurface {}))

        val failure = assertIs<PlayerResult.Failure>(result)
        assertIs<PlayerError.SurfaceBindingFailed>(failure.error)
        assertEquals(PlayerState.Error, player.state.value)
        assertEquals(emptyList(), engine.operations)
    }

    @Test
    fun secondSurfaceBindUnbindsPreviousSurfaceBeforeBindingNewSurface() = runTest {
        val engine = RecordingSurfaceEngine()
        val player = MpvMediaPlayer(
            engine = engine,
            capabilities = mpvPlayerCapabilities(windowsMpvRuntimeProfile()),
        )
        val surface = DescriptorSurface(PlayerSurfacePlatform.Desktop, PlayerSurfaceHost.DesktopChildWindow)

        assertIs<PlayerResult.Success<PlayerSurfaceHandle>>(player.bindSurface(PlayerSurfaceRequest(surface)))
        assertIs<PlayerResult.Success<PlayerSurfaceHandle>>(player.bindSurface(PlayerSurfaceRequest(surface, PlayerSurfaceSize(800, 450))))

        assertEquals(
            listOf(
                MpvEngineOperation.BindSurface,
                MpvEngineOperation.UnbindSurface,
                MpvEngineOperation.BindSurface,
            ),
            engine.operations,
        )
    }

    @Test
    fun releaseUnbindsActiveSurfaceBeforeReleasingEngine() = runTest {
        val engine = RecordingSurfaceEngine()
        val player = MpvMediaPlayer(
            engine = engine,
            capabilities = mpvPlayerCapabilities(windowsMpvRuntimeProfile()),
        )
        val surface = DescriptorSurface(PlayerSurfacePlatform.Desktop, PlayerSurfaceHost.DesktopChildWindow)

        assertIs<PlayerResult.Success<PlayerSurfaceHandle>>(player.bindSurface(PlayerSurfaceRequest(surface)))
        val releaseResult = player.release()

        assertIs<PlayerResult.Success<Unit>>(releaseResult)
        assertEquals(PlayerState.Released, player.state.value)
        assertEquals(
            listOf(
                MpvEngineOperation.BindSurface,
                MpvEngineOperation.UnbindSurface,
                MpvEngineOperation.Release,
            ),
            engine.operations,
        )
    }

    @Test
    fun surfaceBindingFailureIsMappedToPlayerErrorAndErrorState() = runTest {
        val engine = RecordingSurfaceEngine(bindFailure = true)
        val player = MpvMediaPlayer(
            engine = engine,
            capabilities = mpvPlayerCapabilities(windowsMpvRuntimeProfile()),
        )
        val surface = DescriptorSurface(PlayerSurfacePlatform.Desktop, PlayerSurfaceHost.DesktopChildWindow)

        val result = player.bindSurface(PlayerSurfaceRequest(surface))

        val failure = assertIs<PlayerResult.Failure>(result)
        assertIs<PlayerError.SurfaceBindingFailed>(failure.error)
        assertEquals(PlayerState.Error, player.state.value)
        assertEquals(listOf(MpvEngineOperation.BindSurface), engine.operations)
    }

    private class DescriptorSurface(
        platform: PlayerSurfacePlatform,
        host: PlayerSurfaceHost,
    ) : PlayerSurface {
        override val descriptor: PlayerSurfaceDescriptor = PlayerSurfaceDescriptor(
            platform = platform,
            host = host,
        )
    }

    private class RecordingSurfaceEngine(
        private val bindFailure: Boolean = false,
    ) : MpvEngine {
        override val events: Flow<MpvEngineEvent> = emptyFlow()
        val operations = mutableListOf<MpvEngineOperation>()
        private var nextSurfaceId = 0

        override suspend fun initialize(): MpvEngineResult<Unit> = success(MpvEngineOperation.Initialize)
        override suspend fun load(request: MpvLoadRequest): MpvEngineResult<Unit> =
            success(MpvEngineOperation.Load)
        override suspend fun play(): MpvEngineResult<Unit> = success(MpvEngineOperation.Play)
        override suspend fun pause(): MpvEngineResult<Unit> = success(MpvEngineOperation.Pause)
        override suspend fun stop(): MpvEngineResult<Unit> = success(MpvEngineOperation.Stop)
        override suspend fun seek(request: MpvSeekRequest): MpvEngineResult<Unit> =
            success(MpvEngineOperation.Seek)
        override suspend fun selectAudioTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> =
            success(MpvEngineOperation.SelectAudioTrack)
        override suspend fun selectSubtitleTrack(selection: MpvSubtitleSelection): MpvEngineResult<Unit> =
            success(MpvEngineOperation.SelectSubtitleTrack)
        override suspend fun selectVideoTrack(selection: MpvTrackSelection): MpvEngineResult<Unit> =
            success(MpvEngineOperation.SelectVideoTrack)
        override suspend fun selectSource(selection: MpvSourceSelection): MpvEngineResult<Unit> =
            success(MpvEngineOperation.SelectSource)
        override suspend fun setPlaybackSpeed(speed: me.paxton.yanamix.videoplayer.api.PlaybackSpeed): MpvEngineResult<Unit> =
            success(MpvEngineOperation.SetPlaybackSpeed)
        override suspend fun toggleStatsOverlay(): MpvEngineResult<Unit> =
            success(MpvEngineOperation.ToggleStatsOverlay)

        override suspend fun bindSurface(request: PlayerSurfaceRequest): MpvEngineResult<PlayerSurfaceHandle> {
            operations += MpvEngineOperation.BindSurface
            if (bindFailure) {
                return MpvEngineResult.Failure(
                    MpvEngineFailure(
                        operation = MpvEngineOperation.BindSurface,
                        message = "surface bind failed",
                    ),
                )
            }
            nextSurfaceId += 1
            return MpvEngineResult.Success(PlayerSurfaceHandle("surface-$nextSurfaceId"))
        }

        override suspend fun unbindSurface(handle: PlayerSurfaceHandle): MpvEngineResult<Unit> =
            success(MpvEngineOperation.UnbindSurface)

        override suspend fun release(): MpvEngineResult<Unit> = success(MpvEngineOperation.Release)

        private fun success(operation: MpvEngineOperation): MpvEngineResult<Unit> {
            operations += operation
            return MpvEngineResult.Success(Unit)
        }
    }
}
