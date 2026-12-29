package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.openani.mediamp.mpv.MPVHandle

/**
 * 能力申报与真实 native runtime 的一致性校验。
 *
 * 背景：`mediampWindowsCapabilities()` 申报的编解码能力会作为 Emby DeviceProfile 的输入参与
 * PlaybackInfo 协商——多报会让服务端选择 direct play，而实际解码失败（MediaMP 0.2.0 时代
 * eac3 direct play「Failed to initialize a decoder for codec 'eac3'」无声即此类），少报则白白转码。
 * 因此申报口径必须以**运行期实际加载的 libmpv/FFmpeg** 为准，而不是文档或源码树。
 *
 * 本测试用 mpv 的 `decoder-list` / `demuxer-lavf-list` 属性（由当前进程真实加载的 libavcodec /
 * libavformat 提供）逐项核对 0.3.0 起新增申报的解码器与容器确实可用。
 */
class MediampRuntimeDecoderMatrixTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    @Test
    fun declaredDecodersAndDemuxersExistInTheLoadedRuntime() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val player = withTimeout(60_000) { windowsMediampTestFactory().createPlayer() }
            try {
                val adapter = player as DesktopMediampMediaPlayer
                val handle = adapter.mediamp.impl as MPVHandle
                val decoders = handle.getPropertyString("decoder-list").orEmpty()
                val demuxers = handle.getPropertyString("demuxer-lavf-list").orEmpty()

                // 0.3.0 新增申报的音频/视频解码器（FFmpeg 组件名；DTS 的组件名是 dca）。
                listOf("ac3", "eac3", "dca", "truehd", "vorbis", "alac", "mpeg2video", "vc1")
                    .forEach { codec ->
                        assertTrue(
                            Regex("\\b${Regex.escape(codec)}\\b").containsMatchIn(decoders),
                            "declared decoder '$codec' is missing from the loaded runtime's decoder-list",
                        )
                    }

                // 0.3.0 新增申报的容器。
                listOf("avi", "asf").forEach { demuxer ->
                    assertTrue(
                        Regex("\\b${Regex.escape(demuxer)}\\b").containsMatchIn(demuxers),
                        "declared container demuxer '$demuxer' is missing from demuxer-lavf-list",
                    )
                }

                // flv 未启用：能力集不申报它，此处确认 runtime 侧同样确实没有，防止两侧同时漂移。
                assertTrue(
                    !Regex("\\bflv\\b").containsMatchIn(demuxers),
                    "the flv demuxer unexpectedly exists in the runtime; revisit the declared containers",
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }
}
