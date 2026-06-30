package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult

/**
 * 播放器内弹幕面板的交互状态：承载高频渲染参数的即时调节值、当前命中信息与手动选集搜索状态。
 *
 * 面板调节即时反映到 DanmakuHostState（经 [PlayerDanmakuController] 下发），同时由
 * `PlayerDanmakuEffect` 持久化到 `DanmakuSettingsRepository`，下次播放沿用。
 *
 * 源的增删/启停不在此面板（已移到设置页 D5），故本状态不再持有源列表。
 */
@Stable
internal class DanmakuPanelState {
    var config: DanmakuConfig by mutableStateOf(DanmakuConfig())
        private set

    // 当前命中的弹幕源显示名与番剧标题，供面板顶部「当前弹幕：源 · 番名」展示。
    var currentSourceName: String? by mutableStateOf(null)
        private set
    var currentAnimeTitle: String? by mutableStateOf(null)
        private set

    var manualSearchQuery: String by mutableStateOf("")
        private set

    var manualSearchLoading: Boolean by mutableStateOf(false)
        private set

    // 按源分组的搜索结果（ADR-0032），驱动手动选集分 Tab 展示。
    var manualSearchResults: List<DanmakuSourceSearchResult> by mutableStateOf(emptyList())
        private set

    var manualFetchLoading: Boolean by mutableStateOf(false)
        private set

    var manualFetchError: String? by mutableStateOf(null)
        private set

    fun updateConfig(config: DanmakuConfig) {
        this.config = config
    }

    fun updateMatchInfo(sourceName: String?, animeTitle: String?) {
        this.currentSourceName = sourceName
        this.currentAnimeTitle = animeTitle
    }

    fun beginManualSearch() {
        manualSearchLoading = true
        manualSearchResults = emptyList()
    }

    fun manualSearchSuccess(results: List<DanmakuSourceSearchResult>) {
        manualSearchLoading = false
        manualSearchResults = results
    }

    fun manualSearchFailure(message: String) {
        manualSearchLoading = false
    }

    fun beginManualFetch() {
        manualFetchLoading = true
        manualFetchError = null
    }

    fun manualFetchSuccess() {
        manualFetchLoading = false
    }

    fun manualFetchFailure(message: String) {
        manualFetchLoading = false
        manualFetchError = message
    }

    fun resetManualSearch() {
        manualSearchQuery = ""
        manualSearchResults = emptyList()
        manualSearchLoading = false
    }
}

internal data class ManualSelectItem(
    val providerId: String,
    val episodeId: String,
    val title: String,
)
