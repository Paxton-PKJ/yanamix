package me.paxton.yanamix.videoplayer.ui

import me.paxton.yanamix.videoplayer.api.PlayerError

/** 轨道种类。用于区分同一个观测插槽上报的三类选轨动作。 */
enum class PlayerTrackKind {
    Video,
    Audio,
    Subtitle,
}

/**
 * 一次用户选轨的**结果**快照，经 [VideoPlayerUi] 的 `onTrackSwitched` 插槽上报给宿主。
 *
 * 只在拿到 [me.paxton.yanamix.videoplayer.api.PlayerResult] 之后上报一次（成功与失败各一条），不在点击时刻
 * 预先上报——否则「意图」与「结果」会分居两处，宿主侧无从配对。见
 * `.trellis/spec/backend/logging-guidelines.md`「一次取数尝试只记一条日志」。
 *
 * 用插槽而非让本模块直接依赖 `platform:api` 的 `AppLogger`：`shared/video-player` 全树至今不认识应用侧的日志
 * 门面，沿用 `seekPreviewImageUrl` / `videoSurface` 的既有下发范式即可满足观测需要，无需新增模块依赖。
 */
data class PlayerTrackSwitch(
    val kind: PlayerTrackKind,
    /** 目标轨的 datasource id（ADR-0028：该边界恒为规范 id，不是 mpv ordinal）。字幕关闭时为 null。 */
    val trackId: String?,
    /** 选轨菜单上显示的文案，与用户实际点到的那一行一致。字幕关闭时为 null。 */
    val trackLabel: String?,
    /** null 表示切换成功。 */
    val error: PlayerError?,
)
