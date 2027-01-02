package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import org.junit.Rule
import org.junit.Test

class ServerManagementDialogLayoutDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aggregationRowsUseMinimumTouchHeightWithoutExtraListGap() {
        val servers = testServers(6)
        setContent {
            AggregationServerManagerSheet(
                servers = servers,
                onParticipatesChange = { _, _ -> },
                onDismiss = {},
            )
        }

        val first = composeRule.onNodeWithContentDescription(servers[0].name)
            .getUnclippedBoundsInRoot()
        val second = composeRule.onNodeWithContentDescription(servers[1].name)
            .getUnclippedBoundsInRoot()

        assertEquals(48.dp, first.bottom - first.top, "聚合服务器行只保留 Material 最小触控高度")
        assertEquals(0.dp, second.top - first.bottom, "聚合服务器列表不应叠加额外行距")
        saveDialogScreenshot("aggregation-compact-rows.png", dialogTitle = "聚合服务器管理")
    }

    @Test
    fun tagEditorCloseActionStaysAtBottomRightWhenContentScrolls() {
        val server = testServers(1).single()
        val tags = List(36) { index -> "标签 $index" }
        setContent {
            ServerTagEditorPanel(
                editor = ServerTagEditorUiState(
                    serverId = server.id,
                    serverName = server.name,
                    tags = tags,
                    lastPersistedTags = tags,
                ),
                systemTags = emptyList(),
                onTagsChanged = {},
                onDismiss = {},
            )
        }

        val close = composeRule.onNodeWithText("关闭")
        val before = close.getUnclippedBoundsInRoot()
        val scroller = composeRule.onNode(hasScrollAction())
        val contentBefore = scroller.getUnclippedBoundsInRoot()

        scroller.performTouchInput { swipeUp() }
        composeRule.waitForIdle()

        val after = close.getUnclippedBoundsInRoot()
        assertEquals(before, after, "内容滚动不得带动底部关闭操作")
        assertTrue(before.left >= 320.dp, "关闭操作应位于 640dp 测试视口右半侧：$before")
        assertTrue(before.top >= contentBefore.bottom, "关闭操作应位于可滚动内容下方：close=$before content=$contentBefore")
        saveDialogScreenshot("tag-editor-fixed-close.png", dialogTitle = "编辑标签 · ${server.name}")
    }

    @Test
    fun tagEditorSingleLineContentKeepsCloseActionAtDialogBottomRight() {
        val server = testServers(1).single()
        setContent {
            ServerTagEditorPanel(
                editor = ServerTagEditorUiState(
                    serverId = server.id,
                    serverName = server.name,
                    tags = emptyList(),
                    lastPersistedTags = emptyList(),
                ),
                systemTags = listOf("聚合", "钉住"),
                onTagsChanged = {},
                onDismiss = {},
            )
        }

        val dialog = composeRule.onNodeWithTag(ServerTagEditorDialogTestTag)
            .getUnclippedBoundsInRoot()
        val close = composeRule.onNodeWithText("关闭")
            .getUnclippedBoundsInRoot()
        val trailingInset = dialog.right - close.right
        val bottomInset = dialog.bottom - close.bottom

        saveDialogScreenshot("tag-editor-single-line-close.png", dialogTitle = "编辑标签 · ${server.name}")
        assertEquals(
            trailingInset,
            bottomInset,
            "单行内容时关闭操作应使用相同的右侧与底部标准边距：dialog=$dialog close=$close",
        )
    }

    @Test
    fun longTagKeepsRemoveActionVisible() {
        val server = testServers(1).single()
        val longTag = "超长服务器标签".repeat(40)
        setContent {
            ServerTagEditorPanel(
                editor = ServerTagEditorUiState(
                    serverId = server.id,
                    serverName = server.name,
                    tags = listOf(longTag),
                    lastPersistedTags = listOf(longTag),
                ),
                systemTags = emptyList(),
                onTagsChanged = {},
                onDismiss = {},
            )
        }

        composeRule.onNodeWithContentDescription("删除标签 $longTag")
            .assertIsDisplayed()
        saveDialogScreenshot("tag-editor-long-tag.png", dialogTitle = "编辑标签 · ${server.name}")
    }

    @Test
    fun tagEditorDuplicateSubmissionShowsSnackbarErrorAndClearsOnEditOrAdd() {
        val server = testServers(1).single()
        var currentTags by mutableStateOf(listOf("4K"))
        var updatedTags: List<String>? = null
        val snackbarManager = AppSnackbarManager()
        composeRule.mainClock.autoAdvance = false
        setContentWithSnackbar(snackbarManager) {
            ServerTagEditorPanel(
                editor = ServerTagEditorUiState(
                    serverId = server.id,
                    serverName = server.name,
                    tags = currentTags,
                    lastPersistedTags = currentTags,
                ),
                systemTags = emptyList(),
                onTagsChanged = { tags ->
                    updatedTags = tags
                    currentTags = tags
                },
                onDismiss = {},
            )
        }

        val input = composeRule.onNode(hasSetTextAction())
        input.performTextInput("4K")
        input.performImeAction()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        val duplicateErrorNode = composeRule.onNode(
            hasText("标签「4K」已存在") and hasAnyAncestor(isDialog()),
        )
        duplicateErrorNode.assertIsDisplayed()
        assertEquals(
            LiveRegionMode.Assertive,
            duplicateErrorNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion),
        )
        maybeSaveEnvScreenshot("tag-editor-duplicate-error.png", dialogTitle = "编辑标签 · ${server.name}")

        composeRule.onNode(hasContentDescription("关闭") and hasAnyAncestor(isDialog()))
            .performClick()
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("标签「4K」已存在").assertDoesNotExist()

        input.performTextClearance()
        input.performTextInput("HDR")
        input.performImeAction()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        assertEquals(listOf("4K", "HDR"), updatedTags)
        composeRule.onNodeWithText("标签「4K」已存在").assertDoesNotExist()
    }

    @Test
    fun tagEditorMessageEmitsSnackbarWithAssertiveLiveRegion() {
        val server = testServers(1).single()
        val snackbarManager = AppSnackbarManager()
        composeRule.mainClock.autoAdvance = false
        setContentWithSnackbar(snackbarManager) {
            ServerTagEditorPanel(
                editor = ServerTagEditorUiState(
                    serverId = server.id,
                    serverName = server.name,
                    tags = listOf("4K"),
                    lastPersistedTags = listOf("4K"),
                    message = "标签保存失败",
                ),
                systemTags = emptyList(),
                onTagsChanged = {},
                onDismiss = {},
            )
        }

        val messageNode = composeRule.onNode(
            hasText("标签保存失败") and hasAnyAncestor(isDialog()),
        )
        messageNode.assertIsDisplayed()
        assertEquals(
            LiveRegionMode.Assertive,
            messageNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion),
        )
    }

    @Test
    fun serverLoginDialogStatusMessageEmitsSnackbarAndLocalizesRequiredErrors() {
        var language by mutableStateOf(AppDisplayLanguage.SimplifiedChinese)
        var operation by mutableStateOf(ServerManagementOperation.Idle)
        var dialogMessage by mutableStateOf<ServerManagementDialogMessage?>(
            ServerManagementDialogMessage(
                text = "Connection timed out",
                type = ServerManagementDialogMessageType.Error,
            ),
        )
        val snackbarManager = AppSnackbarManager()
        composeRule.mainClock.autoAdvance = false
        setContentWithSnackbar(snackbarManager) {
            CompositionLocalProvider(LocalAppDisplayLanguage provides language) {
                ServerLoginDialog(
                    title = "Add Server",
                    initialServerUrl = "",
                    initialServerName = "",
                    operation = operation,
                    message = dialogMessage,
                    confirmText = "Confirm",
                    onDismiss = {},
                    onDialogMessageCleared = { dialogMessage = null },
                    onTestConnection = {},
                    onLogin = { _, _, _, _, _ -> },
                )
            }
        }

        val initialErrorNode = composeRule.onNode(
            hasText("Connection timed out") and hasAnyAncestor(isDialog()),
        )
        initialErrorNode.assertIsDisplayed()
        assertEquals(
            LiveRegionMode.Assertive,
            initialErrorNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion),
        )
        assertNull(dialogMessage)
        composeRule.onNode(hasContentDescription("关闭") and hasAnyAncestor(isDialog()))
            .performClick()
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()

        val addressBeforeSubmit = composeRule.onNode(hasSetTextAction() and hasText("服务器地址"))
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Error)
        assertNull(addressBeforeSubmit, "Reserved blank supporting text must not expose error semantics before validation")

        operation = ServerManagementOperation.TestingConnection
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
        val testingNode = composeRule.onNode(
            hasText("正在测试连接…") and hasAnyAncestor(isDialog()),
        )
        testingNode.assertIsDisplayed()
        assertEquals(
            LiveRegionMode.Polite,
            testingNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion),
        )

        operation = ServerManagementOperation.Idle
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Confirm").performClick()
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()

        assertEquals(3, composeRule.onAllNodesWithText("必填").fetchSemanticsNodes().size)
        assertEquals(
            "必填",
            composeRule.onNode(hasSetTextAction() and hasText("服务器地址"))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
        )
        assertNull(
            composeRule.onNode(hasSetTextAction() and hasText("密码"))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
            "Password field must remain optional and must not expose required error semantics on submit",
        )
        maybeSaveEnvScreenshot("server-login-validation-zh.png", dialogTitle = "Add Server")

        language = AppDisplayLanguage.English
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
        assertEquals(3, composeRule.onAllNodesWithText("Required").fetchSemanticsNodes().size)
        assertEquals(
            "Required",
            composeRule.onNode(hasSetTextAction() and hasText("Server address"))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
        )
        assertNull(
            composeRule.onNode(hasSetTextAction() and hasText("Password"))
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Error),
            "Password field must remain optional in English locale as well",
        )
        maybeSaveEnvScreenshot("server-login-validation-en.png", dialogTitle = "Add Server")
    }

    @Test
    fun serverLoginDialogAllowsEmptyPasswordOnBlurAndSubmitWhileValidatingRequiredFields() {
        var submittedUrl: String? = null
        var submittedUsername: String? = null
        var submittedPassword: String? = null
        var loginCalls = 0

        setContent {
            CompositionLocalProvider(LocalAppDisplayLanguage provides AppDisplayLanguage.SimplifiedChinese) {
                ServerLoginDialog(
                    title = "Add Server",
                    initialServerUrl = "",
                    initialServerName = "",
                    operation = ServerManagementOperation.Idle,
                    message = null,
                    confirmText = "Confirm",
                    onDismiss = {},
                    onDialogMessageCleared = {},
                    onTestConnection = {},
                    onLogin = { _, url, _, username, password ->
                        loginCalls += 1
                        submittedUrl = url
                        submittedUsername = username
                        submittedPassword = password
                    },
                )
            }
        }

        val addressField = composeRule.onNode(hasSetTextAction() and hasText("服务器地址"))
        val portField = composeRule.onNode(hasSetTextAction() and hasText("端口"))
        val usernameField = composeRule.onNode(hasSetTextAction() and hasText("用户名"))
        val passwordField = composeRule.onNode(hasSetTextAction() and hasText("密码"))

        // Focus then blur the blank password field by moving focus to username; must not show required error.
        passwordField.performClick()
        composeRule.waitForIdle()
        usernameField.performClick()
        composeRule.waitForIdle()

        assertEquals(0, composeRule.onAllNodesWithText("必填").fetchSemanticsNodes().size)
        assertNull(
            passwordField.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error),
            "Blurring a blank password field must not produce a required validation error",
        )

        // Row alignment: username and password fields should share the same vertical bounds.
        val usernameBounds = usernameField.getUnclippedBoundsInRoot()
        val passwordBounds = passwordField.getUnclippedBoundsInRoot()
        assertEquals(usernameBounds.top, passwordBounds.top, "Username and password fields must stay top-aligned")
        assertEquals(usernameBounds.bottom, passwordBounds.bottom, "Username and password fields must share height")

        // Fill address and port, leave username and password blank -> submit must still be blocked by missing username.
        addressField.performTextInput("https://example.test")
        portField.performTextClearance()
        portField.performTextInput("8096")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(0, loginCalls)
        assertEquals(1, composeRule.onAllNodesWithText("必填").fetchSemanticsNodes().size)
        assertEquals(
            "必填",
            usernameField.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error),
        )
        assertNull(passwordField.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error))

        // Fill username while keeping password empty -> submit must succeed with password == "".
        usernameField.performTextInput("demo")
        composeRule.waitForIdle()
        maybeSaveEnvScreenshot("server-login-empty-password.png", dialogTitle = "Add Server")
        composeRule.onNodeWithText("Confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(1, loginCalls)
        assertEquals("https://example.test:8096", submittedUrl)
        assertEquals("demo", submittedUsername)
        assertEquals("", submittedPassword)
        assertEquals(0, composeRule.onAllNodesWithText("必填").fetchSemanticsNodes().size)
    }

    private fun setContentWithSnackbar(
        snackbarManager: AppSnackbarManager,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ) {
        composeRule.setContent {
            CompositionLocalProvider(LocalAppSnackbarManager provides snackbarManager) {
                MaterialTheme {
                    androidx.compose.material3.Surface(
                        modifier = Modifier.size(width = 640.dp, height = 480.dp),
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            content()
                            AppSnackbarHost(
                                manager = snackbarManager,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.waitForIdle()
    }

    private fun setContent(content: @androidx.compose.runtime.Composable () -> Unit) {
        composeRule.setContent {
            MaterialTheme {
                androidx.compose.material3.Surface(
                    modifier = Modifier.size(width = 640.dp, height = 480.dp),
                ) {
                    content()
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun saveDialogScreenshot(fileName: String, dialogTitle: String) {
        val image = composeRule.onNode(
            isRoot() and hasAnyDescendant(hasText(dialogTitle)),
        ).captureToImage().toAwtImage()
        val colors = buildSet {
            for (y in 0 until image.height) {
                for (x in 0 until image.width) {
                    add(image.getRGB(x, y))
                }
            }
        }
        assertTrue(colors.size > 1, "dialog screenshot is monochrome")

        val output = File("build/reports/server-management-dialog-layout/$fileName").absoluteFile
        output.parentFile.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }

    private fun maybeSaveEnvScreenshot(fileName: String, dialogTitle: String) {
        val dir = System.getenv("YANAMIX_SCREENSHOT_DIR") ?: return
        val image = composeRule.onNode(
            isRoot() and hasAnyDescendant(hasText(dialogTitle)),
        ).captureToImage().toAwtImage()
        val output = File(dir, fileName)
        output.parentFile?.mkdirs()
        assertTrue(ImageIO.write(image, "png", output), "failed to write $output")
    }

    private fun testServers(count: Int): List<ServerProfile> = List(count) { index ->
        ServerProfile(
            id = ServerId("dialog-server-$index"),
            name = "服务器 $index",
            baseUrl = "https://server-$index.example.test",
            type = ServerType.Emby,
            loggedIn = true,
            participatesInAggregation = index % 2 == 0,
        )
    }
}
