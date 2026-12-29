package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Composable
import me.paxton.yanamix.videoplayer.api.PlayerPosition

/**
 * 「读播放位置」的独立组合作用域。
 *
 * 背景：`VideoPlayerUi` 原先在组合期直接读 `position` 状态（形如
 * `PlatformPlayerSurfaceContent(position = position, …)`），把读点挂在播放器那一层。位置值变化可使读取它的
 * 父作用域失效；兄弟叶子的跳过取决于各自参数 / 编译器。本函数仅移动该读点归属，不证明实际渲染或收益。
 * 位置事件的到达频率由后端决定，本文件不对其作断言。
 *
 * 本函数把这次读取收进一个**独立的可重启组合作用域**：读取发生在函数体内部，本读点订阅归属本 scope；
 * 其他独立读取者不受影响。调用方（父作用域）只转发一个稳定的 provider 引用，因此不再随位置事件重跑。
 *
 * 有意为之的约束：
 * - **非 inline**：inline 会把读取重新内联回调用方作用域，本函数的隔离作用随即失效。
 * - **不把位置交回父作用域**：位置只能经 [content] 向下传给真正需要它的子树。一旦作为返回值交回，
 *   父作用域的组合代码就再次持有该值，隔离被绕过。
 * - 只承载播放位置这一个字段；将来需要别的字段时按同一形状再加一个独立 scope，不把本函数扩成
 *   通用状态模型（那会把「谁订阅了什么」重新变成不可读的公共契约）。
 */
@Composable
internal fun PlayerPositionReadScope(
    positionProvider: () -> PlayerPosition,
    content: @Composable (PlayerPosition) -> Unit,
) {
    content(positionProvider())
}
