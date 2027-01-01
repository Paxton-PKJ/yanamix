package me.paxton.yanamix.videoplayer.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import me.paxton.yanamix.ui.foundation.theme.spacingL
import kotlinx.coroutines.delay
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 全页锁定时叠加在播放页上的**唯一**应用内操作层：一块吞掉指针事件的全屏透明遮罩 + 一颗「解除」按钮。
 *
 * 遮罩为什么必须吞指针：锁定后页面所有常规控件/手势/Popup 都已不组合，但视频 surface 与宿主仍在其下；
 * 遮罩把一切点击/双击/拖动吞掉，保证「锁定后唯一应用操作就是解除」不依赖「下面恰好没有响应者」这一脆弱前提。
 * 它**始终保留**，不随解除按钮的自动隐藏而消失——隐藏不等于解锁，也绝不放行底层。
 *
 * 解除按钮与锁定按钮是**同一颗按钮的两态**：同一 [PlayerSideActionColumn]（上槽）、同一 48dp 圆角矩形、
 * 同一半透明底衬，只有图标（[Icons.Filled.LockOpen]）与语义标签（「解除锁定 / Unlock」）不同；下槽用等高
 * [androidx.compose.foundation.layout.Spacer] 保位，使它精确落在锁定按钮原来的矩形上，不因少一颗截图按钮而位移。
 * 外观与高亮由 [PlayerSideActionButton] 的显式圆角矩形 shape 决定（不再是 Material3 默认圆形 IconButton 的圆高亮）。
 *
 * 自动隐藏（与常规控件同一节奏，复用 [OverlayAutoHideDelay] / [OverlayFadeDuration]）：入锁先可见，鼠标静止
 * 3 秒后淡出、再 300ms 后隐藏。任何真实指针活动（移动/进入/按下）立即唤醒并复位倒计时；鼠标静止即便停在按钮
 * 上也照样隐藏。隐藏时按钮**不组合**（不留隐形点击热点）：隐藏态下的首个点击/触摸只会把它唤醒，不会同次解除、
 * 播放或 seek；唤醒后下一次点击才正常解除。根上的活动观察器**只观察、不消费**，因此可见按钮的正常点击不被提前吞掉。
 *
 * 为什么按钮要主动请求焦点、以及退路：锁定时整棵常规控件子树已卸载，键盘焦点会落到无处可去；不主动聚焦则
 * Tab/Enter 这条唯一的应用内解除路径起步就被卡住。聚焦状态写回 [lockState]（`isUnlockFocused`），供 App 根键
 * 门控判断是否把 Enter/Space 放行给**这颗**按钮。自动隐藏后按钮不组合，[PlayerPageLockState.requestUnlockFocus]
 * 会先经锁层登记的**显现回调**把按钮带回来（并标记待聚焦），锁层在按钮重新组合后落焦点——故自动隐藏不会让
 * 「按 Tab 找回解除」这条退路失效。
 */
