package me.paxton.yanamix.appshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.ui.adaptive.InputMode
import me.paxton.yanamix.ui.adaptive.LocalInputMode
import me.paxton.yanamix.ui.foundation.shortcut.DesktopBackHandler
import me.paxton.yanamix.ui.foundation.shortcut.DesktopShortcutRegistry
import me.paxton.yanamix.ui.foundation.shortcut.LocalDesktopShortcutRegistry
import me.paxton.yanamix.ui.foundation.shortcut.ShortcutKeyEvent

@OptIn(ExperimentalTestApi::class)
class DesktopShortcutNavigationTest {

    private fun press(
        registry: DesktopShortcutRegistry,
        key: Key,
        isCtrlPressed: Boolean = false,
        isAltPressed: Boolean = false,
    ): Boolean {
        val handled = registry.dispatch(
            ShortcutKeyEvent(
                key = key,
                type = KeyEventType.KeyDown,
                isCtrlPressed = isCtrlPressed,
                isAltPressed = isAltPressed,
            ),
        )
        registry.dispatch(
            ShortcutKeyEvent(
                key = key,
                type = KeyEventType.KeyUp,
                isCtrlPressed = isCtrlPressed,
                isAltPressed = isAltPressed,
            ),
        )
        return handled
    }

    @Test
    fun ctrlKAndCtrlFNavigateToSearchAndAltLeftOrEscapeFollowLifoBackStack() = runComposeUiTest {
        val registry = DesktopShortcutRegistry()
        var sidebarSorting by mutableStateOf(true)
        var syncSheetOpen by mutableStateOf(true)
        var frostedPreviewOpen by mutableStateOf(true)
        var searchNavigations = 0
        var fallbackBacks = 0
        var canFallbackBack = true

        setContent {
            CompositionLocalProvider(
                LocalInputMode provides InputMode.Pointer,
                LocalDesktopShortcutRegistry provides registry,
            ) {
                DesktopAppShellShortcuts(
                    registry = registry,
                    isPageLocked = false,
                    isSplash = false,
                    onBeforeNavigateSearch = {
                        syncSheetOpen = false
                        sidebarSorting = false
                    },
                    onNavigateSearch = { searchNavigations++ },
                    onFallbackBack = {
                        if (canFallbackBack) {
                            fallbackBacks++
                            true
                        } else {
                            false
                        }
                    },
                )
                // LIFO registration order matching App.kt: sidebar sorting -> sync sheet -> frosted preview.
                DesktopBackHandler(registry.backDispatcher, enabled = sidebarSorting) {
                    sidebarSorting = false
                }
                DesktopBackHandler(registry.backDispatcher, enabled = syncSheetOpen) {
                    syncSheetOpen = false
                }
                DesktopBackHandler(registry.backDispatcher, enabled = frostedPreviewOpen && !syncSheetOpen) {
                    frostedPreviewOpen = false
                }
                Box(Modifier.fillMaxSize())
            }
        }
        waitForIdle()

        // Sync sheet is open (so frosted preview explicitly yields, matching AppSettingsRoutes.kt).
        assertTrue(press(registry, Key.Escape))
        waitForIdle()
        assertFalse(syncSheetOpen)
        assertTrue(frostedPreviewOpen)
        assertTrue(sidebarSorting)
        assertEquals(0, fallbackBacks)

        // Next Escape closes frosted preview (registered after sidebar sorting -> LIFO priority).
        assertTrue(press(registry, Key.Escape))
        waitForIdle()
        assertFalse(frostedPreviewOpen)
        assertTrue(sidebarSorting)
        assertEquals(0, fallbackBacks)

        // Next Escape exits sidebar sorting.
        assertTrue(press(registry, Key.Escape))
        waitForIdle()
        assertFalse(sidebarSorting)
        assertEquals(0, fallbackBacks)

        // Next Alt+Left falls back to nav.goBack().
        assertTrue(press(registry, Key.DirectionLeft, isAltPressed = true))
        waitForIdle()
        assertEquals(1, fallbackBacks)

        // When already at tab root, fallback returns false.
        canFallbackBack = false
        assertFalse(press(registry, Key.Escape))

        // Ctrl+K and Ctrl+F navigate to Search.
        assertTrue(press(registry, Key.K, isCtrlPressed = true))
        assertTrue(press(registry, Key.F, isCtrlPressed = true))
        assertEquals(2, searchNavigations)
    }

    @Test
    fun pageLockSuppressesGlobalNavigationAndBackShortcutsAndPreservesF5() = runComposeUiTest {
        val registry = DesktopShortcutRegistry()
        var locked by mutableStateOf(true)
        var searchNavigations = 0
        var fallbackBacks = 0

        setContent {
            CompositionLocalProvider(
                LocalInputMode provides InputMode.Pointer,
                LocalDesktopShortcutRegistry provides registry,
            ) {
                DesktopAppShellShortcuts(
                    registry = registry,
                    isPageLocked = locked,
                    isSplash = false,
                    onBeforeNavigateSearch = {},
                    onNavigateSearch = { searchNavigations++ },
                    onFallbackBack = {
                        fallbackBacks++
                        true
                    },
                )
                Box(Modifier.fillMaxSize())
            }
        }
        waitForIdle()

        // Locked: Ctrl+K, Ctrl+F, Alt+Left, Escape are all suppressed.
        assertFalse(press(registry, Key.K, isCtrlPressed = true))
        assertFalse(press(registry, Key.F, isCtrlPressed = true))
        assertFalse(press(registry, Key.DirectionLeft, isAltPressed = true))
        assertFalse(press(registry, Key.Escape))
        assertEquals(0, searchNavigations)
        assertEquals(0, fallbackBacks)

        // Unlock: F5 is never consumed by the shortcut registry (preserved for YanamixRefreshablePage).
        locked = false
        waitForIdle()
        assertFalse(press(registry, Key.F5))
        assertTrue(press(registry, Key.K, isCtrlPressed = true))
        assertEquals(1, searchNavigations)
    }
}
