package me.paxton.yanamix.data.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.DefaultFrostedBackdropBlurDp
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.DefaultFrostedContentScrimAlpha
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.DefaultFrostedSidebarScrimAlpha
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.FrostedBackdropBlurMax
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.FrostedBackdropBlurMin
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.FrostedScrimAlphaMax
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.FrostedScrimAlphaMin
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyAggregationEnabled
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyAmoledBlack
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyCrossServerRecommendationPreferences
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyDetailDynamicThemeEnabled
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyDynamicColorEnabled
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyFrostedBackdropBlurDp
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyFrostedContentScrimAlpha
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyFrostedPageBackgroundEnabled
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyFrostedSidebarScrimAlpha
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyLibraryDynamicThemeEnabled
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyMediaImageQuality
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeySelectedPalette
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.KeyThemeMode
import me.paxton.yanamix.data.settings.SettingsRepository.Companion.LegacyKeyDarkTheme
import me.paxton.yanamix.domain.settings.CrossServerAudioCodec
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import me.paxton.yanamix.domain.settings.CrossServerHdrType
import me.paxton.yanamix.domain.settings.CrossServerRecommendationMode
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreset
import me.paxton.yanamix.domain.settings.MediaImageQuality
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.SettingsStoreEntry

// 主题设置仓库（ADR-0031 v1.1 方案 A）：在 SettingsStore 之上维护 StateFlow 缓存供 UI/组合层订阅，
// 写入时先持久化再更新 flow。SettingsStore 接口本身不动，所有响应式能力集中在此。
class RealSettingsRepository(
    private val store: SettingsStore,
    scope: CoroutineScope,
    private val logger: AppLogger? = null,
) : SettingsRepository {
    private val scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    fun close() = scope.cancel()

    private val _themeMode = MutableStateFlow(ThemeMode.Auto)
    override val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _dynamicColorEnabled = MutableStateFlow(false)
    override val dynamicColorEnabled: StateFlow<Boolean> = _dynamicColorEnabled.asStateFlow()

    private val _selectedPalette = MutableStateFlow(ThemePalette.Blue)
    override val selectedPalette: StateFlow<ThemePalette> = _selectedPalette.asStateFlow()

    private val _amoledBlack = MutableStateFlow(false)
    override val amoledBlack: StateFlow<Boolean> = _amoledBlack.asStateFlow()

    private val _libraryDynamicThemeEnabled = MutableStateFlow(false)
    override val libraryDynamicThemeEnabled: StateFlow<Boolean> = _libraryDynamicThemeEnabled.asStateFlow()

    private val _detailDynamicThemeEnabled = MutableStateFlow(false)
    override val detailDynamicThemeEnabled: StateFlow<Boolean> = _detailDynamicThemeEnabled.asStateFlow()

    // 媒体库 / 详情页整页毛玻璃背景（相对纯色 background）：默认 true 保持当前毛玻璃体验；
    // 关闭后两页恢复纯色底，hero 底边改用实心渐变衔接。
    private val _frostedPageBackgroundEnabled = MutableStateFlow(true)
    override val frostedPageBackgroundEnabled: StateFlow<Boolean> = _frostedPageBackgroundEnabled.asStateFlow()

    // 毛玻璃背景「遮罩」强度（仅整页毛玻璃开启时生效）：主内容区与侧边栏两路独立不透明度，用户可分别调节。
    // 主内容区遮罩越低越通透、越高越实；侧边栏遮罩是在主内容区遮罩之上再叠的一层，令侧边栏「更厚」。
    // 存 SettingsStore 无 Float API，故按字符串持久化（与既有 JSON 偏好同策略）。默认值与既有呈现常量一致，
    // 首次无键时不写盘，读侧回退默认。取值钳制到 [FrostedScrimAlphaMin, FrostedScrimAlphaMax]。
    private val _frostedContentScrimAlpha = MutableStateFlow(DefaultFrostedContentScrimAlpha)
    override val frostedContentScrimAlpha: StateFlow<Float> = _frostedContentScrimAlpha.asStateFlow()
    private var persistedFrostedContentScrimAlpha: Float = DefaultFrostedContentScrimAlpha

    private val _frostedSidebarScrimAlpha = MutableStateFlow(DefaultFrostedSidebarScrimAlpha)
    override val frostedSidebarScrimAlpha: StateFlow<Float> = _frostedSidebarScrimAlpha.asStateFlow()
    private var persistedFrostedSidebarScrimAlpha: Float = DefaultFrostedSidebarScrimAlpha

    // 毛玻璃背景模糊半径（dp）：用户可调的模糊强度，越低越清晰、越高越模糊。
    private val _frostedBackdropBlurDp = MutableStateFlow(DefaultFrostedBackdropBlurDp)
    override val frostedBackdropBlurDp: StateFlow<Float> = _frostedBackdropBlurDp.asStateFlow()
    private var persistedFrostedBackdropBlurDp: Float = DefaultFrostedBackdropBlurDp

    // 聚合模式总开关（ADR-0042）：app 级布尔偏好，与每服务器「参与聚合」标记
    // （ServerProfile.participatesInAggregation）是两个独立概念。总开关 OFF 时聚合搜索 / 聚合收藏 /
    // 聚合历史顶层项 / 详情页「同一部」区块一律不启用。默认 false（聚合是显式选择）。
    private val _aggregationEnabled = MutableStateFlow(false)
    override val aggregationEnabled: StateFlow<Boolean> = _aggregationEnabled.asStateFlow()

    private val _crossServerRecommendationPreferences = MutableStateFlow(CrossServerRecommendationPreferences())
    override val crossServerRecommendationPreferences: StateFlow<CrossServerRecommendationPreferences> =
        _crossServerRecommendationPreferences.asStateFlow()

    // 媒体图片质量档位（约束卡片/网格向服务端请求缩略图的尺寸倍率，见 ADR-0030 v1.10）。默认 Medium。
    private val _mediaImageQuality = MutableStateFlow(MediaImageQuality.Default)
    override val mediaImageQuality: StateFlow<MediaImageQuality> = _mediaImageQuality.asStateFlow()

    private val writeMutex = Mutex()
    private val initialLoad = CompletableDeferred<Unit>()
    private val loadJob: Job

    init {
        loadJob = this.scope.launch {
            loadFromStore()
        }
        loadJob.invokeOnCompletion { cause ->
            when (cause) {
                null -> initialLoad.complete(Unit)
                is CancellationException -> initialLoad.cancel(cause)
                else -> initialLoad.completeExceptionally(cause)
            }
        }
    }

    override suspend fun awaitLoaded() {
        initialLoad.await()
    }

    private suspend fun loadFromStore() = writeMutex.withLock {
        readSettingSafely(LegacyKeyDarkTheme, Unit) {
            migrateLegacyDarkThemeKey()
        }
        _themeMode.value = readSettingSafely(KeyThemeMode, _themeMode.value) {
            readThemeMode()
        }
        _dynamicColorEnabled.value = readSettingSafely(KeyDynamicColorEnabled, _dynamicColorEnabled.value) {
            store.readBoolean(KeyDynamicColorEnabled) ?: false
        }
        _selectedPalette.value = readSettingSafely(KeySelectedPalette, _selectedPalette.value) {
            readSelectedPalette()
        }
        _amoledBlack.value = readSettingSafely(KeyAmoledBlack, _amoledBlack.value) {
            store.readBoolean(KeyAmoledBlack) ?: false
        }
        _libraryDynamicThemeEnabled.value = readSettingSafely(KeyLibraryDynamicThemeEnabled, _libraryDynamicThemeEnabled.value) {
            store.readBoolean(KeyLibraryDynamicThemeEnabled) ?: false
        }
        _detailDynamicThemeEnabled.value = readSettingSafely(KeyDetailDynamicThemeEnabled, _detailDynamicThemeEnabled.value) {
            store.readBoolean(KeyDetailDynamicThemeEnabled) ?: false
        }
        // 缺省 true：与已落地的毛玻璃页默认一致；首次无键时不写盘，读侧默认开启。
        _frostedPageBackgroundEnabled.value = readSettingSafely(KeyFrostedPageBackgroundEnabled, _frostedPageBackgroundEnabled.value) {
            store.readBoolean(KeyFrostedPageBackgroundEnabled) ?: true
        }
        persistedFrostedContentScrimAlpha = readSettingSafely(KeyFrostedContentScrimAlpha, persistedFrostedContentScrimAlpha) {
            readScrimAlpha(KeyFrostedContentScrimAlpha, DefaultFrostedContentScrimAlpha)
        }
        _frostedContentScrimAlpha.value = persistedFrostedContentScrimAlpha
        persistedFrostedSidebarScrimAlpha = readSettingSafely(KeyFrostedSidebarScrimAlpha, persistedFrostedSidebarScrimAlpha) {
            readScrimAlpha(KeyFrostedSidebarScrimAlpha, DefaultFrostedSidebarScrimAlpha)
        }
        _frostedSidebarScrimAlpha.value = persistedFrostedSidebarScrimAlpha
        persistedFrostedBackdropBlurDp = readSettingSafely(KeyFrostedBackdropBlurDp, persistedFrostedBackdropBlurDp) {
            readFloatSetting(KeyFrostedBackdropBlurDp, DefaultFrostedBackdropBlurDp, FrostedBackdropBlurMin, FrostedBackdropBlurMax)
        }
        _frostedBackdropBlurDp.value = persistedFrostedBackdropBlurDp
        _aggregationEnabled.value = readSettingSafely(KeyAggregationEnabled, _aggregationEnabled.value) {
            store.readBoolean(KeyAggregationEnabled) ?: false
        }
        _crossServerRecommendationPreferences.value = readCrossServerRecommendationPreferences()
        _mediaImageQuality.value = readSettingSafely(KeyMediaImageQuality, _mediaImageQuality.value) {
            readMediaImageQuality()
        }
    }

    private suspend fun <T> readSettingSafely(
        key: String,
        fallback: T,
        read: suspend () -> T,
    ): T = try {
        read()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        logger?.log(
            LogLevel.Warning,
            TAG,
            "Failed to read setting '$key' during startup; keeping default.",
            cause = error,
        )
        fallback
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

    private suspend fun readMediaImageQuality(): MediaImageQuality =
        MediaImageQuality.fromName(store.readString(KeyMediaImageQuality))

    // 一次性迁移：旧 dark_theme(Boolean) → theme_mode(String)。
    // 首次升级（theme_mode 不存在且 dark_theme 存在）：true→dark / false→light。
    // 不删除 dark_theme 键以便回滚，见 ADR-0031 §6。
    private suspend fun migrateLegacyDarkThemeKey() {
        if (store.readString(KeyThemeMode) != null) return
        val legacy = store.readBoolean(LegacyKeyDarkTheme) ?: return
        val migrated = if (legacy) "dark" else "light"
        store.writeString(KeyThemeMode, migrated)
    }

    override suspend fun setThemeMode(mode: ThemeMode) = writeMutex.withLock {
        store.writeString(KeyThemeMode, mode.name.lowercase())
        _themeMode.value = mode
    }

    override suspend fun setDynamicColorEnabled(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyDynamicColorEnabled, enabled)
        _dynamicColorEnabled.value = enabled
    }

    override suspend fun setSelectedPalette(palette: ThemePalette) = writeMutex.withLock {
        store.writeString(KeySelectedPalette, palette.name)
        _selectedPalette.value = palette
    }

    override suspend fun setMediaImageQuality(quality: MediaImageQuality) = writeMutex.withLock {
        store.writeString(KeyMediaImageQuality, quality.name)
        _mediaImageQuality.value = quality
    }

    // Q6-b 互斥语义：点某个调色板 → 自动关掉动态色彩开关并写入选中项。
    // 一次点击表达完整意图，用户不用先关开关再点调色板。
    override suspend fun selectPalette(palette: ThemePalette) = writeMutex.withLock {
        store.writeBatch(
            listOf(
                SettingsStoreEntry.StringEntry(KeySelectedPalette, palette.name),
                SettingsStoreEntry.BooleanEntry(KeyDynamicColorEnabled, false),
            ),
        )
        _selectedPalette.value = palette
        _dynamicColorEnabled.value = false
    }

    override suspend fun setAmoledBlack(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyAmoledBlack, enabled)
        _amoledBlack.value = enabled
    }

    override suspend fun setLibraryDynamicThemeEnabled(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyLibraryDynamicThemeEnabled, enabled)
        _libraryDynamicThemeEnabled.value = enabled
    }

    override suspend fun setDetailDynamicThemeEnabled(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyDetailDynamicThemeEnabled, enabled)
        _detailDynamicThemeEnabled.value = enabled
    }

    override suspend fun setFrostedPageBackgroundEnabled(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyFrostedPageBackgroundEnabled, enabled)
        _frostedPageBackgroundEnabled.value = enabled
    }

    // 毛玻璃遮罩强度写入：钳制到合法区间后按字符串持久化再更新 flow（SettingsStore 无 Float API）。
    override suspend fun setFrostedContentScrimAlpha(alpha: Float) = writeMutex.withLock {
        val clamped = alpha.coerceIn(FrostedScrimAlphaMin, FrostedScrimAlphaMax)
        store.writeString(KeyFrostedContentScrimAlpha, clamped.toString())
        persistedFrostedContentScrimAlpha = clamped
        _frostedContentScrimAlpha.value = clamped
    }

    override suspend fun setFrostedSidebarScrimAlpha(alpha: Float) = writeMutex.withLock {
        val clamped = alpha.coerceIn(FrostedScrimAlphaMin, FrostedScrimAlphaMax)
        store.writeString(KeyFrostedSidebarScrimAlpha, clamped.toString())
        persistedFrostedSidebarScrimAlpha = clamped
        _frostedSidebarScrimAlpha.value = clamped
    }

    override suspend fun setFrostedBackdropBlurDp(dp: Float) = writeMutex.withLock {
        val clamped = dp.coerceIn(FrostedBackdropBlurMin, FrostedBackdropBlurMax)
        store.writeString(KeyFrostedBackdropBlurDp, clamped.toString())
        persistedFrostedBackdropBlurDp = clamped
        _frostedBackdropBlurDp.value = clamped
    }

    // 毛玻璃三项的拖动预览：只更新 flow（导航壳背景层即时跟随），不写盘；松手时由对应 setter 持久化。
    // 拖动滑块每帧都会回调，若每次都写，桌面端每次都要整文件重写 settings.properties。
    override fun previewFrostedContentScrimAlpha(alpha: Float) {
        _frostedContentScrimAlpha.value = alpha.coerceIn(FrostedScrimAlphaMin, FrostedScrimAlphaMax)
    }

    override fun previewFrostedSidebarScrimAlpha(alpha: Float) {
        _frostedSidebarScrimAlpha.value = alpha.coerceIn(FrostedScrimAlphaMin, FrostedScrimAlphaMax)
    }

    override fun previewFrostedBackdropBlurDp(dp: Float) {
        _frostedBackdropBlurDp.value = dp.coerceIn(FrostedBackdropBlurMin, FrostedBackdropBlurMax)
    }

    override fun revertFrostedContentScrimAlphaPreview() {
        _frostedContentScrimAlpha.value = persistedFrostedContentScrimAlpha
    }

    override fun revertFrostedSidebarScrimAlphaPreview() {
        _frostedSidebarScrimAlpha.value = persistedFrostedSidebarScrimAlpha
    }

    override fun revertFrostedBackdropBlurDpPreview() {
        _frostedBackdropBlurDp.value = persistedFrostedBackdropBlurDp
    }

    // 读取并钳制毛玻璃遮罩强度：无键 / 非法值时回退默认（非静默兜底——缺省即首次使用，无既有用户选择）。
    private suspend fun readScrimAlpha(key: String, default: Float): Float {
        val raw = store.readString(key) ?: return default
        val parsed = raw.toFloatOrNull() ?: return default
        return parsed.coerceIn(FrostedScrimAlphaMin, FrostedScrimAlphaMax)
    }

    // 通用 Float 设置读取（指定 key、默认值与钳制区间）。
    private suspend fun readFloatSetting(key: String, default: Float, min: Float, max: Float): Float {
        val raw = store.readString(key) ?: return default
        val parsed = raw.toFloatOrNull() ?: return default
        return parsed.coerceIn(min, max)
    }

    // 聚合模式总开关写入（ADR-0042）：先持久化再更新 flow，与其它偏好写入同构。
    override suspend fun setAggregationEnabled(enabled: Boolean) = writeMutex.withLock {
        store.writeBoolean(KeyAggregationEnabled, enabled)
        _aggregationEnabled.value = enabled
    }

    override suspend fun setCrossServerRecommendationPreferences(preferences: CrossServerRecommendationPreferences) =
        writeMutex.withLock {
            store.writeString(
                KeyCrossServerRecommendationPreferences,
                json.encodeToString(CrossServerRecommendationPreferencesDto.serializer(), preferences.toDto()),
            )
            _crossServerRecommendationPreferences.value = preferences
        }

    private suspend fun readCrossServerRecommendationPreferences(): CrossServerRecommendationPreferences {
        // 损坏、字段漂移或读取失败的推荐偏好不得中断启动阶段 loadFromStore()，否则后续 mediaImageQuality 等设置无法加载。
        return try {
            val raw = store.readString(KeyCrossServerRecommendationPreferences)
                ?: return CrossServerRecommendationPreferences()
            json.decodeFromString(CrossServerRecommendationPreferencesDto.serializer(), raw).toDomain()
        } catch (error: CancellationException) {
            throw error
        } catch (error: SerializationException) {
            logger?.log(
                LogLevel.Warning,
                TAG,
                "跨服推荐偏好解码失败，回退默认配置",
                cause = error,
            )
            CrossServerRecommendationPreferences()
        } catch (error: IllegalArgumentException) {
            logger?.log(
                LogLevel.Warning,
                TAG,
                "跨服推荐偏好枚举值无效，回退默认配置",
                cause = error,
            )
            CrossServerRecommendationPreferences()
        } catch (error: Exception) {
            logger?.log(
                LogLevel.Warning,
                TAG,
                "跨服推荐偏好读取失败，回退默认配置",
                cause = error,
            )
            CrossServerRecommendationPreferences()
        }
    }

    companion object {
        private const val TAG = "SettingsRepository"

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
