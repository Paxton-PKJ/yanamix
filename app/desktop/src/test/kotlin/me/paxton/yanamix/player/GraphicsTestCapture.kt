package me.paxton.yanamix.player

import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import java.awt.Rectangle
import java.awt.Robot
import java.awt.image.BufferedImage
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerEvent

/**
 * 真实图形截图的取证支持（仅测试用）。
 *
 * ## 为什么需要它
 *
 * 早前的截图直接按 `window.bounds` 抓屏，既不保证测试窗口在前景，也没有区分客户区与装饰，结果抓到了
 * 别的窗口/桌面背景（主审目视 02/coil/09 均非本测试内容）。本工具把「窗口确在前台」变成**可失败前置**：
 * - 给测试窗口一个**唯一标题**，用 Win32 `FindWindow` 定位其 HWND，再用 `GetForegroundWindow` 轮询确认
 *   它真的是前台窗口；确认不了就**显式抛错**（不把别人的窗口抓来当证据）；
 * - 截图只取**客户区**（`contentPane.locationOnScreen` + `contentPane.size`，真实 ClientRect→屏幕坐标，
 *   不含标题栏/边框），DPI 由 AWT 与 `Robot` 共用的坐标口径保证一致；
 * - 即使窗口确在前台，也只在**像素内容确认**后才由调用方保存。
 *
 * 只前置本测试窗口（`isAlwaysOnTop` + `toFront`），不改动用户应用的任何窗口。
 */
internal class ForegroundTestWindow private constructor(
    val window: ComposeWindow,
    val uniqueTitle: String,
) {
    companion object {
        /** 前台确认预算：既有测试终止预算口径，不是产品限制。 */
        private const val FOREGROUND_BUDGET_MS = 20_000L
        private const val FRONT_POLL_MS = 100L

        /** 给窗口设唯一标题、置顶、激活，并确认它已成为前台窗口后才返回。 */
        suspend fun show(window: ComposeWindow): ForegroundTestWindow {
            val uniqueTitle = "yanamix-graphics-probe-${UUID.randomUUID()}"
            withContext(Dispatchers.Swing) {
                window.title = uniqueTitle
                window.isAlwaysOnTop = true
                window.isVisible = true
                window.toFront()
                window.requestFocus()
            }
            val target = ForegroundTestWindow(window, uniqueTitle)
            target.awaitForeground()
            return target
        }
    }

    /**
     * 用 Win32 `GetForegroundWindow` 确认「唯一标题定位到的 HWND」就是前台窗口；确认不了即抛错，
     * 不给「把别的窗口当本窗口截图」留后门。
     */
    suspend fun awaitForeground() {
        val hwnd = findWindowHandle(uniqueTitle)
            ?: error("could not locate the test window by its unique title '$uniqueTitle' (FindWindow)")
        val deadline = System.currentTimeMillis() + FOREGROUND_BUDGET_MS
        while (System.currentTimeMillis() < deadline) {
            withContext(Dispatchers.Swing) {
                window.toFront()
                window.requestFocus()
            }
            forceForeground(hwnd)
            if (foregroundWindowHandle() == hwnd) return
            delay(FRONT_POLL_MS)
        }
        error(
            "the test window '$uniqueTitle' never became the foreground window within " +
                "${FOREGROUND_BUDGET_MS}ms (current foreground hwnd=${foregroundWindowHandle()}, ours=$hwnd); " +
                "a screenshot taken now would not prove this window was visible in front, so it is refused",
        )
    }

    /** 本窗口**客户区**在屏幕坐标中的矩形（真实 ClientRect→屏幕坐标，不含标题栏/边框）。 */
    suspend fun clientRect(): Rectangle = withContext(Dispatchers.Swing) {
        val content = window.contentPane
        Rectangle(content.locationOnScreen, content.size)
    }

    /** 只截本窗口客户区；调用前应先 [awaitForeground]。 */
    suspend fun captureClientArea(): BufferedImage {
        val rect = clientRect()
        return withContext(Dispatchers.IO) { Robot().createScreenCapture(rect) }
    }

    /** 收尾：解除置顶（窗口随后由调用方 dispose，只影响本测试窗口）。 */
    suspend fun releaseForegroundPin() {
        withContext(Dispatchers.Swing) { window.isAlwaysOnTop = false }
    }

    private fun findWindowHandle(title: String): Long? =
        User32.INSTANCE.FindWindow(null, title)?.let { handle ->
            Pointer.nativeValue(handle.pointer).takeIf { it != 0L }
        }

    /**
     * 主动把窗口提到前台：Windows 禁止后台进程直接 `SetForegroundWindow`，用 `AttachThreadInput` 把当前
     * 前台线程与本进程线程的输入队列临时挂接后再设置，这是等待窗口自然获得焦点的替代手段。只影响本测试
     * 窗口；挂接在 `finally` 里解除。
     */
    private fun forceForeground(hwnd: Long) {
        val target = WinDef.HWND(Pointer(hwnd))
        val foreground = User32.INSTANCE.GetForegroundWindow()
        val targetThread = User32.INSTANCE.GetWindowThreadProcessId(target, null)
        val foregroundThread = foreground?.let { User32.INSTANCE.GetWindowThreadProcessId(it, null) } ?: 0
        val attached = foregroundThread != 0 && foregroundThread != targetThread &&
            User32.INSTANCE.AttachThreadInput(
                WinDef.DWORD(foregroundThread.toLong()),
                WinDef.DWORD(targetThread.toLong()),
                true,
            )
        try {
            User32.INSTANCE.ShowWindow(target, WinUser.SW_RESTORE)
            User32.INSTANCE.BringWindowToTop(target)
            User32.INSTANCE.SetForegroundWindow(target)
            User32.INSTANCE.SetFocus(target)
        } finally {
            if (attached) {
                User32.INSTANCE.AttachThreadInput(
                    WinDef.DWORD(foregroundThread.toLong()),
                    WinDef.DWORD(targetThread.toLong()),
                    false,
                )
            }
        }
    }

    private fun foregroundWindowHandle(): Long? =
        User32.INSTANCE.GetForegroundWindow()?.let { handle ->
            Pointer.nativeValue(handle.pointer).takeIf { it != 0L }
        }
}

