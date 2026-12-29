package me.paxton.yanamix.danmaku.ui

import jdk.jfr.Category
import jdk.jfr.Description
import jdk.jfr.Enabled
import jdk.jfr.Event
import jdk.jfr.Label
import jdk.jfr.Name
import jdk.jfr.StackTrace

/** JFR 事件名。同时用作新 JFC 的 settings key 与校准读取的过滤名。 */
internal const val DANMAKU_TRACE_MARKER_EVENT_NAME = "yanamix.DanmakuTraceMarker"

/**
 * 默认关闭的自定义 JFR 事件：弹幕帧探针的**低频播放边界 marker**（临时诊断）。
 *
 * 作用：把 [DanmakuPlaybackDiagnosticEvent] 的到达点写进**同一个 JFR 录制**，从而让帧 CSV 的单调时钟时间线与
 * JFR 内的 UTC 时间线（GC/EDT park/Skiko 锁等）能用**共同 session UUID + marker_seq** 对齐；否则两者没有共同标记，
 * 只能靠不可靠的邻近猜测。见 `docs/work/72373f00-…-danmaku-frame-pacing/timeline-probe-design.md`。
 *
 * 边界（刻意固定，勿放宽）：
 * - [Enabled]`(false)`：即使 JFR 录制使用别的 settings，也**默认不录**；只有本 work 新派生的
 *   `yanamix-timeline-jfr.jfc` 显式把它打开。旧 GC/legacy JFC 原字节不变、不会打开它。
 * - [StackTrace]`(false)`：marker 不需要调用栈，关掉以免额外开销/噪声。
 * - 载荷**只有**共同 UUID、marker 序号与有限枚举的 ordinal：**没有**弹幕文本 / 媒体 id / 来源 URI / 凭据。
 * - 由 [DesktopDanmakuFrameTrace] 在**低频**边界（打开/关闭/播放事件）提交；**不**逐帧提交。
 */
@Name(DANMAKU_TRACE_MARKER_EVENT_NAME)
@Label("Yanamix Danmaku Trace Marker")
@Category("Yanamix")
@Description(
    "Low-frequency playback-boundary marker of the default-off danmaku frame-pacing trace probe; " +
        "carries the shared session UUID, a marker sequence and a finite event-kind ordinal only.",
)
@Enabled(false)
@StackTrace(false)
internal class DanmakuTraceMarkerEvent : Event() {

    /** 与本 trace 的帧 CSV / timeline sidecar 文件名相同的 UUID（对齐键）。 */
    @JvmField
    var sessionId: String = ""

    /** 在本 trace 内单调递增的 marker 序号（与 sidecar 的 marker_seq 一一对应）。 */
    @JvmField
    var markerSeq: Long = 0L

    /** [DanmakuPlaybackDiagnosticEvent] 的 ordinal（有限枚举；分析按名→ordinal 与 sidecar 交叉核对）。 */
    @JvmField
    var kind: Int = 0
}
