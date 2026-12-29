package me.paxton.yanamix.appshell

import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.time.Duration
import me.paxton.yanamix.feature.player.PlayerDiagnosticScenario

/**
 * 诊断自动播放场景的应用侧契约：由桌面入口在统一采集的显式参数下提供，普通启动为 null。
 * 壳层在 Splash 后打开 [mediaId] 并全屏，播放页按 [segments] 驱动；具体步骤见 feature/player 的场景驱动。
 */
interface DiagnosticPlaybackScenario {
    val mediaId: String
    val start: Duration
    val end: Duration
    /** 每段的弹幕层可见性，按顺序播放。 */
    val danmakuVisibleSegments: List<Boolean>
    /** 与 [danmakuVisibleSegments] 等长；非空项覆盖该段的描边条件。 */
    val segmentStrokeOff: List<Boolean?> get() = danmakuVisibleSegments.map { null }
    /** 对照条件：本次会话弹幕不画描边，不写用户配置。 */
    val danmakuStrokeOff: Boolean

    fun mark(step: String, segment: Int, danmakuVisible: Boolean, position: Duration?)
    fun finished(failure: String?)
    fun playerReleased()
}

val LocalDiagnosticPlaybackScenario = staticCompositionLocalOf<DiagnosticPlaybackScenario?> { null }

internal fun DiagnosticPlaybackScenario.toPlayerScenario(): PlayerDiagnosticScenario {
    val source = this
    return object : PlayerDiagnosticScenario {
        override val mediaId get() = source.mediaId
        override val start get() = source.start
        override val end get() = source.end
        override val segments = source.danmakuVisibleSegments.mapIndexed { index, visible ->
            PlayerDiagnosticScenario.Segment(index, visible, source.segmentStrokeOff.getOrNull(index))
        }
        override val danmakuStrokeOff get() = source.danmakuStrokeOff
        override fun mark(step: String, segment: Int, danmakuVisible: Boolean, position: Duration?) =
            source.mark(step, segment, danmakuVisible, position)
        override fun finished(failure: String?) = source.finished(failure)
        override fun playerReleased() = source.playerReleased()
    }
}
