package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import org.openani.mediamp.mpv.MPVHandle
import org.openani.mediamp.mpv.MPVLog
import org.openani.mediamp.mpv.MpvMediampPlayer

internal actual fun platformMediampMediaPlayerFactory(): MediaPlayerFactory {
    val osName = System.getProperty("os.name").orEmpty()
    return if ("windows" in osName.lowercase()) {
        WindowsMediampMediaPlayerFactory()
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
                applyDesktopDemuxerCacheSizes(handle)
            }
        }
        return DesktopMediampMediaPlayer(
            mediamp = mediampPlayer,
            capabilities = capabilities,
        )
    }
}

/**
 * 桌面端 demuxer 缓存容量覆盖。
 *
 * MediaMP 对所有平台统一把前后向 demuxer 缓存压到 64 MiB，其源码注释写明动机是
 * 「defaults are too high for mobile devices」——该取舍面向移动端内存约束，对桌面端过紧：
 * 64 MiB 后向缓存在 20 Mbps 码率下只有约 26 秒，40 Mbps（4K）下约 13 秒，往回拖动超出该范围
 * 就会触发底层重新拉流（表现为"已经播过的部分往回拉要重新加载"）。
 *
 * 这里在桌面端放宽为前向 512 MiB / 后向 256 MiB。**这不是无依据的兜底或保护逻辑，而是修正一个
 * 面向其他平台的上游默认值**：mpv 自身的默认前向缓存本就远高于 64 MiB，`cache=auto` 与
 * `demuxer-seekable-cache=auto` 已启用（实测读回确认），缓存内回退本应无需重新下载。
 *
 * 容量取舍：后向 256 MiB 在 20 Mbps 下约可回退 1.7 分钟、10 Mbps 下约 3.4 分钟，覆盖"看漏一句
 * 往回拖"的实际用法；内存增量有上界且仅在长时间播放后才逼近，桌面端可接受。
 *
 * 仅桌面端应用：Android 走 backend-mpv，不经过本工厂，移动端的原始约束不受影响。
 */
private fun applyDesktopDemuxerCacheSizes(handle: MPVHandle) {
    // 写失败不阻断播放（只是回退体验退回上游默认），但显式记录，不静默吞掉。
    listOf(
        "demuxer-max-bytes" to DESKTOP_DEMUXER_FORWARD_BYTES,
        "demuxer-max-back-bytes" to DESKTOP_DEMUXER_BACK_BYTES,
    ).forEach { (name, value) ->
        if (!handle.setPropertyString(name, value.toString())) {
            System.err.println("[Yanamix mediamp][warn] mpv rejected $name=$value; backward seek may re-buffer")
        }
    }
}

private const val DESKTOP_DEMUXER_FORWARD_BYTES = 512L * 1024 * 1024
private const val DESKTOP_DEMUXER_BACK_BYTES = 256L * 1024 * 1024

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
