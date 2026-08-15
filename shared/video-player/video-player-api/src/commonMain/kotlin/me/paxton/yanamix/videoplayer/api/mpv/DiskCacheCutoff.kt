package me.paxton.yanamix.videoplayer.api.mpv

/**
 * 「临时文件缓存上限」与「最低剩余磁盘空间保护」的判定（纯函数）。
 *
 * ## 这层限制为什么必须有（AGENTS.md 要求的完整说明）
 *
 * mpv 的 `cache-on-disk` 临时文件**只增不减**，唯一回收时机是媒体关闭，且 mpv 自身**没有任何**
 * 限制该文件大小的选项（已穷举其全部 cache 相关选项，见 ADR-0048）。实测：一部 10 分钟 /
 * 5 Mbps 的样片播完即写出 363.6 MiB；按此速率，一集 4K 长片可无声写满用户磁盘。
 * 这不是"看起来更稳"的防御，而是补上底层缺失的必要边界——**客观依据是 mpv 缺少该能力**。
 *
 * ## 与已废弃的 v1.x `DiskCacheLimiter` 的区别
 *
 * v1.x 用 `file-cache-bytes` 判定后，把它当作"有效缓存范围"的度量，据此对用户承诺"写满即停、
 * 此前内容始终有效"——那是错的（实测：文件涨到 32.5 MiB 时 ranges 起点已从 0 前移到 26 秒，
 * 磁盘上有字节 ≠ 该位置可 seek）。
 *
 * 本次只用它做**一件事**：限制临时文件的累计磁盘占用。**不用它判断有效缓存范围**——那仍然
 * 只看 `seekable-ranges`。语义边界不同，故不是旧方案的回归。
 *
 * ## 触发条件（满足任一）
 *
 * - `fileCacheBytes >= fileSizeLimitBytes`：本次播放的临时文件已达用户设定上限。
 * - `usableSpaceBytes <= MIN_FREE_SPACE_BYTES`（5 GiB）：缓存目录所在文件系统剩余空间告急。
 *   这是内部安全保护，不暴露给用户——用户设的上限只约束**本应用**写多少，而磁盘可能被其他
 *   程序占满；没有这条，用户设 8 GB 上限却在只剩 200 MB 的盘上播放就会把系统写死。
 *
 * ## 动作与影响范围
 *
 * 仅把 `cache-on-disk` 置 `no`，停止**新增**落盘。经真实 libmpv 验证（ADR-0048 v2.2）：
 * 播放不中断；`file-cache-bytes` 立即停止增长；已落盘部分仍可 seek 且回跳零重新下载；
 * 后续缓存按 mpv 原生行为进入内存；`seekable-ranges` 正常增长与分段。
 *
 * **不做的事**：不删除、不 truncate、不移动 mpv 正在使用的缓存文件；不清空已有缓存；
 * 不中断播放；不改变正常成功路径；不实现任何应用侧缓存淘汰算法。
 *
 * ## 恢复时机
 *
 * **本次会话内不再自动重新开启**（[alreadyCutOff] 一旦为 true 即恒不再触发）。文件只增不减，
 * 按"降到阈值以下就恢复"会立刻反复横跳；剩余空间也可能只是短暂回升。下次 load 新媒体时由
 * 调用方重置——mpv 关闭媒体即删除缓存文件，每次播放是全新预算。
 *
 * ## 可观测性
 *
 * 触发时由调用方输出一条 info 日志，含实际用量、上限与剩余空间。按产品决定不在 UI 打扰用户。
 *
 * ## 风险
 *
 * 判定挂在每秒一次的缓冲采样上，故实际落盘量最多超出上限约「一秒的下载量」。上限档位以 GB 计，
 * 该误差可忽略；换取的是不新增任何轮询。
 */
object DiskCacheCutoff {

    /**
     * 最低剩余磁盘空间保护线。低于此值即停止继续落盘。
     *
     * 5 GiB 的依据：留给操作系统与其他应用的常规工作空间（Windows 在系统盘剩余不足数 GiB 时
     * 会出现更新失败、页面文件无法扩展等问题）。这是内部安全常量，不做成设置项——用户无从
     * 判断该给多少，而写满系统盘的后果由整机承担。
     */
    const val MIN_FREE_SPACE_BYTES: Long = 5L * 1024 * 1024 * 1024

    /**
     * @param fileSizeLimitBytes 用户设定的临时文件上限；null＝未启用磁盘缓存，无需判定。
     * @param fileCacheBytes 当前临时文件已写入字节数（`demuxer-cache-state/file-cache-bytes`）；
     * null＝mpv 未输出该键（未启用磁盘缓存或尚未创建文件），此时仅凭剩余空间判定。
     * @param usableSpaceBytes 缓存目录所在文件系统的可用空间；null＝取不到（目录不存在或平台
     * 不支持），此时**不因此触发**——取不到不等于空间不足，据此关闭属无依据的臆测。
     * @param alreadyCutOff 本次会话是否已经因触达而关闭过。关闭后 `file-cache-bytes` 仍停在高位，
     * 不加此判断会每次采样都重复写属性与打日志。
     * @return true＝本次应当把 `cache-on-disk` 置 `no`。
     */
    fun shouldStopWritingToDisk(
        fileSizeLimitBytes: Long?,
        fileCacheBytes: Long?,
        usableSpaceBytes: Long?,
        alreadyCutOff: Boolean,
    ): Boolean {
        if (alreadyCutOff) return false
        if (fileSizeLimitBytes == null) return false
        val hitSizeLimit = fileCacheBytes != null && fileCacheBytes >= fileSizeLimitBytes
        val hitFreeSpaceFloor = usableSpaceBytes != null && usableSpaceBytes <= MIN_FREE_SPACE_BYTES
        return hitSizeLimit || hitFreeSpaceFloor
    }
}
