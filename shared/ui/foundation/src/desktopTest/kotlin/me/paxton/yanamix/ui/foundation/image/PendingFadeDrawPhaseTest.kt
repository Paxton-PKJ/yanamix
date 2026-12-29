package me.paxton.yanamix.ui.foundation.image

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.ColorImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `PendingWhenVisible` 的淡入只改变绘制：画面要逐帧从背景过渡到图片，但不应逐帧重组图片内容，
 * 也不能改变图片按 painter 固有尺寸测量的结果。
 *
 * - 重组次数用 [Composer.setTracer] 计：编译器只在 `DataSourceAwareImageContent` 的函数体真正执行时发出
 *   `traceEventStart`，跳过时不发。
 * - 时钟手动推进：先逐帧推进到成功分支第一次组合，再开始计量；淡入在那之后的下一帧才开始。
 */
@OptIn(ExperimentalTestApi::class, InternalComposeTracingApi::class)
class PendingFadeDrawPhaseTest {
    @Test
    fun pendingFadeBlendsFrameByFrameWithoutRecomposingImageContent() = runComposeUiTest {
        val contentCompositions = AtomicInteger()
        Composer.setTracer(countingTracer(contentCompositions))
        try {
            mainClock.autoAdvance = false
            val loader = succeedingLoader(ImageColor, width = 1, height = 1)
            setContent { FadeScene(loader, Modifier.size(SceneSize)) }
            awaitSuccessComposed(contentCompositions)
            val compositionsAtSuccess = contentCompositions.get()

            // 每帧都截图：截图会渲染这一帧，淡入因此逐帧推进；只推进时钟、不渲染时淡入不会走。
            val samples = mutableListOf(centerPixel())
            repeat(FadeFrames) {
                mainClock.advanceTimeByFrame()
                waitForIdle()
                samples += centerPixel()
            }
            val fadeCompositions = contentCompositions.get() - compositionsAtSuccess
            // 逐帧像素序列：改动前后各跑一次，两份输出应完全相同。
            println("[pending-fade] center pixels: ${samples.joinToString { "%08X".format(it) }}")
            println("[pending-fade] image content compositions during the fade: $fadeCompositions")

            // 像素先证明淡入确实逐帧发生，下面“没有重组”的断言才不是空转。
            assertEquals(BackgroundColor, samples.first(), "Alpha 0 shows only the background")
            assertEquals(ImageColor, samples.last(), "The finished fade shows only the image")
            val reds = samples.map { (it shr 16) and 0xFF }
            assertTrue(reds.zipWithNext().all { (before, after) -> after <= before }, "The blend must progress monotonically: $reds")
            assertTrue(reds.any { it != reds.first() && it != reds.last() }, "At least one frame must be part-way through: $reds")
            assertEquals(0, fadeCompositions, "The fade must not recompose the image content on every frame")
        } finally {
            Composer.setTracer(NoTracing)
        }
    }

    @Test
    fun pendingFadeKeepsThePainterIntrinsicSize() = runComposeUiTest {
        val contentCompositions = AtomicInteger()
        Composer.setTracer(countingTracer(contentCompositions))
        try {
            mainClock.autoAdvance = false
            val loader = succeedingLoader(ImageColor, width = 7, height = 5)
            // 不给图片尺寸，让它按 painter 的固有尺寸测量。
            setContent { FadeScene(loader, Modifier) }
            awaitSuccessComposed(contentCompositions)
            mainClock.advanceTimeByFrame()
            waitForIdle()

            val node = onAllNodes(hasContentDescription(ContentDescription)).fetchSemanticsNodes().single()
            assertEquals(IntSize(7, 5), node.size)
        } finally {
            Composer.setTracer(NoTracing)
        }
    }

    @Composable
    private fun FadeScene(loader: ImageLoader, imageModifier: Modifier) {
        CompositionLocalProvider(LocalImageLoader provides loader) {
            Box(Modifier.size(SceneSize).background(Color(BackgroundColor)).testTag(SceneTag)) {
                AsyncMediaImage(
                    url = "https://example.invalid/pending-fade.jpg",
                    contentDescription = ContentDescription,
                    modifier = imageModifier,
                    placeholderLabel = null,
                    publicContentKey = "pending-fade-test",
                    transitionPolicy = ImageTransitionPolicy.PendingWhenVisible,
                )
            }
        }
    }

    /**
     * 逐帧推进，直到成功分支第一次组合。淡入要等成功分支组合后的下一帧才开始，所以这里多走的帧
     * 不会提前消耗淡入。截止时间只把“结果永远不来”变成失败，不是产品限制。
     */
    private fun ComposeUiTest.awaitSuccessComposed(contentCompositions: AtomicInteger) {
        val deadline = System.nanoTime() + SuccessTimeoutMillis * 1_000_000
        var frames = 0
        while (contentCompositions.get() == 0) {
            check(System.nanoTime() < deadline) {
                "Image success never composed after $frames frames; trace events seen: ${allTraceEvents.get()}"
            }
            mainClock.advanceTimeByFrame()
            waitForIdle()
            frames++
        }
    }

    private fun ComposeUiTest.centerPixel(): Int {
        val image = onNodeWithTag(SceneTag).captureToImage().toAwtImage()
        return image.getRGB(image.width / 2, image.height / 2)
    }

    private fun succeedingLoader(color: Int, width: Int, height: Int): ImageLoader =
        ImageLoader.Builder(PlatformContext.INSTANCE)
            .memoryCache(null)
            .diskCache(null)
            .components {
                add(
                    Interceptor { chain ->
                        // NETWORK：不是内存命中，PendingWhenVisible 会播放淡入。
                        SuccessResult(
                            image = ColorImage(color = color, width = width, height = height),
                            request = chain.request,
                            dataSource = DataSource.NETWORK,
                        )
                    },
                )
            }
            .build()

    private val allTraceEvents = AtomicInteger()

    private fun countingTracer(counter: AtomicInteger) = object : CompositionTracer {
        override fun isTraceInProgress(): Boolean = true
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
            allTraceEvents.incrementAndGet()
            if ("DataSourceAwareImageContent" in info) counter.incrementAndGet()
        }
        override fun traceEventEnd() = Unit
    }

    private companion object {
        val NoTracing = object : CompositionTracer {
            override fun isTraceInProgress(): Boolean = false
            override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) = Unit
            override fun traceEventEnd() = Unit
        }

        const val SceneTag = "pending-fade-scene"
        const val ContentDescription = "pending-fade-image"
        val SceneSize = 40.dp
        const val BackgroundColor = 0xFFFFFFFF.toInt()
        const val ImageColor = 0xFF3366AA.toInt()

        /** 测试时钟每帧 16ms；多留 4 帧，保证淡入跑完（首帧只记录起始时间）。 */
        const val FadeFrames = ImageTransitionSpec.crossfadeMillis / 16 + 4

        /** Coil 交付结果要经过后台线程，冷 JVM 的首个请求还要加载类；给足余量，只用于把挂起变成失败。 */
        const val SuccessTimeoutMillis = 10_000L
    }
}
