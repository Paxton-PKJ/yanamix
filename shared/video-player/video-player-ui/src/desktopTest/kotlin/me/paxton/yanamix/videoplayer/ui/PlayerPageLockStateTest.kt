package me.paxton.yanamix.videoplayer.ui

import androidx.compose.ui.input.key.Key
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [PlayerPageLockState] 的会话语义：默认解锁、lock/unlock 单向切换。
 *
 * 页面会话边界（换集保留、退出重置、重进解锁）由持有方（app-shell 的 remember + LaunchedEffect）保证，
 * 这里只守住状态对象本身的行为，避免把它写成「lock 后无法再解锁」之类的死状态。
 */
class PlayerPageLockStateTest {
    @Test
    fun aFreshStateIsUnlocked() {
        assertFalse(PlayerPageLockState().isLocked)
    }

    @Test
    fun lockAndUnlockFlipTheFlagBothWays() {
        val state = PlayerPageLockState()

        state.lock()
        assertTrue(state.isLocked)

        state.unlock()
        assertFalse(state.isLocked, "unlock must always be able to leave the locked state")
    }

    @Test
    fun unlockClearsTheRecordedUnlockFocus() {
        val state = PlayerPageLockState()
        state.lock()
        state.isUnlockFocused = true

        state.unlock()

        assertFalse(state.isUnlockFocused, "解锁必须清掉焦点标记，避免 App 根键门控读到过期焦点")
    }

    @Test
    fun activationKeysIncludeDirectionCenterAndExcludeDirections() {
        assertTrue(isPageLockActivationKey(Key.Enter))
        assertTrue(isPageLockActivationKey(Key.NumPadEnter))
        assertTrue(isPageLockActivationKey(Key.Spacebar))
        assertTrue(isPageLockActivationKey(Key.DirectionCenter))

        assertFalse(isPageLockActivationKey(Key.DirectionUp))
        assertFalse(isPageLockActivationKey(Key.DirectionDown))
        assertFalse(isPageLockActivationKey(Key.DirectionLeft))
        assertFalse(isPageLockActivationKey(Key.DirectionRight))
        assertFalse(isPageLockActivationKey(Key.Back))
        assertFalse(isPageLockActivationKey(Key.Tab))
    }
}
