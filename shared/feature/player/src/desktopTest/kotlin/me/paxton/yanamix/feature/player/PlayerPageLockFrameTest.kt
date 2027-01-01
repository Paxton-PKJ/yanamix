package me.paxton.yanamix.feature.player

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.PlayerFeedbackBannerDismissTag
import me.paxton.yanamix.ui.foundation.component.PlayerFeedbackBannerTag
import me.paxton.yanamix.ui.foundation.component.playerFeedbackSeverityIconTag
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.UiText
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
    private val unlockLabel = "解除锁定"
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

            onNodeWithText("正在加载播放器…").assertDoesNotExist()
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

            onNodeWithText("正在加载播放器…").assertExists()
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

    @Test
    fun feedbackBannerStackRendersDistinctSeveritiesAndSupportsDismissWhenUnlocked() {
        runComposeUiTest {
            var screenshotNotice by mutableStateOf<PlayerFeedbackNotice?>(
                PlayerFeedbackNotice(UiText.Resource(AppStrings.player_screenshot_saved), AppSnackbarSeverity.Success),
            )
            var lockNotice by mutableStateOf<PlayerFeedbackNotice?>(
                PlayerFeedbackNotice(unlockRestoreFailedText(), AppSnackbarSeverity.Warning),
            )
            var danmakuNotice by mutableStateOf<String?>("弹幕选集绑定保存失败。")

            setContent {
                MaterialTheme {
                    PlayerPageLockFrame(lockState = PlayerPageLockState(), onUnlock = {}) {
                        PlayerFeedbackBannerStack(
                            locked = false,
                            lockNotice = lockNotice,
                            onDismissLockNotice = { lockNotice = null },
                            screenshotNotice = screenshotNotice,
                            onDismissScreenshotNotice = { screenshotNotice = null },
                            danmakuFeedbackNotice = danmakuNotice,
                            onDismissDanmakuFeedback = { danmakuNotice = null },
                        )
                    }
                }
            }

            onNodeWithTag(playerFeedbackSeverityIconTag(AppSnackbarSeverity.Success), useUnmergedTree = true).assertExists()
            onNodeWithTag(playerFeedbackSeverityIconTag(AppSnackbarSeverity.Warning), useUnmergedTree = true).assertExists()
            onNodeWithTag(playerFeedbackSeverityIconTag(AppSnackbarSeverity.Error), useUnmergedTree = true).assertExists()
            onNodeWithText("弹幕选集绑定保存失败。").assertExists()

            // Dismissing each banner clears it cleanly.
            onAllNodes(hasClickAction())[0].performClick()
            waitForIdle()
            onNodeWithTag(playerFeedbackSeverityIconTag(AppSnackbarSeverity.Warning), useUnmergedTree = true).assertDoesNotExist()

            onAllNodes(hasClickAction())[0].performClick()
            waitForIdle()
            onNodeWithTag(playerFeedbackSeverityIconTag(AppSnackbarSeverity.Success), useUnmergedTree = true).assertDoesNotExist()

            onNodeWithTag(PlayerFeedbackBannerDismissTag).assertExists().performClick()
            waitForIdle()
            onNodeWithTag(PlayerFeedbackBannerTag).assertDoesNotExist()
        }
    }

    @Test
    fun feedbackBannerStackRendersReportingNoticeWithWarningSeverityAndDismissesCleanly() {
        runComposeUiTest {
            var reportingNotice by mutableStateOf<UiText?>(
                UiText.Resource(AppStrings.player_reporting_network_failed),
            )

            setContent {
                MaterialTheme {
                    PlayerPageLockFrame(lockState = PlayerPageLockState(), onUnlock = {}) {
                        PlayerFeedbackBannerStack(
                            locked = false,
                            lockNotice = null,
                            onDismissLockNotice = {},
                            screenshotNotice = null,
                            onDismissScreenshotNotice = {},
                            danmakuFeedbackNotice = null,
                            onDismissDanmakuFeedback = {},
                            reportingNotice = reportingNotice,
                            onDismissReportingNotice = { reportingNotice = null },
                        )
                    }
                }
            }

            onAllNodesWithTag(PlayerFeedbackBannerTag).assertCountEquals(1)
            onNodeWithTag(
                playerFeedbackSeverityIconTag(AppSnackbarSeverity.Warning),
                useUnmergedTree = true,
            ).assertExists()

            onNodeWithTag(PlayerFeedbackBannerDismissTag).assertExists().performClick()
            waitForIdle()
            onNodeWithTag(PlayerFeedbackBannerTag).assertDoesNotExist()
        }
    }

    @Test
    fun lockedBodySuppressesAllPlayerFeedbackBannersLeavingOnlyUnlockButton() {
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
                        PlayerFeedbackBannerStack(
                            locked = true,
                            lockNotice = PlayerFeedbackNotice(lockSuppressFailedText(), AppSnackbarSeverity.Error),
                            onDismissLockNotice = {},
                            screenshotNotice = PlayerFeedbackNotice(
                                UiText.Resource(AppStrings.player_screenshot_saved),
                                AppSnackbarSeverity.Success,
                            ),
                            onDismissScreenshotNotice = {},
                            danmakuFeedbackNotice = "弹幕选集绑定保存失败。",
                            onDismissDanmakuFeedback = {},
                            reportingNotice = UiText.Resource(AppStrings.player_reporting_network_failed),
                            onDismissReportingNotice = {},
                        )
                    }
                }
            }

            onNodeWithText(videoMarker).assertExists()
            onNodeWithTag(PlayerFeedbackBannerTag).assertDoesNotExist()
            onNodeWithText("弹幕选集绑定保存失败。").assertDoesNotExist()
            assertEquals(1, onAllNodes(hasClickAction()).fetchSemanticsNodes().size, "锁定时唯一可点击节点必须是解除按钮")
            onNodeWithContentDescription(unlockLabel).assertExists().assertIsFocused()
        }
    }

    private fun locked(): PlayerPageLockState = PlayerPageLockState().apply { lock() }
}
