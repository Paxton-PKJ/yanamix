package me.paxton.yanamix.window

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.appshell.DetachedWindowSpec
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.theme.DarkColorScheme
import me.paxton.yanamix.ui.foundation.theme.YanamixTheme

class DesktopDetachedWindowSnackbarTest {

    private fun ImageComposeScene.hasText(expected: String): Boolean {
        fun visit(node: SemanticsNode): Boolean {
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty()
            if (texts.any { it.text == expected }) return true
            return node.children.any { visit(it) }
        }
        return semanticsOwners.any { owner -> visit(owner.unmergedRootSemanticsNode) }
    }

    @Test
    fun detachedWindowContentMountsScopedSnackbarHostThatDisplaysAndDismissesMessages() {
        val mainWindowManager = AppSnackbarManager()
        var detachedManager: AppSnackbarManager? = null

        val spec = DetachedWindowSpec(
            title = "Detached Tool",
            alwaysOnTop = false,
            focusRequest = 0,
            onCloseRequest = {},
            content = {
                YanamixTheme(colorScheme = DarkColorScheme) {
                    val manager = LocalAppSnackbarManager.current
                    SideEffect { detachedManager = manager }
                    Text("Detached body")
                }
            },
        )

        val scene = ImageComposeScene(width = 720, height = 480) {
            CompositionLocalProvider(LocalAppSnackbarManager provides mainWindowManager) {
                DesktopDetachedWindowContent(spec = spec)
            }
        }
        try {
            scene.render(0L)
            scene.render(16_000_000L)

            val windowManager = assertNotNull(detachedManager)
            assertNotSame(mainWindowManager, windowManager, "Detached window must scope its own AppSnackbarManager")
            assertTrue(scene.hasText("Detached body"))

            // Show a snackbar scoped to the detached window.
            runBlocking {
                windowManager.show(
                    AppSnackbarMessage(
                        text = "Logs copied",
                        severity = AppSnackbarSeverity.Success,
                        duration = SnackbarDuration.Indefinite,
                    ),
                )
            }
            repeat(5) { frame ->
                scene.render((frame + 2) * 16_000_000L)
            }
            assertTrue(scene.hasText("Logs copied"), "Detached window AppSnackbarHost should display scoped message")

            // Dismiss via the detached window manager and verify removal after M3 fade-out animation.
            assertTrue(windowManager.tryDismissCurrent())
            var timeNs = 200_000_000L
            repeat(20) {
                timeNs += 50_000_000L
                scene.render(timeNs)
            }
            assertFalse(scene.hasText("Logs copied"), "Dismissed snackbar should disappear from detached window")
        } finally {
            scene.close()
        }
    }
}
