package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import me.paxton.yanamix.videoplayer.api.VideoEnhancementSupport
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import me.paxton.yanamix.videoplayer.api.DesktopComposeCanvasPlayerSurface
import me.paxton.yanamix.videoplayer.api.PlayerSurfaceRequest
import org.junit.Assume.assumeTrue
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
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            // 该用例没有真实媒体：控制器只登记手动注入的尺寸。播放器初始化时 mediaProperties 会先送
            // 一次「视频尺寸未知」，若合成尺寸抢在那之前注入，这次回调会把尺寸覆盖回未知，性能模式
            // 随后被判为 Off，表现为忙轮询直到超时。故先等这次初始回调处理完再注入。
            // 三个等待点都由播放器自身的诊断（sink 的 prefix 固定为 yanamix/anime4k）驱动，
            // 不用忙轮询；60s 是既有 native 冒烟的边界，本轮沿用而非新增。
            val initialUnknownProcessed = CompletableDeferred<Unit>()
            val shaderAppended = CompletableDeferred<Unit>()
            val shaderRemoved = CompletableDeferred<Unit>()
            val sink = object : MpvLogSink {
                override fun beginSession(label: String?) = Unit

                // 该回调可能落在 mpv 事件线程或状态机线程上，实现必须非阻塞：只做字符串判断与
                // Deferred.complete，不做 IO、不加锁、不等待。
                override fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long) {
                    if (prefix != "yanamix/anime4k") return
                    when {
                        line == "trigger=video requested=Off effective=Off video=nullxnull viewport=0x0" ->
                            initialUnknownProcessed.complete(Unit)

                        line.startsWith("shader-append accepted=true path=") &&
                            line.endsWith("Anime4K_Restore_CNN_S.glsl") -> shaderAppended.complete(Unit)

                        line.startsWith("shader-remove accepted=true path=") &&
                            line.endsWith("Anime4K_Restore_CNN_S.glsl") -> shaderRemoved.complete(Unit)
                    }
                }
            }
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(
                    mainDispatcher = mediampTestMachineDispatcher(),
                    logSink = sink,
                ).createPlayer()
            }
            try {
                val adapter = assertIs<DesktopMediampMediaPlayer>(player)
                val support = assertIs<VideoEnhancementSupport>(adapter)
                val handle = assertIs<MPVHandle>(adapter.mediamp.impl)
                try {
                    withTimeout(60_000) {
                        initialUnknownProcessed.await()
                        support.setVideoEnhancementVideoSize(640, 360)
                        support.setVideoEnhancementViewport(1920, 1080)
                        support.setVideoEnhancementMode(VideoEnhancementMode.Performance)
                        shaderAppended.await()
                    }
                    // 回执只说明控制器把命令交给了 mpv。是否真的挂上 shader 以 mpv 自身属性为准，
                    // 并在状态机线程上读取，保证排在 append 命令之后。
                    val appliedShaders = assertNotNull(
                        withContext(adapter.mediamp.mainDispatcher) { handle.getPropertyString("glsl-shaders") },
                    )
                    assertTrue(appliedShaders.contains("Anime4K_Restore_CNN_S.glsl"))
                    support.setVideoEnhancementMode(VideoEnhancementMode.Off)
                    withTimeout(60_000) { shaderRemoved.await() }
                    val removedShaders = assertNotNull(
                        withContext(adapter.mediamp.mainDispatcher) { handle.getPropertyString("glsl-shaders") },
                    )
                    assertFalse(removedShaders.contains("Anime4K_Restore_CNN_S.glsl"))
                } finally {
                    // 断言失败时也要把增强状态收回去：同一状态机队列上，在刚入队的 Off 之后排一个
                    // 完成屏障再返回。它只保证本次实例的收尾顺序，不代替上面对初始回调的等待。
                    withContext(NonCancellable) {
                        support.setVideoEnhancementMode(VideoEnhancementMode.Off)
                        withContext(adapter.mediamp.mainDispatcher) { Unit }
                    }
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { player.release() }
            }
        }
    }

    @Test
    fun imageSubtitlesUseTheValidatedWindowsPgsProfile() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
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
        assumeTrue("MediaMP Windows runtime is required", isWindows)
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
        assumeTrue("MediaMP Windows runtime is required", isWindows)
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
        assumeTrue("MediaMP Windows runtime is required", isWindows)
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
