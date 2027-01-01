package me.paxton.yanamix.videoplayer.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key

/**
 * 播放页「全页锁定」的页面会话状态：唯一状态源，由 app-shell 以**页面会话**为界持有并下发给 [PlayerRoute]，
 * 播放器 UI 各层只读它。
 *
 * 生命周期口径（见 work record 的 Task L）：
 * - 原地换集与窗口/全屏切换**保留**锁态——它挂在页面会话上，不随媒体引用或 surface 变化重建；
 * - 完全退出播放页时复位，重进默认解锁。
 *
 * 因此**不得**以 `mediaRef` 之类的媒体身份作为 `remember` key 重建本对象：那样每次换集都会悄悄解锁。
 *
 * 为什么用 [Stable] 类而不是一个裸 Boolean：锁态需要跨 app-shell 与播放器子树共享**同一份可变状态**，
 * 用值传递的 Boolean 无法让两层读到彼此的变更；用一个稳定实例承载 `mutableStateOf` 才能让锁定立即传播、
 * 又不因传值改变触发无关子树重建。
 */
@Stable
class PlayerPageLockState {
    var isLocked: Boolean by mutableStateOf(false)
        private set

    /**
     * 解除按钮当前是否持有键盘焦点。由锁层 [PlayerPageLockOverlay] 经 `onFocusChanged` 更新。
     *
     * 为什么需要它：App 根的键门控（app-shell 的 `playerPageLockKeyGate`）必须判断 Enter/Space 是否应
     * **放行给真实的解除处理器**。若无条件放行激活键，锁定时底层节点一旦被 `requestFocus()` 抢回焦点，
     * Enter/Space 就会激活底层控件（穿透锁态）；只有把放行绑定到「解除按钮确实持有焦点」才安全。
     */
    var isUnlockFocused: Boolean by mutableStateOf(false)
        internal set

    /**
     * 锁定层解除按钮的当前可见性状态，由 [PlayerPageLockOverlay] 同步更新。
     * 供桌面端在锁定且播放中于解除按钮自动隐藏后同步隐藏鼠标光标。
     */
    var overlayVisibilityState: OverlayVisibilityState by mutableStateOf(OverlayVisibilityState.Visible)
        internal set

    /** 锁层挂载时登记的焦点请求器，供 [requestUnlockFocus] 把焦点拉回解除按钮。 */
    private var unlockFocusRequester: FocusRequester? = null

    /**
     * 锁层登记的内部**显现回调**：解除按钮可能因「鼠标静止自动隐藏」而不在组合树中，此刻直接
     * `requestFocus()` 无从附着。故 [requestUnlockFocus] 先调用它让锁层把按钮重新显现（置可见 + 复位
     * 自动隐藏倒计时 + 标记待聚焦），再由锁层在按钮重新组合后落到真正的 [FocusRequester]。
     */
    private var revealUnlock: (() -> Unit)? = null

    internal fun attachUnlockFocusRequester(
        requester: FocusRequester?,
        onReveal: (() -> Unit)? = null,
    ) {
        unlockFocusRequester = requester
        revealUnlock = onReveal
    }

    /**
     * 把键盘焦点请求回解除按钮。App 根键门控在锁定、焦点不在解除按钮时按 Tab 调用它，使「解除」这条
     * 唯一应用内退路始终可达。
     *
     * 自动隐藏后按钮不在组合树里，故先请锁层**显现**它（否则直接把焦点请求打在尚未附着的请求器上只会失败），
     * 再尽力即时请求一次焦点；真正落点在锁层按钮重新组合之后（锁层据显现回调置的「待聚焦」标记执行）。
     * 锁层未挂载时是 no-op；请求器尚未附着到焦点树时 Compose 会抛 [IllegalStateException]，此处按
     * 「当前没有可聚焦的解除按钮」处理（保持锁定，不冒泡异常）——显现后由锁层补上聚焦。
     */
    fun requestUnlockFocus() {
        revealUnlock?.invoke()
        val requester = unlockFocusRequester ?: return
        try {
            requester.requestFocus()
        } catch (_: IllegalStateException) {
            // 焦点树里暂时没有该节点（锁层尚未完成首次组合 / 按钮刚被显现尚未重组）：忽略，
            // 显现回调已置「待聚焦」，锁层会在按钮组合后补上。页面仍处于锁定态。
        }
    }

    /** 进入锁定。调用方负责先完成锁定前置（取消在途截图、抑制 native 统计），见 PlayerPageLockController。 */
    fun lock() {
        isLocked = true
    }

    /** 解除锁定。同时清掉焦点与可见性标记：解锁后锁层随之卸载，避免读到过期状态。 */
    fun unlock() {
        isLocked = false
        isUnlockFocused = false
        overlayVisibilityState = OverlayVisibilityState.Visible
    }
}

/**
 * 锁定态下触发「解除」的激活键：主键盘 Enter、小键盘 Enter、空格、以及 Android TV 遥控器确认键（DirectionCenter）。
 *
 * 抽成共享判定而不是在两个模块各写一遍：app-shell 的根键门控据此放行/消费，video-player-ui 的锁层据此
 * 成对消费并解除。两处必须对「哪些键算激活」保持同一定义，否则会出现「门控放行了锁层不认」的透传缺口。
 */
fun isPageLockActivationKey(key: Key): Boolean =
    key == Key.Enter || key == Key.NumPadEnter || key == Key.Spacebar || key == Key.DirectionCenter