// ---------------------------------------------------------------- pixel metrics

/** 亮度标准差：全黑 / 单一纯色的呈现 stddev≈0，用来拒绝「没渲染出内容」的截图。 */
internal fun BufferedImage.luminanceStdDev(): Double {
    var n = 0L
    var sum = 0.0
    var sumSq = 0.0
    for (y in 0 until height) {
        for (x in 0 until width) {
            val rgb = getRGB(x, y)
            val lum = 0.299 * ((rgb shr 16) and 0xFF) +
                0.587 * ((rgb shr 8) and 0xFF) +
                0.114 * (rgb and 0xFF)
            n++
            sum += lum
            sumSq += lum * lum
        }
    }
    val mean = sum / n
    return sqrt((sumSq / n) - mean * mean)
}

/** 两帧之间任一通道差 > [threshold] 的像素占比：活动画面持续改像素，静态背景不会。 */
internal fun BufferedImage.changedFraction(other: BufferedImage, threshold: Int = 16): Double {
    require(width == other.width && height == other.height) {
        "capture sizes differ: ${width}x$height vs ${other.width}x${other.height}"
    }
    var changed = 0L
    for (y in 0 until height) {
        for (x in 0 until width) {
            val a = getRGB(x, y)
            val b = other.getRGB(x, y)
            val d = maxOf(
                abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)),
                abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)),
                abs((a and 0xFF) - (b and 0xFF)),
            )
            if (d > threshold) changed++
        }
    }
    return changed.toDouble() / (width.toLong() * height.toLong())
}

/**
 * 在 [region]（客户区图像内的子矩形）内统计与 `(r,g,b)` 在 [tolerance] 内的像素数。用于确认 Coil
 * 本地图片的**可验证图案**确实被画到了指定区域，而不是「onSuccess 只证加载」。
 */
