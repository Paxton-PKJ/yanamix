package me.paxton.yanamix.videoplayer.ui

import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import java.awt.EventQueue
import javax.swing.Timer
import me.paxton.yanamix.videoplayer.ui.platform.Gdi32Ext
import me.paxton.yanamix.videoplayer.ui.platform.User32Ext
import me.paxton.yanamix.videoplayer.ui.platform.classifyOverlayResizeEdges
import me.paxton.yanamix.videoplayer.ui.platform.computeOverlayExternalDelta
import me.paxton.yanamix.videoplayer.ui.platform.computeOwnerResizeRect

internal class PlayerOverlayWindowSync(
    private val ownerHwnd: WinDef.HWND,
    private val overlayHwnd: WinDef.HWND,
    private val probeSession: PlayerOverlayProbeSession?,
    private val composeSizeBridge: OverlayComposeSizeBridge?,
    private val preallocatedSize: PlayerOverlayPreallocatedSize,
    private val viewportState: PlayerOverlayViewportState,
    private val requestRebuild: () -> Unit,
    private val selfSyncGuard: me.paxton.yanamix.videoplayer.ui.platform.OverlaySelfSyncGuard,
) {
    @Volatile
    private var lastBounds: PlayerContentBounds? = null

    @Volatile
    private var syncPending: Boolean = false

    @Volatile
    private var isDragging: Boolean = false

    @Volatile
    private var disabled: Boolean = false

    // 外部拖动区间（AltSnap 等）：ADR-0034 v3/v5。区间内**冻结全部 sync**（overlay 与主窗口互不同步），
    // overlay 由外部工具放行驱动、真实变化；每帧 `delta = AltSnap 目标 − overlay 当前旧 rect` 平行施加到
    // 主窗口（净增量，永不累加）。区间由「overlay 首个外部几何帧」开启、「鼠标键松开」（物理真值，不依赖
    // AltSnap 消息，天然自愈）关闭并权威对齐。
    @Volatile
    private var externalDragActive: Boolean = false

    // 缩放会话（ADR-0034 v6）：AltSnap 对 overlay 大画布判错缩放边/幅度，故缩放帧不信其 WINDOWPOS，改用
    // 光标 vs 可见视频区自判边 + 光标 1:1 位移驱动主窗口。首个缩放帧锁定边和光标起点，之后每帧用光标位移算。
    @Volatile
    private var resizeSessionActive: Boolean = false

    @Volatile
    private var resizeEdgeLeft: Boolean = false

    @Volatile
    private var resizeEdgeRight: Boolean = false

    @Volatile
    private var resizeEdgeTop: Boolean = false

    @Volatile
    private var resizeEdgeBottom: Boolean = false

    @Volatile
    private var resizeCursorStartX: Int = 0

    @Volatile
    private var resizeCursorStartY: Int = 0

    @Volatile
    private var resizeOwnerStartX: Int = 0

    @Volatile
    private var resizeOwnerStartY: Int = 0

    @Volatile
    private var resizeOwnerStartW: Int = 0

    @Volatile
    private var resizeOwnerStartH: Int = 0

    // 仅区间内运行：轮询鼠标键是否已松开（拖动一定按住鼠标，松开＝拖动结束）。
    private val externalDragEndPollTimer = Timer(EXTERNAL_DRAG_POLL_INTERVAL_MS) {
        if (!isAnyMouseButtonDown()) endExternalDrag()
    }.apply {
        isRepeats = true
        setCoalesce(true)
    }

    /**
     * overlay WndProc 每帧回调（外部工具改 overlay 几何且非本应用 sync）。返回追加到 WINDOWPOS.flags 的位：
     * 全屏→`SWP_NOMOVE|SWP_NOSIZE` 否决钉住；否则 0 放行 overlay 真实变化。副作用：首帧开区间（冻结 sync +
     * 快照上一帧 rect + 启动鼠标松开轮询），每帧算帧间 delta 平行驱动主窗口、更新上一帧 rect。
     *
     * 本方法在 overlay WndProc 的 AWT-Windows 原生线程执行；`SetWindowPos`、`GetAsyncKeyState` 直接调用无需
     * 切 EDT，但 Swing `Timer` 的 start/stop 需在 EDT，故经 `EventQueue.invokeLater`。
     */
    fun onExternalOverlayFrame(
        newX: Int, newY: Int, newW: Int, newH: Int,
        curX: Int, curY: Int, curW: Int, curH: Int,
        hasMove: Boolean, hasSize: Boolean,
    ): Int {
        // 全屏期间放行、不介入（见 ADR-0034 v6.2）。桌面全屏走独立的 FullscreenTransition：把 mpv canvas
        // reparent 到桌面、overlay re-own 到 canvas，并在 overlay 上再叠一层 FullscreenOverlaySubclass（本
        // OverlayWindowProc 成为其 originalProc）。全屏进入时该转换用 SetWindowPos(overlay, 显示器 rect)（无
        // NOMOVE/NOSIZE）把 overlay 铺满，并把「我方帧」forward 给本 proc。若不放行，本方法会把这帧误判为
        // 「AltSnap 缩放」→ handleExternalResizeFrame + 返回 SWP_NOMOVE|SWP_NOSIZE 否决全屏定位 → overlay 尺寸
        // 错乱「部分消失」。且 `fullscreen` 判据读主窗口 WS_THICKFRAME，canvas-reparent 全屏下主窗口仍有该样式
        // → 误判为窗口化拖动，连全屏钉住也不生效。`disabled` 由全屏进入 onSyncDisable() 置位、退出 onSyncEnable()
        // 清除，与本实例同源，覆盖整个全屏会话，是最干净的抑制信号。
        if (disabled) return 0

        // 用户正常拖/缩**主窗口**时放行、不介入（见 ADR-0034 v6.3）。主窗口是 overlay 的 owner，Win32 改
        // owner 几何会同步连带给 owned overlay 发 WM_WINDOWPOSCHANGING（寄生帧）。该寄生帧 !guard.active，若
        // 不放行会被误判为「AltSnap 拖 overlay」→ 开 externalDragActive 区间冻结全部 sync → overlay 拖动中不
        // 跟随、只在松手才 sync。isDragging 由主窗口 WM_ENTERSIZEMOVE（在寄生帧之前）置位、WM_EXITSIZEMOVE
        // 清除，恰好覆盖「用户正常拖主窗口」全程；此时放行让既有 MainWindowProc→onOwnerWindowPosChanged→sync
        // 正常跟随。AltSnap 直接拖 overlay 时主窗口不进 sizemove 循环、isDragging=false，不受影响。
        if (isDragging) return 0

        val fullscreen = !ownerWindowHasResizableFrame(ownerHwnd)

        if (!externalDragActive) {
            // 开区间：冻结全部 sync + 启动鼠标松开轮询。无需快照——delta 每帧现读 overlay 当前旧 rect 作基准。
            externalDragActive = true
            startExternalDragPolling()
        }

        if (fullscreen) {
            return User32Ext.SWP_NOMOVE or User32Ext.SWP_NOSIZE
        }

        // 缩放帧（WINDOWPOS 改尺寸）：AltSnap 按 overlay 大画布判错缩放边和幅度（见 ADR-0034 v6 / Overlay
        // ExternalPos）。改用光标 vs 可见视频区自判边 + 光标 1:1 位移驱动主窗口对应边，并**否决 overlay 自身
        // 几何**（不触发 Skiko 动态 resize 崩溃）。返回 SWP_NOMOVE|SWP_NOSIZE 让 overlay 不动，靠区间结束 sync 归位。
        if (hasSize) {
            handleExternalResizeFrame()
            return User32Ext.SWP_NOMOVE or User32Ext.SWP_NOSIZE
        }

        // 移动帧（WINDOWPOS 只改位置）：AltSnap 用绝对定位 pt−offset（与窗口 rect 无关），delta 干净，维持既有
        // 路径——delta = AltSnap 目标位置 − overlay 当前旧 rect，镜像到主窗口。
        resizeSessionActive = false
        val delta = computeOverlayExternalDelta(
            hasMove = hasMove, hasSize = false,
            newX = newX, newY = newY, newW = newW, newH = newH,
            prevX = curX, prevY = curY, prevW = curW, prevH = curH,
            fullscreen = false,
        )
        // 平行驱动主窗口：把这一帧净 delta 加到主窗口当前 rect。sync 全关，不回写 overlay。
        if (delta.hasDelta) {
            val ownerRect = WinDef.RECT()
            if (User32Ext.INSTANCE.GetWindowRect(ownerHwnd, ownerRect)) {
                val ow = ownerRect.right - ownerRect.left
                val oh = ownerRect.bottom - ownerRect.top
                val nx = ownerRect.left + delta.dx
                val ny = ownerRect.top + delta.dy
                val nw = ow + delta.dw
                val nh = oh + delta.dh
                if (nw > 0 && nh > 0) {
                    val flags = User32Ext.SWP_NOACTIVATE or User32Ext.SWP_NOZORDER or
                        (if (delta.dw == 0 && delta.dh == 0) User32Ext.SWP_NOSIZE else 0) or
                        (if (delta.dx == 0 && delta.dy == 0) User32Ext.SWP_NOMOVE else 0)
                    // 用 guard 包裹：主窗口是 overlay 的 owner，改 owner 几何时系统会同步（同线程同栈）给
                    // owned overlay 连带发 WM_WINDOWPOSCHANGING。不包裹则该连带帧被 onExternalOverlayFrame
                    // 误判为「AltSnap 又一帧」，算出寄生 delta 再驱动主窗口 → 次级反馈 → 小范围抖动 + 掉帧。
                    // 包裹后连带帧在 WndProc 层 `if (guard.active) return` 直接放行（overlay 自然跟随 owner），
                    // 不再算寄生 delta。SetWindowPos 同步派发，withSelfSync 区间覆盖得到该连带消息。
                    selfSyncGuard.withSelfSync {
                        User32Ext.INSTANCE.SetWindowPos(ownerHwnd, null, nx, ny, nw, nh, flags)
                    }
                }
            }
        }
        return 0 // 放行 overlay 真实变化。
    }

    /**
     * 缩放帧处理（ADR-0034 v6）：不信 AltSnap 的 WINDOWPOS 尺寸（它按 overlay 大画布算，方向和幅度都错）。
     * 首帧用光标屏幕坐标 vs 可见视频区 3×3 分区锁定缩放边、快照光标与主窗口起点；每帧用光标相对起点位移 1:1
     * 驱动主窗口对应边（`SetWindowPos` 包 guard，overlay owned 连带帧放行）。overlay 自身几何在调用方被否决。
     */
    private fun handleExternalResizeFrame() {
        val cursor = WinDef.POINT()
        if (!User32Ext.INSTANCE.GetCursorPos(cursor)) return

        if (!resizeSessionActive) {
            val view = viewportState.viewport ?: return
            val viewTopLeft = WinDef.POINT(view.leftPx, view.topPx)
            if (!User32Ext.INSTANCE.ClientToScreen(ownerHwnd, viewTopLeft)) return
            val edges = classifyOverlayResizeEdges(
                cursorX = cursor.x, cursorY = cursor.y,
                viewLeft = viewTopLeft.x, viewTop = viewTopLeft.y,
                viewW = view.widthPx, viewH = view.heightPx,
            )
            if (!edges.any) return // 光标在正中，无缩放意图，忽略本帧。
            val ownerRect = WinDef.RECT()
            if (!User32Ext.INSTANCE.GetWindowRect(ownerHwnd, ownerRect)) return
            resizeEdgeLeft = edges.left
            resizeEdgeRight = edges.right
            resizeEdgeTop = edges.top
            resizeEdgeBottom = edges.bottom
            resizeCursorStartX = cursor.x
            resizeCursorStartY = cursor.y
            resizeOwnerStartX = ownerRect.left
            resizeOwnerStartY = ownerRect.top
            resizeOwnerStartW = ownerRect.right - ownerRect.left
            resizeOwnerStartH = ownerRect.bottom - ownerRect.top
            resizeSessionActive = true
        }

        val edges = me.paxton.yanamix.videoplayer.ui.platform.OverlayResizeEdges(
            left = resizeEdgeLeft, right = resizeEdgeRight, top = resizeEdgeTop, bottom = resizeEdgeBottom,
        )
        val target = computeOwnerResizeRect(
            edges = edges,
            cursorDx = cursor.x - resizeCursorStartX,
            cursorDy = cursor.y - resizeCursorStartY,
            ownerX = resizeOwnerStartX, ownerY = resizeOwnerStartY,
            ownerW = resizeOwnerStartW, ownerH = resizeOwnerStartH,
        )
        if (!target.valid) return
        val flags = User32Ext.SWP_NOACTIVATE or User32Ext.SWP_NOZORDER
        // guard 包裹同移动帧：主窗口是 overlay owner，改 owner 几何连带给 owned overlay 发 WINDOWPOSCHANGING，
        // 放行避免寄生重入。
        selfSyncGuard.withSelfSync {
            User32Ext.INSTANCE.SetWindowPos(ownerHwnd, null, target.x, target.y, target.w, target.h, flags)
        }
        // 缩放帧内让 overlay 跟随主窗口新客户区。缩放帧否决了 overlay 自身几何（返回 SWP_NOMOVE|SWP_NOSIZE），
        // 若不主动重贴，overlay 会冻结在旧尺寸/旧位置 → 缩小主窗口时 overlay 溢出，直到松手 sync 才归位（用户
        // 复测的偶发溢出）。overlay 始终预分配大画布尺寸，这里只更新位置 + window region（Compose scene 尺寸恒为
        // 预分配值、不变），不触发 Skiko 动态 resize 崩溃路径。
        reglueOverlayToCurrentOwnerClient()
    }

    /**
     * 把 overlay 重贴到主窗口**当前**客户区（缩放帧内用）。绕过 `externalDragActive` 冻结（该冻结是为了让
     * overlay 真实响应外部工具，但缩放帧我们否决了 overlay 自身几何，需主动重贴）。复用 `syncOverlayBounds`，
     * 其内部对 overlay 的 `SetWindowPos` 已包 guard；overlay 是 owned 窗，重贴不改 owner，无回环。
     */
    private fun reglueOverlayToCurrentOwnerClient() {
        if (User32Ext.INSTANCE.IsIconic(ownerHwnd)) return
        val offsetBounds = lastBounds ?: return
        val clientRect = WinDef.RECT()
        if (!User32Ext.INSTANCE.GetClientRect(ownerHwnd, clientRect)) return
        val clientW = clientRect.right - clientRect.left
        val clientH = clientRect.bottom - clientRect.top
        val bounds = playerOverlayBoundsInOwnerClient(
            contentLeftPx = offsetBounds.leftPx,
            contentTopPx = offsetBounds.topPx,
            ownerClientWidthPx = clientW,
            ownerClientHeightPx = clientH,
        ) ?: return
        syncOverlayBounds(
            ownerHwnd = ownerHwnd,
            overlayHwnd = overlayHwnd,
            viewportBounds = bounds,
            ownerClientSize = PlayerOverlayOwnerClientSize(widthPx = clientW, heightPx = clientH),
            preallocatedSize = preallocatedSize,
            viewportState = viewportState,
            probeSession = probeSession,
            sequence = null,
            composeSizeBridge = composeSizeBridge,
            ownerCallbackHwnd = ownerHwnd,
            showOverlay = true,
            selfSyncGuard = selfSyncGuard,
        )
    }

    private fun startExternalDragPolling() {
        if (EventQueue.isDispatchThread()) {
            externalDragEndPollTimer.start()
        } else {
            EventQueue.invokeLater { externalDragEndPollTimer.start() }
        }
    }

    /** 鼠标松开→关区间：停轮询、重开 sync、权威对齐 overlay=主窗口客户区。 */
    private fun endExternalDrag() {
        if (!externalDragActive) return
        externalDragActive = false
        resizeSessionActive = false
        externalDragEndPollTimer.stop()
        syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
    }

    fun disable() {
        disabled = true
    }

    fun enable() {
        disabled = false
        if (EventQueue.isDispatchThread()) {
            syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
        } else {
            EventQueue.invokeLater {
                syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
            }
        }
    }

    @Volatile
    private var dragStartLeftPx: Int = 0

    @Volatile
    private var dragStartTopPx: Int = 0

    @Volatile
    private var ownerCallbackDiagnosticsLogged: Boolean = false

    fun syncBounds(bounds: PlayerContentBounds) {
        lastBounds = bounds
        if (disabled) return
        if (isDragging) return
        if (EventQueue.isDispatchThread()) {
            syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
        } else {
            EventQueue.invokeLater {
                if (!isDragging && !disabled) syncLatestContentBounds(TRIGGER_COMPOSE_BOUNDS)
            }
        }
    }

    fun syncInitialBounds(bounds: PlayerContentBounds) {
        lastBounds = bounds
        syncLatestContentBounds(TRIGGER_SETUP_INITIAL)
    }

    fun close() {
        require(EventQueue.isDispatchThread()) { "PlayerOverlayWindowSync.close must be called on AWT EDT" }
        externalDragEndPollTimer.stop()
    }

    fun onOwnerWindowPosChanged(callbackHwnd: WinDef.HWND) {
        val sequence = probeSession?.newSequence(TRIGGER_NATIVE_WINDOWPOS)
        probeSession?.logEvent(
            event = "owner-windowpos",
            sequence = sequence,
            fields = mapOf(
                "callbackHwnd" to pointerValue(callbackHwnd),
                "ownerHwnd" to pointerValue(ownerHwnd),
            ),
        )
        logOwnerCallbackDiagnostics("owner-windowpos", callbackHwnd)
        syncFromCurrentOwnerClient(
            sequence = sequence,
            ownerCallbackHwnd = callbackHwnd,
            showOverlay = true,
        )
    }

    fun onOwnerEnterSizeMove(callbackHwnd: WinDef.HWND) {
        val bounds = lastBounds
        // Native resize enters a modal Win32 loop where Compose layouts do not run.
        // Keep the content offset from the start of this drag; breakpoint/layout changes
        // are corrected by the next Compose relayout after WM_EXITSIZEMOVE.
        dragStartLeftPx = bounds?.leftPx ?: 0
        dragStartTopPx = bounds?.topPx ?: 0
        isDragging = true
        val sequence = probeSession?.newSequence(TRIGGER_NATIVE_ENTER_SIZEMOVE)
        logOwnerCallbackDiagnostics("owner-enter", callbackHwnd)
        probeSession?.logEvent(
            event = "owner-enter",
            sequence = sequence,
            fields = mapOf(
                "dragStartLeftPx" to dragStartLeftPx,
                "dragStartTopPx" to dragStartTopPx,
                "hadLastBounds" to (bounds != null),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "overlayVisibility" to "visible-preallocated",
            ),
        )
    }

    fun onOwnerExitSizeMove(callbackHwnd: WinDef.HWND) {
        val sequence = probeSession?.newSequence(TRIGGER_NATIVE_EXIT_SIZEMOVE)
        logOwnerCallbackDiagnostics("owner-exit", callbackHwnd)
        probeSession?.logEvent(
            event = "owner-exit",
            sequence = sequence,
            fields = mapOf(
                "callbackHwnd" to pointerValue(callbackHwnd),
                "ownerHwnd" to pointerValue(ownerHwnd),
            ),
        )
        if (isDragging) {
            syncFromCurrentOwnerClient(
                sequence = sequence,
                ownerCallbackHwnd = callbackHwnd,
                showOverlay = true,
            )
        }
        isDragging = false
        dragStartLeftPx = 0
        dragStartTopPx = 0
    }

    private fun scheduleSync(sequence: PlayerOverlayProbeSequence?) {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { scheduleSync(sequence) }
            return
        }
        if (syncPending) return
        syncPending = true
        EventQueue.invokeLater {
            syncPending = false
            syncFromCurrentOwnerClient(
                sequence = sequence,
                ownerCallbackHwnd = ownerHwnd,
                showOverlay = true,
            )
        }
    }

    private fun syncLatestContentBounds(trigger: String) {
        // 外部缩放拖动区间内不写 overlay（让 overlay 真实响应 AltSnap 缩放，见 ADR-0034 v2）。
        if (externalDragActive) return
        // Minimized owner windows do not provide a meaningful client rectangle for overlay placement.
        if (User32Ext.INSTANCE.IsIconic(ownerHwnd)) return
        val bounds = lastBounds?.takeIf { it.widthPx > 0 && it.heightPx > 0 }
        val sequence = bounds?.let { probeSession?.newSequence(trigger, it.toProbeRect()) }
        if (bounds != null) {
            probeSession?.logEvent(trigger, sequence)
        }
        if (bounds == null || !syncOverlayBounds(
                ownerHwnd = ownerHwnd,
                overlayHwnd = overlayHwnd,
                viewportBounds = bounds,
                ownerClientSize = currentOwnerClientSize(ownerHwnd),
                preallocatedSize = preallocatedSize,
                viewportState = viewportState,
                probeSession = probeSession,
                sequence = sequence,
                composeSizeBridge = composeSizeBridge,
                ownerCallbackHwnd = ownerHwnd,
                showOverlay = true,
                selfSyncGuard = selfSyncGuard,
            )
        ) {
            User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
        }
    }

    private fun syncFromCurrentOwnerClient(
        sequence: PlayerOverlayProbeSequence?,
        ownerCallbackHwnd: WinDef.HWND,
        showOverlay: Boolean,
    ) {
        // 外部缩放拖动区间内不写 overlay（见 ADR-0034 v2）。
        if (externalDragActive) return
        // Minimized owner windows do not provide a meaningful client rectangle for overlay placement.
        if (User32Ext.INSTANCE.IsIconic(ownerHwnd)) return
        val offsetBounds = lastBounds
        val leftPx = if (isDragging) dragStartLeftPx else offsetBounds?.leftPx
        val topPx = if (isDragging) dragStartTopPx else offsetBounds?.topPx
        if (leftPx == null || topPx == null) {
            User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
            return
        }

        val clientRect = WinDef.RECT()
        if (!User32Ext.INSTANCE.GetClientRect(ownerHwnd, clientRect)) {
            User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
            return
        }

        val bounds = playerOverlayBoundsInOwnerClient(
            contentLeftPx = leftPx,
            contentTopPx = topPx,
            ownerClientWidthPx = clientRect.right - clientRect.left,
            ownerClientHeightPx = clientRect.bottom - clientRect.top,
        )
        probeSession?.updateExpectedRect(sequence, bounds?.toProbeRect())
        if (bounds == null || !syncOverlayBounds(
                ownerHwnd = ownerHwnd,
                overlayHwnd = overlayHwnd,
                viewportBounds = bounds,
                ownerClientSize = PlayerOverlayOwnerClientSize(
                    widthPx = clientRect.right - clientRect.left,
                    heightPx = clientRect.bottom - clientRect.top,
                ),
                preallocatedSize = preallocatedSize,
                viewportState = viewportState,
                probeSession = probeSession,
                sequence = sequence,
                composeSizeBridge = composeSizeBridge,
                ownerCallbackHwnd = ownerCallbackHwnd,
                showOverlay = showOverlay,
                selfSyncGuard = selfSyncGuard,
            )
        ) {
            User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
        }
    }

    fun onMinimized() {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { onMinimized() }
            return
        }
        User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
    }

    fun onRestored(callbackHwnd: WinDef.HWND) {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { onRestored(callbackHwnd) }
            return
        }
        val sequence = probeSession?.newSequence(TRIGGER_NATIVE_SIZE_RESTORE)
        probeSession?.logEvent(
            event = "owner-size-restore",
            sequence = sequence,
            fields = mapOf(
                "callbackHwnd" to pointerValue(callbackHwnd),
                "ownerHwnd" to pointerValue(ownerHwnd),
            ),
        )
        scheduleSync(sequence)
    }

    fun onDisplayConfigurationChanged(callbackHwnd: WinDef.HWND, message: Int) {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater { onDisplayConfigurationChanged(callbackHwnd, message) }
            return
        }
        User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_HIDE)
        probeSession?.logEvent(
            event = "owner-display-config-changed",
            sequence = null,
            fields = mapOf(
                "message" to message,
                "callbackHwnd" to pointerValue(callbackHwnd),
                "ownerHwnd" to pointerValue(ownerHwnd),
            ),
        )
        requestRebuild()
    }

    private fun logOwnerCallbackDiagnostics(sourceEvent: String, callbackHwnd: WinDef.HWND) {
        if (ownerCallbackDiagnosticsLogged) return
        ownerCallbackDiagnosticsLogged = true
        probeSession?.logEvent(
            event = "owner-callback-thread",
            sequence = null,
            fields = mapOf(
                "sourceEvent" to sourceEvent,
                "threadName" to Thread.currentThread().name,
                "isDispatchThread" to EventQueue.isDispatchThread(),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "overlayHwnd" to pointerValue(overlayHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "stackTrace" to Throwable("owner window callback stack").stackTraceToString(),
            ),
        )
    }
}

