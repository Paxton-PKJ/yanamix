package me.paxton.yanamix.appshell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.videoplayer.ui.isPageLockActivationKey

/**
 * 播放页「全页锁定」时 app-shell 外层 chrome 的可见性策略与客户区几何。
 *
 * 需求口径：锁定后全页只剩播放画面与**唯一的**解除按钮（解除按钮由播放覆盖层自己提供）。因此壳层负责的
 * 一切应用外观——导航骨架（侧边栏 / 底部栏 / 竖屏抽屉）、桌面窗口标题栏及其让位空白、snackbar、窗口态返回
 * 浮层、login / sync 等应用弹窗——在锁定期间一律不呈现，且**不为其预留任何空间**（[contentTopInset] 归零）。
 *
 * 这只是「呈现」的门控：底层的业务状态收集（同步队列、登录、服务器列表等）照常运行，锁定不解绑任何业务。
 *
 * 抽成纯策略而非散落在 App.kt 里的 `!locked &&`：这几条可见性与客户区几何是同一条产品承诺的多个出口，
 * 集中一处才可能被单测逐条守住，也避免将来新增 chrome 时漏掉锁定分支。真正的布局由
 * [PlayerOverlayChromeLayout] 消费本策略，故几何也可离屏测。
 */
internal data class PlayerPageShellChrome(
    val navigation: Boolean,
    val windowTitleBar: Boolean,
    val snackbar: Boolean,
    val pageBackButton: Boolean,
    val appDialog: Boolean,
    /**
     * 传给导航壳的顶部内嵌（桌面＝自定义标题栏高度）。锁定时归零：标题栏已隐藏，再留这段内嵌就是一条
     * 悬在画面之上的空带，违背「锁定铺满客户区」。
     */
    val contentTopInset: Dp,
)

internal fun playerPageShellChrome(
    locked: Boolean,
    fullscreenActive: Boolean,
    hasActiveTab: Boolean,
    windowContentTopPadding: Dp,
): PlayerPageShellChrome = PlayerPageShellChrome(
    // 导航骨架：有活动标签、非全屏、且未锁定时才呈现（全屏已隐藏，锁定额外隐藏）。
    navigation = hasActiveTab && !fullscreenActive && !locked,
    // 桌面自定义标题栏：全屏已隐藏，锁定额外隐藏（含标题栏让位的那段空白）。
    windowTitleBar = !fullscreenActive && !locked,
    // snackbar / 应用弹窗（login、sync sheet 等入参）/ 窗口态返回浮层：锁定即不呈现。
    snackbar = !locked,
    pageBackButton = !fullscreenActive && !locked,
    appDialog = !locked,
    // 锁定不留标题栏让位；解锁还原。全屏既有行为不变（由导航壳自身在隐藏导航时归零）。
    contentTopInset = if (locked) 0.dp else windowContentTopPadding,
)

/**
 * 播放覆盖层的**客户区布局宿主**：App.kt 实际用它包裹 PlayerRoute 与窗口态返回浮层，是「锁定/全屏时铺满
 * 客户区、解锁恢复让位」这条几何契约的唯一实现处。
 *
 * 抽成生产组件（而非内联在 App.kt 的 Modifier 链里）是为了让几何可离屏验证：锁定时内容必须从客户区
 * (0,0) 开始，不留标题栏 / 返回 / 导航的让位；解锁时恢复 [contentPadding] 与 [backAvoidanceTop]。
 *
 * 它只改**修饰符取值**，不切换调用结构——PlayerRoute 始终是 [content] 槽里的同一组合位置，故锁定/全屏
 * 切换不会重建播放器与 surface 绑定。
 */
@Composable
internal fun PlayerOverlayChromeLayout(
    locked: Boolean,
    fullscreenActive: Boolean,
    contentPadding: PaddingValues,
    backAvoidanceTop: Dp,
    pageColor: Color,
    playerContentPresent: Boolean,
    modifier: Modifier = Modifier,
    overlay: @Composable BoxScope.() -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .then(
                playerOverlayContainerColor(
                    fullscreenActive = fullscreenActive,
                    playerContentPresent = playerContentPresent,
                    pageColor = pageColor,
                )?.let { color -> Modifier.background(color) } ?: Modifier,
            ),
    ) {
        // 锁定时不预留任何应用 chrome 空间（铺满客户区）；解锁恢复内容区 padding 与窗口态返回避让。
        val reserveChrome = !locked
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (reserveChrome) Modifier.padding(contentPadding) else Modifier)
                .then(
                    if (reserveChrome && !fullscreenActive) Modifier.padding(top = backAvoidanceTop) else Modifier,
                ),
        ) {
            content()
        }
        overlay()
    }
}

