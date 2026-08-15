package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.DurationUnit
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import org.openani.mediamp.mpv.MPVHandle
import org.openani.mediamp.mpv.MPVLog
import org.openani.mediamp.mpv.MpvMediampPlayer

internal actual fun platformMediampMediaPlayerFactory(
    cacheSettings: PlayerCacheSettings?,
): MediaPlayerFactory {
    val osName = System.getProperty("os.name").orEmpty()
    return if ("windows" in osName.lowercase()) {
        WindowsMediampMediaPlayerFactory(
            cacheSettings = cacheSettings ?: desktopDefaultCacheSettings(),
        )
    } else {
        // 本阶段仅接入 Windows（任务范围）；MediaMP 自身具备 macOS/Linux 后端，未来平台接入时
        // 在此分支补充对应实现与 runtime 依赖即可，公共架构不变。
        UnavailableMediampMediaPlayerFactory(
            reason = "MediaMP desktop backend is wired for Windows only in this stage (os.name=$osName).",
        )
    }
}

/**
 * @param mainDispatcher MediaMP 状态机的确认线程（v2 起命令必须在其线程上调用）。生产默认
 * [Dispatchers.Main]（桌面 JVM 为 Swing EDT，与 MediaMP 上游默认一致；应用存活期间 Compose 窗口
 * 常驻，EDT 身份稳定）。无窗口的测试环境必须显式传入独占单线程调度器：AWT 在无可显示窗口且事件
 * 队列空闲时会终止 EventDispatchThread 并在下次派发时新建一个，线程身份随之改变，MediaMP 的
 * 线程校验会失败。MediaMP 明确支持该构造参数覆盖（spec §4「Constructor-overridable（headless/tests）」）。
 */
internal class WindowsMediampMediaPlayerFactory(
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val cacheSettings: PlayerCacheSettings = desktopDefaultCacheSettings(),
) : MediaPlayerFactory {
    override val capabilities = mediampWindowsCapabilities()

    override suspend fun createPlayer(): MediaPlayer {
        installMediampLogBridge()
        // MpvMediampPlayer 构造会加载 native runtime（零配置路径：首个实例创建时从 classpath 的
        // mediamp-mpv-runtime-windows-x64 jar 解包 DLL）并执行 mpv_create/initialize，
        // 属阻塞型初始化工作，切到 IO 线程避免卡住 Compose 主线程。
        val mediampPlayer = withContext(Dispatchers.IO) {
            // context 参数仅 Android 使用（native 层只对其做 global ref），桌面端传占位对象。
            MpvMediampPlayer(
                context = Any(),
                parentCoroutineContext = EmptyCoroutineContext,
                mainDispatcher = mainDispatcher,
            ).also { player ->
                val handle = player.impl as MPVHandle
                // MediaMP 其余 PGS profile 已与已验证的 Windows mpv 路径一致，只有
                // blend-subtitles 默认为 no；video 会在视频坐标/色彩路径中合成图形字幕。
                if (!handle.setPropertyString("blend-subtitles", "video")) {
                    player.close()
                    error("MediaMP runtime rejected blend-subtitles=video.")
                }
                applyCacheSettings(handle, cacheSettings)
            }
        }
        return DesktopMediampMediaPlayer(
            mediamp = mediampPlayer,
            capabilities = capabilities,
        )
    }
}

/**
 * 桌面端缓存配置的默认值。仅在未经装配层下发设置时使用（测试、直接构造工厂）。
 *
 * 为何要显式声明而不是沿用 MediaMP 内置值：MediaMP 对所有平台统一把前后向 demuxer 缓存压到
 * 64 MiB，其源码注释写明动机是「defaults are too high for mobile devices」——该取舍面向移动端
 * 内存约束。这里与「设置 → 播放器 → 播放缓存」的平台默认档位保持同一口径。
 */
