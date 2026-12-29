package me.paxton.yanamix.videoplayer.ui.platform

/**
 * 标记「当前这次 overlay `SetWindowPos` 是本应用自己发起的同步」。
 *
 * overlay 的位置/尺寸有两个改动来源，二者都表现为 overlay 的 `WM_WINDOWPOSCHANGING`：
 * 1. 本应用 sync：每帧把 overlay 贴到主窗口客户区（跟随主窗口）。
 * 2. 外部拖窗工具（AltSnap 等）：`SetWindowPos(overlayHwnd, …)` 拖动/缩放 overlay。
 *
 * overlay 的 WndProc 用本 guard 区分：`active` 为 true 时是本应用的同步，放行不转发；为 false 时是外部
 * 来源，否决 overlay 自身几何改动并把增量转发到主窗口（见 ADR-0034）。
 *
 * 用深度计数而非布尔，容忍 sync 路径可能的重入；跨线程读写（WndProc 在 AWT-Windows 原生线程回调，
 * sync 在 EDT），故用 `@Volatile`。区间极短（仅包住一次 SetWindowPos 调用），无锁足够。
 */
internal class OverlaySelfSyncGuard {
    @Volatile
    private var depth: Int = 0

    val active: Boolean get() = depth > 0

    fun <T> withSelfSync(block: () -> T): T {
        enter()
        try {
            return block()
        } finally {
            exit()
        }
    }

    fun enter() {
        depth++
    }

    fun exit() {
        depth--
    }
}
