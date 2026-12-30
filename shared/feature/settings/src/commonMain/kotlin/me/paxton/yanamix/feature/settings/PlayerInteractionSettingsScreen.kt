package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlin.math.roundToInt
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.SettingsGroup
import me.paxton.yanamix.ui.foundation.component.SettingsScrollShadowPadding
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS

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
    onConfigChange: (PlayerInteractionConfig) -> Unit,
) {
    val isTouch = LocalInputProfile.current == InputProfile.Touch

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
                    title = localizedAppText(simplifiedChinese = "滑动手势", english = "Swipe gestures"),
                )
                SettingsGroup {
                    entry { pad ->
                        InteractionToggleRow(
                            title = localizedAppText(simplifiedChinese = "左侧亮度手势", english = "Left-side brightness swipe"),
                            summary = localizedAppText(
                                simplifiedChinese = "在画面左半区上下滑动调节亮度",
                                english = "Swipe up/down on the left half to adjust brightness",
                            ),
                            checked = config.brightnessGestureEnabled,
                            onCheckedChange = { onConfigChange(config.copy(brightnessGestureEnabled = it)) },
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        InteractionToggleRow(
                            title = localizedAppText(simplifiedChinese = "右侧音量手势", english = "Right-side volume swipe"),
                            summary = localizedAppText(
                                simplifiedChinese = "在画面右半区上下滑动调节音量",
                                english = "Swipe up/down on the right half to adjust volume",
                            ),
                            checked = config.volumeGestureEnabled,
                            onCheckedChange = { onConfigChange(config.copy(volumeGestureEnabled = it)) },
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        InteractionToggleRow(
                            title = localizedAppText(simplifiedChinese = "横向进度手势", english = "Horizontal seek swipe"),
                            summary = localizedAppText(
                                simplifiedChinese = "左右横向滑动快进 / 快退",
                                english = "Swipe left/right to seek",
                            ),
                            checked = config.seekGestureEnabled,
                            onCheckedChange = { onConfigChange(config.copy(seekGestureEnabled = it)) },
                            contentPadding = pad,
                        )
                    }
                }
            }

            // —— 第二组：overlay 顶栏显示项 ——
            SettingsSectionHeader(
                title = localizedAppText(simplifiedChinese = "overlay 显示", english = "Overlay display"),
            )
            SettingsGroup {
                entry { pad ->
                    InteractionToggleRow(
                        title = localizedAppText(simplifiedChinese = "缓冲速度", english = "Buffer speed"),
                        summary = localizedAppText(
                            simplifiedChinese = "在顶栏显示实时缓冲 / 下载速率",
                            english = "Show live buffering/download rate in the top bar",
                        ),
                        checked = config.showBufferSpeed,
                        onCheckedChange = { onConfigChange(config.copy(showBufferSpeed = it)) },
                        contentPadding = pad,
                    )
                }
                entry { pad ->
                    InteractionToggleRow(
                        title = localizedAppText(simplifiedChinese = "系统时间", english = "System time"),
                        summary = localizedAppText(
                            simplifiedChinese = "在顶栏显示当前时间",
                            english = "Show the current time in the top bar",
                        ),
                        checked = config.showSystemTime,
                        onCheckedChange = { onConfigChange(config.copy(showSystemTime = it)) },
                        contentPadding = pad,
                    )
                }
                if (isTouch) {
                    entry { pad ->
                        // 剩余电量为触摸独占：仅移动端有电量数据源，桌面/TV 不显示此项。
                        InteractionToggleRow(
                            title = localizedAppText(simplifiedChinese = "剩余电量", english = "Battery level"),
                            summary = localizedAppText(
                                simplifiedChinese = "在顶栏显示剩余电量百分比",
                                english = "Show battery percentage in the top bar",
                            ),
                            checked = config.showBattery,
                            onCheckedChange = { onConfigChange(config.copy(showBattery = it)) },
                            contentPadding = pad,
                        )
                    }
                }
                entry { pad ->
                    InteractionToggleRow(
                        title = localizedAppText(simplifiedChinese = "节目 Logo", english = "Title logo"),
                        summary = localizedAppText(
                            simplifiedChinese = "在顶栏显示节目标志",
                            english = "Show the title logo in the top bar",
                        ),
                        checked = config.showLogo,
                        onCheckedChange = { onConfigChange(config.copy(showLogo = it)) },
                        contentPadding = pad,
                    )
                }
                if (!isTouch) {
                    entry { pad ->
                        // 悬停预览为指针独占：触摸端没有「悬停」这一交互态（按下即拖动），
                        // 故该项只对有指针的端显示。时间提示不受此开关控制，恒显示。
                        InteractionToggleRow(
                            title = localizedAppText(
                                simplifiedChinese = "显示进度缩略图",
                                english = "Show seek preview thumbnails",
                            ),
                            summary = localizedAppText(
                                simplifiedChinese = "鼠标悬停进度条时，在时间上方显示该位置的画面预览（需服务器已生成预览图）",
                                english = "While hovering the progress bar, show a frame preview above the time " +
                                    "(requires server-generated previews)",
                            ),
                            checked = config.showSeekPreviewThumbnails,
                            onCheckedChange = { onConfigChange(config.copy(showSeekPreviewThumbnails = it)) },
                            contentPadding = pad,
                        )
                    }
                }
            }

            // —— 第三组：长按加速（触摸独占）——
            if (isTouch) {
                SettingsSectionHeader(
                    title = localizedAppText(simplifiedChinese = "长按加速", english = "Long-press speed-up"),
                )
                SettingsGroup {
                    entry { pad ->
                        InteractionToggleRow(
                            title = localizedAppText(simplifiedChinese = "长按加速", english = "Long-press to speed up"),
                            summary = localizedAppText(
                                simplifiedChinese = "长按画面临时加速播放",
                                english = "Press and hold to temporarily speed up playback",
                            ),
                            checked = config.longPressSpeedEnabled,
                            onCheckedChange = { onConfigChange(config.copy(longPressSpeedEnabled = it)) },
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        InteractionMultiplierRow(
                            multiplier = config.longPressSpeedMultiplier,
                            enabled = config.longPressSpeedEnabled,
                            onMultiplierChange = { onConfigChange(config.copy(longPressSpeedMultiplier = it)) },
                            contentPadding = pad,
                        )
                    }
                    entry { pad ->
                        InteractionToggleRow(
                            title = localizedAppText(simplifiedChinese = "长按滑动调速", english = "Slide to adjust rate"),
                            summary = localizedAppText(
                                simplifiedChinese = "长按时左右滑动实时调整倍率",
                                english = "Slide left/right while holding to adjust the rate",
                            ),
                            checked = config.longPressSlideAdjustEnabled,
                            onCheckedChange = { onConfigChange(config.copy(longPressSlideAdjustEnabled = it)) },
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
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge, color = titleColor)
            Text(text = summary, style = MaterialTheme.typography.bodySmall, color = summaryColor)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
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
                text = localizedAppText(simplifiedChinese = "加速倍率", english = "Speed-up rate"),
                style = MaterialTheme.typography.bodyLarge,
                color = labelColor,
            )
            Text(
                text = formatMultiplier(multiplier),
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