private fun syncOverlayBounds(
    ownerHwnd: WinDef.HWND,
    overlayHwnd: WinDef.HWND,
    viewportBounds: PlayerContentBounds,
    ownerClientSize: PlayerOverlayOwnerClientSize?,
    preallocatedSize: PlayerOverlayPreallocatedSize,
    viewportState: PlayerOverlayViewportState,
    probeSession: PlayerOverlayProbeSession?,
    sequence: PlayerOverlayProbeSequence?,
    composeSizeBridge: OverlayComposeSizeBridge?,
    ownerCallbackHwnd: WinDef.HWND,
    showOverlay: Boolean,
    selfSyncGuard: me.paxton.yanamix.videoplayer.ui.platform.OverlaySelfSyncGuard,
): Boolean {
    val overlayBounds = playerOverlayPreallocatedBounds(viewportBounds, preallocatedSize) ?: return false
    val topLeft = WinDef.POINT(overlayBounds.leftPx, overlayBounds.topPx)
    if (!User32Ext.INSTANCE.ClientToScreen(ownerHwnd, topLeft)) return false

    probeSession?.beginSetWindowPos(sequence)
    // guard 标记这次是本应用自己的同步：overlay WndProc 的 WM_WINDOWPOSCHANGING 拦截据此放行、不转发，
    // 避免把自己的同步误判成外部拖动而反推主窗口形成回环。
    val setWindowPosResult = try {
        selfSyncGuard.withSelfSync {
            User32Ext.INSTANCE.SetWindowPos(
                overlayHwnd,
                null,
                topLeft.x,
                topLeft.y,
                overlayBounds.widthPx,
                overlayBounds.heightPx,
                OVERLAY_SET_WINDOW_POS_FLAGS,
            )
        }
    } finally {
        probeSession?.endSetWindowPos()
    }
    probeSession?.logEvent(
        event = "set-window-pos",
        sequence = sequence,
        fields = mapOf(
            "x" to topLeft.x,
            "y" to topLeft.y,
            "width" to overlayBounds.widthPx,
            "height" to overlayBounds.heightPx,
            "viewportLeft" to viewportBounds.leftPx,
            "viewportTop" to viewportBounds.topPx,
            "viewportWidth" to viewportBounds.widthPx,
            "viewportHeight" to viewportBounds.heightPx,
            "flags" to OVERLAY_SET_WINDOW_POS_FLAGS,
            "result" to setWindowPosResult,
            "showOverlay" to showOverlay,
        ),
    )

    val overlayRect = WinDef.RECT()
    val overlayRectResult = User32Ext.INSTANCE.GetWindowRect(overlayHwnd, overlayRect)
    probeSession?.logEvent(
        event = "overlay-rect-after-set",
        sequence = sequence,
        fields = mapOf(
            "result" to overlayRectResult,
            "left" to overlayRect.left,
            "top" to overlayRect.top,
            "right" to overlayRect.right,
            "bottom" to overlayRect.bottom,
            "width" to (overlayRect.right - overlayRect.left),
            "height" to (overlayRect.bottom - overlayRect.top),
        ),
    )
    if (!setWindowPosResult) return false
    if (!applyOverlayWindowRegion(
            ownerHwnd = ownerHwnd,
            overlayHwnd = overlayHwnd,
            viewportBounds = viewportBounds,
            ownerClientSize = ownerClientSize,
            probeSession = probeSession,
            sequence = sequence,
        )
    ) {
        // Without the region, the preallocated HWND would again block clicks outside the player viewport.
        return false
    }

    viewportState.update(viewportBounds)
    probeSession?.markApplied(sequence)
    if (composeSizeBridge != null) {
        composeSizeBridge.setSceneSize(
            sequence,
            overlayBounds.widthPx,
            overlayBounds.heightPx,
            ownerHwnd,
            ownerCallbackHwnd,
        )
    } else {
        probeSession?.logEvent(
            event = "scene-set-size",
            sequence = sequence,
            fields = mapOf(
                "status" to "skipped",
                "reason" to "bridge-unavailable",
                "threadName" to Thread.currentThread().name,
                "isDispatchThread" to EventQueue.isDispatchThread(),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(ownerCallbackHwnd),
            ),
        )
    }
    if (showOverlay) {
        User32Ext.INSTANCE.ShowWindow(overlayHwnd, User32Ext.SW_SHOWNOACTIVATE)
    }
    return true
}

