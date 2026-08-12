package me.paxton.yanamix.videoplayer.api

/**
 * 播放缓存配置：由应用装配层从设置读出后下发给后端，后端据此写 mpv 属性。
 *
 * 为什么放在 api 层而不是让后端依赖 data 层：后端模块只依赖 video-player-api（backend-mpv 还带
 * JNI 原生构建），引入 data 层会把设置存储、Koin 装配等一并拖进来。这里只是一个纯值对象。
 *
 * 三个量的语义按 mpv 官方口径：
 * - [forwardBytes]（`demuxer-max-bytes`）＝**尚未播放**的预读缓冲上限。
 * - [backwardBytes]（`demuxer-max-back-bytes`）＝**已播放过**、仍保留在内存里的数据上限，
 *   决定"往回拖多远还能秒开"。
 * - [diskLimitBytes]＝磁盘缓存（`cache-on-disk`）临时文件的容量上界；null＝不启用磁盘缓存。
 */
data class PlayerCacheSettings(
    val forwardBytes: Long,
    val backwardBytes: Long,
    val diskLimitBytes: Long?,
    /**
     * 磁盘缓存目录。启用磁盘缓存时**必须显式提供**：留空时 mpv 会记录
     * `[lavf] Failed to create file cache` 并静默退回内存缓存（实测确认）。
     * Android 须传应用私有缓存目录。
     */
    val diskCacheDir: String?,
)
