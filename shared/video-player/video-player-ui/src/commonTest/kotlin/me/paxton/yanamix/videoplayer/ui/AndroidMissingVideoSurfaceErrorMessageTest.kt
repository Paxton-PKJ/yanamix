package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

class AndroidMissingVideoSurfaceErrorMessageTest {
    @Test
    fun missingVideoSurfaceErrorUsesLocalizedAppText() {
        assertEquals(
            localizedAppText(
                simplifiedChinese = "Android MediaMP 视频输出需要注入 videoSurface。",
                english = "Android MediaMP video output requires an injected videoSurface.",
            ),
            androidMissingVideoSurfaceErrorMessage(),
        )
    }
}
