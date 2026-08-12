package me.paxton.yanamix.videoplayer.api.mpv

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 磁盘缓存上限的判定规则。
 *
 * 这是本项目为数不多的「新增上限」之一，因此其触发条件必须可测且明确：mpv 自身没有任何限制
 * 磁盘缓存文件大小的选项（已穷举全部 cache 相关选项），缓存文件 append-only 只增不减，
 * 不加这层判定磁盘会被无声写满。判定做成纯函数即为「可观测、可调整」——真实容量下的验证
 * 不必下载数 GB，注入极小阈值即可。
 */
class DiskCacheLimiterTest {

    @Test
    fun disablesOnceUsageReachesTheLimit() {
        assertTrue(
            DiskCacheLimiter.shouldDisable(limitBytes = 1_000, fileCacheBytes = 1_000, alreadyDisabled = false),
            "reaching the limit exactly must stop further writing to disk",
        )
        assertTrue(
            DiskCacheLimiter.shouldDisable(limitBytes = 1_000, fileCacheBytes = 5_000, alreadyDisabled = false),
        )
    }

    @Test
    fun staysEnabledBelowTheLimit() {
        assertFalse(
            DiskCacheLimiter.shouldDisable(limitBytes = 1_000, fileCacheBytes = 999, alreadyDisabled = false),
            "disk caching must keep working until the configured limit is actually reached",
        )
    }

    @Test
    fun doesNotRepeatOnceAlreadyDisabled() {
        // 关闭后 file-cache-bytes 仍停在高位（缓存文件不缩小），不加此判断会每秒重复写属性并刷日志。
        assertFalse(
            DiskCacheLimiter.shouldDisable(limitBytes = 1_000, fileCacheBytes = 9_000, alreadyDisabled = true),
        )
    }

    @Test
    fun noLimitConfiguredMeansNeverDisable() {
        // limit 为 null＝用户关掉了磁盘缓存；此时根本不该有落盘，更不该去写属性。
        assertFalse(
            DiskCacheLimiter.shouldDisable(limitBytes = null, fileCacheBytes = 9_999_999, alreadyDisabled = false),
        )
    }

    @Test
    fun unknownUsageNeverTriggers() {
        // mpv 只在 cache-on-disk=yes 时输出 file-cache-bytes；缺席表示未落盘，不是 0，
        // 更不能当成"已超限"。
        assertFalse(
            DiskCacheLimiter.shouldDisable(limitBytes = 1_000, fileCacheBytes = null, alreadyDisabled = false),
        )
    }
}
