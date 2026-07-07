package me.paxton.yanamix.videoplayer.api

import kotlin.time.Duration

enum class PlayerState {
    Idle,
    Loading,
    Ready,
    Buffering,
    Playing,
    Paused,
    Stopped,
    Completed,
    Error,
    Released,
}

data class PlayerBufferingState(
    val isBuffering: Boolean,
    val bufferedPosition: Duration? = null,
    // 引擎上报的当前网络下载 / 缓存写入速率（字节 / 秒）。overlay 的「缓冲速度」信息簇据此显示，如「1.2 MB/s」。
    // null＝该端未上报该指标（例如未接入或本地文件），显示侧据此隐藏，不臆造 0。见 ADR-0037 的能力缺席即隐藏口径。
    val downloadRateBytesPerSec: Long? = null,
)

@JvmInline
value class PlaybackSpeed(val rate: Float) {
    init {
        require(rate > 0f) { "Playback speed must be positive." }
    }

    companion object {
        val Normal = PlaybackSpeed(1.0f)
    }
}
