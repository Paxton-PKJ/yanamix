package me.paxton.yanamix.appshell.diagnostics

/**
 * 启动探针的公共协议：与 feature 层共用同一单调时钟原点，只记录数值时间，不记录媒体/服务器身份。
 *
 * 生产默认不创建实现（null）：AppShell 不启动帧采样 effect，ImageLoader 不添加图片 interceptor，
 * LibraryStateHolder 不接收诊断接缝。实现必须线程安全：Holder collector 与 Compose 帧回调可能在不同
 * 线程写入；记录只入内存队列，不做同步 IO，导出由应用入口在退出后一次性完成。
 */
interface LibraryStartupProbe {
    /** 探针创建时的时钟原点（ns）。所有事件时间都相对同一时钟，但保留原始值，不强制减去原点。 */
    val originNanos: Long

    /** 与 feature 层 diagnostics 共用的单调时钟（纳秒）。 */
    fun nowNanos(): Long

    /** 记录一个阶段区间。取消/异常路径也应按 try/finally 记录结束点。 */
    fun recordSpan(phase: String, startNanos: Long, endNanos: Long)

    /** 零长度标记（阶段名 + 当前时刻）。 */
    fun marker(phase: String) {
        val now = nowNanos()
        recordSpan(phase, now, now)
    }

    /**
     * 记录 Compose 帧回调：`frameTimeNanos` 是 `withFrameNanos` 的原始时间戳，
     * [nowNanos] 是探针在回调内实际取到的时刻。二者都保留，不把帧回调间隔当作 GPU present。
     */
    fun recordFrame(frameTimeNanos: Long)

    /** 当前已记录事件的不可变快照（用于导出或测试断言）。 */
    fun snapshot(): LibraryStartupSnapshot
}

/** 探针事件 schema 版本；导出文件与测试共同引用，避免只靠文件名字符串猜格式。 */
const val LibraryStartupProbeSchemaVersion: String = "library-startup-probe/v1"

/** 一次阶段区间。phase 是固定阶段名，不含业务身份。 */
data class LibraryStartupSpan(
    val phase: String,
    val startNanos: Long,
    val endNanos: Long,
)

/**
 * 一次 Compose 帧回调。`frameTimeNanos` 来自 `withFrameNanos`；`observedNanos` 来自探针时钟。
 * 这是帧回调间隔，不是 GPU present 或 vsync 交付证明。
 */
data class LibraryStartupFrame(
    val frameTimeNanos: Long,
    val observedNanos: Long,
)

sealed interface LibraryStartupEvent {
    data class Span(val value: LibraryStartupSpan) : LibraryStartupEvent
    data class Frame(val value: LibraryStartupFrame) : LibraryStartupEvent
}

/** 某一时刻的事件快照。span 与 frame 计数分开，避免把帧回调混进阶段耗时。 */
class LibraryStartupSnapshot(
    val originNanos: Long,
    val events: List<LibraryStartupEvent>,
) {
    val spanCount: Int = events.count { it is LibraryStartupEvent.Span }
    val frameCount: Int = events.count { it is LibraryStartupEvent.Frame }

    fun spans(): List<LibraryStartupSpan> = events.mapNotNull { (it as? LibraryStartupEvent.Span)?.value }

    fun frames(): List<LibraryStartupFrame> = events.mapNotNull { (it as? LibraryStartupEvent.Frame)?.value }
}
