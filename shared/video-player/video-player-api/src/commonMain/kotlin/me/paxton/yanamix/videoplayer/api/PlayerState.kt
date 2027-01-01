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

/**
 * 播放器本地已缓存的一段播放区间（绝对播放时刻）。
 *
 * 不同后端按各自引擎可证明的真实缓存范围上报：
 * - **全量可 Seek 后端（mpv / Desktop）**：对应 `demuxer-cache-state/seekable-ranges` 的一项，
 *   表示「the buffered data that can actually be used for cached seeking」，区间可以有多段且不连续
 *   （跳着看会留下多个缓存孤岛），顺序任意、短暂可重叠。刻意不用 `demuxer-cache-time`（猜测值）。
 * - **前向缓冲后端（Media3 / ExoPlayer / Android）**：仅上报当前播放位置向前已缓冲的活动区间
 *   （`currentPosition..bufferedPosition`，且仅在 `bufferedPosition > currentPosition` 时上报），
 *   绝不虚报播放头之后可能已被驱逐的历史分段。
 */
data class CachedRange(
    val start: Duration,
    val end: Duration,
)

data class PlayerBufferingState(
    val isBuffering: Boolean,
    // 本地已缓存区间：mpv 端为多段可不连续的 seekable-ranges；前向缓冲端（Media3）为播放头前的单段前向区间。
    // null＝该端未上报该指标（未接入 / 本地文件 / 空闲、装载中、停播或无有效前向缓冲），
    // 显示侧据此不画缓存段，不臆造空列表——「没有缓存」与「不知道有没有缓存」是两回事。
    // 见 ADR-0037 的能力缺席即隐藏口径。
    val cachedRanges: List<CachedRange>? = null,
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
