package me.paxton.yanamix.feature.settings

import me.paxton.yanamix.data.danmaku.BlocklistEntry
import me.paxton.yanamix.data.danmaku.DanmakuFontEntry
import me.paxton.yanamix.data.danmaku.DanmakuSourceEntry
import me.paxton.yanamix.ui.strings.UiText

/**
 * 「弹幕」设置子页状态（ADR-0039）。从原 [SettingsUiState.Content] 拆出：弹幕源、关键词黑名单、
 * 字体（导入/选择/粗体）与 dandanplay 凭证，统一由 [DanmakuSettingsStateHolder] 持有。
 */
data class DanmakuSettingsUiState(
    val enabled: Boolean = true,
    val sources: List<DanmakuSourceEntry> = emptyList(),
    val blocklist: List<BlocklistEntry> = emptyList(),
    val fonts: List<DanmakuFontEntry> = emptyList(),
    // 当前选中字体 id（null=默认）。与播放器内面板共用同一 DanmakuConfig，
    // 双向均经 DanmakuSettingsRepository.setConfig 持久化，互为一致；粗体仅在播放器 D6 调节。
    val fontId: String? = null,
    // 导入字体时的即时反馈：null=无操作，非空=上一次导入/删除的错误提示。
    val fontError: UiText? = null,
    // 初始读取持久化设置失败时的显式提示：非空表示当前仅展示占位状态，原始存储未改动。
    val loadError: String? = null,
    val loadErrorText: UiText? = null,
    val dandanplayAppId: String = "",
    val dandanplayAppSecret: String = "",
)