/**
 * 播放页锁定期间的**应用键门控**：挂在 App 根（App.kt 的最外层 Box）。
 *
 * 锁定后页面只剩视频与解除按钮，任何普通应用键都不应再穿透到底层页面或全局快捷键（F5 / 字母 / 方向键……）。
 * 放行规则（其余一律消费）：
 * - **Alt+F4**：唯一放行的组合——明确的 OS 窗口操作，交给系统（DefWindowProc 关窗）。**不放行 Alt+普通
 *   应用键**（Alt+Space / Alt+E …… 既非解除也不是窗口操作，必须消费，不能因为它带 Alt 就整类放行）。
 * - **Enter / Space / NumpadEnter（无 Alt）**：仅在**解除按钮确实持有焦点**时放行，交给锁层里真实的解除
 *   处理器（锁层会在 preview 阶段成对消费并解除）。若焦点被底层 `requestFocus()` 抢走，则消费而不放行，
 *   避免这些键激活底层控件——这正是「放行必须绑定真实 unlock 焦点」的原因。
 *
 * Tab / Shift+Tab 也在消费之列：锁定后底部内容已不组合、唯一可聚焦节点就是解除按钮。消费 Tab 不使其越层，
 * 并在焦点已被抢走时把焦点**请求回**解除按钮（[onRequestUnlockFocus]），保证唯一的键盘退路始终可达。
 *
 * 为什么要传 `unlockFocused` 给门控而不是无条件放行激活键：键事件先派发给焦点节点、再从该节点向上冒泡。
 * 只在根上做 preview 才能无条件截住任何焦点路径；而「Enter/Space 是否放行」必须看**此刻**焦点是否真在
 * 解除按钮上，否则底层一旦抢到焦点就会被这两个键激活。[unlockFocused] 用惰性求值读实时状态，避免焦点
 * 变化触发 App 整棵重组。
 *
 * 为什么必须在 App 根而不是锁层内部：键事件只在焦点位于锁层子树内时才经过锁层；焦点落在底层节点时事件
 * 根本不经过锁层，只有根上的 preview 阶段才能截住。
 */
@Composable
internal fun Modifier.playerPageLockKeyGate(
    locked: Boolean,
    unlockFocused: () -> Boolean,
    onRequestUnlockFocus: () -> Unit,
): Modifier {
    // 记录在解锁按钮未聚焦时用于唤醒的按键：同一次按压持续被消费到对应 KeyUp，
    // 避免按钮恢复焦点后长按/自动重复产生的 KeyDown 被放行到锁层并在松手时同次误解锁。
    val suppressedWakeKeys = remember(locked) { mutableSetOf<Key>() }
    return if (!locked) {
        this
    } else {
        this.onPreviewKeyEvent { event ->
            when {
                // 明确的 OS 窗口组合：Alt+F4 放行给系统，应用不消费。
                event.isAltPressed && event.key == Key.F4 -> false
                // 正在进行中的唤醒按压：持续消费焦点恢复后的重复 KeyDown，直到对应 KeyUp 才解除抑制。
                event.key in suppressedWakeKeys -> {
                    if (event.type == KeyEventType.KeyUp) {
                        suppressedWakeKeys.remove(event.key)
                    } else if (event.type == KeyEventType.KeyDown && !event.isAltPressed && !unlockFocused()) {
                        onRequestUnlockFocus()
                    }
                    true
                }
                // 解除按钮已聚焦：把激活键（含 TV 遥控器确认键 DirectionCenter）放行给真实的解除处理器
                // （锁层在观测到匹配 KeyDown 后于 KeyUp 成对消费并解除），且不带 Alt。
                !event.isAltPressed && unlockFocused() && isPageLockActivationKey(event.key) -> false
                // 焦点被底层抢走或自动隐藏时按 Tab：请求回解除按钮并消费本次 Tab（焦点不越层）。
                event.key == Key.Tab -> {
                    onRequestUnlockFocus()
                    true
                }
                // 解除按钮未聚焦（自动隐藏后未组合或焦点被底层抢走）：按激活键或 D-pad 方向键唤醒并聚焦
                // 解除按钮，同时消费本次按压直到对应 KeyUp（含焦点恢复后的重复 KeyDown），不误解除也不穿透到底层。
                !event.isAltPressed && !unlockFocused() && isPageLockWakeKey(event.key) -> {
                    if (event.type == KeyEventType.KeyDown) {
                        suppressedWakeKeys.add(event.key)
                        onRequestUnlockFocus()
                    }
                    true
                }
                // 其余一律消费：所有 Alt+普通应用键、F5、已聚焦时的方向键、字母……
                else -> true
            }
        }
    }
}

private fun isPageLockWakeKey(key: Key): Boolean =
    isPageLockActivationKey(key) ||
        key == Key.DirectionUp ||
        key == Key.DirectionDown ||
        key == Key.DirectionLeft ||
        key == Key.DirectionRight
