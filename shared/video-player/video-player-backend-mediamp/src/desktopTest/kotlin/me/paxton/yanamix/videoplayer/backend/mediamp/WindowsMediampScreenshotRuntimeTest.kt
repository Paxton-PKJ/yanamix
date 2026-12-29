package me.paxton.yanamix.videoplayer.backend.mediamp

import androidx.compose.ui.awt.ComposeWindow
import java.awt.Component
import java.awt.Container
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerPosition
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerScreenshot
import me.paxton.yanamix.videoplayer.api.PlayerScreenshotSupport
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState
import org.junit.Assume.assumeTrue

/**
 * 真实 MediaMP + 公开 surface 下的截图取证：播放态与暂停态各导出一张 PNG，并**独立解码**它。
 *
 * ## 为什么必须真窗口
 *
 * MediaMP 0.5 的 Windows 首次 open 依赖实际 SkiaLayer redrawer，`takeScreenshotImpl` 的主路径也要求
 * `ringBackend` 存在（surface 已挂载）且 `dwidth/dheight > 0`，否则它会退到 mpv `screenshot-to-file` 兜底。
 * 因此只有「真窗口 + 公开 [MediampVideoSurface]」才能覆盖生产实际走的路径。见 [withMediampTestSurfaceWindow]。
 *
 * ## 断言边界
 *
 * 断言的是**产物**：PNG 头、ImageIO 可解码、**尺寸等于合成源（640×360）**、画面非纯色、截图前后播放
 * 状态不变。窗口刻意取一个**不同于 640×360** 的尺寸（且宽高比不同）——这样「导出图恰好是 640×360」就
 * 排除了「截的是被 letterbox 的 surface」「截的是窗口客户区」两种可能，也不会退化成用
 * `result.width == ImageIO.width` 自证。
 *
 * 不断言像素内容等同于某种「画质」——像素方差只说明「有画面」，不说明画面正确或清晰
 * （与 `docs/development/quality.md` 的既有边界一致）。
 *
 * ## 渲染后端（D3D / OpenGL）
 *
 * Skiko 的后端由 `skiko.renderApi` / `SKIKO_RENDER_API` 决定；本模块的 `desktopTest` 会把宿主端的
 * `-Pyanamix.skiko.renderApi=...` 或 `YANAMIX_SKIKO_RENDER_API` 转发进 worker。运行报告里同时打印
 * **请求值**与**实际生效值**（反射读 SkiaLayer）；实际值取不到即断言失败（否则「OpenGL 用例」可能
 * 其实跑在 D3D 上，证据名不副实），显式请求时两者还必须一致。
 *
 * 无 Windows 或图形会话不可用时以 JUnit `Assume` 显式跳过，不靠 return 假装通过。
 */
class WindowsMediampScreenshotRuntimeTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    /** 合成源尺寸。导出图必须等于它（见类注释「断言边界」）。 */
    private val sourceWidth = 640
    private val sourceHeight = 360

    /**
     * 测试窗口尺寸：**刻意不同于** 640×360，且宽高比也不同（900/500 = 1.8 vs 640/360 ≈ 1.78）。
     * 若导出图是被 letterbox 的 surface 尺寸，就会是 900×500（含上下/左右黑边），从而被尺寸断言抓住。
     */
    private val windowWidth = 900
    private val windowHeight = 500

    /** 合成的 lavfi 测试图：纯本地解码，无网络/文件依赖；testsrc2 是彩色+运动图案，非纯色。 */
    private val sourceUri = "av://lavfi:testsrc2=duration=30:size=640x360:rate=30"

    /** 判定「有画面」的最低亮度标准差；全黑/纯色帧会被这条拒绝。 */
    private val minLuminanceStdDev = 10.0

    @Test
    fun playingAndPausedFramesComeBackAsDecodablePngs() = runBlocking {
        assumeScreenshotPreconditions()
        withScreenshotPlayer { player, window ->
            val support = assertIs<PlayerScreenshotSupport>(
                player,
                "the Windows MediaMP adapter must expose PlayerScreenshotSupport",
            )
            reportRenderer(window, "before-load")

            // 未装载媒体：必须是**局部**失败，且不改变任何公共状态。
            val beforeLoad = assertIs<PlayerResult.Failure>(support.captureScreenshot())
            assertIs<PlayerError.InvalidState>(beforeLoad.error)
            assertEquals(PlayerState.Idle, player.state.value, "a rejected capture must not touch the player state")

            // 首帧同步：订阅必须**先于** load 真正建立。用 `CoroutineStart.UNDISPATCHED`——async 会同步跑到
            // 第一个挂起点（SharedFlow 的订阅注册与 replay 排空都在挂起前同步完成），而非默认调度下「只排队
            // 不执行」；否则 load 可能先发出 FirstFrameRendered，测试靠 replay=32 重放恰好命中，看起来通过却
            // 并没有验证「订阅先于 load」。`first {}` 挂在 player.events（replay=32）上，本类所有订阅点同此口径。
            coroutineScope {
                val firstFrame = async(start = CoroutineStart.UNDISPATCHED) {
                    player.events.first { it is PlayerEvent.FirstFrameRendered }
                }
                assertIs<PlayerResult.Success<Unit>>(withTimeout(60_000) { player.load(syntheticMedia("shot"), null) })
                assertIs<PlayerResult.Success<Unit>>(player.play())
                withTimeout(30_000) { firstFrame.await() }
            }

            val playingShot = captureAndDecode(support, "playing", window)
            assertEquals(
                PlayerState.Playing,
                player.state.value,
                "capturing a screenshot must not pause or otherwise disturb playback",
            )

            assertIs<PlayerResult.Success<Unit>>(player.pause())
            assertEquals(PlayerState.Paused, player.state.value)
            val pausedShot = captureAndDecode(support, "paused", window)
            assertEquals(
                PlayerState.Paused,
                player.state.value,
                "capturing a screenshot while paused must not resume playback",
            )

            println(
                "[screenshot] playing=${playingShot.width}x${playingShot.height} " +
                    "paused=${pausedShot.width}x${pausedShot.height} evidence=${evidenceDir().absolutePath}",
            )
        }
    }

    /**
     * 受控字幕实验：给合成源挂一条**外挂 SRT**（纯绿色大字），测量它是否进入导出图。
     *
     * 为什么必须带对照组：测试图案本身（testsrc2）就有绿色区域，「图里有绿色像素」单独什么都证明不了
     * ——那是把图案当成字幕。因此这里**固定同一帧**（暂停后画面不再前进），先带字幕截一次、再关掉字幕轨
     * 重新渲染同一帧截一次，只有两者之差才归因于字幕。
     *
     * 为什么这条结论不能靠源码单独得出：项目设了 `blend-subtitles=video`（图形字幕在视频坐标/色彩路径里
     * 合成），而上游 `renderFramePixels` 是「重新渲染当前帧」而不是简单复制——含不含字幕取决于该渲染路径
     * 是否带上字幕合成，源码层面无法单独证明。
     *
     * seek 的同步口径：seek 的订阅用 `CoroutineStart.UNDISPATCHED` 发起——它在 `async` 返回前就**同步**完成
     * 订阅注册并排空 replay（此刻 `seekIssued` 仍为 false，replay 里的旧 SeekCompleted 被谓词 `&& seekIssued`
     * 挡下），随后挂起等待新事件；**订阅挂起之后**才置 `seekIssued=true` 并发起 seek。这样被接受的
     * SeekCompleted 一定产生于本次 seek，而不是靠 replay 命中旧事件——默认调度的 `async` 只排队不执行，
     * `seekIssued` 会在订阅真正开始前就被置位，旧口径「先订阅排除 replay」不成立，故改为此。**不**按位置过滤
     * ——mpv 的落点未必等于请求位置（本轮实测 requested=2s、landed≈1.166s，导出帧内嵌时间码为
     * `00:00:01.167`，与该落点一致）。因此本实验只宣称「同一暂停帧下字幕 on/off 的像素差」，**不**宣称请求
     * 的 2s 已生效、也不把导出帧当作「seek 到的那一帧」；「非 2 秒落点」只作为该受控 lavfi 实验的观察记录，
     * **不**推广成普通媒体 seek 的功能结论。
     *
     * 断言：带字幕帧的绿色像素**严格多于**关字幕帧。这是本项目在**实测**（D3D 与 OpenGL 两条路径各自
     * 复跑本用例）之后才收紧的断言：若某平台/驱动实测为「不含」，本用例会红，那时应改回记录式并说明
     * 该平台差异，而不是悄悄放宽阈值。
     */
    @Test
    fun externalSubtitleIsBlendedIntoTheExportedFrame() = runBlocking {
        assumeScreenshotPreconditions()
        val srtFile = File(evidenceDir(), "subtitle-probe.srt").apply {
            writeText(
                """
                1
                00:00:00,000 --> 00:00:30,000
                <font color="#00FF00">██████████████████████</font>
                <font color="#00FF00">██████████████████████</font>
                <font color="#00FF00">██████████████████████</font>

                """.trimIndent(),
            )
        }
        withScreenshotPlayer { player, window ->
            val support = assertIs<PlayerScreenshotSupport>(player)
            coroutineScope {
                // 同样 UNDISPATCHED：订阅先于 load 真正建立（口径见 playingAndPausedFrames… 用例内的说明）。
                val firstFrame = async(start = CoroutineStart.UNDISPATCHED) {
                    player.events.first { it is PlayerEvent.FirstFrameRendered }
                }
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(60_000) { player.load(mediaWithExternalSubtitle(srtFile), null) },
                )
                assertIs<PlayerResult.Success<Unit>>(player.play())
                withTimeout(30_000) { firstFrame.await() }
            }

            // 外挂字幕在首帧信号之后经 sub-add 注入。seek 之后暂停，使两次捕获取自同一静止帧。
            //
            // 事件边界（UNDISPATCHED）：订阅必须**同步**跑到挂起点才从 async 返回，从而在「置 seekIssued /
            // 发起 seek」之前就完成注册并排空 replay（旧 SeekCompleted 在 seekIssued=false 时被谓词挡下）。
            // 默认调度的 async 只排队不执行，seekIssued 会先于订阅真正开始就被置位，旧注释「先订阅排除 replay」
            // 并不成立——故改成显式顺序。注意 mpv 落点不一定等于请求位置：本轮实测 requested=2s 时 landed≈1.166s
            // （见下方 println 证据），故本实验**不**宣称导出帧反映 seek 目标，只要求 on/off 两次截的是同一暂停帧。
            val target = 2.seconds
            coroutineScope {
                var seekIssued = false
                val seekCompleted = async(start = CoroutineStart.UNDISPATCHED) {
                    player.events.first { it is PlayerEvent.SeekCompleted && seekIssued } as PlayerEvent.SeekCompleted
                }
                // 走到这里时订阅已注册、replay 已排空并挂起等待新事件，才置位并发起本次 seek。
                seekIssued = true
                assertIs<PlayerResult.Success<Unit>>(player.seek(PlayerPosition(target, 30.seconds)))
                val completed = withTimeout(10_000) { seekCompleted.await() }
                println("[screenshot][seek] requested=$target landed=${completed.position.position}")
            }
            assertIs<PlayerResult.Success<Unit>>(player.pause())
            assertEquals(PlayerState.Paused, player.state.value)

            val subtitleOn = captureAndDecode(support, "subtitle-on", window)
            val greenOn = greenPixelCount(subtitleOn)

            // 对照组：关掉字幕轨后重新渲染同一帧。
            assertIs<PlayerResult.Success<Unit>>(player.selectSubtitleTrack(null))
            val subtitleOff = captureAndDecode(support, "subtitle-off", window)
            val greenOff = greenPixelCount(subtitleOff)

            println(
                "[screenshot][subtitle] greenWithSubtitle=$greenOn greenWithoutSubtitle=$greenOff " +
                    "totalPixels=${subtitleOn.width * subtitleOn.height}",
            )
            assertTrue(
                greenOn > greenOff,
                "the external subtitle must be blended into the exported frame " +
                    "(green pixels with=$greenOn without=$greenOff)",
            )
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun assumeScreenshotPreconditions() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        assumeGraphicsEnvironment()
    }

    private suspend fun withScreenshotPlayer(block: suspend (MediaPlayer, ComposeWindow) -> Unit) {
        val factory = windowsMediampTestFactory()
        val player = withTimeout(60_000) { factory.createPlayer() }
        try {
            withMediampTestSurfaceWindow(player, windowWidth, windowHeight) { window -> block(player, window) }
        } finally {
            withContext(Dispatchers.IO) { player.release() }
        }
    }

    /**
     * 捕获一次并**独立解码**验真：PNG 可解码、尺寸等于合成源、画面不是纯色；同时把 PNG 落盘作为证据。
     * 尺寸断言用**合成源的** 640×360，而不是 `result.width == ImageIO.width`（那只证明两个同源字段自洽）。
     */
    private suspend fun captureAndDecode(
        support: PlayerScreenshotSupport,
        label: String,
        window: ComposeWindow?,
    ): BufferedImage {
        val result = withTimeout(30_000) { support.captureScreenshot() }
        val screenshot: PlayerScreenshot = assertIs<PlayerResult.Success<PlayerScreenshot>>(
            result,
            "capture '$label' must succeed",
        ).value
        assertTrue(screenshot.pngBytes.size > 0, "capture '$label' returned no bytes")
        val image = assertNotNull(
            ImageIO.read(ByteArrayInputStream(screenshot.pngBytes)),
            "capture '$label' bytes must decode as an image",
        )
        assertEquals(
            sourceWidth,
            image.width,
            "capture '$label' must be the synthetic source width, not the letterboxed surface/window",
        )
        assertEquals(sourceHeight, image.height, "capture '$label' must be the synthetic source height")
        assertEquals(screenshot.width, image.width, "the reported width must match the decoded PNG")
        assertEquals(screenshot.height, image.height, "the reported height must match the decoded PNG")
        val stdDev = image.luminanceStdDev()
        assertTrue(
            stdDev > minLuminanceStdDev,
            "capture '$label' looks like a flat (black/blank) frame: luminance stddev=$stdDev",
        )
        val file = File(evidenceDir(), "$label-${rendererLabel(window)}.png")
        withContext(Dispatchers.IO) { file.writeBytes(screenshot.pngBytes) }
        println(
            "[screenshot] $label -> ${file.name} ${image.width}x${image.height} " +
                "stddev=${"%.2f".format(stdDev)} bytes=${screenshot.pngBytes.size}",
        )
        return image
    }

    private fun mediaWithExternalSubtitle(srtFile: File): PlayerMedia {
        val subtitle = PlayerSubtitleTrack(
            id = "ext-sub",
            codec = "srt",
            language = "zho",
            displayName = "probe",
            url = srtFile.absolutePath,
            isExternal = true,
        )
        return PlayerMedia(
            id = "subtitle-probe",
            title = "subtitle-probe",
            duration = 30.seconds,
            sources = listOf(
                PlayerMediaSource(
                    id = "subtitle-probe-src",
                    uri = sourceUri,
                    tracks = PlayerTracks(
                        video = listOf(PlayerVideoTrack("v1", "h264", width = 640, height = 360)),
                        subtitles = listOf(subtitle),
                    ),
                    selectedTracks = SelectedTrackState(sourceId = "subtitle-probe-src", subtitleTrackId = subtitle.id),
                ),
            ),
            tracks = PlayerTracks(
                video = listOf(PlayerVideoTrack("v1", "h264", width = 640, height = 360)),
                subtitles = listOf(subtitle),
            ),
        )
    }

    private fun syntheticMedia(id: String): PlayerMedia = PlayerMedia(
        id = id,
        title = id,
        duration = 30.seconds,
        sources = listOf(
            PlayerMediaSource(
                id = "$id-src",
                uri = sourceUri,
                tracks = PlayerTracks(video = listOf(PlayerVideoTrack("v1", "h264", width = 640, height = 360))),
            ),
        ),
        tracks = PlayerTracks(video = listOf(PlayerVideoTrack("v1", "h264", width = 640, height = 360))),
    )

    // ------------------------------------------------------- renderer introspection

    /**
     * 打印请求与实际生效的 Skiko 渲染后端。**实际值必须可读**（取不到即断言失败）——否则「OpenGL 用例」
     * 可能实际跑在 D3D 上，证据就名不副实。显式请求（`skiko.renderApi` / `SKIKO_RENDER_API`）时两者必须一致。
     */
    private fun reportRenderer(window: ComposeWindow?, label: String) {
        val requested = System.getenv("SKIKO_RENDER_API")
        val actual = actualRenderApi(window)
        println("[screenshot][renderer][$label] requested=${requested ?: "<default>"} actual=$actual")
        assertNotNull(
            actual,
            "the effective Skiko render api must be readable, otherwise the D3D/OpenGL claim is unverifiable",
        )
        val explicit = System.getProperty("skiko.renderApi") ?: requested
        if (!explicit.isNullOrBlank()) {
            assertEquals(
                explicit.uppercase(),
                actual.uppercase(),
                "with skiko.renderApi=$explicit the effective Skia render api must really be $explicit",
            )
        }
    }

    private fun rendererLabel(window: ComposeWindow?): String =
        (actualRenderApi(window) ?: "unknown").lowercase()

    private fun actualRenderApi(window: ComposeWindow?): String? = runCatching {
        val layer = window?.let { findSkiaLayer(it) } ?: return@runCatching null
        layer.javaClass.getMethod("getRenderApi").invoke(layer)?.toString()
    }.getOrNull()

    private fun findSkiaLayer(component: Component): Any? {
        // 必须按真实类型判断：org.jetbrains.skiko 包下还有 SkiaLayer$1 之类嵌套类，按前缀匹配会误命中。
        if (skiaLayerClass?.isInstance(component) == true) return component
        if (component is Container) {
            for (child in component.components) {
                findSkiaLayer(child)?.let { return it }
            }
        }
        return null
    }

    // ------------------------------------------------------------------ pixels

    /** 亮度标准差（0..255 灰度）。全黑/纯色帧接近 0；有内容的帧显著大于 0。 */
    private fun BufferedImage.luminanceStdDev(): Double {
        var sum = 0.0
        var sumOfSquares = 0.0
        val count = width * height
        for (x in 0 until width) {
            for (y in 0 until height) {
                val rgb = getRGB(x, y)
                val r = (rgb shr 16) and 0xFF
                val g = (rgb shr 8) and 0xFF
                val b = rgb and 0xFF
                val luminance = (r * 299 + g * 587 + b * 114) / 1000.0
                sum += luminance
                sumOfSquares += luminance * luminance
            }
        }
        val mean = sum / count
        return kotlin.math.sqrt((sumOfSquares / count) - mean * mean)
    }

    /** 明显偏绿的像素个数。字幕实验里带字幕帧与关字幕帧的**差值**才归因于字幕。 */
    private fun greenPixelCount(image: BufferedImage): Int {
        var green = 0
        for (x in 0 until image.width) {
            for (y in 0 until image.height) {
                val rgb = image.getRGB(x, y)
                val r = (rgb shr 16) and 0xFF
                val g = (rgb shr 8) and 0xFF
                val b = rgb and 0xFF
                if (g > 128 && r < 100 && b < 100 && abs(g - r) > 60) green++
            }
        }
        return green
    }

    private fun evidenceDir(): File {
        val raw = System.getenv("YANAMIX_SCREENSHOT_EVIDENCE_DIR")
        val dir = if (!raw.isNullOrBlank()) {
            File(raw)
        } else {
            File(System.getProperty("java.io.tmpdir"), "yanamix-screenshot-evidence")
        }
        dir.mkdirs()
        return dir
    }

    private companion object {
        val skiaLayerClass: Class<*>? = runCatching { Class.forName("org.jetbrains.skiko.SkiaLayer") }.getOrNull()
    }
}
