package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerCacheStorage
import org.junit.Assume.assumeTrue
import org.openani.mediamp.mpv.MPVHandle

/**
 * 缓存设置 → mpv 参数映射的真实 runtime 验证，覆盖内存与磁盘两种存储模式。
 *
 * 属性写失败只会打印告警、不会让播放失败，因此必须由测试守住"设置真的进了 native 层"。
 *
 * | 设置项 | 内存模式 | 磁盘模式 |
 * |---|---|---|
 * | 前向预读时长 | `cache-secs` | `cache-secs`（同左，含义一致） |
 * | 前向缓存容量上限 | `demuxer-max-bytes`＝用户档位 | `demuxer-max-bytes`＝内部 metadata 预算 |
 * | 回退缓存容量 | `demuxer-max-back-bytes`＝用户档位 | `demuxer-max-back-bytes`＝内部 metadata 预算 |
 * | 存储介质 | `cache-on-disk=no` | `cache-on-disk=yes` + `demuxer-cache-dir` |
 * | —（固定下发） | `demuxer-donate-buffer=no` | 同左 |
 */
class MediampDemuxerCacheOverrideTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test
    fun memoryStorageMapsUserCapacitiesOntoNativeMpvProperties() {
        if (!isWindows) return
        runBlocking {
            // 用与平台默认值不同的取值，确保读回的是本次下发的值而不是恰好相同的内置默认。
            val settings = PlayerCacheSettings(
                forwardDuration = 4.minutes,
                storage = PlayerCacheStorage.Memory(
                    forwardCapacityBytes = 256L * 1024 * 1024,
                    backwardCapacityBytes = 128L * 1024 * 1024,
                ),
                diskCacheDir = null,
            )
            withPlayer(settings) { handle ->
                assertEquals(
                    240.0,
                    handle.getPropertyString("cache-secs")?.toDoubleOrNull(),
                    "forward read-ahead duration did not reach cache-secs",
                )
                assertEquals(
                    256L * 1024 * 1024,
                    handle.getPropertyString("demuxer-max-bytes")?.toLongOrNull(),
                    "forward capacity did not reach demuxer-max-bytes",
                )
                assertEquals(
                    128L * 1024 * 1024,
                    handle.getPropertyString("demuxer-max-back-bytes")?.toLongOrNull(),
                    "backward capacity did not reach demuxer-max-back-bytes",
                )
                assertEquals(
                    "no",
                    handle.getPropertyString("cache-on-disk"),
                    "memory storage must not enable cache-on-disk",
                )

                // donate-buffer 必须为 no：默认 yes 时后向可借用前向预算（mpv 文档「the back buffer
                // may use memory up to the sum of the forward and back buffer options」），
                // 设置页上的"回退 128 MB"实际会占到 128+256 MB，两个设置项互相串味。
                assertEquals(
                    "no",
                    handle.getPropertyString("demuxer-donate-buffer"),
                    "forward/backward budgets must be independent; donate-buffer must be no",
                )

                // 回退能命中缓存还依赖这两项：cache 对网络流启用、seek 可用缓存。
                // 它们是 mediamp 侧的默认值，一旦上游改动会让上面的容量设置失去意义，故一并守住。
                assertTrue(
                    handle.getPropertyString("cache") in setOf("auto", "yes"),
                    "mpv cache must be enabled for cached backward seeks; got ${handle.getPropertyString("cache")}",
                )
                assertTrue(
                    handle.getPropertyString("demuxer-seekable-cache") in setOf("auto", "yes"),
                    "seekable cache must be enabled; got ${handle.getPropertyString("demuxer-seekable-cache")}",
                )
            }
        }
    }

    @Test
    fun tempFileStorageEnablesDiskCacheAndKeepsDurationAndDonateBuffer() {
        if (!isWindows) return
        runBlocking {
            val dir = System.getProperty("java.io.tmpdir") + "yanamix-cache-test"
            val settings = PlayerCacheSettings(
                forwardDuration = 4.minutes,
                storage = PlayerCacheStorage.TempFile(fileSizeLimitBytes = 4L * 1024 * 1024 * 1024),
                diskCacheDir = dir,
            )
            withPlayer(settings) { handle ->
                assertEquals(
                    "yes",
                    handle.getPropertyString("cache-on-disk"),
                    "temp-file storage must enable cache-on-disk",
                )
                // 前向预读时长在两种模式下含义一致，必须同样生效。
                assertEquals(
                    240.0,
                    handle.getPropertyString("cache-secs")?.toDoubleOrNull(),
                    "read-ahead duration must apply in temp-file mode too",
                )
                assertEquals(
                    "no",
                    handle.getPropertyString("demuxer-donate-buffer"),
                    "donate-buffer must stay no in temp-file mode",
                )
                // 目录是项目选择（统一临时文件位置），非 mpv 必填项；给了就必须真的写进去。
                assertEquals(
                    dir,
                    handle.getPropertyString("demuxer-cache-dir"),
                    "the project-chosen cache directory did not reach mpv",
                )
            }
        }
    }

    @Test
    fun tempFileStorageUsesInternalMetadataBudgetNotUserMediaCapacities() {
        if (!isWindows) return
        runBlocking {
            // cache-on-disk=yes 时 demuxer-max-bytes / demuxer-max-back-bytes 主要限制 packet
            // metadata，不能解释为磁盘媒体 payload 的容量上限。故该模式下 PlayerCacheStorage.TempFile
            // 根本不携带容量字段（类型上就传不进用户档位），后端改用内部常量。
            // 这里断言运行时确实是那两个常量，确认既没回退成 mpv 内置默认、也没被误接成别的值。
            val settings = PlayerCacheSettings(
                forwardDuration = 2.minutes,
                storage = PlayerCacheStorage.TempFile(fileSizeLimitBytes = 4L * 1024 * 1024 * 1024),
                diskCacheDir = null,
            )
            withPlayer(settings) { handle ->
                assertEquals(
                    128L * 1024 * 1024,
                    handle.getPropertyString("demuxer-max-bytes")?.toLongOrNull(),
                    "temp-file mode must use the internal metadata budget for demuxer-max-bytes",
                )
                assertEquals(
                    64L * 1024 * 1024,
                    handle.getPropertyString("demuxer-max-back-bytes")?.toLongOrNull(),
                    "temp-file mode must use the internal metadata budget for demuxer-max-back-bytes",
                )
            }
        }
    }

    /**
     * C3 的写入入口注入验证：`applyCacheSettings` 的配置计算完全不变，只把写入入口从默认的
     * `handle::setPropertyString` 换成传入的 `writeOption`（工厂在上游 `configureOptions` hook 内
     * 改传 `handle::option`，使缓存在 `mpv_initialize` 之前生效）。
     *
     * 用记录型 writer 覆盖两种存储模式，逐项核对属性名、取值与顺序都不变。
     *
     * 关于 native：`MPVHandle(Any())` 会真实创建（尚未 `initialize` 的）native mpv 句柄，因此本用例
     * 依赖 Windows-only 的 native runtime，非 Windows 上以 Assume 显式跳过。本用例不调用 `initialize`，
     * 也不经该句柄读写属性——writer 只记录，句柄仅作非空入参，末尾 `close()` 释放。
     */
    @Test
    fun cacheSettingsUseTheInjectedOptionWriter() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        // MPVHandle(Any()) 会真实创建 native 句柄（mpv_create），但本用例不 initialize、也不经它读写属性；
        // writer 只记录，句柄仅作非空入参，末尾 close 释放。
        val handle = MPVHandle(Any())
        try {
            val memoryWrites = mutableListOf<Pair<String, String>>()
            applyCacheSettings(
                handle,
                PlayerCacheSettings(
                    forwardDuration = 4.minutes,
                    storage = PlayerCacheStorage.Memory(
                        forwardCapacityBytes = 256L * 1024 * 1024,
                        backwardCapacityBytes = 128L * 1024 * 1024,
                    ),
                    diskCacheDir = null,
                ),
                writeOption = { name, value ->
                    memoryWrites += name to value
                    true
                },
            )
            assertEquals(
                listOf(
                    "cache-secs" to "240.0",
                    "demuxer-max-bytes" to (256L * 1024 * 1024).toString(),
                    "demuxer-max-back-bytes" to (128L * 1024 * 1024).toString(),
                    "demuxer-donate-buffer" to "no",
                ),
                memoryWrites,
                "the memory-mode property computation must be unchanged when the writer is injected",
            )

            val diskWrites = mutableListOf<Pair<String, String>>()
            applyCacheSettings(
                handle,
                PlayerCacheSettings(
                    forwardDuration = 2.minutes,
                    storage = PlayerCacheStorage.TempFile(fileSizeLimitBytes = 4L * 1024 * 1024 * 1024),
                    diskCacheDir = null,
                ),
                writeOption = { name, value ->
                    diskWrites += name to value
                    true
                },
            )
            assertEquals(
                listOf(
                    "cache-secs" to "120.0",
                    "demuxer-max-bytes" to (128L * 1024 * 1024).toString(),
                    "demuxer-max-back-bytes" to (64L * 1024 * 1024).toString(),
                    "cache-on-disk" to "yes",
                    "demuxer-donate-buffer" to "no",
                ),
                diskWrites,
                "the disk-mode property computation must be unchanged when the writer is injected",
            )
        } finally {
            handle.close()
        }
    }

    private suspend fun withPlayer(settings: PlayerCacheSettings, block: (MPVHandle) -> Unit) {
        val player = withTimeout(60_000) {
            WindowsMediampMediaPlayerFactory(
                mainDispatcher = mediampTestMachineDispatcher(),
                cacheSettings = settings,
            ).createPlayer()
        }
        try {
            block((player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle)
        } finally {
            withContext(Dispatchers.IO) { player.release() }
        }
    }
}
