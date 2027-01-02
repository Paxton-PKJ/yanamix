package me.paxton.yanamix.data.settings

import kotlinx.coroutines.flow.StateFlow
import me.paxton.yanamix.domain.settings.CrossServerRecommendationPreferences
import me.paxton.yanamix.domain.settings.MediaImageQuality
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette

// 主题与全局偏好设置仓库契约（ADR-0031 v1.1 方案 A）：对外暴露 StateFlow 缓存与挂起写入方法，
// 具体存储与协程生命周期由实现类（shared/data 中的 RealSettingsRepository）承载。
interface SettingsRepository {
    val themeMode: StateFlow<ThemeMode>
    val dynamicColorEnabled: StateFlow<Boolean>
    val selectedPalette: StateFlow<ThemePalette>
    val amoledBlack: StateFlow<Boolean>
    val libraryDynamicThemeEnabled: StateFlow<Boolean>
    val detailDynamicThemeEnabled: StateFlow<Boolean>
    val frostedPageBackgroundEnabled: StateFlow<Boolean>
    val frostedContentScrimAlpha: StateFlow<Float>
    val frostedSidebarScrimAlpha: StateFlow<Float>
    val frostedBackdropBlurDp: StateFlow<Float>
    val aggregationEnabled: StateFlow<Boolean>
    val crossServerRecommendationPreferences: StateFlow<CrossServerRecommendationPreferences>
    val mediaImageQuality: StateFlow<MediaImageQuality>

    suspend fun awaitLoaded()

    suspend fun setThemeMode(mode: ThemeMode)
    suspend fun setDynamicColorEnabled(enabled: Boolean)
    suspend fun setSelectedPalette(palette: ThemePalette)
    suspend fun setMediaImageQuality(quality: MediaImageQuality)

    // Q6-b 互斥语义：点某个调色板 → 自动关掉动态色彩开关并写入选中项。
    suspend fun selectPalette(palette: ThemePalette)

    suspend fun setAmoledBlack(enabled: Boolean)
    suspend fun setLibraryDynamicThemeEnabled(enabled: Boolean)
    suspend fun setDetailDynamicThemeEnabled(enabled: Boolean)
    suspend fun setFrostedPageBackgroundEnabled(enabled: Boolean)
    suspend fun setFrostedContentScrimAlpha(alpha: Float)
    suspend fun setFrostedSidebarScrimAlpha(alpha: Float)
    suspend fun setFrostedBackdropBlurDp(dp: Float)

    // 毛玻璃三项的拖动预览：只更新 flow（导航壳背景层即时跟随），不写盘；松手时由对应 setter 持久化。
    fun previewFrostedContentScrimAlpha(alpha: Float)
    fun previewFrostedSidebarScrimAlpha(alpha: Float)
    fun previewFrostedBackdropBlurDp(dp: Float)

    // 毛玻璃预览提交失败时恢复为最近一次已持久化值。
    fun revertFrostedContentScrimAlphaPreview() {}
    fun revertFrostedSidebarScrimAlphaPreview() {}
    fun revertFrostedBackdropBlurDpPreview() {}

    suspend fun setAggregationEnabled(enabled: Boolean)
    suspend fun setCrossServerRecommendationPreferences(preferences: CrossServerRecommendationPreferences)

    companion object {
        const val KeyThemeMode = "theme_mode"
        const val KeyDynamicColorEnabled = "dynamic_color_enabled"
        const val KeySelectedPalette = "selected_palette"
        const val KeyAmoledBlack = "amoled_black"
        const val KeyLibraryDynamicThemeEnabled = "library_dynamic_theme_enabled"
        const val KeyDetailDynamicThemeEnabled = "detail_dynamic_theme_enabled"
        const val KeyFrostedPageBackgroundEnabled = "frosted_page_background_enabled"
        const val KeyFrostedContentScrimAlpha = "frosted_content_scrim_alpha"
        const val KeyFrostedSidebarScrimAlpha = "frosted_sidebar_scrim_alpha"
        const val KeyFrostedBackdropBlurDp = "frosted_backdrop_blur_dp"
        const val KeyAggregationEnabled = "aggregation_enabled"
        const val KeyCrossServerRecommendationPreferences = "cross_server_recommendation_preferences"
        const val KeyMediaImageQuality = "media_image_quality"
        const val LegacyKeyDarkTheme = "dark_theme"

        // 毛玻璃遮罩不透明度默认值与既有呈现常量一致（内容区 0.52 较通透 / 侧边栏额外叠加 0.55 更厚）。
        // 首次无键时读侧回退这些默认，不写盘；改动这些默认即改动首次体验，与呈现层常量保持同值。
        const val DefaultFrostedContentScrimAlpha = 0.52f
        const val DefaultFrostedSidebarScrimAlpha = 0.55f
        // 遮罩强度可调范围。设下限而非允许 0：整页毛玻璃底若无任何遮罩，封面强色会压过文案可读性；
        // 设上限而非允许 1：全不透明会完全盖住背景图、退化成纯色，失去毛玻璃语义。范围为可调呈现参数。
        const val FrostedScrimAlphaMin = 0.1f
        const val FrostedScrimAlphaMax = 0.95f
        // 背景模糊半径（dp）默认值与可调范围。默认 48dp 与既有呈现一致。
        const val DefaultFrostedBackdropBlurDp = 48f
        const val FrostedBackdropBlurMin = 8f
        const val FrostedBackdropBlurMax = 96f
    }
}
