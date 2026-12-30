package me.paxton.yanamix.feature.player

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText
import me.paxton.yanamix.videoplayer.ui.PlayerPageLockState

/**
 * 播放页锁定时的**呈现门控**：锁定后页面只剩视频与唯一可聚焦的解除按钮——错误页（含重试按钮）与加载页
 * **根本不组合**，不是被透明锁层盖住。解锁后按最新业务状态重现；未锁定时保持历史「错误优先」语义。
 *
 * 通过 [PlayerPageLockFrame] + [PlayerPageBody] 的真实生产组合验证：前者提供锁层，后者是 PlayerRoute
 * 实际用的三分支门控。只断言「能点解锁」不足以守住「只剩解锁」这条产品承诺。
 */
@OptIn(ExperimentalTestApi::class)
class PlayerPageLockFrameTest {
    private val unlockLabel = localizedAppText(
        simplifiedChinese = "解除锁定",
        english = "Unlock",
        language = AppLanguageSettings.currentDisplayLanguage,
    )
    private val errorMessage = "播放器发生错误"
    private val retryLabel = "重试"
    private val videoMarker = "VIDEO-SURFACE"

    @Test
    fun lockedBodyOverAnErrorPresentsOnlyTheUnlockButton() {
        var unlocks = 0
        var retries = 0
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    PlayerPageLockFrame(lockState = locked(), onUnlock = { unlocks++ }) {
                        PlayerPageBody(
                            locked = true,
                            error = errorMessage,
                            onRetry = { retries++ },
                            onExit = {},
                            loadingMessage = playerLoadingMessage(),
                            hasVideo = false,
                        ) {}
                    }
                }
            }

            // 错误文字与重试按钮在锁定时根本不组合 ⇒ 既不可见，也不可点击 / 可聚焦。
            onNodeWithText(errorMessage).assertDoesNotExist()
            onNodeWithText(retryLabel).assertDoesNotExist()

            // 「唯一可见 / 可点击 / 可聚焦为解除按钮」——不是「能点到解除」，而是除它之外没有第二个。
            assertEquals(1, onAllNodes(hasClickAction()).fetchSemanticsNodes().size, "锁定时唯一可点击节点必须是解除按钮")
            assertEquals(1, onAllNodes(isFocusable()).fetchSemanticsNodes().size, "锁定时唯一可聚焦节点必须是解除按钮")

            onNodeWithContentDescription(unlockLabel).assertExists().assertIsFocused().performClick()
            waitForIdle()
        }

        assertEquals(1, unlocks, "错误内容之上仍必须有可用的解除按钮")
        assertEquals(0, retries, "锁定时错误页的重试按钮不得被组合，更不得被触发")
    }

    @Test
    fun lockedBodyOverLoadingPresentsOnlyTheUnlockButton() {
        var unlocks = 0
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    PlayerPageLockFrame(lockState = locked(), onUnlock = { unlocks++ }) {
                        PlayerPageBody(
                            locked = true,
                            error = null,
                            onRetry = {},
                            onExit = {},
                            loadingMessage = playerLoadingMessage(),
                            hasVideo = false,
                        ) {}
                    }
                }
            }

            onNodeWithText(playerLoadingMessage()).assertDoesNotExist()
            onNodeWithContentDescription(unlockLabel).assertExists().assertIsFocused().performClick()
            waitForIdle()
        }

        assertEquals(1, unlocks, "加载内容之上仍必须有可用的解除按钮")
    }

    @Test
    fun lockedBodyKeepsTheVideoContentMounted() {
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    PlayerPageLockFrame(lockState = locked(), onUnlock = {}) {
                        PlayerPageBody(
                            locked = true,
                            error = null,
                            onRetry = {},
                            onExit = {},
                            loadingMessage = playerLoadingMessage(),
                            hasVideo = true,
                        ) {
                            Text(videoMarker)
                        }
                    }
                }
            }

            // 有视频时画面保持组合（不因锁定重建 / 卸载 surface）。
            onNodeWithText(videoMarker).assertExists()
            onNodeWithContentDescription(unlockLabel).assertExists()
        }
    }

    /**
     * 锁定 + 已有视频实例 + 中途发生错误：**必须保留同一个视频调用点**，只隐藏错误呈现。若错误分支在锁定时
     * 仍优先于视频，视频会在此刻被卸载、解锁后重绑——这正是被退回的「锁态错误变化仍会卸载视频」缺陷。
     */
    @Test
    fun lockedBodyKeepsTheVideoMountedEvenWhenAnErrorIsPresent() {
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    PlayerPageLockFrame(lockState = locked(), onUnlock = {}) {
                        PlayerPageBody(
                            locked = true,
                            error = errorMessage,
                            onRetry = {},
                            onExit = {},
                            loadingMessage = playerLoadingMessage(),
                            hasVideo = true,
                        ) {
                            Text(videoMarker)
                        }
                    }
                }
            }

            onNodeWithText(videoMarker).assertExists("锁态有视频实例时不得因错误卸载画面")
            onNodeWithText(errorMessage).assertDoesNotExist()
            onNodeWithText(retryLabel).assertDoesNotExist()
            onNodeWithContentDescription(unlockLabel).assertExists("解除入口始终可用")
        }
    }

    @Test
    fun unlockedBodyShowsTheLatestErrorWithItsRetryButton() {
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    PlayerPageLockFrame(lockState = PlayerPageLockState(), onUnlock = {}) {
                        PlayerPageBody(
                            locked = false,
                            error = errorMessage,
                            onRetry = {},
                            onExit = {},
                            loadingMessage = playerLoadingMessage(),
                            hasVideo = false,
                        ) {}
                    }
                }
            }

            onNodeWithText(errorMessage).assertExists()
            onNodeWithText(retryLabel).assertExists()
            onNodeWithContentDescription(unlockLabel).assertDoesNotExist()
        }
    }

    /** 未锁定时保持历史「错误优先」语义：即便有视频实例，错误页也替换播放器（本批不得改动这条）。 */
    @Test
    fun unlockedBodyKeepsErrorPriorityOverAnExistingVideo() {
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    PlayerPageLockFrame(lockState = PlayerPageLockState(), onUnlock = {}) {
                        PlayerPageBody(
                            locked = false,
                            error = errorMessage,
                            onRetry = {},
                            onExit = {},
                            loadingMessage = playerLoadingMessage(),
                            hasVideo = true,
                        ) {
                            Text(videoMarker)
                        }
                    }
                }
            }

            onNodeWithText(errorMessage).assertExists()
            onNodeWithText(retryLabel).assertExists()
            onNodeWithText(videoMarker).assertDoesNotExist()
        }
    }

    @Test
    fun unlockedBodyShowsTheLoadingState() {
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    PlayerPageLockFrame(lockState = PlayerPageLockState(), onUnlock = {}) {
                        PlayerPageBody(
                            locked = false,
                            error = null,
                            onRetry = {},
                            onExit = {},
                            loadingMessage = playerLoadingMessage(),
                            hasVideo = false,
                        ) {}
                    }
                }
            }

            onNodeWithText(playerLoadingMessage()).assertExists()
            onNodeWithContentDescription(unlockLabel).assertDoesNotExist()
        }
    }

    @Test
    fun unlockIsAbsentWhileNotLocked() {
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    PlayerPageLockFrame(lockState = PlayerPageLockState(), onUnlock = {}) {
                        PlayerPageBody(
                            locked = false,
                            error = null,
                            onRetry = {},
                            onExit = {},
                            loadingMessage = playerLoadingMessage(),
                            hasVideo = false,
                        ) {}
                    }
                }
            }

            onNodeWithContentDescription(unlockLabel).assertDoesNotExist()
        }
    }

    private fun locked(): PlayerPageLockState = PlayerPageLockState().apply { lock() }
}
