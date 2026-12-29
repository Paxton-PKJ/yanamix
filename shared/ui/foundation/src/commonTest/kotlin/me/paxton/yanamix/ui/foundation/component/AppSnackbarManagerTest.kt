package me.paxton.yanamix.ui.foundation.component

import kotlinx.coroutines.test.runTest
import androidx.compose.material3.SnackbarDuration
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppSnackbarManagerTest {
    /**
     * P4f's zero-placeholder contract: Failed is rare (transient failures retry, auth uses
     * Blocked, and only permanent 4xx becomes Failed), so an idle host must add no persistent chrome.
     */
    @Test
    fun idleManagerDoesNotEmitPlaceholderSnackbar() = runTest {
        val manager = AppSnackbarManager()

        assertFalse(manager.messages.tryReceive().isSuccess)
    }

    @Test
    fun deduplicatesQueuedMessagesByKey() = runTest {
        val manager = AppSnackbarManager()
        val first = AppSnackbarMessage(text = "first", dedupeKey = "server-1")
        val second = AppSnackbarMessage(text = "second", dedupeKey = "server-1")

        assertTrue(manager.show(first))
        assertFalse(manager.show(second))
        assertTrue(manager.messages.receive() === first)
        manager.onFinished(first)
        assertTrue(manager.show(second))
    }

    @Test
    fun blockedSnackbarRetainsActionSeverityAndLongDurationThroughQueueLifecycle() = runTest {
        val manager = AppSnackbarManager()
        val blocked = AppSnackbarMessage(
            text = "服务器因登录失效已暂停同步",
            severity = AppSnackbarSeverity.Error,
            actionLabel = "重新登录",
            duration = SnackbarDuration.Long,
            dedupeKey = "sync-blocked:server-1",
        )

        assertTrue(manager.show(blocked))
        val delivered = manager.messages.receive()
        assertTrue(delivered === blocked)
        assertTrue(delivered.severity == AppSnackbarSeverity.Error)
        assertTrue(delivered.actionLabel == "重新登录")
        assertTrue(delivered.duration == SnackbarDuration.Long)
        manager.onFinished(delivered)

        assertTrue(manager.show(blocked))
    }

    @Test
    fun messagesWithoutKeysRemainFifo() = runTest {
        val manager = AppSnackbarManager()
        val first = AppSnackbarMessage(text = "first")
        val second = AppSnackbarMessage(text = "second")

        assertTrue(manager.show(first))
        assertTrue(manager.show(second))
        assertTrue(manager.messages.receive() === first)
        manager.onFinished(first)
        assertTrue(manager.messages.receive() === second)
        manager.onFinished(second)
    }
}
