package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString

class AndroidMissingVideoSurfaceErrorMessageTest {
    @Test
    fun missingVideoSurfaceErrorUsesLocalizedAppText() {
        assertEquals(
            resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.player_android_missing_video_surface),
            androidMissingVideoSurfaceErrorMessage(),
        )
    }
}
