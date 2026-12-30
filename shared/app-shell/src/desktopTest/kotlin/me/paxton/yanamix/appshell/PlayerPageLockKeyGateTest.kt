package me.paxton.yanamix.appshell

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockOverlay
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState

/**
 * [playerPageLockKeyGate] 的**按键与焦点隔离**契约：挂在 App 根，锁定时消费普通应用键，并且**只在解除
 * 按钮真正持有焦点时**才把 Enter/Space 放行给真实的解除处理器（[PlayerPageLockOverlay] 就是 App 生产用的
 * 那一个），只额外放行明确的 OS 窗口组合 Alt+F4。
 *
 * 用**真实按键注入**（`performKeyInput`）驱动真实的生产组件——不是对一个布尔 helper 的等价复述。关键覆盖：
 * - 底层节点被 `requestFocus()` 抢回焦点后，Enter/Space 既不激活底层也不误触解除；
 * - Alt+普通应用键被消费（不放行），只有 Alt+F4 放行给 OS；
 * - 解除键**成对消费**：KeyDown 不解除、KeyUp 才解除一次，且解除后的 KeyUp 不会落到底层；
 * - Tab 把被抢走的焦点请求回解除按钮；
 * - **自动隐藏后**（虚拟时钟推进 3s + 淡出，非直接调 `requestUnlockFocus`）真实 Tab 仍能找回并聚焦解除按钮，
 *   随后 Enter 成对消费且底层按键计数为 0。
 */
@OptIn(ExperimentalTestApi::class)
class PlayerPageLockKeyGateTest {

    private val unlockLabel = localizedAppText(
        language = AppLanguageSettings.currentDisplayLanguage,
        simplifiedChinese = "解除锁定",
        english = "Unlock",
    )

    @Test
    fun unlockButtonHoldsFocusWhileLocked() = runComposeUiTest {
        val lock = lockedState()
        setContent { Harness(lock, onUnlock = {}, onUnderlyingKey = {}) }
        waitForIdle()

        onNodeWithContentDescription(unlockLabel).assertIsFocused()
    }

    @Test
    fun lockedGateConsumesApplicationKeysBeforeTheyReachTheFocusedNode() = runComposeUiTest {
        val lock = lockedState()
        var underKeys = 0
        setContent { Harness(lock, onUnlock = {}, onUnderlyingKey = { underKeys++ }) }
        onNodeWithTag(UnderTag).requestFocus()
        waitForIdle()

        onNodeWithTag(RootTag).performKeyInput { pressKey(Key.F5) }
        waitForIdle()

        assertEquals(0, underKeys, "锁定时 F5 必须在根门控被消费，不得到达焦点节点")
    }

    @Test
    fun aStolenFocusDoesNotTurnEnterOrSpaceIntoAnUnderlyingActivation() = runComposeUiTest {
        val lock = lockedState()
        var underKeys = 0
        var unlocks = 0
        setContent { Harness(lock, onUnlock = { unlocks++ }, onUnderlyingKey = { underKeys++ }) }

        // 模拟底层强行取回焦点（锁层主动请求过焦点，但被 requestFocus 抢走）。
        onNodeWithTag(UnderTag).requestFocus()
        waitForIdle()
        onNodeWithTag(UnderTag).assertIsFocused()

        onNodeWithTag(RootTag).performKeyInput { pressKey(Key.Enter) }
        onNodeWithTag(RootTag).performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()

        assertEquals(0, underKeys, "焦点被抢走后 Enter/Space 不得激活底层控件")
        assertEquals(0, unlocks, "焦点不在解除按钮上时 Enter/Space 不得误触解除")
    }

