package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.MpvOption
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import org.junit.Assume.assumeTrue
import org.openani.mediamp.mpv.MPVHandle

class MediampEngineSettingsTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()
    @Test
    fun enhancementModesRemainExplicit() {
        assertEquals(listOf(VideoEnhancementMode.Off, VideoEnhancementMode.Performance, VideoEnhancementMode.Quality), VideoEnhancementMode.entries)
    }

    @Test
    fun customOptionValuesAreStructured() {
        val option = MpvOption("gpu-api", "d3d11")
        assertTrue(option.name.isNotBlank())
        assertTrue(option.value.isNotBlank())
    }

    @Test
    fun colorProfileKeepsSdrColorManagementEnabled() {
        assertEquals(listOf("gpu-dumb-mode" to "no"), mediampRequiredColorOptions())
    }

    /**
     * 用户 mpv 选项在工厂构造后仍能按声明顺序回读。
     *
     * 这是**保持性**断言：`config=no` 就是上游默认值，重复键 `cache-secs` 与 `keep-open` 在迁移前
     * 也是可运行期写入的属性，因此它不证明「选项在 initialize 之前应用」（该证据见
     * [MediampInitializationOptionsTest]）。它守住的是：迁移配置时机后，用户有效项（含重复键
     * 原顺序，末次写入生效）与 initialize 后上游覆写的 `keep-open` 都不会丢失。
     */
    @Test
    fun userOptionsSurviveInitializationInDeclaredOrder() = runBlocking {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        val player = withTimeout(60_000) {
            WindowsMediampMediaPlayerFactory(
                mainDispatcher = mediampTestMachineDispatcher(),
                engineSettings = PlayerEngineSettings(
                    mpvOptionsText = "config=no\ncache-secs=17\ncache-secs=23\nkeep-open=no",
                ),
            ).createPlayer()
        }
        try {
            val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle
            assertEquals("no", handle.getPropertyString("options/config"))
            assertEquals(
                23.0,
                handle.getPropertyString("cache-secs")?.toDoubleOrNull(),
                "the last duplicate cache-secs must win",
            )
            assertEquals(
                "no",
                handle.getPropertyString("keep-open"),
                "a user keep-open must survive the post-initialize override",
            )
        } finally {
            withContext(Dispatchers.IO) { player.release() }
        }
    }
}
