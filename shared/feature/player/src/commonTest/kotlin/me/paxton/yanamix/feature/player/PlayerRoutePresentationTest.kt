package me.paxton.yanamix.feature.player

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerState
import me.paxton.yanamix.videoplayer.backend.fake.FakeMediaPlayer

class PlayerRoutePresentationTest {
    @Test
    fun loadingMessageDescribesPlayerLoading() {
        assertEquals("正在加载播放器…", playerLoadingMessage())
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
