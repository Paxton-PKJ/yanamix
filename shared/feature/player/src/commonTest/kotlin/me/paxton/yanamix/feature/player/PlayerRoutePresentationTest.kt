package me.paxton.yanamix.feature.player

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.applyPlatformLocale
import me.paxton.yanamix.ui.strings.player_loading
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer
import org.jetbrains.compose.resources.getString

class PlayerRoutePresentationTest {
    @Test
    fun loadingMessageDescribesPlayerLoading() = runTest {
        applyPlatformLocale(AppDisplayLanguage.SimplifiedChinese)
        assertEquals("正在加载播放器…", getString(Res.string.player_loading))
    }

    @Test
    fun retainedExitPausesPlayingPlayer() = runTest {
        val player = FakeMediaPlayer()
        player.load(
            PlayerMedia(
                id = "media",
                sources = listOf(PlayerMediaSource("source", "https://example.invalid/video")),
            ),
        )
        player.play()

        pausePlayerForExit(player, appLogger = null)

        assertEquals(PlayerState.Paused, player.state.value)
        player.release()
    }
}
