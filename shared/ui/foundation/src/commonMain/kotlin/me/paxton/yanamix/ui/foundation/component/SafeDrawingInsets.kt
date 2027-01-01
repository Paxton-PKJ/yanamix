package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * 测试覆写槽位：默认 null，生产环境始终读取平台真实
 * `WindowInsets.statusBars.union(WindowInsets.navigationBars).union(WindowInsets.displayCutout)`。
 * 仅在桌面渲染测试中注入模拟的移动端系统栏与刘海挖孔 insets。
 */
internal val LocalSafeDrawingInsetsOverride = staticCompositionLocalOf<WindowInsets?> { null }

/**
 * 统一的安全绘制区域 insets：合并状态栏、导航栏与刘海挖孔（display cutout）。
 *
 * 使用 `union` 取各边最大值，避免顶部刘海与状态栏重叠时发生双重内边距；不包含 IME，
 * 防止软键盘弹出挤压导航抽屉或侧滑面板项。在桌面端与 Android TV 上三项 insets 均为 0，
 * 自动折叠为零内边距。
 */
@Composable
fun yanamixSafeDrawingInsets(): WindowInsets =
    LocalSafeDrawingInsetsOverride.current
        ?: WindowInsets.statusBars
            .union(WindowInsets.navigationBars)
            .union(WindowInsets.displayCutout)

/**
 * 为导航覆盖层与悬浮控件叠加安全绘制区域内边距（状态栏 + 导航栏 + 刘海挖孔）。
 *
 * [sides] 为 null 时应用四边；传入 [WindowInsetsSides] 时仅应用指定方向（例如悬浮顶栏
 * 仅需 Top + Horizontal 或 Top + Start）。仅作用于内容内边距，不影响外层 Surface 的
 * 铺满边界与毛玻璃/抬升质感。
 */
@Composable
fun Modifier.yanamixSafeDrawingPadding(
    sides: WindowInsetsSides? = null,
): Modifier {
    val insets = yanamixSafeDrawingInsets()
    val effectiveInsets = if (sides != null) insets.only(sides) else insets
    return windowInsetsPadding(effectiveInsets)
}

/**
 * 返回顶部安全绘制内边距（状态栏与顶部刘海挖孔的较大值），用于计算悬浮顶栏避让高度。
 */
@Composable
fun yanamixSafeDrawingTopInset(): Dp =
    yanamixSafeDrawingInsets()
        .only(WindowInsetsSides.Top)
        .asPaddingValues()
        .calculateTopPadding()
