package me.paxton.yanamix.videoplayer.api

import kotlin.time.Duration

/**
 * 播放位置与总时长。
 *
 * 注意「已缓冲位置」不在这里：它随后端的缓冲事件变化（频率与位置事件不同），统一由
 * [PlayerBufferingState.bufferedPosition] 承载，经 [PlayerEvent.BufferingChanged] 上报。
 */
data class PlayerPosition(
    val position: Duration,
    val duration: Duration? = null,
)
