package me.paxton.yanamix.videoplayer.ui.platform

/**
 * overlay 收到外部（AltSnap 等）`WM_WINDOWPOSCHANGING` 时的处理决策（纯函数，便于单测）。
 *
 * v3 策略（见 ADR-0034 v3 / change proposal 第三轮拷问）：拖动区间内**冻结全部 sync**，overlay 由 AltSnap
 * 直接放行驱动（真实移动/缩放、自读自洽），同一手势用 **overlay 帧间 delta** 平行施加到主窗口——主窗口不
 * 参与 AltSnap 的读取回路，故无反馈环、无累加、无反向。移动与缩放统一用帧间 delta（移动只有位置分量、缩放
 * 有尺寸分量），不再反推非客户区边距、不再否决 overlay。全屏则钉住不转发。
 *
 * delta = overlay 新 rect（WINDOWPOS 目标）− overlay 上一帧 rect。
 */
internal data class OverlayExternalDelta(
    /** 是否钉住（全屏）：钉住则否决 overlay 且不转发。 */
    val pin: Boolean,
    val dx: Int,
    val dy: Int,
    val dw: Int,
    val dh: Int,
) {
    val hasDelta: Boolean get() = !pin && (dx != 0 || dy != 0 || dw != 0 || dh != 0)
}

/**
 * @param newX/newY/newW/newH WINDOWPOS 目标（overlay 将去的 rect）；未改的分量传入「上一帧值」即得 delta=0。
 * @param prevX/prevY/prevW/prevH overlay 上一帧 rect（区间开始时快照，之后每帧更新）。
 * @param hasMove WINDOWPOS 未含 SWP_NOMOVE。
 * @param hasSize WINDOWPOS 未含 SWP_NOSIZE。
 * @param fullscreen 主窗口是否全屏。
 */
internal fun computeOverlayExternalDelta(
    hasMove: Boolean,
    hasSize: Boolean,
    newX: Int,
    newY: Int,
    newW: Int,
    newH: Int,
    prevX: Int,
    prevY: Int,
    prevW: Int,
    prevH: Int,
    fullscreen: Boolean,
): OverlayExternalDelta {
    if (fullscreen) {
        return OverlayExternalDelta(pin = true, dx = 0, dy = 0, dw = 0, dh = 0)
    }
    val dx = if (hasMove) newX - prevX else 0
    val dy = if (hasMove) newY - prevY else 0
    val dw = if (hasSize) newW - prevW else 0
    val dh = if (hasSize) newH - prevH else 0
    return OverlayExternalDelta(pin = false, dx = dx, dy = dy, dw = dw, dh = dh)
}

/**
 * AltSnap 缩放意图的边（相对可见视频区，非 overlay 大画布）。见 ADR-0034 v6。
 *
 * 根因（v6 修正 v3-v5 的错误前提）：overlay 真实 HWND 是「最大显示器尺寸的预分配大画布」（见
 * `overlay-resize-windows.md`：故意固定尺寸以绕开 Skiko 无法非 EDT 安全动态 resize surface 的崩溃缺陷），
 * 只用 `SetWindowRgn` 把**可见部分**裁到视频区。AltSnap 在拖动起点用 `GetWindowRect(overlay)` 读到**整块大
 * 画布**，据此把光标位置切 9 宫格判缩放边和幅度 → 光标在「可见视频右侧中间」却落在大画布内部偏左上 → 判成
 * 斜向缩放；且缩放量按大画布尺寸算 → 微小位移巨额缩放。
 *
 * v6 修正：不信 AltSnap 读到的大画布 rect，改用**光标屏幕坐标 vs 可见视频区**自行判边，用光标 1:1 位移驱动
 * 主窗口对应边（否决 overlay 自身几何，不触发 Skiko 动态 resize 崩溃）。
 */
internal data class OverlayResizeEdges(
    val left: Boolean,
    val right: Boolean,
    val top: Boolean,
    val bottom: Boolean,
) {
    val any: Boolean get() = left || right || top || bottom
}

/**
 * 按光标屏幕坐标相对**可见视频区**的 3×3 分区判定 AltSnap 意图缩放的边。
 *
 * 分区：viewport 宽/高各三等分，光标落在左 1/3→拉左边，右 1/3→拉右边，中间 1/3→该轴不缩放；纵向同理。
 * 角落自然得到两条边（斜向），正中得到空集（无缩放意图）。edge 判定只依据可见区，故与大画布尺寸无关。
 *
 * @param cursorX/cursorY 光标屏幕坐标。
 * @param viewLeft/viewTop/viewW/viewH 可见视频区屏幕矩形。
 */
internal fun classifyOverlayResizeEdges(
    cursorX: Int,
    cursorY: Int,
    viewLeft: Int,
    viewTop: Int,
    viewW: Int,
    viewH: Int,
): OverlayResizeEdges {
    if (viewW <= 0 || viewH <= 0) {
        return OverlayResizeEdges(left = false, right = false, top = false, bottom = false)
    }
    val relX = cursorX - viewLeft
    val relY = cursorY - viewTop
    val thirdW = viewW / 3
    val thirdH = viewH / 3
    val left = relX < thirdW
    val right = relX >= viewW - thirdW
    val top = relY < thirdH
    val bottom = relY >= viewH - thirdH
    // 同轴左右/上下不同时成立（thirdW*3<=viewW 保证中段非空），无需互斥处理。
    return OverlayResizeEdges(left = left && !right, right = right, top = top && !bottom, bottom = bottom)
}

/** 缩放帧主窗口新外框：按锁定的边施加光标相对首帧的位移（1:1，非按画布比例）。 */
internal data class OwnerResizeRect(
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
) {
    val valid: Boolean get() = w > 0 && h > 0
}

/**
 * 由光标相对缩放起点的位移，算主窗口新外框。左/上边动则同时挪 x/y 并反向改宽高；右/下边只改宽高。
 *
 * @param edges 首帧锁定的缩放边。
 * @param cursorDx/cursorDy 光标相对缩放起点的屏幕位移。
 * @param ownerX/ownerY/ownerW/ownerH 缩放起点时主窗口外框。
 */
internal fun computeOwnerResizeRect(
    edges: OverlayResizeEdges,
    cursorDx: Int,
    cursorDy: Int,
    ownerX: Int,
    ownerY: Int,
    ownerW: Int,
    ownerH: Int,
): OwnerResizeRect {
    var x = ownerX
    var y = ownerY
    var w = ownerW
    var h = ownerH
    if (edges.left) {
        x = ownerX + cursorDx
        w = ownerW - cursorDx
    } else if (edges.right) {
        w = ownerW + cursorDx
    }
    if (edges.top) {
        y = ownerY + cursorDy
        h = ownerH - cursorDy
    } else if (edges.bottom) {
        h = ownerH + cursorDy
    }
    return OwnerResizeRect(x = x, y = y, w = w, h = h)
}
