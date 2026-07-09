package me.paxton.yanamix.feature.settings

import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette

sealed interface SettingsUiState {
    data class Content(
        val themeMode: ThemeMode,
        val selectedPalette: ThemePalette,
        val amoledBlack: Boolean,
        val dynamicColorEnabled: Boolean,
        val libraryDynamicThemeEnabled: Boolean,
        val detailDynamicThemeEnabled: Boolean,
        val diagnosticsAvailable: Boolean,
        // 聚合模式总开关（ADR-0042）：app 级布尔，OFF 时四个聚合界面一律不启用。
        val aggregationEnabled: Boolean,
        val appDisplayLanguage: AppDisplayLanguage,
        val preferredAudioLanguage: String?,
        val preferredSubtitleLanguage: String?,
        val cacheSizeBytes: Long = 0L,
        val isClearingCache: Boolean = false,
        val danmakuSources: List<DanmakuSourceEntry> = emptyList(),
        val danmakuBlocklist: List<BlocklistEntry> = emptyList(),
        val danmakuFonts: List<DanmakuFontEntry> = emptyList(),
        // 当前选中字体 id（null=默认）与粗体开关（ADR-0035）。与播放器内面板共用同一 DanmakuConfig，
        // 双向均经 DanmakuSettingsRepository.setConfig 持久化，互为一致。
        val danmakuFontId: String? = null,
        val danmakuBold: Boolean = false,
        // 导入字体时的即时反馈：null=无操作，"loading"=正在写入，非空=上一次导入/删除的错误提示。
        val danmakuFontError: String? = null,
        val dandanplayAppId: String = "",
        val dandanplayAppSecret: String = "",
    ) : SettingsUiState
}
