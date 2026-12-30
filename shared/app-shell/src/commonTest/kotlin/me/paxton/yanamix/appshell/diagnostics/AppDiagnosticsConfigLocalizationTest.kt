package me.paxton.yanamix.appshell.diagnostics

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import me.paxton.yanamix.appshell.DataDiagnosticsConfig
import me.paxton.yanamix.appshell.PlayerBackendDiagnosticsConfig
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

class AppDiagnosticsConfigLocalizationTest {

    @AfterTest
    fun tearDown() {
        AppLanguageSettings.updateCurrentDisplayLanguage(AppDisplayLanguage.SimplifiedChinese)
    }

    @Test
    fun stageDescriptionResolvesLazilyAgainstActiveDisplayLanguage() {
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

        // Default parameter reflects runtime AppLanguageSettings.currentDisplayLanguage without recreating config
        AppLanguageSettings.updateCurrentDisplayLanguage(AppDisplayLanguage.English)
        assertEquals(desktopEn, desktopPlayer.resolveStageDescription())
        assertEquals(embyEn, embyData.resolveStageDescription())
        AppLanguageSettings.updateCurrentDisplayLanguage(AppDisplayLanguage.SimplifiedChinese)
        assertEquals(desktopZh, desktopPlayer.resolveStageDescription())
        assertEquals(embyZh, embyData.resolveStageDescription())
    }

    @Test
    fun explicitStageDescriptionOverrideIsPreserved() {
        val custom = PlayerBackendDiagnosticsConfig(
            playerBackend = "CustomBackend",
            stageDescription = "Custom stage description",
        )
        assertEquals("Custom stage description", custom.resolveStageDescription(AppDisplayLanguage.SimplifiedChinese))
        assertEquals("Custom stage description", custom.resolveStageDescription(AppDisplayLanguage.English))
    }
}
