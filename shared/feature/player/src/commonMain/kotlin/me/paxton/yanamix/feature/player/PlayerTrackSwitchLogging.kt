package me.paxton.yanamix.feature.player

import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withPageScope
import me.paxton.yanamix.videoplayer.ui.PlayerTrackKind
import me.paxton.yanamix.videoplayer.ui.PlayerTrackSwitch

/**
 * 把 `video-player-ui` 上报的选轨结果写成应用日志。
 *
 * 这里是链路上唯一持有 `AppLogger` 的位置：`shared/video-player` 全树不依赖 `platform:api`，故观测经
 * [PlayerTrackSwitch] 插槽下发（沿用 `seekPreviewImageUrl` / `videoSurface` 的既有范式），日志在本模块落地。
 *
 * 本文件只记**应用侧的用户操作**。mpv / mediamp 引擎自身的日志仍走各后端的 `System.err` / logcat，不并入此处
 * ——它们量级与用途都不同，后续在日志查看器里做单独的「后端日志」切换选项查看。
 */
internal const val PlayerTrackSwitchLogTag = "VideoPlayerUi"

/**
 * 记一条选轨日志。
 *
 * 必须显式 `withPageScope`：播放器是覆盖层、连 Holder 都没有，且本函数被 `rememberCoroutineScope()` 的组合
 * 作用域调用，拿不到壳层 `entryHolder` 的自动注入。不绑的话首位 chip 会回退成域标签（ADR-0048 决策 20c 正是
 * 漏绑取数路径导致播放器日志显示成「媒体库」）。见
 * `.trellis/spec/backend/logging-guidelines.md`「在 Composable 里调用用例，需显式绑页面归属」。
 *
 * 不包 `withNewTrace`：一次选轨只产生这一条日志、不发起任何 HTTP 请求，包 trace 只会生成一个仅含单条子项的
 * 可展开操作节点；散日志素行（ADR-0048 决策 8 / 19d）本就是「一条独立日志」的正确形态，且已带首位归属 chip。
 */
internal suspend fun logPlayerTrackSwitch(logger: AppLogger?, switch: PlayerTrackSwitch) {
    val appLogger = logger ?: return
    withPageScope(PlayerPageScope) {
        appLogger.log(
            level = playerTrackSwitchLogLevel(switch),
            tag = PlayerTrackSwitchLogTag,
            message = playerTrackSwitchLogMessage(switch),
            // 不写 operation：这是 UI 层结果日志，操作名按契约只由业务层写（logging-guidelines「`operation`
            // 只表业务目的，且只由业务层写」）。域沿用 PlayerDanmakuEffect 的 UI 层写法，仅作兜底。
            context = LogContext(domain = LogDomain.Playback),
        )
    }
}

/**
 * 选轨失败用 `Warning` 而非 `Error`：切换被拒时播放照旧沿用原轨、仍可继续，属「降级但可继续」。
 * 与 `PlayerRoute` 既有的播放器命令失败日志同级。
 */
internal fun playerTrackSwitchLogLevel(switch: PlayerTrackSwitch): LogLevel =
    if (switch.error == null) LogLevel.Info else LogLevel.Warning

/**
 * 散日志素行只显示 message（`operation` 是操作节点标题用的，素行不渲染），故这条必须自解释：
 * 动作 + 用户点到的那一行文案 + datasource id，失败时再接引擎给出的原因。
 */
internal fun playerTrackSwitchLogMessage(switch: PlayerTrackSwitch): String {
    val action = when (switch.kind) {
        PlayerTrackKind.Video -> "切换视频轨"
        PlayerTrackKind.Audio -> "切换音频轨"
        // 关闭项没有 track（id 与文案同时为 null），与「切到某条字幕轨」是不同动作，分开表述。
        PlayerTrackKind.Subtitle -> if (switch.trackId == null) "关闭字幕" else "切换字幕轨"
    }
    val head = if (switch.error == null) action else "${action}失败"
    val target = switch.trackLabel?.let { label -> "$head: $label (id=${switch.trackId})" } ?: head
    return switch.error?.let { error -> "$target — ${error.message}" } ?: target
}
