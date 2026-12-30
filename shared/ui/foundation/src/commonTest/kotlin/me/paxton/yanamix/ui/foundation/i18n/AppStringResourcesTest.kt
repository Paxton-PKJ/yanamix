package me.paxton.yanamix.ui.foundation.i18n

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.resources.Res
import me.paxton.yanamix.ui.foundation.resources.details_track_segment_format
import me.paxton.yanamix.ui.foundation.resources.diagnostics_emby_stage_combined
import me.paxton.yanamix.ui.foundation.resources.diagnostics_mediamp_desktop_stage
import me.paxton.yanamix.ui.foundation.resources.log_viewer_count_filtered
import me.paxton.yanamix.ui.foundation.resources.settings_title

class AppStringResourcesTest {

    @Test
    fun resolvesSimplifiedChineseAndEnglishBundles() {
        assertEquals(
            "设置",
            resolveAppString(Res.string.settings_title, language = AppDisplayLanguage.SimplifiedChinese),
        )
        assertEquals(
            "Settings",
            resolveAppString(Res.string.settings_title, language = AppDisplayLanguage.English),
        )
    }

    @Test
    fun resolvesTraditionalChineseDiagnosticsBundle() {
        assertEquals(
            "Windows 桌面使用 MediaMP mpv Render API 後端，影片繪製於主視窗 Compose 畫布內。",
            resolveAppString(
                Res.string.diagnostics_mediamp_desktop_stage,
                language = AppDisplayLanguage.TraditionalChinese,
            ),
        )
        val combined = resolveAppString(
            Res.string.diagnostics_emby_stage_combined,
            "Player backend.",
            language = AppDisplayLanguage.English,
        )
        assertEquals(
            "The app uses the real Emby datasource, playback facade, and current player backend. Player backend.",
            combined,
        )
    }

    @Test
    fun formatsParameterizedTemplatesPerLocale() {
        assertEquals(
            "版本：1080p",
            resolveAppString(
                Res.string.details_track_segment_format,
                "版本",
                "1080p",
                language = AppDisplayLanguage.SimplifiedChinese,
            ),
        )
        assertEquals(
            "Version: 1080p",
            resolveAppString(
                Res.string.details_track_segment_format,
                "Version",
                "1080p",
                language = AppDisplayLanguage.English,
            ),
        )
        assertEquals(
            "共 12 条日志 · 筛选：错误",
            resolveAppString(
                Res.string.log_viewer_count_filtered,
                12,
                "错误",
                language = AppDisplayLanguage.SimplifiedChinese,
            ),
        )
        assertEquals(
            "12 logs · Filter: Error",
            resolveAppString(
                Res.string.log_viewer_count_filtered,
                12,
                "Error",
                language = AppDisplayLanguage.English,
            ),
        )
    }
}
