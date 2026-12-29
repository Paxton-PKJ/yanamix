package me.paxton.yanamix.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import java.awt.Component
import java.awt.Container
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import me.paxton.yanamix.videoplayer.backend.mediamp.MediampVideoSurface
import me.paxton.yanamix.videoplayer.backend.mediamp.mediampMediaPlayerFactory
import me.paxton.yanamix.window.WindowsComposeFullscreenController
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * 本地真实图形矩阵：真窗口 + 真 MediaMP surface + 本地真实视频。
 *
 * ## 覆盖层级（明确标注，不冒充全平台）
 *
 * 本测试用**生产**装配：
 * - 真 [ComposeWindow] + 公开 [MediampVideoSurface]（Compose 画布 Render API 路径）；
 * - 生产公开工厂 [mediampMediaPlayerFactory]（Windows 工厂 → 真实 libmpv）；
 * - 生产全屏入口 [WindowsComposeFullscreenController]（Win32 WINDOWPLACEMENT 无边框铺满，与 `main.kt`
 *   对 MediaMP 后端使用的正是同一实现）；
 * - 本地真实视频样片（ffmpeg 生成），**无 Surface 之外的网络/账号依赖**。
 *
 * 逐场景：首次打开、起播首帧、暂停、seek、原地换集（含非方形像素 SAR 样片）、窗口放大/缩小、
 * 最小化恢复、全屏进出、退出后再进入。
 *
 * ## 截图纪律（本轮的修正重点）
 *
 * 早前按 `window.bounds` 抓屏并不能证明测试窗口在前景，抓到的可能是别人的窗口/桌面。现在每张图都经
 * [ForegroundTestWindow]：
 * - 唯一标题 + Win32 `GetForegroundWindow` **确认本窗口确实在前台**（确认不了就抛错，绝不用别人的窗口
 *   冒充证据）；
 * - 只截**客户区**（真实 ClientRect→屏幕坐标，不含标题栏/边框）；
 * - 视频场景**轮询到真实视频像素**（亮度非均匀）才保存——`FirstFrameRendered` 只说明 mpv 交了首帧，窗口
 *   合成可能还没跟上；起播后还比较两帧差异确认画面确在**活动**（用真实 `PositionChanged` 驱动第二帧，
 *   不是固定 sleep）。
 *
 * ## renderer/GPU/驱动口径
 *
 * - **请求 renderer**：反射读 `SkikoProperties.renderApi`（`skiko.renderApi` / `SKIKO_RENDER_API`）；
 * - **实际 renderer**：反射读窗口内 [org.jetbrains.skiko.SkiaLayer] 的 `getRenderApi()`（渲染**实际生效**
 *   的后端）；当 shell 显式注入 `SKIKO_RENDER_API` 时断言两者一致——不凭「请求参数」称通过；
 * - **GPU/驱动**：由测试外围（PowerShell WMI `Win32_VideoController`）另行采集，测试内不伪造。
 *
 * 缺 Windows / 无图形会话 / 缺样片时用 JUnit `Assume` 显式跳过。各 `withTimeout` 只是测试终止预算。
 */
class MediampLocalGraphicsMatrixTest {

    /** 视频画面亮度非均匀的最小标准差：全黑/纯色（没渲染出内容）会被拒绝。 */
    private val minLuminanceStdDev = 20.0

    /** 起播后两帧之间活动变化的最小像素占比：证明是**活动视频**而非静态图。 */
    private val minMotionFraction = 0.01

