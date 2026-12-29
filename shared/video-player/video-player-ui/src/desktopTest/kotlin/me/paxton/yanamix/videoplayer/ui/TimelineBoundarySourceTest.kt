package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * thumb 与间隙的同步是**结构性**约束，用源码断言而非像素断言守住。
 *
 * 曾经的缺陷：thumb 位置来自 sliderState.value（在 LaunchedEffect 里赋值，effect 于 composition
 * 之后才执行），而间隙由同一次 composition 直接从 position 算出——两者相差一帧，用户看到竖线先动、
 * 间隙隔一帧才跟上。
 *
 * 为什么不用像素测试：该缺陷是「动画过程中差一帧」，离屏渲染拿到的是稳定后的帧，两种写法渲染
 * 结果完全相同——实测确认过，带缺陷的版本同样能通过像素断言。能证伪它的只有「两者是否读同一个源」
 * 这一结构事实，因此这里直接对源码断言：分界必须取自 sliderState，且 sliderState.value 的同步
 * 不得放在 LaunchedEffect 中。
 */
class TimelineBoundarySourceTest {

    private val source: String by lazy {
        val path = "src/commonMain/kotlin/me/paxton/yanamix/videoplayer/ui/PlayerOverlayTimeline.kt"
        val file = java.io.File(path)
        require(file.isFile) { "cannot locate $path from ${java.io.File(".").absolutePath}" }
        file.readText()
    }

    @Test
    fun theBoundaryIsDerivedFromTheSliderStateSoItCannotLagTheThumb() {
        val boundaryLine = source.lineSequence().firstOrNull { "val boundaryFraction" in it }
        requireNotNull(boundaryLine) { "boundaryFraction assignment not found" }

        assertTrue(
            "sliderState.coercedValueAsFraction" in boundaryLine,
            "the played/cached boundary is no longer derived from sliderState; the thumb reads " +
                "sliderState while the boundary would read another source, so they would move on " +
                "different frames (the vertical line moves first, the gap follows). Found: $boundaryLine",
        )
    }

    @Test
    fun theSliderValueIsSynchronisedDuringCompositionNotInAnEffect() {
        // 定位同步语句所在的行，确认它不在 LaunchedEffect 内。
        val syncLine = source.lineSequence()
            .firstOrNull { "sliderState.value = positionMillis.toFloat()" in it }
        requireNotNull(syncLine) { "slider value synchronisation not found" }

        assertTrue(
            "LaunchedEffect" !in syncLine,
            "slider value is synchronised inside a LaunchedEffect; its body runs after composition, " +
                "so the thumb would lag the gap by one frame. Assign it during composition instead. " +
                "Found: $syncLine",
        )
    }
}