private fun applyOverlayWindowRegion(
    ownerHwnd: WinDef.HWND,
    overlayHwnd: WinDef.HWND,
    viewportBounds: PlayerContentBounds,
    ownerClientSize: PlayerOverlayOwnerClientSize?,
    probeSession: PlayerOverlayProbeSession?,
    sequence: PlayerOverlayProbeSequence?,
): Boolean {
    val resizeBorder = playerOverlayResizeBorder(ownerHwnd)
    val regionBounds = playerOverlayWindowRegion(
        viewportBounds = viewportBounds,
        ownerClientSize = ownerClientSize,
        resizeBorder = resizeBorder,
    ) ?: return false
    val region = Gdi32Ext.INSTANCE.CreateRectRgn(
        regionBounds.leftPx,
        regionBounds.topPx,
        regionBounds.rightPx,
        regionBounds.bottomPx,
    )
    if (region == null) {
        val lastError = Native.getLastError()
        logOverlayBridgeError(
            "Overlay window region could not be created. " +
                "region=${regionBounds.widthPx}x${regionBounds.heightPx}; lastError=$lastError.",
            null,
        )
        probeSession?.logEvent(
            event = "window-region",
            sequence = sequence,
            fields = mapOf(
                "status" to "create-failed",
                "left" to regionBounds.leftPx,
                "top" to regionBounds.topPx,
                "right" to regionBounds.rightPx,
                "bottom" to regionBounds.bottomPx,
                "width" to regionBounds.widthPx,
                "height" to regionBounds.heightPx,
                "lastError" to lastError,
            ),
        )
        return false
    }

    val setRegionResult = User32Ext.INSTANCE.SetWindowRgn(overlayHwnd, region, true)
    val success = setRegionResult != 0
    val setRegionLastError = if (success) null else Native.getLastError()
    if (!success) {
        Gdi32Ext.INSTANCE.DeleteObject(region)
        logOverlayBridgeError(
            "Overlay window region could not be applied. " +
                "region=${regionBounds.widthPx}x${regionBounds.heightPx}; lastError=$setRegionLastError.",
            null,
        )
    }
    probeSession?.logEvent(
        event = "window-region",
        sequence = sequence,
        fields = mapOf(
            "status" to if (success) "applied" else "set-failed",
            "left" to regionBounds.leftPx,
            "top" to regionBounds.topPx,
            "right" to regionBounds.rightPx,
            "bottom" to regionBounds.bottomPx,
            "width" to regionBounds.widthPx,
            "height" to regionBounds.heightPx,
            "result" to setRegionResult,
            "lastError" to setRegionLastError,
        ),
    )
    return success
}

