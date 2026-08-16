package me.paxton.yanamix.videoplayer.api.mpv

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 临时文件缓存上限与剩余磁盘空间保护的判定边界。
 *
 * 这层限制会改变运行时行为（关闭 `cache-on-disk`），因此边界必须被守住——尤其是
 * **"取不到信息时不得触发"**：取不到剩余空间不等于空间不足，据此关闭属无依据的臆测。
 */
class DiskCacheCutoffTest {

    private val limit = 4L * 1024 * 1024 * 1024
    private val plentyOfSpace = 100L * 1024 * 1024 * 1024

    @Test
    fun doesNotTriggerBelowTheLimitWithPlentyOfSpace() {
        assertFalse(
            DiskCacheCutoff.shouldStopWritingToDisk(
                fileSizeLimitBytes = limit,
                fileCacheBytes = limit - 1,
                usableSpaceBytes = plentyOfSpace,
                alreadyCutOff = false,
            ),
        )
    }

    @Test
    fun triggersWhenTheFileReachesTheLimit() {
        // 边界取等号：达到即停，不等到超出。
        assertTrue(
            DiskCacheCutoff.shouldStopWritingToDisk(
                fileSizeLimitBytes = limit,
                fileCacheBytes = limit,
                usableSpaceBytes = plentyOfSpace,
                alreadyCutOff = false,
            ),
        )
    }

    @Test
    fun triggersWhenFreeSpaceHitsTheFloorEvenWellBelowTheLimit() {
        // 剩余空间保护独立于用户上限：盘可能被其他程序占满，用户设的上限约束不到它。
        assertTrue(
            DiskCacheCutoff.shouldStopWritingToDisk(
                fileSizeLimitBytes = limit,
                fileCacheBytes = 1L,
                usableSpaceBytes = DiskCacheCutoff.MIN_FREE_SPACE_BYTES,
                alreadyCutOff = false,
            ),
        )
        assertFalse(
            DiskCacheCutoff.shouldStopWritingToDisk(
                fileSizeLimitBytes = limit,
                fileCacheBytes = 1L,
                usableSpaceBytes = DiskCacheCutoff.MIN_FREE_SPACE_BYTES + 1,
                alreadyCutOff = false,
            ),
        )
    }

    @Test
    fun neverTriggersAgainOnceCutOff() {
        // 关闭后 file-cache-bytes 仍停在高位；不加此判断会每次采样都重复写属性与打日志。
        // 本次会话内也不再自动恢复（文件只增不减，按"降到阈值以下"恢复会反复横跳）。
        assertFalse(
            DiskCacheCutoff.shouldStopWritingToDisk(
                fileSizeLimitBytes = limit,
                fileCacheBytes = limit * 10,
                usableSpaceBytes = 1L,
                alreadyCutOff = true,
            ),
        )
    }

    @Test
    fun doesNotTriggerWhenDiskCacheIsDisabled() {
        // limit 为 null＝内存模式，整条判定短路，与其他入参无关。
        assertFalse(
            DiskCacheCutoff.shouldStopWritingToDisk(
                fileSizeLimitBytes = null,
                fileCacheBytes = Long.MAX_VALUE,
                usableSpaceBytes = 0L,
                alreadyCutOff = false,
            ),
        )
    }

    @Test
    fun unknownReadingsDoNotTriggerOnTheirOwn() {
        // file-cache-bytes 缺席（mpv 尚未创建文件）不代表触达上限。
        assertFalse(
            DiskCacheCutoff.shouldStopWritingToDisk(
                fileSizeLimitBytes = limit,
                fileCacheBytes = null,
                usableSpaceBytes = plentyOfSpace,
                alreadyCutOff = false,
            ),
        )
        // 剩余空间取不到（目录不存在 / 平台不支持）不等于空间不足——据此关闭属无依据的臆测。
        assertFalse(
            DiskCacheCutoff.shouldStopWritingToDisk(
                fileSizeLimitBytes = limit,
                fileCacheBytes = 1L,
                usableSpaceBytes = null,
                alreadyCutOff = false,
            ),
        )
        // 但另一条件成立时仍应触发：未知项不阻断已成立的判定。
        assertTrue(
            DiskCacheCutoff.shouldStopWritingToDisk(
                fileSizeLimitBytes = limit,
                fileCacheBytes = limit,
                usableSpaceBytes = null,
                alreadyCutOff = false,
            ),
        )
    }

    @Test
    fun freeSpaceFloorIsFiveGibibytes() {
        // 内部安全常量不暴露给用户，但取值本身是产品决策，写死以免被随手调整。
        assertTrue(DiskCacheCutoff.MIN_FREE_SPACE_BYTES == 5L * 1024 * 1024 * 1024)
    }
}
