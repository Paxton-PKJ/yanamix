package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.api.VideoEnhancementSupport
import me.paxton.yanamix.videoplayer.api.DesktopComposeCanvasPlayerSurface
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import org.openani.mediamp.mpv.MPVHandle

/**
 * 真实 native runtime 冒烟测试：验证 Windows 工厂能加载 MediaMP runtime（classpath 零配置提取）、
 * 创建/释放播放器且 surface 协议成立。无媒体播放（无网络/文件依赖），只覆盖生命周期与协议面。
 *
 * 非 Windows 环境跳过（该工厂在其它平台不会被 platformMediampMediaPlayerFactory 选中）。
 */
class WindowsMediampSmokeTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test
    fun anime4kPerformanceModeChangesMpvShaderList() {
        if (!isWindows) return
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            try {
                val adapter = assertIs<DesktopMediampMediaPlayer>(player)
                val support = assertIs<VideoEnhancementSupport>(adapter)
                val handle = assertIs<MPVHandle>(adapter.mediamp.impl)
                support.setVideoEnhancementVideoSize(640, 360)
                support.setVideoEnhancementViewport(1920, 1080)
                support.setVideoEnhancementMode(VideoEnhancementMode.Performance)
                withTimeout(60_000) {
                    while (!handle.getPropertyString("glsl-shaders").orEmpty().contains("Anime4K_Restore_CNN_S.glsl")) {
                        kotlinx.coroutines.yield()
                    }
                }
                support.setVideoEnhancementMode(VideoEnhancementMode.Off)
                withTimeout(60_000) {
                    while (handle.getPropertyString("glsl-shaders").orEmpty().contains("Anime4K_Restore_CNN_S.glsl")) {
                        kotlinx.coroutines.yield()
                    }
                }
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    @Test
    fun imageSubtitlesUseTheValidatedWindowsPgsProfile() {
        if (!isWindows) return
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            try {
                val adapter = assertIs<DesktopMediampMediaPlayer>(player)
                val handle = assertIs<MPVHandle>(adapter.mediamp.impl)
                assertEquals(
                    mapOf(
                        "blend-subtitles" to "video",
                        "sub-hdr-peak" to "sdr",
                        "image-subs-hdr-peak" to "sdr",
                        "image-subs-video-resolution" to "no",
                    ),
                    listOf(
                        "blend-subtitles",
                        "sub-hdr-peak",
                        "image-subs-hdr-peak",
                        "image-subs-video-resolution",
                    ).associateWith(handle::getPropertyString),
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    @Test
    fun createBindReleaseLifecycle() {
        if (!isWindows) return
        runBlocking {
            val factory = windowsMediampTestFactory()
            assertTrue(factory.capabilities.supportsSurfaceBinding)

            val player = withTimeout(60_000) { factory.createPlayer() }
            try {
                assertEquals(PlayerState.Idle, player.state.value)

                val bind = player.bindSurface(PlayerSurfaceRequest(DesktopComposeCanvasPlayerSurface()))
                val handle = assertIs<PlayerResult.Success<me.paxton.yanamix.videoplayer.api.PlayerSurfaceHandle>>(bind).value

                assertIs<PlayerResult.Success<Unit>>(player.unbindSurface(handle))
            } finally {
                val release = withContext(Dispatchers.IO) { player.release() }
                assertIs<PlayerResult.Success<Unit>>(release)
            }
            assertEquals(PlayerState.Released, player.state.value)

            // release 后所有操作显式失败，不静默成功。
            val afterRelease = player.play()
            assertIs<PlayerResult.Failure>(afterRelease)
        }
    }

    @Test
    fun surfaceBindingRejectsWrongSurfaceType() {
        if (!isWindows) return
        runBlocking {
            val factory = windowsMediampTestFactory()
            val player = withTimeout(60_000) { factory.createPlayer() }
            try {
                val wrongSurface = object : me.paxton.yanamix.videoplayer.api.PlayerSurface {}
                val result = player.bindSurface(PlayerSurfaceRequest(wrongSurface))
                val failure = assertIs<PlayerResult.Failure>(result)
                assertIs<me.paxton.yanamix.videoplayer.api.PlayerError.SurfaceBindingFailed>(failure.error)
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    @Test
    fun bindEmitsSurfaceChangedEventForAutoplayChain() {
        if (!isWindows) return
        runBlocking {
            val factory = windowsMediampTestFactory()
            val player = withTimeout(60_000) { factory.createPlayer() }
            try {
                player.bindSurface(PlayerSurfaceRequest(DesktopComposeCanvasPlayerSurface()))
                // events 带 replay：bind 先行、订阅在后也必须能读到 SurfaceChanged（宿主 autoplay 链依赖）。
                withTimeout(10_000) {
                    player.events.first { event ->
                        event is PlayerEvent.SurfaceChanged && event.handle != null
                    }
                }
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }
}