internal fun desktopDefaultCacheSettings(): PlayerCacheSettings = PlayerCacheSettings(
    forwardDuration = 2.minutes,
    forwardCapacityBytes = 128L * 1024 * 1024,
    backwardCapacityBytes = 64L * 1024 * 1024,
    diskCacheEnabled = false,
    diskCacheDir = null,
)

/**
 * 把缓存配置写进 mpv。四个设置项一一映射到 mpv 原生 demuxer cache 参数，应用侧不做任何折算、
 * 淘汰或容量判定——区间的创建 / 合并 / 淘汰全部交给 mpv。
 *
 * | 设置项 | mpv 属性 |
 * |---|---|
 * | 前向预读时长 | `cache-secs` |
 * | 前向缓存容量上限 | `demuxer-max-bytes` |
 * | 回退缓存容量 | `demuxer-max-back-bytes` |
 * | 磁盘缓存 | `cache-on-disk`（+ 必填的 `demuxer-cache-dir`） |
 *
 * `demuxer-max-bytes` 是**前向**预读的容量上限，与 `cache-secs` 并列约束、取先触达者
 * （mpv 文档：demuxer「stop reading additional packets as soon as one of the limits is
 * reached」）。它不是"整个 packet cache 的总预算"，也不按码率折算以保证缓存满指定时长。
 *
 * `demuxer-donate-buffer=no` 是本映射成立的前提：该选项默认 `yes`，此时后向可借用前向暂时空闲
 * 的预算（mpv 文档：「the back buffer may use memory up to the **sum** of the forward and back
 * buffer options」），用户设定的"回退缓存 64 MB"实际会占到 64 + 128 MB，两个设置项互相串味。
 * 置 `no` 后两个预算严格独立，设置页上的数字才与实际占用对得上。
 *
 * `demuxer-cache-dir` 必须显式给：留空时 mpv 会记录 `[lavf] Failed to create file cache` 并
 * 静默退回内存缓存（实测确认），是个不报错的坑。
 */
internal fun applyCacheSettings(handle: MPVHandle, settings: PlayerCacheSettings) {
    // 写失败不阻断播放（只是回退体验退回上游默认），但显式记录，不静默吞掉。
    val properties = buildList {
        add("cache-secs" to settings.forwardDuration.toDouble(DurationUnit.SECONDS).toString())
        add("demuxer-max-bytes" to settings.forwardCapacityBytes.toString())
        add("demuxer-max-back-bytes" to settings.backwardCapacityBytes.toString())
        add("demuxer-donate-buffer" to "no")
        val dir = settings.diskCacheDir
        if (settings.diskCacheEnabled && dir != null) {
            add("demuxer-cache-dir" to dir)
            add("cache-on-disk" to "yes")
        }
    }
    properties.forEach { (name, value) ->
        if (!handle.setPropertyString(name, value)) {
            System.err.println("[Yanamix mediamp][warn] mpv rejected $name=$value; cache behaviour falls back to upstream defaults")
        }
    }
}

private val logBridgeInstalled = java.util.concurrent.atomic.AtomicBoolean(false)

/**
 * 把 MediaMP 后端（mpv 本体 / JNI 层 / mediamp Kotlin 层）的日志统一桥接到 System.err，
 * 与现有 WindowsMpvLogSink 的落点一致，便于排查。仅安装一次（MPVLog 为全局单槽 handler）。
 *
 * V/DEBUG/TRACE 级别不输出：这是日志冗长度过滤（mpv verbose 级别每帧多条），不改变任何
 * 播放行为，错误与告警全部保留。
 */
private fun installMediampLogBridge() {
    if (!logBridgeInstalled.compareAndSet(false, true)) return
    MPVHandle.setLogHandler { message ->
        if (message.level <= MPVLog.INFO) {
            val severity = when {
                message.level <= MPVLog.ERROR -> "error"
                message.level <= MPVLog.WARN -> "warn"
                else -> "info"
            }
            System.err.println("[Yanamix mediamp][$severity][${message.prefix}] ${message.line}")
        }
    }
}
