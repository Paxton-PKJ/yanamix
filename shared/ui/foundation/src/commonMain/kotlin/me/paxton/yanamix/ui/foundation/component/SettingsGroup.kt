package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS

/**
 * 设置分组容器：把同一 [SectionHeader] 下的一组交互行装进一张抬升一层的圆角卡片，与页面画布分层。
 *
 * 视觉口径（全设置页统一）：
 * - 底色 `surfaceContainerHigh`：相对页面背景有明度差异，读作「抬升一层」。
 * - 圆角 `shapes.large`（12dp）+ [softShadow] 四向羽化柔光（替代原生 `shadowElevation`，见下方说明）。
 * - 水平外边距 [spacingM]（12dp）：使卡片左右边缘与 [SectionHeader] 文字起点对齐（标题也内缩 spacingM）。
 * - 竖直外边距 [spacingS]（8dp，上下对称）：与 SectionHeader 既有 `bottom=4` 叠加后，header→组 读作 12dp；
 *   组→下一 header 读作 8+12=20dp 的清晰分段。
 *
 * 分组内**不画分隔线**：相邻 entry 仅靠各自的内边距（默认 16/12）留白分隔（相邻两行文字间距 ≈24dp）。
 *
 * 两种用法，共用同一卡片外观：
 * 1. 条目列表模式：在 [content] 内多次调用 [SettingsGroupScope.entry]，由本容器统一下发内边距 token；
 *    行在自身 clickable **内部**应用该内边距，保证点击 / ripple 热区覆盖整行含内边距（不缩水）。
 *    复用行（YanamixSwitchRow 等）传 `containerColor = Color.Transparent` 抹平其自带 surface，
 *    避免与本容器双层叠加。
 * 2. 原生内容模式：[content] 内直接放任意 composable（不调用 [SettingsGroupScope.entry]），
 *    容器不代管内边距。用于 bespoke 面板（弹幕过滤器）与需要自管分隔线 / 动画的分组（外观毛玻璃滑块）。
 *
 * [color] 与 [shadowIntensity] 暴露为参数：供外观页毛玻璃预览态把底色与柔和阴影动画到 0
 * （露出下方整窗毛玻璃预览），其余场景用默认值即可。
 *
 * 阴影用 [softShadow]（平台原生真高斯柔光）替代原生 `shadowElevation`：`shadowElevation` 偏硬、偏下、扩散小，
 * 与本卡「柔和悬浮」诉求不符；故 `Surface` 的 `shadowElevation` 归零，改在其 modifier 上挂 [softShadow]。
 * 阴影基色取 `onSurface`（近黑中性、主题感知），存在感刻意偏弱（`peakAlpha = 0.12`，低于 softShadow
 * 默认 0.18），读作「几乎无感的微浮」；整体强度再由 [shadowIntensity] 控制（默认满强度；毛玻璃分组接
 * `sliderContainerAlpha` 一同淡出）。
 */
@Composable
fun SettingsGroup(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    shadowIntensity: Float = 1f,
    horizontalMargin: Dp = spacingM,
    verticalMargin: Dp = spacingS,
    entryPadding: PaddingValues = PaddingValues(horizontal = spacingL, vertical = spacingM),
    content: @Composable SettingsGroupScope.() -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    // 阴影圆角须与卡片 shape 一致。shapes.large 为 RoundedCornerShape(12dp)，其四角为 CornerSize；
    // 用固定 12dp（与主题 shapes.large 同源，见 YanamixShapes）传给 softShadow，保持轮廓吻合。
    val cornerRadius = SettingsGroupCornerRadius
    val shadowColor = MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = modifier
            .padding(horizontal = horizontalMargin, vertical = verticalMargin)
            .softShadow(
                cornerRadius = cornerRadius,
                color = shadowColor,
                // 存在感刻意弱于 softShadow 默认 0.18：设置项容器求「几乎无感的微浮」，
                // 过强的投影会与扁平设置行争夺注意力，故在调用点单独下调（不动原语默认值）。
                peakAlpha = 0.12f,
                intensity = shadowIntensity,
            ),
        shape = shape,
        color = color,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column {
            SettingsGroupScope(entryPadding).content()
        }
    }
}

// 卡片圆角（= 主题 shapes.large 的 12dp，见 YanamixShapes）。softShadow 圆角以此为准。
private val SettingsGroupCornerRadius: Dp = 12.dp

/**
 * [SettingsGroup] 内容作用域。[entryPadding] 为分组统一下发的行内边距（默认 16/12），
 * 原生内容模式亦可直接读取它以对齐条目列表模式的行高。
 */
class SettingsGroupScope internal constructor(
    val entryPadding: PaddingValues,
) {
    /**
     * 声明一个条目行。把分组的内边距 token（[contentPadding]，默认取分组的 [entryPadding]）**下发**给
     * [content]，由行自身在其 clickable 内部应用，保证点击 / ripple 热区覆盖整行。
     * 需要更紧 / 更松的行（如 About 的 label:value 信息行）可传自定义 [contentPadding] 覆盖默认值。
     */
    @Composable
    fun entry(
        contentPadding: PaddingValues = entryPadding,
        content: @Composable (PaddingValues) -> Unit,
    ) {
        content(contentPadding)
    }
}
