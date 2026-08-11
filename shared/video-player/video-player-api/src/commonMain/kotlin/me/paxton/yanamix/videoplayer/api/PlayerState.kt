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
 * 播放器本地可**直接 Seek** 的一段缓存区间（绝对播放时刻）。
 *
 * 语义严格对应 mpv `demuxer-cache-state/seekable-ranges` 的一项：mpv 文档明确该属性表示
 * 「the buffered data that can actually be used for cached seeking」，即拖到该区间内不会
 * 重新下载。区间可以有多段且不连续（跳着看会留下多个缓存孤岛），顺序任意、短暂可重叠。
 *
 * 刻意不用 `demuxer-cache-time`：那是 mpv 文档所称的 "guessed buffering amount"（猜测值），
 * 通常大于真正可 seek 的末端，拿它画缓冲条会承诺一段实际拖过去仍要重新拉流的区间。
 */
data class CachedRange(
    val start: Duration,
    val end: Duration,
)

data class PlayerBufferingState(
    val isBuffering: Boolean,
    // 本地可直接 Seek 的缓存区间（多段、可不连续）。null＝该端未上报该指标（未接入 / 本地文件），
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
