package me.paxton.yanamix.videoplayer.backend.mediamp

import org.openani.mediamp.ExperimentalMediampApi
import org.openani.mediamp.features.NetworkStats

/**
 * MediaMP [NetworkStats.downloadSpeedBytesPerSecond] 的一项取值 → Yanamix 公共可空速率。
 *
 * 上游用 [NetworkStats.UNKNOWN_SPEED]（-1）表示「本媒体没有网络速率可报」。典型情形是本地文件：
 * 上游 `MpvNetworkStats` 只在 URI 被判定为网络源时发布速率，其余媒体在 open 的 reset 之后一直停留
 * 在该哨兵值上。公共 API 的 `null` 语义是「该指标不可用」（UI 隐藏速率显示），所以哨兵必须映射为
 * null，**不能归零**——0 在上游有真实含义「网络源当前空闲」（缓存读满 / demuxer 空闲），把两者合并
 * 会让本地文件显示成「0 B/s」。
 *
 * 其余取值原样保留：上游已按其语义做过非负约束（`onCacheSpeed` 对负值取 `coerceAtLeast(0)`），
 * 这里不再自造负数过滤或速率上限。
 */
@OptIn(ExperimentalMediampApi::class)
internal fun mediampNetworkRateOrNull(bytesPerSecond: Long): Long? =
    if (bytesPerSecond == NetworkStats.UNKNOWN_SPEED) null else bytesPerSecond
