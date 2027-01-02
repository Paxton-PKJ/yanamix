package me.paxton.yanamix.feature.settings.appearance

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.settings.ThemeMode
import me.paxton.yanamix.domain.settings.ThemePalette
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.feature.settings.launchSettingsWrite
import me.paxton.yanamix.platform.api.logging.LogContext

private data class FrostedGroup(
    val enabled: Boolean,
    val contentScrimAlpha: Float,
    val sidebarScrimAlpha: Float,
    val blurDp: Float,
)

data class AppearanceUiState(
    val themeMode: ThemeMode,
    val selectedPalette: ThemePalette,
    val amoledBlack: Boolean,
    val dynamicColorEnabled: Boolean,
    val libraryDynamicThemeEnabled: Boolean,
    val detailDynamicThemeEnabled: Boolean,
    /** 媒体库 / 详情页整页毛玻璃背景（false = 纯色 background）。 */
    val frostedPageBackgroundEnabled: Boolean,
    /** 主内容区毛玻璃遮罩不透明度（仅毛玻璃开启时可调、生效）。 */
    val frostedContentScrimAlpha: Float,
    /** 侧边栏毛玻璃遮罩不透明度（仅毛玻璃开启时可调、生效）。 */
    val frostedSidebarScrimAlpha: Float,
    /** 背景模糊度 dp（仅毛玻璃开启时可调、生效）。 */
    val frostedBackdropBlurDp: Float,
)

