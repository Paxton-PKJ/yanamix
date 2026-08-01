package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * 设置页分组容器：把同一 SectionHeader 下的交互行装进一个抬升一层的圆角卡片。
 *
 * 视觉口径（与外观/子页一致口径）：
 * - 底色 `surfaceContainerHigh`：相对页面背景有明度差异，读作「抬升一层」。
 * - 圆角 `shapes.large`（12dp）。
 * - `shadowElevation = 1dp` 淡投影：桌面 DWM 读得出，Android 主要靠底色，不喧宾夺主。
 *
 * 行在容器内应**扁平**：调用方应让行不再各自带底色/圆角（如给 YanamixSelectionRow 等
 * 传 `Color.Transparent`），由本容器统一提供底色+圆角+投影，避免双层 surface 叠加。
 * 行间分隔线由调用方在 content 内自行插入（水平内缩 `spacingM` 对齐标题文字起）。
 */
@Composable
fun SettingsGroupContainer(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    shadowElevation: Float = 1f,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = color,
        tonalElevation = 0.dp,
        shadowElevation = shadowElevation.dp,
    ) {
        Column(modifier = Modifier.padding(contentPadding)) {
            content()
        }
    }
}
