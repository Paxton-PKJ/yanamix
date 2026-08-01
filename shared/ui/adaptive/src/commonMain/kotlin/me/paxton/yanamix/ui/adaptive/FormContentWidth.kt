package me.paxton.yanamix.ui.adaptive

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 表单 / 设置类单列页面的内容最大宽度。
 *
 * 必须有此上限的原因：超宽窗口下，设置行若 `fillMaxWidth` 铺满，标题会贴左、尾随控件贴右，
 * 视线跨度过大、扫描与点击成本升高，而多出的横向空白并不承载更多信息。
 * 本 token 只限制内容列宽度，不截断标签、摘要或任何合法文案；窄于上限时仍占满可用宽度。
 *
 * 取值依据：桌面设置页常见可读列宽约 560–720dp（Windows Settings / Material form 量级）；
 * 取 720dp 作为上限，在 Expanded 宽窗下留出两侧边距，Compact / 中等宽度仍自然全宽。
 */
val FormContentMaxWidth = 720.dp

/**
 * 在可用宽度内铺满，但不超过 [FormContentMaxWidth]。
 * 与水平居中的父容器（如 [FormContentHost]）配合，使宽窗下内容列居中。
 *
 * 顺序必须是 `widthIn(max).fillMaxWidth()`：先由 `widthIn` 把约束的 `maxWidth` 压到上限，
 * 再由 `fillMaxWidth` 把 `minWidth` 对齐到该 `maxWidth`，得到 `min == max` 的确定宽度。
 * 若写成 `fillMaxWidth().widthIn(max)`，`fillMaxWidth` 会先把 `minWidth` 设为满宽，
 * 随后 `widthIn` 只降 `maxWidth` 不降 `minWidth`，造成 `minWidth(满宽) > maxWidth(上限)` 的冲突约束，
 * Compose 的 `constrainWidth` 让 `minWidth` 赢，内容仍为满宽，限宽与居中都不会生效。
 */
fun Modifier.formContentWidth(): Modifier =
    widthIn(max = FormContentMaxWidth).fillMaxWidth()

/**
 * 全尺寸宿主：将子内容水平居中锚定在顶部。
 * 子节点（滚动 [androidx.compose.foundation.layout.Column] / LazyColumn 等）应再套 [formContentWidth]。
 */
@Composable
fun FormContentHost(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
        content = content,
    )
}