internal fun BufferedImage.countNearColorIn(
    region: Rectangle,
    r: Int,
    g: Int,
    b: Int,
    tolerance: Int = 48,
): Int {
    var count = 0
    val x0 = region.x.coerceIn(0, width)
    val y0 = region.y.coerceIn(0, height)
    val x1 = (region.x + region.width).coerceIn(0, width)
    val y1 = (region.y + region.height).coerceIn(0, height)
    for (y in y0 until y1) {
        for (x in x0 until x1) {
            val rgb = getRGB(x, y)
            if (abs(((rgb shr 16) and 0xFF) - r) <= tolerance &&
                abs(((rgb shr 8) and 0xFF) - g) <= tolerance &&
                abs((rgb and 0xFF) - b) <= tolerance
            ) {
                count++
            }
        }
    }
    return count
}

/** 把客户区图像裁剪到 [region]（用于只分析视频/图片子区域）。 */
internal fun BufferedImage.crop(region: Rectangle): BufferedImage =
    getSubimage(
        region.x.coerceIn(0, width - 1),
        region.y.coerceIn(0, height - 1),
        region.width.coerceIn(1, width - region.x.coerceIn(0, width - 1)),
        region.height.coerceIn(1, height - region.y.coerceIn(0, height - 1)),
    )

/**
 * 反复截客户区，直到 [predicate] 对截图成立，或耗尽测试终止预算。
 *
 * 这是**可观察像素条件**驱动，不是「固定 sleep 等呈现」：每轮重新截图并判定，条件成立即返回；预算只
 * 用于测试失败检测。截图与判定在 IO 上执行，窗口保持前台由 [ForegroundTestWindow.awaitForeground] 保证。
 */
internal suspend fun ForegroundTestWindow.awaitClientCondition(
    description: String,
    budgetMs: Long = 20_000,
    pollMs: Long = 250,
    predicate: (BufferedImage) -> Boolean,
): BufferedImage {
    val deadline = System.currentTimeMillis() + budgetMs
    var last: BufferedImage? = null
    while (System.currentTimeMillis() < deadline) {
        awaitForeground()
        val shot = captureClientArea()
        last = shot
        if (predicate(shot)) return shot
        delay(pollMs)
    }
    error("client-area pixels never satisfied '$description' within ${budgetMs}ms (last=${last?.width}x${last?.height})")
}

// ---------------------------------------------------------------- event boundary

/**
 * 记录 [MediaPlayer.events] 的完整时间线，并支持「从**动作前**的 [mark] 之后」等待事件。
 *
 * SharedFlow（replay=32）会让朴素的 `events.first { … }` 命中**上一媒体回放的事件**——例如换集后立刻
 * 返回旧 `FirstFrameRendered` 就截图。本记录器在动作前取 [mark]，只匹配该下标之后到达的事件，从而
 * 区分媒体边界；配合 [PlayerEvent.SourceChanged] 的 `sourceId` 可确定性定位「新一次装载」。
 */
internal class PlayerEventRecorder(
    private val player: MediaPlayer,
) {
    // 自有作用域：不能挂到 `runBlocking` 的 scope 上——那次收集永不结束，会让 runBlocking 等不到子任务
    // 完成而挂死。调用方用完须 [close]。
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val events = ArrayList<PlayerEvent>()
    private val version = MutableStateFlow(0)

    init {
        scope.launch {
            player.events.collect {
                synchronized(events) { events.add(it) }
                version.value = synchronized(events) { events.size }
            }
        }
    }

    /** 停止收集。幂等。 */
    fun close() {
        scope.cancel()
    }

    /** 动作前取标记：只观察此后到达的事件。 */
    fun mark(): Int = synchronized(events) { events.size }

    suspend fun awaitAfter(
        mark: Int,
        description: String,
        timeoutMs: Long = 60_000,
        predicate: (PlayerEvent) -> Boolean,
    ): PlayerEvent {
        val deadline = System.currentTimeMillis() + timeoutMs
        var index = mark
        while (true) {
            val next = synchronized(events) { if (index < events.size) events[index] else null }
            if (next == null) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) {
                    throw AssertionError(
                        "timed out after ${timeoutMs}ms waiting for $description; " +
                            "events since mark=$mark = ${synchronized(events) { events.drop(mark) }}",
                    )
                }
                withTimeoutOrNull(remaining) { version.first { it > index } }
                continue
            }
            index++
            if (predicate(next)) return next
        }
    }
}
