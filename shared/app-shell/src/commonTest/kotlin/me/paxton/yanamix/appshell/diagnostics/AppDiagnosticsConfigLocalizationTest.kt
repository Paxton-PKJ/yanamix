package me.paxton.yanamix.appshell.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import me.paxton.yanamix.appshell.DataDiagnosticsConfig
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

class AppDiagnosticsConfigLocalizationTest {

    @Test
    fun stageDescriptionResolvesLazilyAgainstExplicitLanguageAndMatchesLockedDefault() {
        val desktopPlayer = PlayerBackendDiagnosticsConfig.mediamp()
        val androidPlayer = PlayerBackendDiagnosticsConfig.mediampAndroid()
        val embyData = DataDiagnosticsConfig.emby(desktopPlayer)

        val desktopZh = desktopPlayer.resolveStageDescription(AppDisplayLanguage.SimplifiedChinese)
        val desktopTw = desktopPlayer.resolveStageDescription(AppDisplayLanguage.TraditionalChinese)
        val desktopEn = desktopPlayer.resolveStageDescription(AppDisplayLanguage.English)
        assertNotEquals(desktopZh, desktopEn)
        assertNotEquals(desktopZh, desktopTw)

        val androidZh = androidPlayer.resolveStageDescription(AppDisplayLanguage.SimplifiedChinese)
        val androidEn = androidPlayer.resolveStageDescription(AppDisplayLanguage.English)
        assertNotEquals(androidZh, androidEn)

        val embyZh = embyData.resolveStageDescription(AppDisplayLanguage.SimplifiedChinese)
        val embyEn = embyData.resolveStageDescription(AppDisplayLanguage.English)
        assertNotEquals(embyZh, embyEn)

        // Default resolution agrees with both AppLanguageSettings.lockedDisplayLanguage and eager stageDescription
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)
        assertEquals(desktopZh, desktopPlayer.resolveStageDescription())
        assertEquals(desktopZh, desktopPlayer.stageDescription)
        assertEquals(androidZh, androidPlayer.resolveStageDescription())
        assertEquals(androidZh, androidPlayer.stageDescription)
        assertEquals(embyZh, embyData.resolveStageDescription())
        assertEquals(embyZh, embyData.stageDescription)
    }

    @Test
    fun explicitStageDescriptionOverrideAndCopyArePreserved() {
        val custom = PlayerBackendDiagnosticsConfig(
            playerBackend = "CustomBackend",
            stageDescription = "Custom stage description",
        )
        assertEquals("Custom stage description", custom.resolveStageDescription(AppDisplayLanguage.SimplifiedChinese))
        assertEquals("Custom stage description", custom.resolveStageDescription(AppDisplayLanguage.English))

        val copied = PlayerBackendDiagnosticsConfig.mediamp().copy(stageDescription = "Overridden description")
        assertEquals("Overridden description", copied.stageDescription)
        assertEquals("Overridden description", copied.resolveStageDescription(AppDisplayLanguage.SimplifiedChinese))
        assertEquals("Overridden description", copied.resolveStageDescription(AppDisplayLanguage.English))
    }
}
