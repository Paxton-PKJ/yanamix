package me.paxton.yanamix.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.layout.ContentScale
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerEvent
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerResult
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.backend.mediamp.MediampVideoSurface
import me.paxton.yanamix.videoplayer.backend.mediamp.mediampMediaPlayerFactory
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Coil 3.5 与 MediaMP **同窗**真实解码/呈现验证（A 轮 Skiko 告警的组合运行检查）。
 *
 * ## 为什么需要它
 *
 * A 轮记录：项目未改 Coil，但 Compose Multiplatform 1.12 把 Skiko 提升到 0.150.1（Coil 3.5.0 原本拉
 * 0.144.6）。仅凭依赖图解析出「同一版本」不能证明两者在**提升后的运行时**上共存无 ABI 问题。本测试：
 * 1. 用 Coil 3.5 的 [ImageLoader] 在**当前** Skiko 上真实解码一张本地 PNG（非网络），断言解码成功且
 *    尺寸正确——这证明**实际解码**，不是只通过依赖图；
 * 2. 把该 [ImageLoader] **显式**传给 [AsyncImage]（不注册全局 singleton loader，不污染其它测试的
 *    ImageLoader），与真实 [MediampVideoSurface]（真实 libmpv 渲染）放进**同一个** ComposeWindow 并同时
 *    呈现；本地图片放在独立的下半区、使用**可验证的棋盘图案**，测试**轮询客户区像素直到图案真的出现**
 *    才保存截图——`onSuccess` 只证明加载，不证明呈现。
 *
 * ## 截图纪律
 *
 * 截图经 [ForegroundTestWindow]：唯一标题 + Win32 前台确认 + 只截客户区（真实 ClientRect→屏幕坐标），
 * 只保存本测试客户区，不读取用户其它屏幕区域。
 *
 * 缺 Windows / 无图形会话 / 缺样片时用 JUnit `Assume` 显式跳过。
 */
class MediampCoilSameWindowTest {

    /** 棋盘两色（vivid 且与视频 testsrc 图案明显不同），用于在像素层确认图案真的画出来了。 */
    private val checkerA = Triple(255, 0, 255) // magenta
    private val checkerB = Triple(0, 255, 255) // cyan

