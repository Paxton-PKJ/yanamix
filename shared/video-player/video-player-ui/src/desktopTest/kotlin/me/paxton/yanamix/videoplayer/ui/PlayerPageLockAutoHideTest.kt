package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [PlayerPageLockOverlay] 解除按钮的**自动隐藏与唤醒**行为（用户反馈授权：解除＝锁定按钮的一体两态，
 * 保留鼠标静止后隐藏的机制）。全部走真实生产 [PlayerPageLockOverlay]，用 Compose test clock 确定性推进
 * 3 秒静止 + 300ms 淡出（`mainClock.advanceTimeBy`），**不用真实 sleep**。
 *
 * 覆盖：入锁先可见 → 静止淡出至隐藏 → 鼠标移动立即重现；**鼠标真实停在按钮中心**也照样隐藏（悬停不复位、节点
 * 移除不补发合成活动）；移动复位倒计时；隐藏态按钮不组合（无隐形点击热点），隐藏态首个点击只唤醒不同次解锁；
 * 唤醒后对按钮中心的**真实指针点击**正常解除（根上的 Initial 观察器只观察、不吞正常点击）；
 * `requestUnlockFocus`（Tab 退路）把隐藏按钮带回来并聚焦。
 */
@OptIn(ExperimentalTestApi::class)
class PlayerPageLockAutoHideTest {
    private val unlockLabel = "解除锁定"

    @Test
    fun unlockButtonIsVisibleOnEntryHidesAfterIdleAndReturnsOnMouseMove() = runComposeUiTest {
        setContent { Harness(lockedState()) }

        // 入锁先可见；记下按钮中心（相对根），稍后把鼠标真实移进去。
        val buttonCenter = onNodeWithContentDescription(unlockLabel)
            .fetchSemanticsNode().boundsInRoot.center

        // 真实把鼠标移到生产解除按钮**中心**，等待空闲后才开始计时。本用例要证明的正是「鼠标静止**停在按钮上**」
        // 也照样隐藏：若悬停会持续复位倒计时、或按钮被移除时向根补发合成活动事件，这里就会停在可见态而失败。
        onNodeWithTag(LockRootTag).performMouseInput { moveTo(buttonCenter) }
        waitForIdle()

        idlePastAutoHide()
        // 鼠标静止即便真实停在按钮中心上也隐藏（悬停不复位倒计时、节点移除不补发合成活动）。
        onNodeWithContentDescription(unlockLabel).assertDoesNotExist()

        // 移动鼠标（离开按钮）立即重现，不必等点击。
        onNodeWithTag(LockRootTag).performMouseInput { moveTo(Offset(50f, 50f)) }
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertExists()
    }

    @Test
    fun movingTheMouseResetsTheIdleCountdown() = runComposeUiTest {
        setContent { Harness(lockedState()) }

        // 逼近但未到 3 秒。
        mainClock.advanceTimeBy(2_500)
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertExists()

        // 移动复位倒计时：此后 2 秒仍不足 3 秒（若未复位，此时累计已 4.5 秒，早已隐藏）。
        onNodeWithTag(LockRootTag).performMouseInput { moveTo(Offset(60f, 60f)) }
        waitForIdle()
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertExists("移动必须复位静止倒计时")

        // 复位后累计超过 3 秒 + 淡出，隐藏。
        mainClock.advanceTimeBy(1_500)
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertDoesNotExist()
    }

    @Test
    fun theFirstClickOnAHiddenButtonOnlyRevealsItAndDoesNotUnlock() = runComposeUiTest {
        var unlocks = 0
        val lock = lockedState()
        setContent { Harness(lock, onUnlock = { unlocks++ }) }

        // 记下按钮原位置（像素，相对根）。
        val buttonCenter = onNodeWithContentDescription(unlockLabel).fetchSemanticsNode().boundsInRoot.center

        idlePastAutoHide()
        onNodeWithContentDescription(unlockLabel).assertDoesNotExist()

        // 在按钮原位置点一下：按钮不在组合树中，该次点击只唤醒，不能同次解锁。
        onNodeWithTag(LockRootTag).performMouseInput { click(buttonCenter) }
        waitForIdle()
        assertEquals(0, unlocks, "隐藏态首个点击只能唤醒，不得解锁")
        onNodeWithContentDescription(unlockLabel).assertExists("首个点击必须把解除按钮唤醒回来")

        // 唤醒后按钮重新可见：对按钮中心做一次**真实指针点击**（非语义 performClick），证明根上的 Initial
        // 观察器只观察、不消费，不会把这颗可见按钮的正常指针点击提前吞掉。
        onNodeWithTag(LockRootTag).performMouseInput { click(buttonCenter) }
        waitForIdle()
        assertEquals(1, unlocks, "显示后真实指针点击解除一次")
    }