private fun currentOwnerClientSize(ownerHwnd: WinDef.HWND): PlayerOverlayOwnerClientSize? {
    val clientRect = WinDef.RECT()
    if (!User32Ext.INSTANCE.GetClientRect(ownerHwnd, clientRect)) return null
    return PlayerOverlayOwnerClientSize(
        widthPx = clientRect.right - clientRect.left,
        heightPx = clientRect.bottom - clientRect.top,
    ).takeIf { it.isUsable }
}

private fun playerOverlayResizeBorder(ownerHwnd: WinDef.HWND): PlayerOverlayResizeBorder {
    // 全屏铺满时 owner 窗口被去除 WS_THICKFRAME（见 WindowsFullscreenController）以锁定尺寸；
    // 此时无 resize 边缘可让，返回零边框，使 overlay 区域不再内缩，画面贴到显示器边缘、消除页面色让出间隙。
    if (!ownerWindowHasResizableFrame(ownerHwnd)) {
        return PlayerOverlayResizeBorder(widthPx = 0, heightPx = 0)
    }
    val dpi = User32Ext.INSTANCE.GetDpiForWindow(ownerHwnd)
    val padded = User32Ext.INSTANCE.GetSystemMetricsForDpi(User32Ext.SM_CXPADDEDBORDER, dpi)
    return PlayerOverlayResizeBorder(
        widthPx = User32Ext.INSTANCE.GetSystemMetricsForDpi(User32Ext.SM_CXFRAME, dpi) + padded,
        heightPx = User32Ext.INSTANCE.GetSystemMetricsForDpi(User32Ext.SM_CYFRAME, dpi) + padded,
    )
}

