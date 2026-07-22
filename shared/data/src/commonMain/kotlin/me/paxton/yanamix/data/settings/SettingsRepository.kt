package me.paxton.yanamix.data.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.domain.settings.CrossServerAudioCodec
import me.paxton.yanamix.domain.settings.CrossServerHdrType
import me.paxton.yanamix.domain.settings.CrossServerRecommendationMode
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreset
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import me.paxton.yanamix.platform.api.storage.SettingsStore

// 主题设置仓库（ADR-0031 v1.1 方案 A）：在 SettingsStore 之上维护 StateFlow 缓存供 UI/组合层订阅，
// 写入时先持久化再更新 flow。SettingsStore 接口本身不动，所有响应式能力集中在此。
class SettingsRepository(
    private val store: SettingsStore,
    private val scope: CoroutineScope,
) {
    private val _themeMode = MutableStateFlow(ThemeMode.Auto)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _dynamicColorEnabled = MutableStateFlow(false)
    val dynamicColorEnabled: StateFlow<Boolean> = _dynamicColorEnabled.asStateFlow()

    private val _selectedPalette = MutableStateFlow(ThemePalette.Blue)
    val selectedPalette: StateFlow<ThemePalette> = _selectedPalette.asStateFlow()

    private val _amoledBlack = MutableStateFlow(false)
    val amoledBlack: StateFlow<Boolean> = _amoledBlack.asStateFlow()

    private val _libraryDynamicThemeEnabled = MutableStateFlow(false)
    val libraryDynamicThemeEnabled: StateFlow<Boolean> = _libraryDynamicThemeEnabled.asStateFlow()

    private val _detailDynamicThemeEnabled = MutableStateFlow(false)
    val detailDynamicThemeEnabled: StateFlow<Boolean> = _detailDynamicThemeEnabled.asStateFlow()

    // 媒体库 / 详情页整页毛玻璃背景（相对纯色 background）：默认 true 保持当前毛玻璃体验；
    // 关闭后两页恢复纯色底，hero 底边改用实心渐变衔接。
    private val _frostedPageBackgroundEnabled = MutableStateFlow(true)
    val frostedPageBackgroundEnabled: StateFlow<Boolean> = _frostedPageBackgroundEnabled.asStateFlow()

    // 聚合模式总开关（ADR-0042）：app 级布尔偏好，与每服务器「参与聚合」标记
    // （ServerProfile.participatesInAggregation）是两个独立概念。总开关 OFF 时聚合搜索 / 聚合收藏 /
    // 聚合历史顶层项 / 详情页「同一部」区块一律不启用。默认 false（聚合是显式选择）。
    private val _aggregationEnabled = MutableStateFlow(false)
    val aggregationEnabled: StateFlow<Boolean> = _aggregationEnabled.asStateFlow()

    private val _crossServerRecommendationPreferences = MutableStateFlow(CrossServerRecommendationPreferences())
    val crossServerRecommendationPreferences: StateFlow<CrossServerRecommendationPreferences> =
        _crossServerRecommendationPreferences.asStateFlow()

    private val writeMutex = Mutex()

    init {
        scope.launch {
            loadFromStore()
        }
    }

    private suspend fun loadFromStore() {
        migrateLegacyDarkThemeKey()
        _themeMode.value = readThemeMode()
        _dynamicColorEnabled.value = store.readBoolean(KeyDynamicColorEnabled) ?: false
        _selectedPalette.value = readSelectedPalette()
        _amoledBlack.value = store.readBoolean(KeyAmoledBlack) ?: false
        _libraryDynamicThemeEnabled.value = store.readBoolean(KeyLibraryDynamicThemeEnabled) ?: false
        _detailDynamicThemeEnabled.value = store.readBoolean(KeyDetailDynamicThemeEnabled) ?: false
        // 缺省 true：与已落地的毛玻璃页默认一致；首次无键时不写盘，读侧默认开启。
        _frostedPageBackgroundEnabled.value = store.readBoolean(KeyFrostedPageBackgroundEnabled) ?: true
        _aggregationEnabled.value = store.readBoolean(KeyAggregationEnabled) ?: false
        _crossServerRecommendationPreferences.value = readCrossServerRecommendationPreferences()
    }

    private suspend fun readThemeMode(): ThemeMode {
        val raw = store.readString(KeyThemeMode) ?: return ThemeMode.Auto
        return when (raw.lowercase()) {
            "light" -> ThemeMode.Light
            "dark" -> ThemeMode.Dark
            "auto" -> ThemeMode.Auto
            else -> ThemeMode.Auto
        }
    }

    private suspend fun readSelectedPalette(): ThemePalette {
        val name = store.readString(KeySelectedPalette) ?: return ThemePalette.Blue
        return ThemePalette.entries.firstOrNull { it.name == name } ?: ThemePalette.Blue
    }

    // 一次性迁移：旧 dark_theme(Boolean) → theme_mode(String)。
    // 首次升级（theme_mode 不存在且 dark_theme 存在）：true→dark / false→light。
    // 不删除 dark_theme 键以便回滚，见 ADR-0031 §6。
    private suspend fun migrateLegacyDarkThemeKey() {
        if (store.readString(KeyThemeMode) != null) return
        val legacy = store.readBoolean(LegacyKeyDarkTheme) ?: return
        val migrated = if (legacy) "dark" else "light"
        store.writeString(KeyThemeMode, migrated)
    }

    suspend fun setThemeMode(mode: ThemeMode) = writeMutex.withLock {
        store.writeString(KeyThemeMode, mode.name.lowercase())
        _themeMode.value = mode
    }

    suspend fun setDynamicColorEnabled(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyDynamicColorEnabled, enabled)
        _dynamicColorEnabled.value = enabled
    }

    suspend fun setSelectedPalette(palette: ThemePalette) = writeMutex.withLock {
        store.writeString(KeySelectedPalette, palette.name)
        _selectedPalette.value = palette
    }

    // Q6-b 互斥语义：点某个调色板 → 自动关掉动态色彩开关并写入选中项。
    // 一次点击表达完整意图，用户不用先关开关再点调色板。
    suspend fun selectPalette(palette: ThemePalette) = writeMutex.withLock {
        store.writeString(KeySelectedPalette, palette.name)
        store.writeBoolean(KeyDynamicColorEnabled, false)
        _selectedPalette.value = palette
        _dynamicColorEnabled.value = false
    }

    suspend fun setAmoledBlack(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyAmoledBlack, enabled)
        _amoledBlack.value = enabled
    }

    suspend fun setLibraryDynamicThemeEnabled(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyLibraryDynamicThemeEnabled, enabled)
        _libraryDynamicThemeEnabled.value = enabled
    }

    suspend fun setDetailDynamicThemeEnabled(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyDetailDynamicThemeEnabled, enabled)
        _detailDynamicThemeEnabled.value = enabled
    }

    suspend fun setFrostedPageBackgroundEnabled(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyFrostedPageBackgroundEnabled, enabled)
        _frostedPageBackgroundEnabled.value = enabled
    }

    // 聚合模式总开关写入（ADR-0042）：先持久化再更新 flow，与其它偏好写入同构。
    suspend fun setAggregationEnabled(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyAggregationEnabled, enabled)
        _aggregationEnabled.value = enabled
    }

    suspend fun setCrossServerRecommendationPreferences(preferences: CrossServerRecommendationPreferences) =
        writeMutex.withLock {
            store.writeString(
                KeyCrossServerRecommendationPreferences,
                json.encodeToString(CrossServerRecommendationPreferencesDto.serializer(), preferences.toDto()),
            )
            _crossServerRecommendationPreferences.value = preferences
        }

    private suspend fun readCrossServerRecommendationPreferences(): CrossServerRecommendationPreferences {
        val raw = store.readString(KeyCrossServerRecommendationPreferences)
            ?: return CrossServerRecommendationPreferences()
        return json.decodeFromString(CrossServerRecommendationPreferencesDto.serializer(), raw).toDomain()
    }

    companion object {
        const val KeyThemeMode = "theme_mode"
        const val KeyDynamicColorEnabled = "dynamic_color_enabled"
        const val KeySelectedPalette = "selected_palette"
        const val KeyAmoledBlack = "amoled_black"
        const val KeyLibraryDynamicThemeEnabled = "library_dynamic_theme_enabled"
        const val KeyDetailDynamicThemeEnabled = "detail_dynamic_theme_enabled"
        const val KeyFrostedPageBackgroundEnabled = "frosted_page_background_enabled"
        const val KeyAggregationEnabled = "aggregation_enabled"
        const val KeyCrossServerRecommendationPreferences = "cross_server_recommendation_preferences"
        const val LegacyKeyDarkTheme = "dark_theme"

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

@Serializable
private data class CrossServerRecommendationPreferencesDto(
    val automaticServerRecommendationEnabled: Boolean = true,
    val mode: String = CrossServerRecommendationMode.Basic.name,
    val basicPreset: String = CrossServerRecommendationPreset.VideoQuality.name,
    val detailedOrder: List<String>? = null,
    val hdrOrder: List<String>? = null,
    val audioCodecOrder: List<String>? = null,
)

private fun CrossServerRecommendationPreferences.toDto() = CrossServerRecommendationPreferencesDto(
    automaticServerRecommendationEnabled = automaticServerRecommendationEnabled,
    mode = mode.name,
    basicPreset = basicPreset.name,
    detailedOrder = detailedOrder?.map(CrossServerComparisonCriterion::name),
    hdrOrder = hdrOrder?.map(CrossServerHdrType::name),
    audioCodecOrder = audioCodecOrder?.map(CrossServerAudioCodec::name),
)

private fun CrossServerRecommendationPreferencesDto.toDomain() = CrossServerRecommendationPreferences(
    automaticServerRecommendationEnabled = automaticServerRecommendationEnabled,
    mode = CrossServerRecommendationMode.valueOf(mode),
    basicPreset = CrossServerRecommendationPreset.valueOf(basicPreset),
    detailedOrder = detailedOrder?.map(CrossServerComparisonCriterion::valueOf),
    hdrOrder = hdrOrder?.map(CrossServerHdrType::valueOf),
    audioCodecOrder = audioCodecOrder?.map(CrossServerAudioCodec::valueOf),
)