    @Test
    fun altPlusApplicationKeyIsConsumedNotPassedThrough() = runComposeUiTest {
        val lock = lockedState()
        var underKeys = 0
        var unlocks = 0
        setContent { Harness(lock, onUnlock = { unlocks++ }, onUnderlyingKey = { underKeys++ }) }
        onNodeWithTag(UnderTag).requestFocus()
        waitForIdle()

        onNodeWithTag(RootTag).performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.E) } }
        waitForIdle()

        assertEquals(0, underKeys, "锁定时不放行 Alt+普通应用键，不得穿透到底层")
        assertEquals(0, unlocks, "Alt+普通应用键不是解除")
    }

    @Test
    fun altF4IsPassedThroughForOsWindowActions() = runComposeUiTest {
        val lock = lockedState()
        var underKeys = 0
        setContent { Harness(lock, onUnlock = {}, onUnderlyingKey = { underKeys++ }) }
        onNodeWithTag(UnderTag).requestFocus()
        waitForIdle()

        onNodeWithTag(RootTag).performKeyInput { withKeyDown(Key.AltLeft) { keyDown(Key.F4) } }
        waitForIdle()

        assertTrue(underKeys > 0, "锁定时 Alt+F4 必须放行，让 OS 级窗口关闭保持可用")
    }

    @Test
    fun enterUnlocksOnceOnKeyUpAndTheReleaseNeverReachesTheUnderlying() = runComposeUiTest {
        val lock = lockedState()
        var unlocks = 0
        var underKeys = 0
        setContent { Harness(lock, onUnlock = { unlocks++ }, onUnderlyingKey = { underKeys++ }) }
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertIsFocused()

        onNodeWithTag(RootTag).performKeyInput { keyDown(Key.Enter) }
        waitForIdle()
        assertEquals(0, unlocks, "按下 Enter 不得立即解除（成对消费，KeyUp 才解除）")
        assertEquals(0, underKeys, "Enter 的 KeyDown 不得穿透（此时锁层仍应消费）")

        onNodeWithTag(RootTag).performKeyInput { keyUp(Key.Enter) }
        waitForIdle()
        assertEquals(1, unlocks, "松开 Enter 才解除，且只调用一次")
        assertEquals(0, underKeys, "解除后的 KeyUp 不得落到其它节点")
    }

    @Test
    fun tabRequestsFocusBackToTheUnlockButtonAfterItWasStolen() = runComposeUiTest {
        val lock = lockedState()
        setContent { Harness(lock, onUnlock = {}, onUnderlyingKey = {}) }
        onNodeWithTag(UnderTag).requestFocus()
        waitForIdle()
        onNodeWithTag(UnderTag).assertIsFocused()

        onNodeWithTag(RootTag).performKeyInput { pressKey(Key.Tab) }
        waitForIdle()

        onNodeWithContentDescription(unlockLabel).assertIsFocused()
        onNodeWithTag(UnderTag).assertIsNotFocused()
    }

    /**
     * 生产根键门控 + 真实锁层：解除按钮**自动隐藏后**，真实 Tab 键把它找回并聚焦，随后 Enter 成对消费
     * （KeyDown 只吞、KeyUp 才解除一次），全程底层按键计数为 0。
     *
     * 与本文件其它用例的区别：这里经过**真实的自动隐藏**（用虚拟时钟推进 3s + 淡出，不直接调
     * `requestUnlockFocus`），验证的是「隐藏态下 Tab 退路仍可达」这条生产路径，而不是对一个布尔 helper 的复述。
     */
    @Test
    fun autoHiddenUnlockIsReachableByRealTabThenEnterUnlocksOnKeyUpOnly() = runComposeUiTest {
        val lock = lockedState()
        var unlocks = 0
        var underKeys = 0
        // 确定性时钟：只由 advanceTimeBy 推进虚拟时间，任何 delay 都不会被 waitForIdle 自动跑掉。
        mainClock.autoAdvance = false
        setContent { Harness(lock, onUnlock = { unlocks++ }, onUnderlyingKey = { underKeys++ }) }

        // 初始组合 + 入锁聚焦。
        mainClock.advanceTimeBy(300)
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertExists().assertIsFocused()

        // 真实自动隐藏：静止 3 秒 + 300ms 淡出后解除按钮不再组合（不是被调用了 requestUnlockFocus）。
        mainClock.advanceTimeBy(3_000)
        waitForIdle()
        mainClock.advanceTimeBy(600)
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertDoesNotExist()

        // 真实 Tab 键：根门控请求显现，锁层在按钮重组后落焦点。
        onNodeWithTag(RootTag).performKeyInput { pressKey(Key.Tab) }
        mainClock.advanceTimeBy(100)
        waitForIdle()
        onNodeWithContentDescription(unlockLabel).assertExists().assertIsFocused()

        // Enter 成对消费：KeyDown 只吞（不解除、不穿透），KeyUp 才解除一次。
        onNodeWithTag(RootTag).performKeyInput { keyDown(Key.Enter) }
        mainClock.advanceTimeBy(50)
        waitForIdle()
        assertEquals(0, unlocks, "按下 Enter 不得解除（成对消费，KeyUp 才解除）")
        assertEquals(0, underKeys, "Enter 的 KeyDown 不得穿透到底层")

        onNodeWithTag(RootTag).performKeyInput { keyUp(Key.Enter) }
        mainClock.advanceTimeBy(50)
        waitForIdle()
        assertEquals(1, unlocks, "松开 Enter 才解除，且只调用一次")
        assertEquals(0, underKeys, "隐藏态唤醒→解除全程底层按键计数必须为 0")
    }

    @Test
    fun unlockedGateLetsApplicationKeysReachTheFocusedNode() = runComposeUiTest {
        var underKeys = 0
        setContent {
            MaterialTheme {
                Box(
                    Modifier.fillMaxSize().testTag(RootTag).playerPageLockKeyGate(
                        locked = false,
                        unlockFocused = { false },
                        onRequestUnlockFocus = {},
                    ),
                ) {
                    Box(
                        Modifier.size(80.dp).testTag(UnderTag).focusable()
                            .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) underKeys++; false },
                    )
                }
            }
        }
        onNodeWithTag(UnderTag).requestFocus()
        waitForIdle()

        onNodeWithTag(RootTag).performKeyInput { pressKey(Key.F5) }
        waitForIdle()

        assertEquals(1, underKeys, "解锁后门控不得拦截普通按键")
    }

    private fun lockedState(): PlayerPageLockState = PlayerPageLockState().apply { lock() }

    /**
     * 生产组装的**最小复刻**：App 根的键门控包住一把共享锁态、一个可被底层 `requestFocus()` 抢走的节点，
     * 以及 App 实际使用的那个 [PlayerPageLockOverlay]。`locked` 取共享锁态，故解除后门控与锁层真的一起卸载。
     * `onUnderlyingKey` 只计 KeyDown：`pressKey` 会同时注入 KeyDown 与 KeyUp，计数按单次按下口径。
     */
    @Composable
    private fun Harness(
        lock: PlayerPageLockState,
        onUnlock: () -> Unit,
        onUnderlyingKey: () -> Unit,
    ) {
        MaterialTheme {
            Box(
                Modifier.fillMaxSize().testTag(RootTag).playerPageLockKeyGate(
                    locked = lock.isLocked,
                    unlockFocused = { lock.isUnlockFocused },
                    onRequestUnlockFocus = { lock.requestUnlockFocus() },
                ),
            ) {
                Box(
                    Modifier
                        .size(80.dp)
                        .testTag(UnderTag)
                        .focusable()
                        .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) onUnderlyingKey(); false },
                )
                if (lock.isLocked) {
                    PlayerPageLockOverlay(onUnlock = onUnlock, lockState = lock)
                }
            }
        }
    }

    private companion object {
        // 不用 onRoot()：解除按钮带 Tooltip（M3 TooltipBox 会再开一个 Popup 根），onRoot() 会因
        // 两个 isRoot 节点而有歧义；显式标记根节点后按 tag 注入按键。
        const val UnderTag = "gate-under"
        const val RootTag = "gate-root"
    }
}