    @Test(timeout = 180_000)
    fun coilDecodesLocalImageAndSharesOneWindowWithMediampSurface() {
        assumeTrue(
            "MediaMP Windows runtime is required",
            "windows" in System.getProperty("os.name").orEmpty().lowercase(),
        )
        assumeTrue(
            "a real graphics session is required to create a ComposeWindow",
            !GraphicsEnvironment.isHeadless(),
        )
        val fixtureVideo = fixtureVideo()
        assumeTrue("$FIXTURES_ENV must contain standard-16x9.mp4", fixtureVideo != null)

        runBlocking {
            val outputDir = outputDir().also { it.mkdirs() }
            val imageFile = writeCheckerboardImage(outputDir, size = 64, cell = 8)
            // 显式 ImageLoader：不调用 setSingletonImageLoaderFactory，避免全局污染。
            val loader = ImageLoader.Builder(PlatformContext.INSTANCE).build()

            // 1) 真实解码本地图片（当前 Skiko 上的 Coil 3.5）。
            val decodeResult = withTimeout(30_000) {
                loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(imageFile).build())
            }
            val success = assertIs<SuccessResult>(
                decodeResult,
                "Coil must decode the local PNG on the current Skiko build; got $decodeResult",
            )
            assertEquals(64, success.image.width, "decoded image width")
            assertEquals(64, success.image.height, "decoded image height")
            println("[coil] decoded local ${imageFile.name} -> ${success.image.width}x${success.image.height}")

            val factory = mediampMediaPlayerFactory()
            val playerState = mutableStateOf<MediaPlayer?>(null)
            val imageOnSuccess = CompletableDeferred<Unit>()
            val window = withContext(Dispatchers.Swing) {
                ComposeWindow().also { created ->
                    created.setSize(960, 640)
                    created.setContent {
                        Column(Modifier.fillMaxSize()) {
                            val current = playerState.value
                            Box(Modifier.fillMaxWidth().weight(1f)) {
                                if (current != null) {
                                    MediampVideoSurface(current, Modifier.fillMaxSize())
                                }
                            }
                            // 下半区独立固定区域 + 显式 ImageLoader + 可验证棋盘图案（自动填充该区域）。
                            AsyncImage(
                                model = imageFile,
                                contentDescription = null,
                                imageLoader = loader,
                                contentScale = ContentScale.FillBounds,
                                onSuccess = { imageOnSuccess.complete(Unit) },
                                modifier = Modifier.fillMaxWidth().weight(1f),
                            )
                        }
                    }
                    created.isVisible = true
                }
            }
            val player = withTimeout(60_000) { factory.createPlayer() }
            withContext(Dispatchers.Swing) { playerState.value = player }
            val foreground = ForegroundTestWindow.show(window)
            val recorder = PlayerEventRecorder(player)
            try {
                val mark = recorder.mark()
                assertIs<PlayerResult.Success<Unit>>(
                    withTimeout(60_000) {
                        player.load(
                            PlayerMedia(
                                id = "coil-window",
                                sources = listOf(PlayerMediaSource(id = "coil-src", uri = fixtureVideo!!)),
                            ),
                            null,
                        )
                    },
                )
                assertIs<PlayerResult.Success<Unit>>(player.play())
                recorder.awaitAfter(mark, "SourceChanged(coil-src)") {
                    it is PlayerEvent.SourceChanged && it.sourceId == "coil-src"
                }
                recorder.awaitAfter(mark, "FirstFrameRendered for the shared-window video") {
                    it is PlayerEvent.FirstFrameRendered
                }
                assertEquals(PlayerState.Playing, player.state.value)
                withTimeout(20_000) { imageOnSuccess.await() }

                // 2) 轮询客户区像素，直到下半区**真的**出现棋盘图案且上半区**真的**有活动视频
                //    （不是靠 sleep，也不只看 onSuccess）。
                val captured = foreground.awaitClientCondition(
                    description = "the local checkerboard image and live video to be drawn in the shared window",
                    budgetMs = 20_000,
                ) { shot ->
                    val region = lowerHalf(shot)
                    val area = region.width.toLong() * region.height.toLong()
                    val a = shot.countNearColorIn(region, checkerA.first, checkerA.second, checkerA.third)
                    val b = shot.countNearColorIn(region, checkerB.first, checkerB.second, checkerB.third)
                    a >= area * 0.15 && b >= area * 0.15 && liveVideo(shot)
                }
                val imageRegion = lowerHalf(captured)
                val area = imageRegion.width.toLong() * imageRegion.height.toLong()
                val magenta = captured.countNearColorIn(imageRegion, checkerA.first, checkerA.second, checkerA.third)
                val cyan = captured.countNearColorIn(imageRegion, checkerB.first, checkerB.second, checkerB.third)
                println("[coil] checkerboard pixels magenta=$magenta cyan=$cyan regionArea=$area")
                assertTrue(magenta >= area * 0.15, "the magenta checker cells must be really drawn (got $magenta/$area)")
                assertTrue(cyan >= area * 0.15, "the cyan checker cells must be really drawn (got $cyan/$area)")

                // 上半区必须是真的视频画面（非均匀），证明同窗同时呈现视频与图片。
                val videoStdDev = captured.crop(videoHalf(captured)).luminanceStdDev()
                println("[coil] video-half luminance stddev=$videoStdDev")
                assertTrue(
                    videoStdDev > 20.0,
                    "the video half must show non-uniform live video pixels (stddev=$videoStdDev)",
                )

                val outFile = File(outputDir, "coil-same-window.png")
                ImageIO.write(captured, "png", outFile)
                println("[coil] same-window screenshot ${outFile.name} ${captured.width}x${captured.height}")
            } finally {
                recorder.close()
                foreground.releaseForegroundPin()
                withContext(NonCancellable + Dispatchers.Swing) { window.dispose() }
                withContext(NonCancellable + Dispatchers.IO) { player.release() }
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    /** 客户区下半区（图片区域），留边避免与上半区边界串色。 */
    private fun lowerHalf(shot: BufferedImage): Rectangle {
        val top = shot.height / 2 + 4
        return Rectangle(0, top, shot.width, shot.height - top - 4)
    }

    /** 客户区上半区（视频区域），留边避免与下半区边界串色。 */
    private fun videoHalf(shot: BufferedImage): Rectangle = Rectangle(0, 0, shot.width, (shot.height / 2 - 4).coerceAtLeast(1))

    /** 上半区是真的视频画面：亮度非均匀（不是黑框/纯色）。 */
    private fun liveVideo(shot: BufferedImage): Boolean = shot.crop(videoHalf(shot)).luminanceStdDev() > 20.0

    /** magenta/cyan 大格棋盘图案；[ContentScale.FillBounds] 下会铺满图片区域，便于像素确认。 */
    private fun writeCheckerboardImage(dir: File, size: Int, cell: Int): File {
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until size) {
            for (x in 0 until size) {
                val onA = ((x / cell) + (y / cell)) % 2 == 0
                val rgb = if (onA) {
                    (checkerA.first shl 16) or (checkerA.second shl 8) or checkerA.third
                } else {
                    (checkerB.first shl 16) or (checkerB.second shl 8) or checkerB.third
                }
                image.setRGB(x, y, rgb)
            }
        }
        val file = File(dir, "coil-checkerboard-${size}x$size.png")
        ImageIO.write(image, "png", file)
        return file
    }

    private fun fixtureVideo(): String? {
        val raw = System.getenv(FIXTURES_ENV) ?: return null
        val file = Path.of(raw).resolve("standard-16x9.mp4")
        return if (Files.isRegularFile(file)) file.toUri().toString() else null
    }

    private fun outputDir(): File {
        val raw = System.getenv("YANAMIX_GRAPHICS_OUTPUT")
        return if (!raw.isNullOrBlank()) File(raw) else File(System.getProperty("java.io.tmpdir"), "yanamix-graphics")
    }

    private companion object {
        const val FIXTURES_ENV = "YANAMIX_MEDIAMP_DISPLAY_SIZE_FIXTURES"
    }
}