/**
 * owner 窗口是否仍保留可缩放边框（`WS_THICKFRAME`）。
 *
 * 全屏铺满时 `WindowsFullscreenController` 去除该样式以在系统层面锁定尺寸；overlay 与 mpv Canvas 的
 * resize 边缘让出据此跳过，使全屏画面贴到显示器边缘、消除页面色让出间隙（“白边”）。
 */
internal fun ownerWindowHasResizableFrame(ownerHwnd: WinDef.HWND): Boolean {
    val style = User32Ext.INSTANCE.GetWindowLongPtrA(ownerHwnd, User32Ext.GWL_STYLE).toLong()
    return (style and User32Ext.WS_THICKFRAME.toLong()) != 0L
}

private fun PlayerContentBounds.toProbeRect(): OverlayProbeRect = OverlayProbeRect(
    leftPx = leftPx,
    topPx = topPx,
    widthPx = widthPx,
    heightPx = heightPx,
)

private const val OVERLAY_SET_WINDOW_POS_FLAGS =
    User32Ext.SWP_NOACTIVATE or
        User32Ext.SWP_NOZORDER or
        User32Ext.SWP_NOCOPYBITS

// 外部拖动区间内轮询鼠标键是否松开的间隔（毫秒）。非超时/非失败判定，仅观测「拖动是否已结束」的物理真值
// （拖窗一定按住鼠标，松开即结束）；区间外不运行。一帧级间隔即可（16ms≈60Hz），与 overlay 帧率同量级。
private const val EXTERNAL_DRAG_POLL_INTERVAL_MS = 16

// 任一鼠标键（左/中/右）是否按下。用于界定外部拖动区间的结束——不依赖 AltSnap 的 ENTER/EXIT 消息，
// 松开鼠标即真值结束，天然自愈（不会因消息丢失而永久停摆）。
private fun isAnyMouseButtonDown(): Boolean {
    val mask = 0x8000
    return (User32Ext.INSTANCE.GetAsyncKeyState(User32Ext.VK_LBUTTON).toInt() and mask) != 0 ||
        (User32Ext.INSTANCE.GetAsyncKeyState(User32Ext.VK_RBUTTON).toInt() and mask) != 0 ||
        (User32Ext.INSTANCE.GetAsyncKeyState(User32Ext.VK_MBUTTON).toInt() and mask) != 0
}
