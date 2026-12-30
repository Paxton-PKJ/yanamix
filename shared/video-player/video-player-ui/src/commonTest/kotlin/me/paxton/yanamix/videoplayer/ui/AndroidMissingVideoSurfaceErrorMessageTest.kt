package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.player_android_missing_video_surface
import org.jetbrains.compose.resources.getString

class AndroidMissingVideoSurfaceErrorMessageTest {
    @Test
    fun missingVideoSurfaceErrorUsesLocalizedAppText() = runTest {
        assertEquals(
            getString(Res.string.player_android_missing_video_surface),
            androidMissingVideoSurfaceErrorMessage(),
        )
    }
}
