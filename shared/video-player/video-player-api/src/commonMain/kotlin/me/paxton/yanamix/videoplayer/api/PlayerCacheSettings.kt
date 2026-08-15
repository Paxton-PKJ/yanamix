package me.paxton.yanamix.videoplayer.api

import kotlin.time.Duration

/**
 * 播放缓存配置：由应用装配层从设置读出后下发给后端，后端据此写 mpv 属性。
 *
 * 为什么放在 api 层而不是让后端依赖 data 层：后端模块只依赖 video-player-api，引入 data 层会把
 * 设置存储、Koin 装配等一并拖进来。这里只是一个纯值对象。
 *
 * ## 语义严格对齐 mpv 原生 demuxer cache 模型
 *
 * mpv 只有**一个** demuxer cache，不存在"前向池 / 后向池 / 磁盘池"三套独立缓存。各字段是这同一个
 * cache 的不同约束维度：
 *
 * - [forwardDuration] → `cache-secs`：当前播放位置**之后**最多预读多久。
 * - [forwardCapacityBytes] → `demuxer-max-bytes`：前向预读最多占用多少 packet cache。与
 *   [forwardDuration] 是**并列**约束，mpv 文档明确 demuxer「stop reading additional packets as soon
 *   as **one of the limits** is reached」——两者取先触达者，不是"必须缓存满指定时长"的保证。
 * - [backwardCapacityBytes] → `demuxer-max-back-bytes`：已播放过的历史数据保留多少
 *   （mpv 文档 "how much **past data** the demuxer is allowed to preserve"）。
 * - [diskCacheEnabled] → `cache-on-disk`：packet payload 写临时文件而非内存。**只改变存储介质**，
 *   缓存范围仍由同一个 demuxer cache 按上述预算管理，不是独立的二级缓存、也没有独立容量语义。
 *
 * 区间的创建 / 合并 / 淘汰完全由 mpv 负责，应用侧不实现任何缓存淘汰或容量判定逻辑。
 */
data class PlayerCacheSettings(
    val forwardDuration: Duration,
    val forwardCapacityBytes: Long,
    val backwardCapacityBytes: Long,
    val diskCacheEnabled: Boolean,
    /**
     * 磁盘缓存目录。[diskCacheEnabled] 为 true 时**必须显式提供**：留空时 mpv 会记录
     * `[lavf] Failed to create file cache` 并静默退回内存缓存（实测确认）。
     */
    val diskCacheDir: String?,
)