    @Test(timeout = 300_000)
    fun localVideoWindowScenarioMatrix() {
        assumeTrue(
            "MediaMP Windows runtime is required",
            "windows" in System.getProperty("os.name").orEmpty().lowercase(),
        )
        assumeTrue(
            "a real graphics session is required to create a ComposeWindow",
            !GraphicsEnvironment.isHeadless(),
        )
        val fixtures = fixturesDir()
        assumeTrue("$FIXTURES_ENV must point to an existing directory with the local clips", fixtures != null)

        runBlocking {
            val outputDir = outputDir().also { it.mkdirs() }
            val graphicsLog = CollectingLogSink()
            val factory = mediampMediaPlayerFactory(logSink = graphicsLog)
            val requested = requestedRenderApi()
            println("[graphics] requestedRenderer(skiko.renderApi)=$requested")

            val primary = fixtures!!.resolve("standard-16x9.mp4").toUri().toString()
            val sar = fixtures.resolve("non-square-720x576-sar64-45.mp4").toUri().toString()

            val (window, player) = openPlayerWindow(factory)
            val foreground = ForegroundTestWindow.show(window)
            val recorder = PlayerEventRecorder(player)
            try {
                // 实际生效的渲染后端（不是请求值）；显式请求时必须与请求一致。
                val actual = actualRenderApi(window)
                println("[graphics] actualRenderer(skiaLayer.renderApi)=$actual")
                assertNotNull(actual, "the effective Skia render api must be readable (it is the real-backend evidence)")
                val explicitRequest = System.getenv("SKIKO_RENDER_API")
                if (!explicitRequest.isNullOrBlank()) {
                    assertEquals(
                        explicitRequest.uppercase(),
                        actual.uppercase(),
                        "with SKIKO_RENDER_API=$explicitRequest the effective Skia render api must really be " +
                            "$explicitRequest (a requested parameter alone is not evidence)",
                    )
                }
                reportMetrics(window, "opened")

                // 1) 首次打开（暂停态 Ready）：跨界等待 SourceChanged 后再截。
                val markOpen = recorder.mark()
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(60_000) { player.load(media("open", primary), null) },
                )
                recorder.awaitAfter(markOpen, "SourceChanged(open-src)") {
                    it is PlayerEvent.SourceChanged && it.sourceId == "open-src"
                }
                // load() 无播放意图时不得开始播放。命令路径给 Ready，但上游快照可能随后把「已装载但暂停」
                // 投影成 Paused——**OpenGL 渲染路径实测为 Paused、D3D 路径为 Ready**（同一代码、仅渲染后端不同）。
                // 这是适配器状态投影的时序细节，不在本测试范围；此处只断言「没有开始播放」并记录实测值。
                val afterLoad = player.state.value
                assertTrue(
                    afterLoad == PlayerState.Ready || afterLoad == PlayerState.Paused,
                    "load() without play intent must not start playback (state=$afterLoad)",
                )
                println("[graphics] state after load-without-play=$afterLoad")
                captureScene(foreground, outputDir, "01-first-open-ready")

                // 2) 起播 + 首帧（只认本次装载边界之后的 FirstFrameRendered，避免命中旧 replay）。
                val markPlay = recorder.mark()
                assertIs<PlayerResult.Success<Unit>>(player.play())
                recorder.awaitAfter(markPlay, "FirstFrameRendered after play") { it is PlayerEvent.FirstFrameRendered }
                assertEquals(PlayerState.Playing, player.state.value)
                val firstFrame = captureLiveVideoScene(foreground, outputDir, "02-first-frame-playing")
                println("[graphics] actualRenderer(after-first-frame)=${actualRenderApi(window)}")
                // 起播后确实在**活动**：用真实进度事件驱动第二帧（不靠 sleep），比较两帧差异。
                recorder.awaitAfter(markPlay, "playback to advance past 1.2s") {
                    it is PlayerEvent.PositionChanged && it.position.position > 1_200.milliseconds
                }
                val firstFrameLater = foreground.awaitClientCondition(
                    description = "live video pixels for the motion sample",
                    budgetMs = 20_000,
                ) { it.luminanceStdDev() > minLuminanceStdDev }
                val motion = firstFrame.changedFraction(firstFrameLater)
                println("[graphics] first-frame motion fraction=$motion")
                assertTrue(
                    motion > minMotionFraction,
                    "the video must actually be moving between two live captures (changed fraction=$motion)",
                )

                // 真实渲染路径取证（来自 MediaMP/mpv 运行日志，不是请求参数）：VO、硬件解码。
                val renderFacts = graphicsLog.lines.filter {
                    it.contains("device on adapter") || it.contains("via D3D") || it.contains("via OpenGL") ||
                        it.contains("VO: [libmpv]") || it.contains("hardware decoding") ||
                        it.contains("buffer ring allocated")
                }
                renderFacts.forEach { println("[graphics][runtime] $it") }
                assertTrue(
                    renderFacts.any { it.contains("VO: [libmpv]") },
                    "the real mpv VO line must be observed (proves an actual render path ran)",
                )
                // 硬件解码只是**记录**，不作为所有机器的强制门槛：不同 GPU/驱动可能走不同解码路径。
                println(
                    "[graphics] decoder evidence=" +
                        (renderFacts.firstOrNull { it.contains("hardware decoding") } ?: "<no hw-decoding line observed>"),
                )

                // 3) 暂停。
                assertIs<PlayerResult.Success<Unit>>(player.pause())
                assertEquals(PlayerState.Paused, player.state.value)
                captureLiveVideoScene(foreground, outputDir, "03-paused")

                // 4) seek（暂停态 seek 完成信号；目标落在样片实际时长内）。
                val markSeek = recorder.mark()
                assertIs<PlayerResult.Success<Unit>>(player.seek(PlayerPosition(4.seconds, 8.seconds)))
                recorder.awaitAfter(markSeek, "SeekCompleted") { it is PlayerEvent.SeekCompleted }
                captureLiveVideoScene(foreground, outputDir, "04-seek")

                // 5) 原地换集：换成非方形像素 SAR 样片，同一实例、同一 surface。
                assertIs<PlayerResult.Success<Unit>>(player.stop())
                val markSar = recorder.mark()
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(60_000) { player.load(media("sar-episode", sar), PlayerPosition(2.seconds, 8.seconds)) },
                )
                recorder.awaitAfter(markSar, "SourceChanged(sar-episode-src)") {
                    it is PlayerEvent.SourceChanged && it.sourceId == "sar-episode-src"
                }
                assertIs<PlayerResult.Success<Unit>>(player.play())
                recorder.awaitAfter(markSar, "FirstFrameRendered for the SAR episode") {
                    it is PlayerEvent.FirstFrameRendered
                }
                assertEquals(PlayerState.Playing, player.state.value)
                captureLiveVideoScene(foreground, outputDir, "05-in-place-episode-sar")

                // 6) 窗口缩放（放大 / 缩小），surface 应随之重绘。
                resize(window, 1200, 700)
                captureLiveVideoScene(foreground, outputDir, "06-resize-large")
                resize(window, 420, 300)
                captureLiveVideoScene(foreground, outputDir, "07-resize-small")

                // 7) 最小化恢复（最小化期间窗口不可见，**不截图**；恢复后再确认前台并截一张）。
                withContext(Dispatchers.Swing) { window.extendedState = Frame.ICONIFIED }
                assertTrue(
                    withContext(Dispatchers.Swing) { window.extendedState and Frame.ICONIFIED != 0 },
                    "ICONIFIED extended state must be observable while minimized",
                )
                withContext(Dispatchers.Swing) { window.extendedState = Frame.NORMAL }
                assertEquals(PlayerState.Playing, player.state.value, "minimize/restore must not change playback")
                captureLiveVideoScene(foreground, outputDir, "08-minimize-restored")

                // 8) 全屏进出（生产过程入口）。
                val fullscreen = withContext(Dispatchers.Swing) { WindowsComposeFullscreenController(window) }
                withContext(Dispatchers.Swing) { fullscreen.apply(true) }
                assertTrue(fullscreen.isFullscreen, "production fullscreen controller must report fullscreen")
                captureLiveVideoScene(foreground, outputDir, "09-fullscreen")
                withContext(Dispatchers.Swing) { fullscreen.apply(false) }
                assertTrue(!fullscreen.isFullscreen, "exiting fullscreen must clear the controller state")
                captureLiveVideoScene(foreground, outputDir, "10-fullscreen-exited")

                println("[graphics] scenes written to ${outputDir.absolutePath}")
            } finally {
                recorder.close()
                foreground.releaseForegroundPin()
                disposeWindow(window)
                withContext(NonCancellable + Dispatchers.IO) { player.release() }
            }

