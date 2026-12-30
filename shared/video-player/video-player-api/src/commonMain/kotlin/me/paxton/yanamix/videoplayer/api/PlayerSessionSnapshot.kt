package me.paxton.yanamix.videoplayer.api

import kotlin.time.Duration

/**
 * 播放器事件总线侧针对当前播放会话同步记录的最终状态快照。
 *
 * 当下游事件收集器（例如 `PlayerRoute` 的 `activePlayer.events.collect`）因慢消费或挂起而滞后时，
 * 切集或退出前的会话收尾可经 [PlayerSessionSnapshotSupport.currentSessionSnapshot] 读取本会话已发生的
 * 起播标记、最新有效位置、最新用户选轨及终态事件，确保旧集最终状态在 `beginSession()` 清空订阅队列前
 * 可靠交接给旧会话桥，而不会因清空旧队列而丢失。
 */
data class PlayerSessionSnapshot(
    val sessionEpoch: Long,
    val playingObserved: Boolean = false,
    val latestPosition: Duration? = null,
    val latestUserTrackSelection: PlayerEvent.TracksChanged? = null,
    val terminalEvent: PlayerEvent? = null,
)

/**
 * 可选播放器能力：允许会话收尾路径非挂起地读取当前会话在事件总线侧已观测到的最终状态快照。
 */
interface PlayerSessionSnapshotSupport {
    fun currentSessionSnapshot(): PlayerSessionSnapshot
}