@Composable
fun PlayerPageLockOverlay(
    onUnlock: () -> Unit,
    lockState: PlayerPageLockState,
    modifier: Modifier = Modifier,
    hideCursorWhenHidden: Boolean = false,
    onVisibilityStateChange: ((OverlayVisibilityState) -> Unit)? = null,
) {
    val unlockLabel = appStringResource(AppStrings.player_unlock)
    val focusRequester = remember { FocusRequester() }
    // 自动隐藏时解除按钮会卸载；若整棵树无聚焦节点，Compose 的 FocusOwner 不会把 DirectionCenter 等
    // 非焦点遍历按键派发到根节点的 onPreviewKeyEvent。隐藏时把焦点暂驻在始终挂载的透明遮罩上，
    // 保证所有遥控器/键盘事件在隐藏态下仍经过 App 根键门控（playerPageLockKeyGate）。
    val backdropFocusRequester = remember { FocusRequester() }

    // 可见性状态机：入锁先可见；静止 3 秒 → 淡出 300ms → 隐藏。任何真实指针活动经 interactionVersion 复位。
    var visibility by remember { mutableStateOf(OverlayVisibilityState.Visible) }
    var interactionVersion by remember { mutableIntStateOf(0) }
    // 键盘退路请求焦点时置位：等解除按钮重新组合后再落焦点（自动隐藏态下按钮此前不在组合树中）。
    var pendingFocus by remember { mutableStateOf(false) }
    // 成对消费的激活键：仅在解除按钮已聚焦时观测到 KeyDown 才记录，KeyUp 匹配时解除。
    // 这样隐藏态/失焦态下的首次唤醒按键即便在 KeyUp 到达前已完成聚焦，也不会在同一按压松开时误解除。
    var armedActivationKey by remember { mutableStateOf<Key?>(null) }

    LaunchedEffect(interactionVersion) {
        visibility = OverlayVisibilityState.Visible
        delay(OverlayAutoHideDelay)
        visibility = OverlayVisibilityState.FadingOut
        delay(OverlayFadeDuration)
        if (visibility == OverlayVisibilityState.FadingOut) {
            visibility = OverlayVisibilityState.Hidden
        }
    }

    // 隐藏时按钮不组合，焦点自然不在它上面：显式清掉标记，使 App 根键门控在隐藏态消费 Enter/Space（不穿透、
    // 也不误解锁），而不是读到已卸载按钮的过期焦点。同时把可见性同步回 lockState 与回调，供桌面端同步隐藏光标。
    LaunchedEffect(visibility, lockState, onVisibilityStateChange) {
        lockState.overlayVisibilityState = visibility
        onVisibilityStateChange?.invoke(visibility)
        if (visibility == OverlayVisibilityState.Hidden) {
            lockState.isUnlockFocused = false
            armedActivationKey = null
            try {
                backdropFocusRequester.requestFocus()
            } catch (_: IllegalStateException) {
                // 遮罩尚未附着到焦点树时忽略；后续重组或焦点请求仍保持锁定态。
            }
        }
    }
    DisposableEffect(lockState, onVisibilityStateChange) {
        onDispose {
            lockState.overlayVisibilityState = OverlayVisibilityState.Visible
            onVisibilityStateChange?.invoke(OverlayVisibilityState.Visible)
        }
    }

    val targetAlpha = when (visibility) {
        OverlayVisibilityState.Visible -> 1f
        OverlayVisibilityState.FadingOut, OverlayVisibilityState.Hidden -> 0f
    }
    val unlockAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = OverlayFadeDuration.inWholeMilliseconds.toInt()),
        label = "unlockAlpha",
    )

    // 登记焦点请求器 + 显现回调：根门控按 Tab 时经 lockState.requestUnlockFocus() 先请这里把按钮带回来
    // （置可见 + 复位倒计时 + 标记待聚焦），再由下方 effect 在重组后落焦点。卸载时清掉登记与焦点标记。
    DisposableEffect(lockState, focusRequester) {
        lockState.attachUnlockFocusRequester(focusRequester) {
            visibility = OverlayVisibilityState.Visible
            interactionVersion++
            pendingFocus = true
        }
        onDispose {
            lockState.attachUnlockFocusRequester(null)
            lockState.isUnlockFocused = false
        }
    }

    // 按钮重新组合后落焦点。keyed on visibility：隐藏→显现使 effect 在按钮已组合后重启；pendingFocus 变化
    // 亦触发（例如按钮本就在组合中、仅被抢走焦点时）。
    LaunchedEffect(visibility, pendingFocus) {
        if (pendingFocus && visibility != OverlayVisibilityState.Hidden) {
            focusRequester.requestFocus()
            pendingFocus = false
        }
    }

    // 入锁即把焦点交给解除按钮，让 Enter/Tab 起步可用（与既有行为一致）。走与 Tab 相同的「先显现再聚焦」路径。
    LaunchedEffect(Unit) { lockState.requestUnlockFocus() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .desktopCursorHidden(hideCursorWhenHidden && visibility == OverlayVisibilityState.Hidden)
            // 活动观察器：只观察、不消费，保证可见按钮的正常点击不被提前吞掉。哪些指针事件算「真实活动」的
            // 判据与坑见下方 event 处理处。
            .pointerInput(Unit) {
                // 上一事件看到的指针位置：用来识别「按钮被自己隐藏移除时 Compose 补发的合成重派发」。
                // 后者是一次**位置未变**的纯 Move（指针其实没动）；任何真实移动——哪怕测试注入的传送式 moveTo——
                // 都会让位置相对上一事件改变。故不能只看单次事件内的 positionChanged（传送式 moveTo 的
                // previousPosition 恒等于 position，会连同真实移动一起漏掉）。
                var lastPointerPosition: Offset? = null
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val position = event.changes.firstOrNull()?.position
                        // 合成重派发 = 位置与上一事件相同的纯 Move。为何要滤掉它：解除按钮因自动隐藏被移除时，
                        // 指针下的悬停目标改变，Compose 会向本根补发这样一条 Move（类型非 Exit）——若照单全收，
                        // 按钮会在刚隐藏的同一刻被自己移除诱发的合成事件唤醒，「鼠标停在按钮上」永远隐藏不掉
                        // （T8 实测退化为此）。Enter/Press/Release/Scroll 即便位置未变也照常算活动（首次移入、
                        // 隐藏态首击都要能唤醒）。
                        val syntheticReplay = event.type == PointerEventType.Move &&
                            position != null && position == lastPointerPosition
                        val genuineActivity = event.changes.isNotEmpty() &&
                            event.type != PointerEventType.Exit &&
                            !syntheticReplay
                        if (position != null) lastPointerPosition = position
                        if (genuineActivity) {
                            visibility = OverlayVisibilityState.Visible
                            interactionVersion++
                        }
                    }
                }
            },
    ) {
        // 透明遮罩：始终保留，消费一切指针变化（含隐藏后与显示时按钮之外区域）。即便下方将来出现其它响应者，
        // 锁定态也不放行任何一次点击/拖动。同时作为自动隐藏期间的焦点宿主，确保遥控器按键仍能触发根键门控。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(backdropFocusRequester)
                .focusable(enabled = visibility == OverlayVisibilityState.Hidden)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { change -> change.consume() }
                        }
                    }
                },
        )
        // 隐藏态不组合按钮（非隐形热点）；由上方观察器唤醒后重新组合。
        if (visibility != OverlayVisibilityState.Hidden) {
            PlayerSideActionColumn(
                top = PlayerSideAction(
                    icon = Icons.Filled.LockOpen,
                    label = unlockLabel,
                    onClick = onUnlock,
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .onFocusChanged {
                            lockState.isUnlockFocused = it.isFocused
                            if (!it.isFocused) {
                                armedActivationKey = null
                            }
                        }
                        // 激活键**成对消费**：仅在解除按钮已聚焦时观测到匹配的 KeyDown 后，KeyUp 才真正解除。
                        // 若在 KeyDown 就解除，锁层会在同一按键的 KeyUp 到达前卸载，KeyUp 便落到底层节点；
                        // 若不校验匹配 KeyDown，隐藏态/失焦态的首次唤醒按压在聚焦后的 KeyUp 就会同次误解除。
                        // Down/Up 都消费，杜绝穿透；解锁只发生一次（KeyUp）。
                        // 带 Alt 时不算激活：Alt+Space 之类的系统组合不解除（App 根门控也会先把它拦下）。
                        .onPreviewKeyEvent { event ->
                            if (!event.isAltPressed && isPageLockActivationKey(event.key)) {
                                when (event.type) {
                                    KeyEventType.KeyDown -> armedActivationKey = event.key
                                    KeyEventType.KeyUp -> {
                                        if (armedActivationKey == event.key) {
                                            armedActivationKey = null
                                            onUnlock()
                                        }
                                    }
                                }
                                true
                            } else {
                                false
                            }
                        },
                ),
                bottom = null,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = spacingL),
                alpha = unlockAlpha,
            )
        }
    }
}
