package me.paxton.yanamix.data.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.MediaImageQuality
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette

/**
 * In-memory [SettingsRepository] test double without [me.paxton.yanamix.platform.api.storage.SettingsStore] I/O
 * or background coroutines. Supports deterministic initial state, write failure injection, and persisted write recording.
 */
class FakeSettingsRepository(
    initialThemeMode: ThemeMode = ThemeMode.Auto,
    initialDynamicColorEnabled: Boolean = false,
    initialSelectedPalette: ThemePalette = ThemePalette.Blue,
    initialAmoledBlack: Boolean = false,
    initialLibraryDynamicThemeEnabled: Boolean = false,
    initialDetailDynamicThemeEnabled: Boolean = false,
    initialFrostedPageBackgroundEnabled: Boolean = true,
    initialFrostedContentScrimAlpha: Float = DefaultFrostedContentScrimAlpha,
    initialFrostedSidebarScrimAlpha: Float = DefaultFrostedSidebarScrimAlpha,
    initialFrostedBackdropBlurDp: Float = DefaultFrostedBackdropBlurDp,
    initialAggregationEnabled: Boolean = false,
    initialCrossServerRecommendationPreferences: CrossServerRecommendationPreferences =
        CrossServerRecommendationPreferences(),
    initialMediaImageQuality: MediaImageQuality = MediaImageQuality.Default,
    var writeFailure: Throwable? = null,
) : SettingsRepository {
    private val _themeMode = MutableStateFlow(initialThemeMode)
    override val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _dynamicColorEnabled = MutableStateFlow(initialDynamicColorEnabled)
    override val dynamicColorEnabled: StateFlow<Boolean> = _dynamicColorEnabled.asStateFlow()

    private val _selectedPalette = MutableStateFlow(initialSelectedPalette)
    override val selectedPalette: StateFlow<ThemePalette> = _selectedPalette.asStateFlow()

    private val _amoledBlack = MutableStateFlow(initialAmoledBlack)
    override val amoledBlack: StateFlow<Boolean> = _amoledBlack.asStateFlow()

    private val _libraryDynamicThemeEnabled = MutableStateFlow(initialLibraryDynamicThemeEnabled)
    override val libraryDynamicThemeEnabled: StateFlow<Boolean> = _libraryDynamicThemeEnabled.asStateFlow()

    private val _detailDynamicThemeEnabled = MutableStateFlow(initialDetailDynamicThemeEnabled)
    override val detailDynamicThemeEnabled: StateFlow<Boolean> = _detailDynamicThemeEnabled.asStateFlow()

    private val _frostedPageBackgroundEnabled = MutableStateFlow(initialFrostedPageBackgroundEnabled)
    override val frostedPageBackgroundEnabled: StateFlow<Boolean> = _frostedPageBackgroundEnabled.asStateFlow()

    private var persistedFrostedContentScrimAlpha: Float =
        initialFrostedContentScrimAlpha.coerceIn(FrostedScrimAlphaMin, FrostedScrimAlphaMax)
    private val _frostedContentScrimAlpha = MutableStateFlow(persistedFrostedContentScrimAlpha)
    override val frostedContentScrimAlpha: StateFlow<Float> = _frostedContentScrimAlpha.asStateFlow()

    private var persistedFrostedSidebarScrimAlpha: Float =
        initialFrostedSidebarScrimAlpha.coerceIn(FrostedScrimAlphaMin, FrostedScrimAlphaMax)
    private val _frostedSidebarScrimAlpha = MutableStateFlow(persistedFrostedSidebarScrimAlpha)
    override val frostedSidebarScrimAlpha: StateFlow<Float> = _frostedSidebarScrimAlpha.asStateFlow()

    private var persistedFrostedBackdropBlurDp: Float =
        initialFrostedBackdropBlurDp.coerceIn(FrostedBackdropBlurMin, FrostedBackdropBlurMax)
    private val _frostedBackdropBlurDp = MutableStateFlow(persistedFrostedBackdropBlurDp)
    override val frostedBackdropBlurDp: StateFlow<Float> = _frostedBackdropBlurDp.asStateFlow()

    private val _aggregationEnabled = MutableStateFlow(initialAggregationEnabled)
    override val aggregationEnabled: StateFlow<Boolean> = _aggregationEnabled.asStateFlow()

    private val _crossServerRecommendationPreferences = MutableStateFlow(initialCrossServerRecommendationPreferences)
    override val crossServerRecommendationPreferences: StateFlow<CrossServerRecommendationPreferences> =
        _crossServerRecommendationPreferences.asStateFlow()

    private val _mediaImageQuality = MutableStateFlow(initialMediaImageQuality)
    override val mediaImageQuality: StateFlow<MediaImageQuality> = _mediaImageQuality.asStateFlow()

    private val _persistedWrites = MutableStateFlow<List<Pair<String, Any?>>>(emptyList())
    val persistedWrites: List<Pair<String, Any?>>
        get() = _persistedWrites.value

    override suspend fun awaitLoaded() = Unit

    private fun recordWrite(key: String, value: Any?) {
        writeFailure?.let { throw it }
        _persistedWrites.update { it + (key to value) }
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        recordWrite(KeyThemeMode, mode)
        _themeMode.value = mode
    }

    override suspend fun setDynamicColorEnabled(enabled: Boolean) {
        recordWrite(KeyDynamicColorEnabled, enabled)
        _dynamicColorEnabled.value = enabled
    }

    override suspend fun setSelectedPalette(palette: ThemePalette) {
        recordWrite(KeySelectedPalette, palette)
        _selectedPalette.value = palette
    }

    override suspend fun setMediaImageQuality(quality: MediaImageQuality) {
        recordWrite(KeyMediaImageQuality, quality)
        _mediaImageQuality.value = quality
    }

    override suspend fun selectPalette(palette: ThemePalette) {
        recordWrite(KeySelectedPalette, palette)
        recordWrite(KeyDynamicColorEnabled, false)
        _selectedPalette.value = palette
        _dynamicColorEnabled.value = false
    }

    override suspend fun setAmoledBlack(enabled: Boolean) {
        recordWrite(KeyAmoledBlack, enabled)
        _amoledBlack.value = enabled
    }

    override suspend fun setLibraryDynamicThemeEnabled(enabled: Boolean) {
        recordWrite(KeyLibraryDynamicThemeEnabled, enabled)
        _libraryDynamicThemeEnabled.value = enabled
    }

    override suspend fun setDetailDynamicThemeEnabled(enabled: Boolean) {
        recordWrite(KeyDetailDynamicThemeEnabled, enabled)
        _detailDynamicThemeEnabled.value = enabled
    }

    override suspend fun setFrostedPageBackgroundEnabled(enabled: Boolean) {
        recordWrite(KeyFrostedPageBackgroundEnabled, enabled)
        _frostedPageBackgroundEnabled.value = enabled
    }

    override suspend fun setFrostedContentScrimAlpha(alpha: Float) {
        val clamped = alpha.coerceIn(FrostedScrimAlphaMin, FrostedScrimAlphaMax)
        recordWrite(KeyFrostedContentScrimAlpha, clamped)
        persistedFrostedContentScrimAlpha = clamped
        _frostedContentScrimAlpha.value = clamped
    }

    override suspend fun setFrostedSidebarScrimAlpha(alpha: Float) {
        val clamped = alpha.coerceIn(FrostedScrimAlphaMin, FrostedScrimAlphaMax)
        recordWrite(KeyFrostedSidebarScrimAlpha, clamped)
        persistedFrostedSidebarScrimAlpha = clamped
        _frostedSidebarScrimAlpha.value = clamped
    }

    override suspend fun setFrostedBackdropBlurDp(dp: Float) {
        val clamped = dp.coerceIn(FrostedBackdropBlurMin, FrostedBackdropBlurMax)
        recordWrite(KeyFrostedBackdropBlurDp, clamped)
        persistedFrostedBackdropBlurDp = clamped
        _frostedBackdropBlurDp.value = clamped
    }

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

    override suspend fun setAggregationEnabled(enabled: Boolean) {
        recordWrite(KeyAggregationEnabled, enabled)
        _aggregationEnabled.value = enabled
    }

    override suspend fun setCrossServerRecommendationPreferences(preferences: CrossServerRecommendationPreferences) {
        recordWrite(KeyCrossServerRecommendationPreferences, preferences)
        _crossServerRecommendationPreferences.value = preferences
    }
}