// 外观设置状态：直接订阅 SettingsRepository 的响应式流，写入走 repository setter（先持久化再更新 flow）。
// P-T1/P-T4 落地主题模式与 AMOLED；P-T2 追加预设调色板色源（selectedPalette）；
// P-T3 追加系统强调色开关（dynamicColorEnabled，与 selectedPalette 双字段互斥，见 ADR-0031 §2.6）；
// P-T6/P-T8 追加场景动态主题两路独立并列开关（libraryDynamicThemeEnabled / detailDynamicThemeEnabled）。
// 另：媒体库/详情整页毛玻璃背景开关 frostedPageBackgroundEnabled。
// systemAccentAvailable 不在此 state：它来自平台 SystemAppearanceProvider，feature/settings 不依赖平台层
// （ADR-0031 §1），故由 AppearanceRoute 从 app-shell 接收后作 UI 参数直传 AppearanceScreen。
class AppearanceStateHolder(
    private val repository: SettingsRepository,
    private val scope: CoroutineScope,
    private val writeErrors: SettingsWriteErrors = SettingsWriteErrors(),
) {
    // 9 路异构流：嵌套 combine（3+3+3）再合并，避开 vararg reification 问题；无静默兜底。
    // 第三组把整页毛玻璃开关与两路遮罩强度（内容区 / 侧边栏）合为一 Triple。
    val state: StateFlow<AppearanceUiState> =
        combine(
            combine(repository.themeMode, repository.selectedPalette, repository.amoledBlack) { mode, palette, amoled ->
                Triple(mode, palette, amoled)
            },
            combine(
                repository.dynamicColorEnabled,
                repository.libraryDynamicThemeEnabled,
                repository.detailDynamicThemeEnabled,
            ) { dynamic, libraryDynamic, detailDynamic ->
                Triple(dynamic, libraryDynamic, detailDynamic)
            },
            combine(
                repository.frostedPageBackgroundEnabled,
                repository.frostedContentScrimAlpha,
                repository.frostedSidebarScrimAlpha,
                repository.frostedBackdropBlurDp,
            ) { frosted, contentAlpha, sidebarAlpha, blurDp ->
                FrostedGroup(frosted, contentAlpha, sidebarAlpha, blurDp)
            },
        ) { (mode, palette, amoled), (dynamic, libraryDynamic, detailDynamic), frostedGroup ->
            AppearanceUiState(
                themeMode = mode,
                selectedPalette = palette,
                amoledBlack = amoled,
                dynamicColorEnabled = dynamic,
                libraryDynamicThemeEnabled = libraryDynamic,
                detailDynamicThemeEnabled = detailDynamic,
                frostedPageBackgroundEnabled = frostedGroup.enabled,
                frostedContentScrimAlpha = frostedGroup.contentScrimAlpha,
                frostedSidebarScrimAlpha = frostedGroup.sidebarScrimAlpha,
                frostedBackdropBlurDp = frostedGroup.blurDp,
            )
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = AppearanceUiState(
                themeMode = repository.themeMode.value,
                selectedPalette = repository.selectedPalette.value,
                amoledBlack = repository.amoledBlack.value,
                dynamicColorEnabled = repository.dynamicColorEnabled.value,
                libraryDynamicThemeEnabled = repository.libraryDynamicThemeEnabled.value,
                detailDynamicThemeEnabled = repository.detailDynamicThemeEnabled.value,
                frostedPageBackgroundEnabled = repository.frostedPageBackgroundEnabled.value,
                frostedContentScrimAlpha = repository.frostedContentScrimAlpha.value,
                frostedSidebarScrimAlpha = repository.frostedSidebarScrimAlpha.value,
                frostedBackdropBlurDp = repository.frostedBackdropBlurDp.value,
            ),
        )

    fun selectThemeMode(mode: ThemeMode) {
        write("selectThemeMode", "theme_mode", mode.name) { repository.setThemeMode(mode) }
    }

    // 选择预设调色板：走 repository.selectPalette，其内部按 ADR-0031 §2.6 互斥语义
    // 同时关闭系统强调色开关（dynamicColorEnabled=false）——一次点击表达完整意图。
    fun selectPalette(palette: ThemePalette) {
        write("selectPalette", "selected_palette", palette.name) { repository.selectPalette(palette) }
    }

    fun setAmoledBlack(enabled: Boolean) {
        write("setAmoledBlack", "amoled_black", enabled.toString()) { repository.setAmoledBlack(enabled) }
    }

    // 系统强调色开关（ADR-0031 §2.6）：开启后 globalSeed 用系统强调色作种子（app-shell 侧已按
    // dynamicColorEnabled && systemAccentArgb != null 选种子），调色板选择保留为不可用时的回退值
    // （selectPalette 互斥 setter 会同时关本开关，故这里只写本字段不改 selectedPalette）。
    fun setDynamicColorEnabled(enabled: Boolean) {
        write("setDynamicColorEnabled", "dynamic_color_enabled", enabled.toString()) {
            repository.setDynamicColorEnabled(enabled)
        }
    }

    // 场景动态主题两路开关独立并列（ADR-0031 §4）：媒体库 / 详情页各管自己子树种子色，
    // 互不影响、与 Level 2 色源独立并存，无互斥语义，故各自单独 setter。
    fun setLibraryDynamicThemeEnabled(enabled: Boolean) {
        write("setLibraryDynamicThemeEnabled", "library_dynamic_theme_enabled", enabled.toString()) {
            repository.setLibraryDynamicThemeEnabled(enabled)
        }
    }

    fun setDetailDynamicThemeEnabled(enabled: Boolean) {
        write("setDetailDynamicThemeEnabled", "detail_dynamic_theme_enabled", enabled.toString()) {
            repository.setDetailDynamicThemeEnabled(enabled)
        }
    }

    fun setFrostedPageBackgroundEnabled(enabled: Boolean) {
        write("setFrostedPageBackgroundEnabled", "frosted_page_background_enabled", enabled.toString()) {
            repository.setFrostedPageBackgroundEnabled(enabled)
        }
    }

    // 毛玻璃三项（内容区遮罩 / 侧边栏遮罩 / 模糊度）仅整页毛玻璃开启时可调、生效；repository 内部钳制区间。
    // 滑块拖动与输入中只预览（更新 flow、不写盘），交互结束时 [commitFrostedPreviews] 把改过的项各写一次。
    // 拖动每帧都会回调，逐帧持久化会让桌面端反复整文件重写 settings.properties。
    private val pendingFrosted = mutableSetOf<FrostedSetting>()
    private var contentScrimPreviewGeneration = 0L
    private var sidebarScrimPreviewGeneration = 0L
    private var blurPreviewGeneration = 0L

    fun previewFrostedContentScrimAlpha(alpha: Float) {
        contentScrimPreviewGeneration++
        repository.previewFrostedContentScrimAlpha(alpha)
        pendingFrosted += FrostedSetting.ContentScrim
    }

    fun previewFrostedSidebarScrimAlpha(alpha: Float) {
        sidebarScrimPreviewGeneration++
        repository.previewFrostedSidebarScrimAlpha(alpha)
        pendingFrosted += FrostedSetting.SidebarScrim
    }

    fun previewFrostedBackdropBlurDp(dp: Float) {
        blurPreviewGeneration++
        repository.previewFrostedBackdropBlurDp(dp)
        pendingFrosted += FrostedSetting.Blur
    }

    /** 持久化预览过的毛玻璃项（当前 flow 值），未预览的项不写；写失败且无更新预览时恢复已持久化值。 */
    fun commitFrostedPreviews() {
        val pending = pendingFrosted.toList()
        pendingFrosted.clear()
        pending.forEach { setting ->
            when (setting) {
                FrostedSetting.ContentScrim -> {
                    val alpha = repository.frostedContentScrimAlpha.value
                    val generation = contentScrimPreviewGeneration
                    commitFrostedWrite(
                        operation = "setFrostedContentScrimAlpha",
                        settingKey = "frosted_content_scrim_alpha",
                        settingValue = alpha.toString(),
                        write = { repository.setFrostedContentScrimAlpha(alpha) },
                        onFailure = {
                            if (contentScrimPreviewGeneration == generation) {
                                repository.revertFrostedContentScrimAlphaPreview()
                            }
                        },
                    )
                }
                FrostedSetting.SidebarScrim -> {
                    val alpha = repository.frostedSidebarScrimAlpha.value
                    val generation = sidebarScrimPreviewGeneration
                    commitFrostedWrite(
                        operation = "setFrostedSidebarScrimAlpha",
                        settingKey = "frosted_sidebar_scrim_alpha",
                        settingValue = alpha.toString(),
                        write = { repository.setFrostedSidebarScrimAlpha(alpha) },
                        onFailure = {
                            if (sidebarScrimPreviewGeneration == generation) {
                                repository.revertFrostedSidebarScrimAlphaPreview()
                            }
                        },
                    )
                }
                FrostedSetting.Blur -> {
                    val dp = repository.frostedBackdropBlurDp.value
                    val generation = blurPreviewGeneration
                    commitFrostedWrite(
                        operation = "setFrostedBackdropBlurDp",
                        settingKey = "frosted_backdrop_blur_dp",
                        settingValue = dp.toString(),
                        write = { repository.setFrostedBackdropBlurDp(dp) },
                        onFailure = {
                            if (blurPreviewGeneration == generation) {
                                repository.revertFrostedBackdropBlurDpPreview()
                            }
                        },
                    )
                }
            }
        }
    }

    private fun commitFrostedWrite(
        operation: String,
        settingKey: String,
        settingValue: String,
        write: suspend () -> Unit,
        onFailure: () -> Unit,
    ) {
        scope.launch {
            try {
                write()
                writeErrors.reportInfo(
                    tag = LogTag,
                    operation = "settings_updated",
                    message = "Updated setting $settingKey=$settingValue",
                    extras = mapOf(
                        LogContext.EXTRA_SETTING_KEY to settingKey,
                        LogContext.EXTRA_SETTING_VALUE to settingValue,
                    ),
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                onFailure()
                writeErrors.report(LogTag, operation, error)
            }
        }
    }

    private fun write(operation: String, settingKey: String, settingValue: String, block: suspend () -> Unit) {
        scope.launchSettingsWrite(writeErrors, LogTag, operation) {
            block()
            writeErrors.reportInfo(
                tag = LogTag,
                operation = "settings_updated",
                message = "Updated setting $settingKey=$settingValue",
                extras = mapOf(
                    LogContext.EXTRA_SETTING_KEY to settingKey,
                    LogContext.EXTRA_SETTING_VALUE to settingValue,
                ),
            )
        }
    }

    private enum class FrostedSetting { ContentScrim, SidebarScrim, Blur }

    private companion object {
        const val LogTag = "AppearanceStateHolder"
    }
}
