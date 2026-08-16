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
 * mpv 只有**一个** demuxer cache，不存在"前向池 / 后向池 / 磁盘池"三套独立缓存。
 *
 * - [forwardDuration] → `cache-secs`：当前播放位置**之后**最多预读多久。两种存储介质下含义一致。
 * - [storage] → 媒体 packet 数据存放在内存还是临时文件（`cache-on-disk`）。
 *   **容量预算只存在于 [PlayerCacheStorage.Memory] 分支**，理由见该类型的说明。
 *
 * 区间的创建 / 合并 / 淘汰完全由 mpv 负责，应用侧不实现任何缓存淘汰或容量判定逻辑。
 */
data class PlayerCacheSettings(
    val forwardDuration: Duration,
    val storage: PlayerCacheStorage,
    /**
     * 磁盘缓存目录（`demuxer-cache-dir`）。仅 [PlayerCacheStorage.TempFile] 下有意义；
     * null＝不指定，由 mpv 自行选择系统临时目录。
     *
     * **这是项目的选择而非 mpv 的必填项**：显式给目录是为了统一管理临时文件位置、便于排查，
     * 也是「剩余磁盘空间保护」能确定该查哪个文件系统的前提（见 [DiskCacheCutoff]）。
     */
    val diskCacheDir: String?,
)

/**
 * 媒体 packet 数据的存放介质。
 *
 * **为什么容量预算是 [Memory] 分支的成员而不是 [PlayerCacheSettings] 的平铺字段**：
 * `demuxer-max-bytes` / `demuxer-max-back-bytes` 只在内存模式下等价于"媒体数据最多占多少"。
 * 开启 `cache-on-disk` 后 packet payload 写入临时文件，这两个参数转而主要约束**内存中的 packet
 * metadata**，与磁盘上的媒体数据体积无关（mpv 文档："packet data is written to a temporary file
 * rather than stored in memory ... metadata remains in memory"）。
 *
 * 若把两个容量做成平铺字段，调用方在磁盘模式下仍能把用户设的 128 MB 传进来，而那个数字在该模式
 * 下并不表示用户以为的含义。做成分支后**类型上就传不进来**，不依赖调用方记得这条规则。
 */
sealed interface PlayerCacheStorage {
    /**
     * 媒体 packet 数据保存在内存中。两个容量即"媒体数据最多占多少内存"，直接对应用户设置。
     */
    data class Memory(
        val forwardCapacityBytes: Long,
        val backwardCapacityBytes: Long,
    ) : PlayerCacheStorage

    /**
     * 媒体 packet 数据写入临时文件（`cache-on-disk=yes`）。
     *
     * 此模式下的 **metadata 内存预算**由后端用内部常量决定，不经用户设置——`demuxer-max-bytes` /
     * `demuxer-max-back-bytes` 在该模式下约束的是 metadata 而非媒体数据体积，用户无从合理决策。
     *
     * @param fileSizeLimitBytes 本次播放允许临时缓存文件增长到的最大体量（见 [DiskCacheCutoff]）。
     * **不是可循环复用的"磁盘缓存池"**：文件只增不减，达到上限即停止继续落盘，已写入部分保留到
     * 会话结束。有效缓存范围仍只看 `seekable-ranges`，与本上限无关。
     */
    data class TempFile(
        val fileSizeLimitBytes: Long,
    ) : PlayerCacheStorage
}
