package me.paxton.yanamix.window

/**
 * `WM_NCHITTEST` 命中结果。取值与 Win32 `HT*` 命中码一致，可直接作为消息返回值。
 *
 * 见 https://learn.microsoft.com/en-us/windows/win32/inputdev/wm-nchittest
 */
internal enum class WindowsWindowHitResult(val code: Int) {
    /** HTTRANSPARENT：把命中测试透传给下层（父）窗口。 */
    TRANSPARENT(-1),

    /** HTCLIENT：客户区，鼠标事件交给 Compose 正常处理。 */
    CLIENT(1),

    /** HTCAPTION：标题区，系统接管拖拽、双击最大化与 Aero Snap。 */
    CAPTION(2),

    BORDER_LEFT(10),
    BORDER_RIGHT(11),
    BORDER_TOP(12),
    BORDER_TOP_LEFT(13),
    BORDER_TOP_RIGHT(14),
    BORDER_BOTTOM(15),
    BORDER_BOTTOM_LEFT(16),
    BORDER_BOTTOM_RIGHT(17),
    ;

    val isResizeBorder: Boolean
        get() = this == BORDER_LEFT || this == BORDER_RIGHT || this == BORDER_TOP ||
            this == BORDER_BOTTOM || this == BORDER_TOP_LEFT || this == BORDER_TOP_RIGHT ||
            this == BORDER_BOTTOM_LEFT || this == BORDER_BOTTOM_RIGHT
}

/** 窗口客户区坐标系下的一个矩形（物理像素）。 */
internal data class CaptionRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom
}

/**
 * Compose 标题栏几何信息，由 desktop 入口的覆盖层写入、由 [WindowsWindowProcedure] 读取。
 *
 * 采用几何命中（见 ADR-0020）：标题可拖拽区 = 顶部 [captionHeightPx] 高、且水平方向位于
 * [leftInsetPx] 右侧、且不落在任一 [buttonRects]（窗口控制按钮）内的区域。这样无需读取 Compose
 * 内部命中信息即可让“空白处可拖拽、按钮可点击”，左上角导航控件通过 [leftInsetPx] 固定让位。
 *
 * 字段用 `@Volatile` 发布：写入发生在 Compose 布局回调（AWT EDT），读取发生在窗口过程（同为 EDT），
 * `@Volatile` 保证可见性，且不引入任何静默兜底或默认值伪装。
 */
internal class WindowsCaptionHitState {
    @Volatile
    var captionHeightPx: Float = 0f

    @Volatile
    var leftInsetPx: Float = 0f

    @Volatile
    var buttonRects: List<CaptionRect> = emptyList()

    /**
     * Compose 覆盖层根的尺寸（Compose 像素），由 desktop 入口覆盖层的 `onGloballyPositioned` 写入。
     *
     * 用于把窗口过程从 `ScreenToClient` 得到的客户区**物理**坐标，按
     * `物理客户区尺寸 / Compose 覆盖层尺寸` 的实测比例换算回 Compose 像素，再与本类其余字段
     * （[captionHeightPx] / [leftInsetPx] / [buttonRects]，均为 Compose 像素）比较。
     *
     * 这样无需假设 Compose `boundsInWindow` 与 Win32 客户区坐标是否同为物理像素：高 DPI 缩放下
     * 二者若不一致，会导致窗口控制按钮判为标题区而无法点击；用实测比例换算可消除该不一致。
     * 当尺寸尚未上报（为 0）时按 1:1 处理，等价于无缩放，不做静默兜底伪装。
     */
    @Volatile
    var sceneWidthPx: Float = 0f

    @Volatile
    var sceneHeightPx: Float = 0f

    /**
     * 在窗口客户区坐标 ([x], [y]) 上判定标题区 / 客户区。
     *
     * 仅区分 [WindowsWindowHitResult.CAPTION] 与 [WindowsWindowHitResult.CLIENT]；缩放边框由
     * [WindowsWindowProcedure] 在调用本函数前按几何边框单独判定。
     */
    fun hitCaptionOrClient(x: Float, y: Float): WindowsWindowHitResult {
        val height = captionHeightPx
        if (height <= 0f) return WindowsWindowHitResult.CLIENT
        val inCaptionStrip = y >= 0f && y < height && x >= leftInsetPx
        if (!inCaptionStrip) return WindowsWindowHitResult.CLIENT
        // 窗口控制按钮所在区域保持客户区，让 Compose 接收点击。
        if (buttonRects.any { it.contains(x, y) }) return WindowsWindowHitResult.CLIENT
        return WindowsWindowHitResult.CAPTION
    }
}
