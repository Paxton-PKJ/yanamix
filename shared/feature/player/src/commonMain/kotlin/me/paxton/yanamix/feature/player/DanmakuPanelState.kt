package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.data.danmaku.DanmakuSourceSearchResult
import me.paxton.yanamix.domain.error.DomainError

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

    // 当前已注入渲染层的弹幕条数，供匹配状态条显示「当前弹幕：源 · 番名（N 条）」。未匹配时为 null。
    var currentDanmakuCount: Int? by mutableStateOf(null)
        private set

    var manualSearchQuery: String by mutableStateOf("")
        private set

    // 打开手动选集弹窗时用于预填搜索框的建议番名（来自当前播放媒体的剧名/标题）。
    // 与 manualSearchQuery 区分：后者是用户实际提交过的检索词；此项只是初次打开时的默认填充值。
    var suggestedSearchTitle: String by mutableStateOf("")
        private set

    var manualSearchLoading: Boolean by mutableStateOf(false)
        private set

    var manualSearchError: String? by mutableStateOf(null)
        private set

    // 按源分组的搜索结果（ADR-0032），驱动手动选集分 Tab 展示。
    var manualSearchResults: List<DanmakuSourceSearchResult> by mutableStateOf(emptyList())
        private set

    // 手动选集列表每条目的弹幕数量状态，key = "providerId::episodeId"（跨源唯一）。
    // 只在用户切到某源 Tab 时按视口可见窗口有界并发拉取（search/bangumi 不返回逐集弹幕数），故与 matches 分开存。
    var manualCounts: Map<String, DanmakuCountState> by mutableStateOf(emptyMap())
        private set

    // 手动搜索结果代数：每次 manualSearchSuccess / resetManualSearch 单调递增，用于取消旧代数量协程并拒绝过期写入。
    var manualSearchGeneration: Long by mutableStateOf(0L)
        private set

    // 仅在 manualCounts 中 DanmakuCountState.Loaded 值发生变化（或整批重置）时递增，驱动列表二次排序而不因
    // Loading/Failed 状态变化触发无效 sortedWith。
    var manualCountsSortVersion: Long by mutableStateOf(0L)
        private set

    var manualFetchLoading: Boolean by mutableStateOf(false)
        private set

    var manualFetchError: String? by mutableStateOf(null)
        private set

    var manualFetchDomainError: DomainError? by mutableStateOf(null)
        private set

    fun updateConfig(config: DanmakuConfig) {
        this.config = config
    }

    fun updateMatchInfo(sourceName: String?, animeTitle: String?, danmakuCount: Int? = null) {
        this.currentSourceName = sourceName
        this.currentAnimeTitle = animeTitle
        this.currentDanmakuCount = danmakuCount
        this.loadFailure = null
    }

    /**
     * 本次装载请求的明确失败原因（自动匹配失败、绑定读取/拉取失败或无法构造查询）。
     * 面板在匹配卡片中通过 AppBanner 展示并附带重试入口，同时保留给诊断场景（PlayerRoute / PlayerDiagnosticScenario）
     * 区分「仍在装载」与「已失败」。新的匹配信息写入时清空。
     */
    var loadFailure: DomainError? by mutableStateOf(null)
        private set

    /** 持久化弹幕设置读取失败时的显式提示：非空表示至少有一个设置源当前使用默认占位，不写回存储。 */
    private var settingsLoadFailures: Map<DanmakuSettingsSource, String> by mutableStateOf(emptyMap())

    val settingsLoadError: String?
        get() = settingsLoadFailures.values.firstOrNull()

    internal val failedSettingsSources: Set<DanmakuSettingsSource>
        get() = settingsLoadFailures.keys

    /** 显式重新加载弹幕设置观察流的代数；递增后由 PlayerDanmakuEffect 重建订阅以从失败态恢复。 */
    var settingsReloadGeneration: Int by mutableStateOf(0)
        private set

    fun recordLoadFailure(error: DomainError) {
        updateMatchInfo(null, null)
        loadFailure = error
    }

    fun recordSettingsLoadFailure(source: DanmakuSettingsSource, reason: String) {
        settingsLoadFailures = settingsLoadFailures + (source to reason)
    }

    fun clearSettingsLoadFailure(source: DanmakuSettingsSource) {
        if (source in settingsLoadFailures) {
            settingsLoadFailures = settingsLoadFailures - source
        }
    }

    fun requestSettingsReload() {
        settingsReloadGeneration += 1
    }

    fun updateSuggestedSearchTitle(title: String?) {
        this.suggestedSearchTitle = title.orEmpty()
    }

    fun beginManualSearch() {
        // 不清空既有结果/数量：清空会让弹窗瞬间塌回占位态再随新结果撑开（视觉「收缩」）。
        // 加载态只由 manualSearchLoading 表达（搜索按钮转圈），旧结果保留到新结果就位再整体替换。
        manualSearchLoading = true
        manualSearchError = null
    }

    fun manualSearchSuccess(results: List<DanmakuSourceSearchResult>) {
        manualSearchLoading = false
        manualSearchError = null
        manualSearchResults = results
        // 新一批结果对应新的条目集合，递增代数并重置数量缓存，由视口可见窗口按需拉取。
        manualSearchGeneration += 1L
        manualCounts = emptyMap()
        manualCountsSortVersion += 1L
    }

    fun manualSearchFailure(message: String) {
        manualSearchLoading = false
        manualSearchError = message
    }

    fun cancelManualSearch() {
        manualSearchLoading = false
    }

    // 把一组条目标记为「弹幕数量加载中」（按视口窗口批量触发，跳过已有状态的条目；不触发列表重排）。
    fun beginCounts(
        keys: Collection<String>,
        expectedGeneration: Long? = null,
    ): Boolean {
        if (keys.isEmpty()) return false
        return applyCountUpdates(
            updates = keys.associateWith { DanmakuCountState.Loading },
            expectedGeneration = expectedGeneration,
        )
    }

    /**
     * 批量提交弹幕数量状态迁移。
     * - 当指定 [expectedGeneration] 且与当前 [manualSearchGeneration] 不一致时直接拒绝（防过期代污染）。
     * - 仅当本批变更实际引入或修改了 [DanmakuCountState.Loaded] 数值时递增 [manualCountsSortVersion]，
     *   避免 `Loading` / `Failed` 迁移触发无意义的 UI 线程 `sortedWith`。
     */
    fun applyCountUpdates(
        updates: Map<String, DanmakuCountState>,
        expectedGeneration: Long? = null,
    ): Boolean {
        if (expectedGeneration != null && expectedGeneration != manualSearchGeneration) {
            return false
        }
        if (updates.isEmpty()) return false

        val current = manualCounts
        var mapChanged = false
        var loadedChanged = false
        for ((key, nextState) in updates) {
            val previousState = current[key]
            if (previousState != nextState) {
                mapChanged = true
            }
            val previousLoaded = (previousState as? DanmakuCountState.Loaded)?.count
            val nextLoaded = (nextState as? DanmakuCountState.Loaded)?.count
            if (previousLoaded != nextLoaded) {
                loadedChanged = true
            }
        }
        if (!mapChanged) return false

        manualCounts = current + updates
        if (loadedChanged) {
            manualCountsSortVersion += 1L
        }
        return true
    }

    /**
     * 切 Tab 或面板销毁取消在途数量请求时，清除仍处于 [DanmakuCountState.Loading] 的条目，
     * 使切回该 Tab 后这些条目可重新按视口按需加载（已 [DanmakuCountState.Loaded]/[DanmakuCountState.Failed] 不受影响）。
     */
    fun clearLoadingCounts(
        keys: Collection<String>,
        expectedGeneration: Long? = null,
    ) {
        if (expectedGeneration != null && expectedGeneration != manualSearchGeneration) return
        if (keys.isEmpty()) return
        val current = manualCounts
        val toRemove = keys.filter { current[it] == DanmakuCountState.Loading }
        if (toRemove.isEmpty()) return
        manualCounts = current - toRemove.toSet()
    }

    fun countSuccess(key: String, count: Int) {
        applyCountUpdates(mapOf(key to DanmakuCountState.Loaded(count)))
    }

    fun countFailure(key: String) {
        applyCountUpdates(mapOf(key to DanmakuCountState.Failed))
    }

    fun beginManualFetch() {
        manualFetchLoading = true
        manualFetchError = null
        manualFetchDomainError = null
    }

    fun manualFetchSuccess() {
        manualFetchLoading = false
        manualFetchError = null
        manualFetchDomainError = null
    }

    fun manualFetchCancelled() {
        manualFetchLoading = false
    }

    fun manualFetchFailure(message: String) {
        manualFetchLoading = false
        manualFetchDomainError = null
        manualFetchError = message
    }

    fun manualFetchFailure(error: DomainError, displayMessage: String) {
        manualFetchLoading = false
        manualFetchDomainError = error
        manualFetchError = displayMessage
    }

    fun resetManualSearch() {
        manualSearchQuery = ""
        manualSearchResults = emptyList()
        manualSearchGeneration += 1L
        manualCounts = emptyMap()
        manualCountsSortVersion += 1L
        manualSearchLoading = false
        manualSearchError = null
    }

    companion object {
        // 手动选集条目弹幕数量的稳定 key：providerId + episodeId 跨源唯一。episodeId 对兼容源含
        // "address|realId" 编码，已天然含源信息，但仍拼 providerId 以防不同 provider 用相同 episodeId。
        fun countKey(providerId: String, episodeId: String): String = "$providerId::$episodeId"
    }
}

/** 手动选集条目的弹幕数量加载状态。数量非搜索结果自带，须对单集额外 fetch，故独立建模其加载态。 */
internal sealed interface DanmakuCountState {
    data object Loading : DanmakuCountState
    data class Loaded(val count: Int) : DanmakuCountState
    data object Failed : DanmakuCountState
}

internal data class ManualSelectItem(
    val providerId: String,
    val episodeId: String,
    val title: String,
)

internal enum class DanmakuSettingsSource {
    Config,
    Fonts,
    Blocklist,
}