            // 9) 退出后再进入：新实例 + 新窗口可创建并播放。
            val (window2, player2) = openPlayerWindow(factory)
            val foreground2 = ForegroundTestWindow.show(window2)
            val recorder2 = PlayerEventRecorder(player2)
            try {
                val markReentry = recorder2.mark()
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(60_000) { player2.load(media("reentry", primary), null) },
                )
                assertIs<PlayerResult.Success<Unit>>(player2.play())
                recorder2.awaitAfter(markReentry, "FirstFrameRendered after re-entry play") {
                    it is PlayerEvent.FirstFrameRendered
                }
                assertEquals(PlayerState.Playing, player2.state.value)
                captureLiveVideoScene(foreground2, outputDir, "11-exit-and-reenter")
            } finally {
                recorder2.close()
                foreground2.releaseForegroundPin()
                disposeWindow(window2)
                withContext(NonCancellable + Dispatchers.IO) { player2.release() }
            }
        }
    }

    // ---------------------------------------------------------------- window lifecycle

    /**
     * 先建窗口（保持 EDT 存活、身份稳定）**再**创建播放器：生产工厂用 `Dispatchers.Main`（EDT）作 MediaMP
     * 状态机线程，若在无可显示窗口、事件队列空闲时创建，EDT 可能已终止并在随后被重建，导致 play() 时的
     * 线程身份与构造时捕获的不一致（MediaMP 抛 `must be called on the player's main-dispatcher thread`）。
     * 窗口先可见即锁定 EDT 身份，播放器在其后创建，全程同一线程。
     */
    private suspend fun openPlayerWindow(factory: MediaPlayerFactory): Pair<ComposeWindow, MediaPlayer> {
        val playerState = mutableStateOf<MediaPlayer?>(null)
        val window = withContext(Dispatchers.Swing) {
            ComposeWindow().also { created ->
                created.setSize(960, 540)
                created.setContent {
                    val current = playerState.value
                    if (current != null) {
                        MediampVideoSurface(current, Modifier.fillMaxSize())
                    } else {
                        Box(Modifier.fillMaxSize())
                    }
                }
                created.isVisible = true
            }
        }
        val player = withTimeout(60_000) { factory.createPlayer() }
        withContext(Dispatchers.Swing) { playerState.value = player }
        return window to player
    }

    private suspend fun disposeWindow(window: ComposeWindow) {
        withContext(NonCancellable + Dispatchers.Swing) { window.dispose() }
    }

    private suspend fun resize(window: ComposeWindow, width: Int, height: Int) {
        withContext(Dispatchers.Swing) { window.setSize(width, height) }
        reportMetrics(window, "resize-${width}x$height")
    }

    private suspend fun reportMetrics(window: ComposeWindow, label: String) {
        withContext(Dispatchers.Swing) {
            val transform = window.graphicsConfiguration.defaultTransform
            println(
                "[graphics][$label] awtLogical=${window.width}x${window.height} " +
                    "defaultTransformScale=${transform.scaleX}x${transform.scaleY} physicalPixels=" +
                    "${Math.round(window.width * transform.scaleX)}x${Math.round(window.height * transform.scaleY)}",
            )
        }
    }

    // ---------------------------------------------------------------- capture

    /** 确认窗口仍在**客户区前台**、只截客户区并保存；窗口已非前台则 [ForegroundTestWindow.awaitForeground] 抛错。 */
    private suspend fun captureScene(
        foreground: ForegroundTestWindow,
        dir: File,
        name: String,
    ): BufferedImage {
        foreground.awaitForeground()
        val clientRect = foreground.clientRect()
        val image = foreground.captureClientArea()
        val file = File(dir, "$name.png")
        withContext(Dispatchers.IO) { ImageIO.write(image, "png", file) }
        println("[graphics] captured ${file.name} ${image.width}x${image.height} clientRect=$clientRect")
        return image
    }

    /**
     * **像素内容确认后**才保存：轮询客户区直到真实视频像素出现（亮度非均匀）。
     *
     * `FirstFrameRendered` 只表示 mpv 已把首帧交给呈现路径，窗口合成可能还没跟上——此时截到的可能是接近
     * 全黑的帧。全量并发跑时这会真的发生（实测 stddev≈1.2）。这里以**可观察像素条件**驱动，而不是抓一张
     * 立即断言或固定 sleep。
     */
    private suspend fun captureLiveVideoScene(
        foreground: ForegroundTestWindow,
        dir: File,
        name: String,
    ): BufferedImage {
        val image = foreground.awaitClientCondition(
            description = "non-uniform live video pixels for '$name'",
            budgetMs = 20_000,
        ) { it.luminanceStdDev() > minLuminanceStdDev }
        val file = File(dir, "$name.png")
        withContext(Dispatchers.IO) { ImageIO.write(image, "png", file) }
        println("[graphics] captured ${file.name} ${image.width}x${image.height} stddev=${image.luminanceStdDev()}")
        return image
    }

    // ---------------------------------------------------------------- renderer introspection

    private fun requestedRenderApi(): String = runCatching {
        val props = Class.forName("org.jetbrains.skiko.SkikoProperties")
        val instance = props.getField("INSTANCE").get(null)
        props.getMethod("getRenderApi").invoke(instance).toString()
    }.getOrElse { "unavailable: ${it.message}" }

    private fun actualRenderApi(window: ComposeWindow): String? = runCatching {
        val layer = findSkiaLayer(window) ?: return@runCatching null
        layer.javaClass.getMethod("getRenderApi").invoke(layer)?.toString()
    }.getOrElse { "unavailable: ${it.message}" }

    private fun findSkiaLayer(component: Component): Any? {
        // 必须按**真实类型**判断：org.jetbrains.skiko 包下还有 SkiaLayer$1 之类嵌套/匿名类（不是层本身，
        // 也没有 getRenderApi），按类名前缀匹配会误命中并让反射失败。
        if (skiaLayerClass?.isInstance(component) == true) return component
        if (component is Container) {
            for (child in component.components) {
                findSkiaLayer(child)?.let { return it }
            }
        }
        return null
    }

    // ---------------------------------------------------------------- fixtures

    private fun media(id: String, uri: String): PlayerMedia = PlayerMedia(
        id = id,
        title = id,
        duration = 30.seconds,
        sources = listOf(PlayerMediaSource(id = "$id-src", uri = uri)),
    )

    private fun fixturesDir(): Path? {
        val raw = System.getenv(FIXTURES_ENV) ?: return null
        val dir = Path.of(raw)
        if (!Files.isDirectory(dir)) return null
        val required = listOf("standard-16x9.mp4", "non-square-720x576-sar64-45.mp4")
        if (required.any { !Files.isRegularFile(dir.resolve(it)) }) return null
        return dir
    }

    private fun outputDir(): File {
        val raw = System.getenv("YANAMIX_GRAPHICS_OUTPUT")
        return if (!raw.isNullOrBlank()) File(raw) else File(System.getProperty("java.io.tmpdir"), "yanamix-graphics")
    }

    private companion object {
        const val FIXTURES_ENV = "YANAMIX_MEDIAMP_DISPLAY_SIZE_FIXTURES"

        /** 真实 Skia 层的类型：用于在组件树里精确定位层，而不是误命中同包下的匿名/嵌套类。 */
        val skiaLayerClass: Class<*>? = runCatching { Class.forName("org.jetbrains.skiko.SkiaLayer") }.getOrNull()
    }
}

/** 采集真实 mpv/MediaMP 运行日志行（渲染路径取证），跑在 mpv 日志回调线程上，实现必须非阻塞。 */
private class CollectingLogSink : MpvLogSink {
    val lines = java.util.concurrent.CopyOnWriteArrayList<String>()
    override fun beginSession(label: String?) = Unit
    override fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long) {
        lines.add("[$prefix] $line")
    }
}
