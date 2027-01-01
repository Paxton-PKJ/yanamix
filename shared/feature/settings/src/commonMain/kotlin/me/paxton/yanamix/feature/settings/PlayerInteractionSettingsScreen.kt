package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.roundToInt
import me.paxton.yanamix.data.player.PlayerAutoHideTimeout
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.component.SettingsScrollShadowPadding
import me.paxton.yanamix.ui.foundation.component.YanamixDropdownSelectRow
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 「交互与界面选项」子页。三组：
 * 1. 滑动手势（触摸独占）——左侧亮度 / 右侧音量 / 横向进度。
 * 2. overlay 显示——缓冲速度、系统时间（跨端）、剩余电量（触摸独占）、节目 Logo（跨端）。
 * 3. 长按加速（触摸独占）——总开关 + 倍率滑条 + 长按滑动调速。
 *
 * 触摸独占分组仅在 [InputProfile.Touch] 渲染；桌面（Pointer）与 TV（Remote）无对应能力，
 * 天然不显示这些设置项（满足需求「安卓独占功能在其它端不显示其设置项目」）。
 */
@Composable
fun PlayerInteractionSettingsScreen(
    config: PlayerInteractionConfig,
    onConfigChange: ((PlayerInteractionConfig) -> PlayerInteractionConfig) -> Unit,
) {
    val inputProfile = LocalInputProfile.current
    val isTouch = inputProfile == InputProfile.Touch
    val isPointer = inputProfile == InputProfile.Pointer

    // 宽窗下限宽居中：超宽时设置行不再左右拉满；窄于 FormContentMaxWidth 时仍全宽。见 FormContentWidth。
    FormContentHost {
        Column(
            modifier = Modifier
                .formContentWidth()
                .verticalScroll(rememberScrollState())
                // 底部预留 softShadow 外溢空间，避免末尾卡片阴影被 verticalScroll 裁切（见 SettingsScrollShadowPadding）。
                .padding(bottom = SettingsScrollShadowPadding),
        ) {
            // 页面标题已上移至 PageBackAction 顶栏与返回同行。

            // —— 第一组:滑动手势(触摸独占)——
            if (isTouch) {
                SettingsSectionHeader(
                    title = appStringResource(AppStrings.interaction_swipe_gestures_section),
                )
                SettingsGroup {
                    entry { pad ->
                        InteractionToggleRow(
                            title = appStringResource(AppStrings.interaction_brightness_gesture_title),
                            summary = appStringResource(AppStrings.interaction_brightness_gesture_summary),
                            checked = config.brightnessGestureEnabled,
                            onCheckedChange = { enabled -> onConfigChange { it.copy(brightnessGestureEnabled = enabled) } },
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        InteractionToggleRow(
                            title = appStringResource(AppStrings.interaction_volume_gesture_title),
                            summary = appStringResource(AppStrings.interaction_volume_gesture_summary),
                            checked = config.volumeGestureEnabled,
                            onCheckedChange = { enabled -> onConfigChange { it.copy(volumeGestureEnabled = enabled) } },
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        InteractionToggleRow(
                            title = appStringResource(AppStrings.interaction_seek_gesture_title),
                            summary = appStringResource(AppStrings.interaction_seek_gesture_summary),
                            checked = config.seekGestureEnabled,
                            onCheckedChange = { enabled -> onConfigChange { it.copy(seekGestureEnabled = enabled) } },
                            contentPadding = pad,
                        )
                    }
                }
            }

            // —— 第二组：overlay 顶栏显示项 ——
            SettingsSectionHeader(
                title = appStringResource(AppStrings.interaction_overlay_display_section),
            )
            val autoHideDefaultLabel = appStringResource(AppStrings.player_settings_default_badge)
            val autoHideOffLabel = appStringResource(AppStrings.interaction_auto_hide_timeout_off)
            val autoHide3sLabel = appStringResource(AppStrings.interaction_auto_hide_timeout_3s)
            val autoHide10sLabel = appStringResource(AppStrings.interaction_auto_hide_timeout_10s)
            val autoHide30sLabel = appStringResource(AppStrings.interaction_auto_hide_timeout_30s)
            SettingsGroup {
                entry { pad ->
                    YanamixDropdownSelectRow(
                        title = appStringResource(AppStrings.interaction_auto_hide_timeout_title),
                        summary = appStringResource(AppStrings.interaction_auto_hide_timeout_summary),
                        options = PlayerAutoHideTimeout.entries,
                        selected = config.autoHideTimeout,
                        label = { option ->
                            when (option) {
                                PlayerAutoHideTimeout.Off -> autoHideOffLabel
                                PlayerAutoHideTimeout.Seconds3 -> autoHide3sLabel
                                PlayerAutoHideTimeout.Seconds10 -> autoHide10sLabel
                                PlayerAutoHideTimeout.Seconds30 -> autoHide30sLabel
                            }
                        },
                        onSelected = { timeout -> onConfigChange { it.copy(autoHideTimeout = timeout) } },
                        optionSummary = { option ->
                            autoHideDefaultLabel.takeIf { option == PlayerAutoHideTimeout.Seconds3 }
                        },
                        containerColor = Color.Transparent,
                        contentPadding = pad,
                    )
                }
                entry { pad ->
                    InteractionToggleRow(
                        title = appStringResource(AppStrings.interaction_buffer_speed_title),
                        summary = appStringResource(AppStrings.interaction_buffer_speed_summary),
                        checked = config.showBufferSpeed,
                        onCheckedChange = { enabled -> onConfigChange { it.copy(showBufferSpeed = enabled) } },
                        contentPadding = pad,
                    )
                }
                entry { pad ->
                    InteractionToggleRow(
                        title = appStringResource(AppStrings.interaction_system_time_title),
                        summary = appStringResource(AppStrings.interaction_system_time_summary),
                        checked = config.showSystemTime,
                        onCheckedChange = { enabled -> onConfigChange { it.copy(showSystemTime = enabled) } },
                        contentPadding = pad,
                    )
                }
                if (isTouch) {
                    entry { pad ->
                        // 剩余电量为触摸独占：仅移动端有电量数据源，桌面/TV 不显示此项。
                        InteractionToggleRow(
                            title = appStringResource(AppStrings.interaction_battery_title),
                            summary = appStringResource(AppStrings.interaction_battery_summary),
                            checked = config.showBattery,
                            onCheckedChange = { enabled -> onConfigChange { it.copy(showBattery = enabled) } },
                            contentPadding = pad,
                        )
                    }
                }
                entry { pad ->
                    InteractionToggleRow(
                        title = appStringResource(AppStrings.interaction_title_logo_title),
                        summary = appStringResource(AppStrings.interaction_title_logo_summary),
                        checked = config.showLogo,
                        onCheckedChange = { enabled -> onConfigChange { it.copy(showLogo = enabled) } },
                        contentPadding = pad,
                    )
                }
                if (isPointer) {
                    entry { pad ->
                        // 悬停预览为指针独占：触摸端没有「悬停」这一交互态（按下即拖动），
                        // 遥控端（TV）同样无指针悬停；故该项只对有指针的端显示。时间提示不受此开关控制，恒显示。
                        InteractionToggleRow(
                            title = appStringResource(AppStrings.interaction_seek_preview_title),
                            summary = appStringResource(AppStrings.interaction_seek_preview_summary),
                            checked = config.showSeekPreviewThumbnails,
                            onCheckedChange = { enabled -> onConfigChange { it.copy(showSeekPreviewThumbnails = enabled) } },
                            contentPadding = pad,
                        )
                    }
                }
            }

            // —— 第三组：长按加速（触摸独占）——
            if (isTouch) {
                SettingsSectionHeader(
                    title = appStringResource(AppStrings.interaction_long_press_section),
                )
                SettingsGroup {
                    entry { pad ->
                        InteractionToggleRow(
                            title = appStringResource(AppStrings.interaction_long_press_title),
                            summary = appStringResource(AppStrings.interaction_long_press_summary),
                            checked = config.longPressSpeedEnabled,
                            onCheckedChange = { enabled -> onConfigChange { it.copy(longPressSpeedEnabled = enabled) } },
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        InteractionMultiplierRow(
                            multiplier = config.longPressSpeedMultiplier,
                            enabled = config.longPressSpeedEnabled,
                            onMultiplierChange = { value -> onConfigChange { it.copy(longPressSpeedMultiplier = value) } },
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        InteractionToggleRow(
                            title = appStringResource(AppStrings.interaction_long_press_slide_title),
                            summary = appStringResource(AppStrings.interaction_long_press_slide_summary),
                            checked = config.longPressSlideAdjustEnabled,
                            onCheckedChange = { enabled -> onConfigChange { it.copy(longPressSlideAdjustEnabled = enabled) } },
                            enabled = config.longPressSpeedEnabled,
                            contentPadding = pad,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InteractionToggleRow(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
) {
    val titleColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    val summaryColor = if (enabled) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, color = titleColor)
            Text(text = summary, style = MaterialTheme.typography.bodySmall, color = summaryColor)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun InteractionMultiplierRow(
    multiplier: Float,
    enabled: Boolean,
    onMultiplierChange: (Float) -> Unit,
    contentPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingS),
) {
    val labelColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    val valueColor = if (enabled) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.38f)
    }
    val sliderLabel = appStringResource(AppStrings.interaction_speed_up_rate)
    val formattedValue = formatMultiplier(multiplier)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(contentPadding),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = sliderLabel,
                style = MaterialTheme.typography.bodyLarge,
                color = labelColor,
            )
            Text(
                text = formattedValue,
                style = MaterialTheme.typography.bodyLarge,
                color = valueColor,
            )
        }
        Slider(
            value = multiplier.coerceIn(MIN_MULTIPLIER, MAX_MULTIPLIER),
            onValueChange = { onMultiplierChange(snapMultiplier(it)) },
            valueRange = MIN_MULTIPLIER..MAX_MULTIPLIER,
            steps = MULTIPLIER_STEPS,
            enabled = enabled,
            modifier = Modifier.semantics {
                contentDescription = sliderLabel
                stateDescription = formattedValue
            },
        )
    }
}

// 长按加速倍率滑条的取值域与步进。滑条控件本身要求给定 valueRange（UI 固有约束，AGENTS 判据 #2），
// 并非对用户内容的无依据截断。1.5x~5.0x、每 0.5x 一档：覆盖主流播放器常见长按倍率且档位取整易读。
private const val MIN_MULTIPLIER = 1.5f
private const val MAX_MULTIPLIER = 5.0f
// steps = 端点之间的离散分隔数。1.5..5.0 每 0.5 一档共 8 档 → 端点间 6 个分隔。
private const val MULTIPLIER_STEPS = 6

/** 把连续滑动值吸附到最近的 0.5x 档并夹到取值域，避免持久化出 2.3x 这类浮点零头。 */
private fun snapMultiplier(raw: Float): Float =
    ((raw * 2f).roundToInt() / 2f).coerceIn(MIN_MULTIPLIER, MAX_MULTIPLIER)

/** 倍率显示：整数档显示为「Nx」，半档显示为「N.5x」，小数点遵循当前应用语言。 */
private fun formatMultiplier(value: Float): String =
    LocaleFormatters.formatMultiplier(
        value = value.toDouble(),
        minFractionDigits = 0,
        maxFractionDigits = 1,
    )
