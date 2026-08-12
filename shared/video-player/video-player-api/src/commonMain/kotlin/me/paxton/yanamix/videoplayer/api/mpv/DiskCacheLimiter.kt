package me.paxton.yanamix.videoplayer.api.mpv

/**
 * 磁盘缓存上限的判定。
 *
 * **为什么需要应用侧实现**：mpv 没有任何限制磁盘缓存文件大小的选项——已穷举其全部 cache 相关
 * 选项（`cache` / `cache-on-disk` / `cache-pause*` / `cache-secs` / `demuxer-cache-{dir,
 * unlink-files,wait}` / `demuxer-seekable-cache`），无一可限容量。`--demuxer-max-bytes` 在
 * `cache-on-disk=yes` 下按 mpv 文档只约束**元数据**，元数据超限只裁元数据、**不裁缓存文件**。
 * 缓存文件是 append-only、只增不减的，唯一回收时机是媒体关闭。
 *
 * **触发条件**：已落盘字节数（`demuxer-cache-state/file-cache-bytes`）达到用户设定的上限。
 * **动作**：关闭 `cache-on-disk`，停止继续落盘。
 * **影响范围**：仅停止**新增**落盘；已落盘部分仍可 seek（实测确认：关闭后 seekable-ranges
 * 不变、前后向 seek 均为零重新下载），内存缓存继续按 forward/backward 上限工作，缓存段照常显示。
 * **不做的事**：不中断播放、不清空已有缓存、不改变正常成功路径；仅在日志留痕，不打扰用户。
 * **恢复时机**：下次 load 新媒体时重新启用——mpv 关闭媒体即删除缓存文件，每集是全新预算。
 * 不按"文件缩小到阈值以下"恢复：append-only 决定了它不会缩小，那样等于永不恢复。
 */
object DiskCacheLimiter {

    /**
     * @param limitBytes 用户设定的上限；null＝未启用磁盘缓存，无需判定。
     * @param fileCacheBytes 当前已落盘字节数；null＝mpv 未输出该键（未启用磁盘缓存）。
     * @param alreadyDisabled 本次媒体是否已经因超限关闭过——关闭后 file-cache-bytes 仍停在
     * 高位，不加此判断会每次采样都重复写属性与打日志。
     * @return true＝本次应当关闭 `cache-on-disk`。
     */
    fun shouldDisable(
        limitBytes: Long?,
        fileCacheBytes: Long?,
        alreadyDisabled: Boolean,
    ): Boolean {
        if (alreadyDisabled) return false
        if (limitBytes == null) return false
        if (fileCacheBytes == null) return false
        return fileCacheBytes >= limitBytes
    }
}