    @Test
    fun requestUnlockFocusRevealsAndFocusesTheHiddenButton() = runComposeUiTest {
        val lock = lockedState()
        setContent { Harness(lock) }

        idlePastAutoHide()
        onNodeWithContentDescription(unlockLabel).assertDoesNotExist()

        // App 根键门控按 Tab 走的就是这条退路：先显现、再聚焦。
        lock.requestUnlockFocus()
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertExists().assertIsFocused()
    }

    @Test
    fun requestUnlockFocusRestartsAutoHideCountdownAfterRemoteWake() = runComposeUiTest {
        val lock = lockedState()
        setContent { Harness(lock) }

        idlePastAutoHide()
        onNodeWithContentDescription(unlockLabel).assertDoesNotExist()

        lock.requestUnlockFocus()
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertExists().assertIsFocused()

        // 唤醒后重新按 3 秒静止 + 300ms 淡出计时；未满 3 秒仍可见，满 3.3 秒再次自动隐藏。
        mainClock.advanceTimeBy(2_500)
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertExists()

        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertDoesNotExist()
    }

    @Test
    fun directionCenterRequiresPairedKeyDownAndKeyUpOnFocusedUnlockButton() = runComposeUiTest {
        var unlocks = 0
        val lock = lockedState()
        setContent { Harness(lock, onUnlock = { unlocks++ }) }

        idlePastAutoHide()
        onNodeWithContentDescription(unlockLabel).assertDoesNotExist()

        // 模拟隐藏态首按唤醒：KeyDown 在按钮未组合时发生，随后唤醒并聚焦按钮，再松开同一按键（KeyUp）。
        // 按钮未观测到匹配 KeyDown，因此该次 KeyUp 必须被消费且不得误触解锁。
        onNodeWithTag(LockRootTag).performKeyInput { keyDown(Key.DirectionCenter) }
        lock.requestUnlockFocus()
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertExists().assertIsFocused()

        onNodeWithTag(LockRootTag).performKeyInput { keyUp(Key.DirectionCenter) }
        waitForIdle()
        assertEquals(0, unlocks, "隐藏态唤醒后的同次 KeyUp 不得触发解锁")

        // 第二次成对按压：KeyDown 只吞不解除，KeyUp 才解除一次。
        onNodeWithTag(LockRootTag).performKeyInput { keyDown(Key.DirectionCenter) }
        waitForIdle()
        assertEquals(0, unlocks, "按下 DirectionCenter 不得立即解除")

        onNodeWithTag(LockRootTag).performKeyInput { keyUp(Key.DirectionCenter) }
        waitForIdle()
        assertEquals(1, unlocks, "松开 DirectionCenter 应解除一次")
    }

    @Test
    fun hiddenBackdropStillSwallowsClicksSoThePlayerBeneathIsNeverReached() = runComposeUiTest {
        var underClicks = 0
        setContent {
            Box(Modifier.fillMaxSize().testTag(LockRootTag)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .testTag("under")
                        .clickable { underClicks++ },
                )
                PlayerPageLockOverlay(onUnlock = {}, lockState = lockedState())
            }
        }
        idlePastAutoHide()
        onNodeWithContentDescription(unlockLabel).assertDoesNotExist()

        // 真实指针点击（非语义 OnClick）：遮罩必须吞掉它，隐藏不等于放行底层。
        onNodeWithTag(LockRootTag).performMouseInput { click(Offset(5f, 5f)) }
        waitForIdle()
        assertEquals(0, underClicks, "锁定遮罩必须吞掉指针点击，绝不穿透到底层播放器")
    }

    private fun lockedState(): PlayerPageLockState = PlayerPageLockState().apply { lock() }

    /** 推进过一次「3 秒静止 + 300ms 淡出」。 */
    private fun ComposeUiTest.idlePastAutoHide() {
        mainClock.advanceTimeBy(3_000)
        waitForIdle()
        mainClock.advanceTimeBy(500)
        waitForIdle()
    }

    @Composable
    private fun Harness(lock: PlayerPageLockState, onUnlock: () -> Unit = {}) {
        Box(Modifier.fillMaxSize().testTag(LockRootTag)) {
            PlayerPageLockOverlay(onUnlock = onUnlock, lockState = lock)
        }
    }

    private companion object {
        const val LockRootTag = "lock-overlay-root"
    }
}
