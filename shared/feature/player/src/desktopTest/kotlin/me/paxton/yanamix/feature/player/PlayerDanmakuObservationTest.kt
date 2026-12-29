package me.paxton.yanamix.feature.player

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontStore
import me.paxton.yanamix.data.danmaku.DanmakuSettingsRepository
import me.paxton.yanamix.data.danmaku.FakeDanmakuSettingsRepository
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class PlayerDanmakuObservationTest {
    @Test
    fun realControllerRecompositionKeepsTheSameThreeObserversUntilRepositoryChanges() = runComposeUiTest {
        val first = CountingRepository()
        val second = CountingRepository()
        var repository by mutableStateOf(first)
        val player = FakeMediaPlayer()
        val useCase = FakeDanmakuUseCase()
        setContent {
            val controller = rememberPlayerDanmakuController(
                player, null, null, useCase, repository, FontStore,
            )
            Text(controller.panelState.config.opacity.toString())
        }
        waitForIdle()
        runOnIdle {
            assertEquals(listOf(1, 1, 1), first.created.toList())
            assertEquals(listOf(1, 1, 1), first.started.toList())
            first.config.value = DanmakuConfig(enabled = false, opacity = 0.4f)
        }
        waitForIdle()
        runOnIdle {
            first.fonts.value = listOf(DanmakuFontEntry("one", "Font", "one.ttf"))
            first.blocklist.value = listOf(BlocklistEntry("blocked"))
        }
        waitForIdle()
        runOnIdle {
            assertEquals(listOf(1, 1, 1), first.created.toList(), "配置/字体/过滤变更不得重新创建观察流")
            assertEquals(listOf(1, 1, 1), first.started.toList(), "真实 collectAsState 不得因重组重新读取存储")
            assertEquals(listOf(0, 0, 0), first.stopped.toList())
            repository = second
        }
        waitForIdle()
        runOnIdle {
            assertEquals(listOf(1, 1, 1), first.stopped.toList())
            assertEquals(listOf(1, 1, 1), second.created.toList())
            assertEquals(listOf(1, 1, 1), second.started.toList())
        }
    }

    private class CountingRepository : DanmakuSettingsRepository by FakeDanmakuSettingsRepository() {
        val config = MutableStateFlow(DanmakuConfig(enabled = false))
        val fonts = MutableStateFlow<List<DanmakuFontEntry>>(emptyList())
        val blocklist = MutableStateFlow<List<BlocklistEntry>>(emptyList())
        val created = IntArray(3)
        val started = IntArray(3)
        val stopped = IntArray(3)
        private fun <T> observe(index: Int, values: Flow<T>): Flow<T> {
            created[index]++
            return flow {
                started[index]++
                try {
                    emitAll(values)
                } finally {
                    stopped[index]++
                }
            }
        }
        override fun observeConfig() = observe(0, config)
        override fun observeFonts() = observe(1, fonts)
        override fun observeBlocklist() = observe(2, blocklist)
    }

    private object FontStore : DanmakuFontStore {
        override suspend fun saveFont(fileName: String, bytes: ByteArray) = Unit
        override suspend fun deleteFont(fileName: String) = Unit
        override fun fontFile(fileName: String) = FileRef(fileName)
    }
}
