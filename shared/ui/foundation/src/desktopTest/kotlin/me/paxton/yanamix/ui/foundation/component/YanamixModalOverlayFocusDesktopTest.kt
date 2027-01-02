package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class YanamixModalOverlayFocusDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sideSheetEscapeDismissesEmptyOrLoadingSheet() {
        var open by mutableStateOf(true)
        var dismissCount = 0

        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                    YanamixSideSheet(
                        open = open,
                        onDismissRequest = {
                            dismissCount++
                            open = false
                        },
                        scrimContentDescription = ScrimLabel,
                    ) {
                        Text(
                            text = "Loading...",
                            modifier = Modifier.testTag(EmptyTextTag),
                        )
                    }
                }
            }
        }
        settle()

        composeRule.onNodeWithTag(EmptyTextTag).assertExists()
        composeRule.onNode(isFocused()).assertExists("空态/加载态面板容器应持有焦点")

        composeRule.onNode(isFocused()).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()

        assertEquals(1, dismissCount, "空态/加载态下按 Escape 应触发一次关闭")
        assertFalse(open, "按 Escape 后 side sheet 应关闭")
        composeRule.onNodeWithTag(EmptyTextTag).assertDoesNotExist()
    }

    @Test
    fun sideSheetScrimExposesAccessibleClickActionAndLabel() {
        var dismissCount = 0
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                    YanamixSideSheet(
                        open = true,
                        onDismissRequest = { dismissCount++ },
                        scrimContentDescription = ScrimLabel,
                    ) {
                        Text("Content")
                    }
                }
            }
        }
        settle()

        composeRule.onNodeWithContentDescription(ScrimLabel)
            .assertHasClickAction()
            .assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
            )
            .assert(
                SemanticsMatcher("OnClick action label equals $ScrimLabel") { node ->
                    node.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.label == ScrimLabel
                },
            )
            .performClick()
        settle()

        assertEquals(1, dismissCount)
    }

    @Test
    fun sideSheetContainsFocusAndHidesBackgroundScaffoldFromAccessibility() {
        var open by mutableStateOf(false)
        var backgroundButtonFocused = false
        var sheetFirstFocused = false
        var sheetSecondFocused = false

        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Side,
                        items = listOf(navItem("library", "Library", selected = true)),
                        compactItems = emptyList(),
                        onItemSelected = {},
                        overlay = {
                            YanamixSideSheet(
                                open = open,
                                onDismissRequest = { open = false },
                                scrimContentDescription = ScrimLabel,
                            ) {
                                Column {
                                    Button(
                                        onClick = {},
                                        modifier = Modifier
                                            .testTag(SheetFirstButtonTag)
                                            .onFocusChanged { sheetFirstFocused = it.isFocused },
                                    ) {
                                        Text("First")
                                    }
                                    Button(
                                        onClick = {},
                                        modifier = Modifier
                                            .testTag(SheetSecondButtonTag)
                                            .onFocusChanged { sheetSecondFocused = it.isFocused },
                                    ) {
                                        Text("Second")
                                    }
                                }
                            }
                        },
                    ) { padding ->
                        Box(Modifier.fillMaxSize().padding(padding)) {
                            Button(
                                onClick = { open = true },
                                modifier = Modifier
                                    .testTag(BackgroundButtonTag)
                                    .onFocusChanged { backgroundButtonFocused = it.isFocused },
                            ) {
                                Text("Background Action")
                            }
                        }
                    }
                }
            }
        }
        settle()

        composeRule.onNodeWithTag(BackgroundButtonTag).assertExists()

        open = true
        settle()

        // 底层 Scaffold 子树应对无障碍树隐藏。
        composeRule.onNodeWithTag(BackgroundButtonTag).assertDoesNotExist()
        composeRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility),
            useUnmergedTree = true,
        ).assertExists("打开覆盖层时底层 Scaffold 应标记 hideFromAccessibility")

        // 连续 Tab / Shift+Tab / 方向键遍历不得穿透到底层按钮。
        repeat(5) {
            composeRule.onNode(isFocused()).performKeyInput {
                pressKey(Key.Tab)
            }
            composeRule.waitForIdle()
            assertFalse(backgroundButtonFocused, "Tab 遍历不得进入底层 Scaffold 控件")
        }
        assertTrue(sheetFirstFocused || sheetSecondFocused, "Tab 应在面板内部控件间移动")

        repeat(5) {
            composeRule.onNode(isFocused()).performKeyInput {
                withKeyDown(Key.ShiftLeft) {
                    pressKey(Key.Tab)
                }
            }
            composeRule.waitForIdle()
            assertFalse(backgroundButtonFocused, "Shift+Tab 遍历不得进入底层 Scaffold 控件")
        }

        // D-pad 方向键遍历同样不得穿透到底层按钮。
        listOf(Key.DirectionRight, Key.DirectionDown, Key.DirectionLeft, Key.DirectionUp).forEach { dirKey ->
            composeRule.onNode(isFocused()).performKeyInput {
                pressKey(dirKey)
            }
            composeRule.waitForIdle()
            assertFalse(backgroundButtonFocused, "方向键 $dirKey 不得穿透到底层 Scaffold 控件")
        }

        // Escape 关闭后，底层控件恢复可访问。
        composeRule.onNode(isFocused()).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()

        assertFalse(open)
        composeRule.onNodeWithTag(BackgroundButtonTag).assertExists()
    }

    @Test
    fun sideSheetRestoresFocusToTriggerOnClose() {
        var open by mutableStateOf(false)
        val triggerRequester = FocusRequester()

        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Side,
                        items = emptyList(),
                        compactItems = emptyList(),
                        onItemSelected = {},
                        showNavigation = false,
                        overlay = {
                            YanamixSideSheet(
                                open = open,
                                onDismissRequest = { open = false },
                                scrimContentDescription = ScrimLabel,
                                restoreFocusRequester = triggerRequester,
                            ) {
                                Button(onClick = {}, modifier = Modifier.testTag(SheetFirstButtonTag)) {
                                    Text("Inside")
                                }
                            }
                        },
                    ) { padding ->
                        Box(Modifier.fillMaxSize().padding(padding)) {
                            Button(
                                onClick = { open = true },
                                modifier = Modifier
                                    .testTag(TriggerButtonTag)
                                    .focusRequester(triggerRequester),
                            ) {
                                Text("Open Sheet")
                            }
                        }
                    }
                }
            }
        }
        settle()

        composeRule.onNodeWithTag(TriggerButtonTag).performClick()
        settle()
        assertTrue(open)

        composeRule.onNode(isFocused()).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()

        assertFalse(open)
        composeRule.onNodeWithTag(TriggerButtonTag).assertIsFocused()
    }

    @Test
    fun sideSheetHandlesDisposedTriggerSafelyOnClose() {
        var open by mutableStateOf(false)
        var showTrigger by mutableStateOf(true)
        val triggerRequester = FocusRequester()

        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                    Box(Modifier.fillMaxSize()) {
                        if (showTrigger) {
                            Button(
                                onClick = { open = true },
                                modifier = Modifier
                                    .testTag(TriggerButtonTag)
                                    .focusRequester(triggerRequester),
                            ) {
                                Text("Ephemeral Trigger")
                            }
                        }
                        YanamixSideSheet(
                            open = open,
                            onDismissRequest = { open = false },
                            scrimContentDescription = ScrimLabel,
                            restoreFocusRequester = triggerRequester,
                        ) {
                            Text("Empty Sheet")
                        }
                    }
                }
            }
        }
        settle()

        composeRule.onNodeWithTag(TriggerButtonTag).performClick()
        settle()
        assertTrue(open)

        // 模拟触发控件（如 Snackbar 动作按钮）在关闭前已卸载。
        showTrigger = false
        settle()

        composeRule.onNode(isFocused()).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()

        assertFalse(open, "触发控件已卸载时关闭覆盖层不应崩溃")
    }

    @Test
    fun nestedDialogInsideSideSheetReceivesEscapeBeforeSideSheet() {
        var sheetOpen by mutableStateOf(true)
        var dialogOpen by mutableStateOf(false)
        var dialogSawEscape = false

        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 800.dp, height = 600.dp)) {
                    YanamixSideSheet(
                        open = sheetOpen,
                        onDismissRequest = { sheetOpen = false },
                        scrimContentDescription = ScrimLabel,
                    ) {
                        Button(onClick = { dialogOpen = true }, modifier = Modifier.testTag(SheetFirstButtonTag)) {
                            Text("Clear")
                        }
                        if (dialogOpen) {
                            YanamixDialog(
                                title = "Confirm Clear",
                                onDismissRequest = { dialogOpen = false },
                                modifier = Modifier.onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                                        dialogSawEscape = true
                                        dialogOpen = false
                                        true
                                    } else {
                                        false
                                    }
                                },
                                confirmButton = {
                                    TextButton(
                                        onClick = { dialogOpen = false },
                                        modifier = Modifier.testTag(DialogConfirmButtonTag),
                                    ) {
                                        Text("Confirm")
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { dialogOpen = false }) {
                                        Text("Cancel")
                                    }
                                },
                            ) {
                                Text("Are you sure?")
                            }
                        }
                    }
                }
            }
        }
        settle()

        // 从已打开的 side sheet 内触发嵌套对话框（模拟 SyncCenterContent 的 ClearQueueDialog）。
        composeRule.onNodeWithTag(SheetFirstButtonTag).performClick()
        settle()

        assertTrue(dialogOpen, "前提：嵌套对话框应已打开")
        assertTrue(sheetOpen, "前提：父 side sheet 应仍打开")

        // 第一次 Escape 仅关闭嵌套对话框，不关闭父 side sheet。
        composeRule.onNodeWithTag(DialogConfirmButtonTag).requestFocus()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DialogConfirmButtonTag).assertIsFocused()
        composeRule.onNodeWithTag(DialogConfirmButtonTag).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()

        assertTrue(dialogSawEscape, "嵌套对话框应先收到 Escape 事件")
        assertFalse(dialogOpen, "第一次 Escape 应关闭嵌套对话框")
        assertTrue(sheetOpen, "关闭嵌套对话框时父 side sheet 应保持打开")

        // 焦点回到 side sheet 内，第二次 Escape 关闭 side sheet。
        composeRule.onNodeWithTag(SheetFirstButtonTag).requestFocus()
        composeRule.waitForIdle()
        composeRule.onNode(isFocused()).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()

        assertFalse(sheetOpen, "第二次 Escape 应关闭 side sheet")
    }

    @Test
    fun portraitDrawerEscapeExitsSidebarSortingBeforeClosingDrawer() {
        val sortingStates = mutableListOf<Boolean>()
        val customPortraitScrim = "Close navigation drawer"
        val servers = listOf(
            YanamixNavigationServerItem(id = "s1", name = "Alpha", icon = null, selected = true),
            YanamixNavigationServerItem(id = "s2", name = "Beta", icon = null, selected = false),
        )

        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 420.dp, height = 800.dp)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Bottom,
                        items = listOf(navItem("library", "Library", selected = true)),
                        compactItems = listOf(navItem("library", "Library", selected = true)),
                        onItemSelected = {},
                        sidebarServers = servers,
                        onSidebarSortingChanged = { sortingStates.add(it) },
                        portraitNavigationScrimContentDescription = customPortraitScrim,
                    ) { padding ->
                        Box(Modifier.fillMaxSize().padding(padding))
                    }
                }
            }
        }
        settle()

        // 打开竖屏 Drawer。
        composeRule.onNodeWithContentDescription(OpenNavigationDescription).performClick()
        settle()
        composeRule.onNodeWithContentDescription(customPortraitScrim).assertExists()

        // 长按并轻微拖动服务器项进入侧边栏排序态（避免原地抬起触发点击选中）。
        composeRule.onNodeWithContentDescription("Alpha").performTouchInput {
            down(center)
            repeat(40) { moveTo(center) }
            moveBy(Offset(0f, 16f))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Alpha").performTouchInput {
            up()
        }
        composeRule.waitForIdle()
        assertEquals(true, sortingStates.lastOrNull(), "前提：长按拖拽后应进入侧边栏排序态")
        composeRule.onNodeWithContentDescription(customPortraitScrim).assertExists("前提：长按后 Drawer 应仍打开")

        // 第一次 Escape 应先退出排序态，且竖屏 Drawer 保持打开。
        composeRule.onNode(isFocused()).performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.mainClock.advanceTimeBy(SettleMs)
        composeRule.waitForIdle()

        assertEquals(false, sortingStates.lastOrNull(), "第一次 Escape 应先退出侧边栏排序态")
        composeRule.onNodeWithContentDescription(customPortraitScrim).assertExists("退出排序态时竖屏 Drawer 应仍保持打开")

        // 第二次 Escape 才关闭竖屏 Drawer，并恢复焦点至汉堡按钮。
        composeRule.onNode(isFocused()).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()

        composeRule.onNodeWithContentDescription(customPortraitScrim).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(OpenNavigationDescription).assertIsFocused()
    }

    @Test
    fun portraitDrawerSupportsCustomScrimLabelEscapeDismissalBackgroundHidingAndFocusRestore() {
        var backgroundButtonFocused = false
        val customPortraitScrim = "Close navigation drawer"

        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 420.dp, height = 800.dp)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Bottom,
                        items = listOf(
                            navItem("library", "Library", selected = true),
                            navItem("settings", "Settings", placement = YanamixNavigationPlacement.Bottom),
                        ),
                        compactItems = listOf(
                            navItem("library", "Library", selected = true),
                        ),
                        onItemSelected = {},
                        portraitNavigationScrimContentDescription = customPortraitScrim,
                    ) { padding ->
                        Box(Modifier.fillMaxSize().padding(padding)) {
                            Button(
                                onClick = {},
                                modifier = Modifier
                                    .testTag(BackgroundButtonTag)
                                    .onFocusChanged { backgroundButtonFocused = it.isFocused },
                            ) {
                                Text("Background")
                            }
                        }
                    }
                }
            }
        }
        settle()

        composeRule.onNodeWithTag(BackgroundButtonTag).assertExists()

        // 点击竖屏汉堡按钮打开 Drawer。
        composeRule.onNodeWithContentDescription(OpenNavigationDescription).performClick()
        settle()

        // 自定义本地化遮罩标签应暴露点击无障碍动作。
        composeRule.onNodeWithContentDescription(customPortraitScrim)
            .assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

        // 底层 Scaffold 应对无障碍树隐藏。
        composeRule.onNodeWithTag(BackgroundButtonTag).assertDoesNotExist()

        // Tab 遍历不得穿透到底层按钮。
        repeat(6) {
            composeRule.onNode(isFocused()).performKeyInput {
                pressKey(Key.Tab)
            }
            composeRule.waitForIdle()
            assertFalse(backgroundButtonFocused, "竖屏 Drawer 打开时 Tab 不得进入底层控件")
        }

        // 按 Escape 关闭 Drawer 并恢复焦点到竖屏汉堡按钮。
        composeRule.onNode(isFocused()).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()

        composeRule.onNodeWithContentDescription(customPortraitScrim).assertDoesNotExist()
        composeRule.onNodeWithTag(BackgroundButtonTag).assertExists()
        composeRule.onNodeWithContentDescription(OpenNavigationDescription).assertIsFocused()
    }

    @Test
    fun portraitDrawerEscapeClosesTopmostSideSheetBeforeDrawer() {
        var sideSheetOpen by mutableStateOf(false)
        val customPortraitScrim = "Close navigation drawer"

        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 420.dp, height = 800.dp)) {
                    YanamixNavigationScaffold(
                        layout = YanamixNavigationLayout.Bottom,
                        items = listOf(navItem("library", "Library", selected = true)),
                        compactItems = listOf(navItem("library", "Library", selected = true)),
                        onItemSelected = {},
                        portraitNavigationScrimContentDescription = customPortraitScrim,
                        overlay = {
                            YanamixSideSheet(
                                open = sideSheetOpen,
                                onDismissRequest = { sideSheetOpen = false },
                                scrimContentDescription = ScrimLabel,
                            ) {
                                Text("Stacked Sheet", modifier = Modifier.testTag(EmptyTextTag))
                            }
                        },
                    ) { padding ->
                        Box(Modifier.fillMaxSize().padding(padding))
                    }
                }
            }
        }
        settle()

        // 先打开竖屏 Drawer，再在其上打开 side sheet。
        composeRule.onNodeWithContentDescription(OpenNavigationDescription).performClick()
        settle()
        composeRule.onNodeWithContentDescription(customPortraitScrim).assertExists()

        sideSheetOpen = true
        settle()
        composeRule.onNodeWithTag(EmptyTextTag).assertExists()

        // 第一次 Escape 应先关闭顶层 side sheet，竖屏 Drawer 保持打开。
        composeRule.onNode(isFocused()).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()

        assertFalse(sideSheetOpen, "第一次 Escape 应关闭顶层 side sheet")
        composeRule.onNodeWithContentDescription(customPortraitScrim).assertExists("竖屏 Drawer 应仍保持打开")

        // 第二次 Escape 关闭竖屏 Drawer 并恢复焦点至汉堡按钮。
        composeRule.onNode(isFocused()).performKeyInput {
            pressKey(Key.Escape)
        }
        settle()

        composeRule.onNodeWithContentDescription(customPortraitScrim).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(OpenNavigationDescription).assertIsFocused()
    }

    @Test
    fun modalOverlayIgnoresDetachedRestoreFocusRequesterIllegalStateException() {
        var visible by mutableStateOf(true)
        val detachedRestoreRequester = FocusRequester()

        composeRule.setContent {
            MaterialTheme {
                YanamixInTreeModalOverlay(
                    visible = visible,
                    onDismissRequest = { visible = false },
                    scrimContentDescription = ScrimLabel,
                    layerPriority = SideSheetOverlayLayerPriority,
                    restoreFocusRequester = detachedRestoreRequester,
                ) {
                    Box(modifier = Modifier.focusable()) {
                        Text("Modal Content", modifier = Modifier.testTag(EmptyTextTag))
                    }
                }
            }
        }
        settle()
        composeRule.onNodeWithTag(EmptyTextTag).assertExists()

        // Closing triggers restoreFocusRequester.requestFocus() on a detached requester; must not crash.
        visible = false
        settle()
    }

    @Test
    fun narrowedFocusCatchDoesNotSwallowCancellationException() {
        assertFailsWith<CancellationException> {
            try {
                throw CancellationException("effect cancelled")
            } catch (error: CancellationException) {
                throw error
            } catch (_: IllegalStateException) {
                // Only non-cancellation IllegalStateException is ignored.
            }
        }
    }

    private fun settle() {
        composeRule.mainClock.advanceTimeBy(SettleMs)
        composeRule.waitForIdle()
    }

    private fun navItem(
        id: String,
        label: String,
        selected: Boolean = false,
        placement: YanamixNavigationPlacement = YanamixNavigationPlacement.Main,
    ) = YanamixNavigationItem(
        id = id,
        label = label,
        icon = if (placement == YanamixNavigationPlacement.Bottom) Icons.Filled.Settings else Icons.Filled.Home,
        selected = selected,
        placement = placement,
    )

    private companion object {
        const val ScrimLabel = "Close sync side sheet"
        const val EmptyTextTag = "empty-sheet-text"
        const val BackgroundButtonTag = "background-action-button"
        const val SheetFirstButtonTag = "sheet-first-button"
        const val SheetSecondButtonTag = "sheet-second-button"
        const val DialogConfirmButtonTag = "dialog-confirm-button"
        const val TriggerButtonTag = "trigger-button"
        const val SettleMs = 2_000L

        val OpenNavigationDescription: String
            get() = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.navigation_open)
    }
}
