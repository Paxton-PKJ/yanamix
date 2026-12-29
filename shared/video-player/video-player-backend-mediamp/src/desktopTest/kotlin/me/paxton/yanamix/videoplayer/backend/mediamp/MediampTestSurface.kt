package me.paxton.yanamix.videoplayer.backend.mediamp

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import me.paxton.yanamix.videoplayer.api.MediaPlayer

/**
 * 真实公开 surface 夹具：用公开 [ComposeWindow] 挂载公开 `MediampVideoSurface`，为 GPU 播放测试
 * 提供实际 SkikoLayer redrawer。
 *
 * ## 为什么必须有真窗口
 *
 * MediaMP 0.5 的 Windows 首次 `setMediaData` 是 surface-dependent：上游
 * `MpvMediampPlayer.desktop.kt` 的 `ensureRenderContextForLoad()` 在没有附加渲染环境时返回 false，
 * `openImpl` 于是**停留在 Opening**（上游 `docs/playback-state-v2.md` §6 把
 * `surface-independent-open` 标为 degraded），直到 `MpvMediampPlayerSurface` 里的
 * `LaunchedEffect` 找到 `SkiaLayer.redrawer`、`createSkiaInterop` 完成并触发
 * `renderContextBecameReady()`。0.5.1 之前的旧假设「构造即拥有可用 D3D11 context」不成立，
 * 无 surface 的 load 会一直等（本批 B2 已实测 60s 超时）。
 *
 * 因此 GPU 播放闭环测试必须提供真窗口；仅实例创建/属性回读的测试不需要（不调用本夹具即可）。
 *
 * ## 清理语义
 *
 * - 窗口句柄在 EDT（[Dispatchers.Swing]）内赋值：若在 `withContext` 返回途中被取消，已创建的窗口
 *   不会因跨调度器丢失引用而泄漏。
 * - `finally` 只对 dispose 使用 [NonCancellable]：这样 timeout/cancel 也能完成关窗，正常路径与
 *   block 抛错路径同样关窗。生产释放顺序不随本夹具调整。
 * - 图形环境不可用时（headless）本夹具会失败；调用方应先用 JUnit `Assume` 显式跳过，不能靠 return
 *   伪装成播放通过。
 *
 * 就绪不靠等待固定时长：需要渲染环境的下游 `load` 自身带上游的 Opening 信号与测试终止预算，窗口就绪
 * 由上游的 redrawer 选择驱动。
 */
internal suspend fun <T> withMediampTestSurface(
    player: MediaPlayer,
    block: suspend () -> T,
): T = withMediampTestSurfaceWindow(player) { block() }

/**
 * [withMediampTestSurface] 的变体，把已创建的窗口交给 block，供清理验证断言窗口确已释放
 * （[ComposeWindow.isDisplayable] 在 dispose 后为 false；`Window.getWindows()` 计数不反映释放）。
 */
internal suspend fun <T> withMediampTestSurfaceWindow(
    player: MediaPlayer,
    width: Int = MEDIAMP_TEST_SURFACE_WIDTH,
    height: Int = MEDIAMP_TEST_SURFACE_HEIGHT,
    block: suspend (ComposeWindow) -> T,
): T {
    var window: ComposeWindow? = null
    return try {
        withContext(Dispatchers.Swing) {
            ComposeWindow().also { created ->
                window = created
                created.setSize(width, height)
                created.setContent { MediampVideoSurface(player, Modifier.fillMaxSize()) }
                created.isVisible = true
            }
        }
        block(window!!)
    } finally {
        withContext(NonCancellable + Dispatchers.Swing) { window?.dispose() }
    }
}

/**
 * 图形环境前提：headless 环境下 `new ComposeWindow()` 抛 HeadlessException，必须显式 JUnit `Assume`
 * 跳过，不能靠 `return` 把「未验」记成通过。调用方在进入依赖窗口的用例前先调用本函数。
 */
internal fun assumeGraphicsEnvironment() {
    org.junit.Assume.assumeTrue(
        "a real graphics session is required to create a ComposeWindow",
        !java.awt.GraphicsEnvironment.isHeadless(),
    )
}

/** 小窗口即可提供 redrawer；尺寸本身不参与断言。 */
private const val MEDIAMP_TEST_SURFACE_WIDTH = 640
private const val MEDIAMP_TEST_SURFACE_HEIGHT = 360

/**
 * AWT 窗口尺寸口径。**`window.width/height` 是 AWT 逻辑尺寸**（设备无关，随 DPI 缩放变化），
 * **不是**屏幕/渲染的物理像素。物理像素必须由**实测**的 [java.awt.GraphicsConfiguration.getDefaultTransform]
 * 缩放因子乘以逻辑尺寸得到——不能假定缩放为 1.0，也不能把逻辑尺寸冒充成屏幕实测值。
 */
internal data class WindowMetrics(
    val logicalWidth: Int,
    val logicalHeight: Int,
    val scaleX: Double,
    val scaleY: Double,
) {
    val physicalWidth: Int get() = (logicalWidth * scaleX).roundToInt()
    val physicalHeight: Int get() = (logicalHeight * scaleY).roundToInt()
}

/**
 * 在 EDT 上读取窗口的逻辑尺寸与**实测** `defaultTransform` 缩放（物理像素 = 逻辑 × 该实测缩放）。
 * 供测试把 AWT 逻辑尺寸与物理像素如实分开记录，不把逻辑尺寸当屏幕实测。
 */
internal suspend fun windowMetrics(window: ComposeWindow): WindowMetrics = withContext(Dispatchers.Swing) {
    val transform = window.graphicsConfiguration.defaultTransform
    WindowMetrics(window.width, window.height, transform.scaleX, transform.scaleY)
}
