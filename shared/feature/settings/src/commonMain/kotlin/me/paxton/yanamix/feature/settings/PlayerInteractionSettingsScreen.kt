package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import me.paxton.yanamix.data.player.PlayerInteractionConfig
import me.paxton.yanamix.ui.adaptive.InputProfile
import me.paxton.yanamix.ui.adaptive.LocalInputProfile
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        // 标题与返回按钮之间的间隙缩小一半（本次需求④）：标题竖直内边距 12dp 减半为 6dp。
        // 仅改子页自身标题内边距，不动共享的 pageBackAvoidanceTop（其影响所有 PageBackAction 页面）。
        Text(
            text = localizedAppText(simplifiedChinese = "交互与界面选项", english = "Interaction & interface"),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )

        // —— 第一组：滑动手势（触摸独占）——
        if (isTouch) {
            InteractionSectionHeader(
                localizedAppText(simplifiedChinese = "滑动手势", english = "Swipe gestures"),
            )
            InteractionToggleRow(
                title = localizedAppText(simplifiedChinese = "左侧亮度手势", english = "Left-side brightness swipe"),
                summary = localizedAppText(
                    simplifiedChinese = "在画面左半区上下滑动调节亮度",
                    english = "Swipe up/down on the left half to adjust brightness",
                ),
                checked = config.brightnessGestureEnabled,
                onCheckedChange = { onConfigChange(config.copy(brightnessGestureEnabled = it)) },
            )
            InteractionToggleRow(
                title = localizedAppText(simplifiedChinese = "右侧音量手势", english = "Right-side volume swipe"),
                summary = localizedAppText(
                    simplifiedChinese = "在画面右半区上下滑动调节音量",
                    english = "Swipe up/down on the right half to adjust volume",
                ),
                checked = config.volumeGestureEnabled,
                onCheckedChange = { onConfigChange(config.copy(volumeGestureEnabled = it)) },
            )
            InteractionToggleRow(
                title = localizedAppText(simplifiedChinese = "横向进度手势", english = "Horizontal seek swipe"),
                summary = localizedAppText(
                    simplifiedChinese = "左右横向滑动快进 / 快退",
                    english = "Swipe left/right to seek",
                ),
                checked = config.seekGestureEnabled,
                onCheckedChange = { onConfigChange(config.copy(seekGestureEnabled = it)) },
            )
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
        }

        // —— 第二组：overlay 顶栏显示项 ——
        InteractionSectionHeader(
            localizedAppText(simplifiedChinese = "overlay 显示", english = "Overlay display"),
        )
        InteractionToggleRow(
            title = localizedAppText(simplifiedChinese = "缓冲速度", english = "Buffer speed"),
            summary = localizedAppText(
                simplifiedChinese = "在顶栏显示实时缓冲 / 下载速率",
                english = "Show live buffering/download rate in the top bar",
            ),
            checked = config.showBufferSpeed,
            onCheckedChange = { onConfigChange(config.copy(showBufferSpeed = it)) },
        )
        InteractionToggleRow(
            title = localizedAppText(simplifiedChinese = "系统时间", english = "System time"),
            summary = localizedAppText(
                simplifiedChinese = "在顶栏显示当前时间",
                english = "Show the current time in the top bar",
            ),
            checked = config.showSystemTime,
            onCheckedChange = { onConfigChange(config.copy(showSystemTime = it)) },
        )
        if (isTouch) {
            // 剩余电量为触摸独占：仅移动端有电量数据源，桌面/TV 不显示此项。
            InteractionToggleRow(
                title = localizedAppText(simplifiedChinese = "剩余电量", english = "Battery level"),
                summary = localizedAppText(
                    simplifiedChinese = "在顶栏显示剩余电量百分比",
                    english = "Show battery percentage in the top bar",
                ),
                checked = config.showBattery,
                onCheckedChange = { onConfigChange(config.copy(showBattery = it)) },
            )
        }
        InteractionToggleRow(
            title = localizedAppText(simplifiedChinese = "节目 Logo", english = "Title logo"),
            summary = localizedAppText(
                simplifiedChinese = "在顶栏显示节目标志",
                english = "Show the title logo in the top bar",
            ),
            checked = config.showLogo,
            onCheckedChange = { onConfigChange(config.copy(showLogo = it)) },
        )

        // —— 第三组：长按加速（触摸独占）——
        if (isTouch) {
            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
            InteractionSectionHeader(
                localizedAppText(simplifiedChinese = "长按加速", english = "Long-press speed-up"),
            )
            InteractionToggleRow(
                title = localizedAppText(simplifiedChinese = "长按加速", english = "Long-press to speed up"),
                summary = localizedAppText(
                    simplifiedChinese = "长按画面临时加速播放",
                    english = "Press and hold to temporarily speed up playback",
                ),
                checked = config.longPressSpeedEnabled,
                onCheckedChange = { onConfigChange(config.copy(longPressSpeedEnabled = it)) },
            )
            InteractionMultiplierRow(
                multiplier = config.longPressSpeedMultiplier,
                enabled = config.longPressSpeedEnabled,
                onMultiplierChange = { onConfigChange(config.copy(longPressSpeedMultiplier = it)) },
            )
            InteractionToggleRow(
                title = localizedAppText(simplifiedChinese = "长按滑动调速", english = "Slide to adjust rate"),
                summary = localizedAppText(
                    simplifiedChinese = "长按时左右滑动实时调整倍率",
                    english = "Slide left/right while holding to adjust the rate",
                ),
                checked = config.longPressSlideAdjustEnabled,
                onCheckedChange = { onConfigChange(config.copy(longPressSlideAdjustEnabled = it)) },
                enabled = config.longPressSpeedEnabled,
            )
        }
    }
}

@Composable
private fun InteractionSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun InteractionToggleRow(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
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
            .padding(horizontal = 16.dp, vertical = 12.dp),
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
            .padding(horizontal = 16.dp, vertical = 8.dp),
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

/** 倍率显示：整数档显示为「Nx」，半档显示为「N.5x」（区域无关，避免 String.format 的地区化小数点）。 */
private fun formatMultiplier(value: Float): String {
    val tenths = (value * 10f).roundToInt()
    val whole = tenths / 10
    val frac = tenths % 10
    return if (frac == 0) "${whole}x" else "$whole.${frac}x"
}
