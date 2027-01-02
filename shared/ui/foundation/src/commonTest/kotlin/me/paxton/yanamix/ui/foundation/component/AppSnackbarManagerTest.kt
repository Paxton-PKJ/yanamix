package me.paxton.yanamix.ui.foundation.component

import androidx.compose.material3.SnackbarDuration
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AppSnackbarManagerTest {
    /**
     * P4f's zero-placeholder contract: Failed is rare (transient failures retry, auth uses
     * Blocked, and only permanent 4xx becomes Failed), so an idle host must add no persistent chrome.
     */
    @Test
    fun idleManagerDoesNotEmitPlaceholderSnackbar() = runTest {
        val manager = AppSnackbarManager()

        assertNull(manager.tryNextMessage())
        assertFalse(manager.dismissCurrent())
    }

    @Test
    fun deduplicatesQueuedMessagesByKey() = runTest {
        val manager = AppSnackbarManager()
        val first = AppSnackbarMessage(text = "first", dedupeKey = "server-1")
        val second = AppSnackbarMessage(text = "second", dedupeKey = "server-1")

        assertTrue(manager.show(first))
        assertFalse(manager.show(second))
        assertSame(first, manager.tryNextMessage())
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
        val delivered = manager.tryNextMessage()
        assertSame(blocked, delivered)
        assertEquals(AppSnackbarSeverity.Error, delivered?.severity)
        assertEquals("重新登录", delivered?.actionLabel)
        assertEquals(SnackbarDuration.Long, delivered?.duration)
        manager.onFinished(delivered!!)

        assertTrue(manager.show(blocked))
    }

    @Test
    fun messagesWithoutKeysRemainFifo() = runTest {
        val manager = AppSnackbarManager()
        val first = AppSnackbarMessage(text = "first")
        val second = AppSnackbarMessage(text = "second")

        assertTrue(manager.show(first))
        assertTrue(manager.show(second))
        assertSame(first, manager.tryNextMessage())
        manager.onFinished(first)
        assertSame(second, manager.tryNextMessage())
        manager.onFinished(second)
    }

    @Test
    fun boundedQueueEvictsOldestLowestSeverityMessageAndCleansDedupeKey() = runTest {
        val manager = AppSnackbarManager(maxQueueSize = 5)
        val warn1 = AppSnackbarMessage(text = "warn-1", severity = AppSnackbarSeverity.Warning, dedupeKey = "w1")
        val info1 = AppSnackbarMessage(text = "info-1", severity = AppSnackbarSeverity.Info, dedupeKey = "i1")
        val info2 = AppSnackbarMessage(text = "info-2", severity = AppSnackbarSeverity.Info, dedupeKey = "i2")
        val success1 = AppSnackbarMessage(text = "success-1", severity = AppSnackbarSeverity.Success, dedupeKey = "s1")
        val warn2 = AppSnackbarMessage(text = "warn-2", severity = AppSnackbarSeverity.Warning, dedupeKey = "w2")
        val incoming = AppSnackbarMessage(text = "success-2", severity = AppSnackbarSeverity.Success, dedupeKey = "s2")

        assertTrue(manager.show(warn1))
        assertTrue(manager.show(info1))
        assertTrue(manager.show(info2))
        assertTrue(manager.show(success1))
        assertTrue(manager.show(warn2))

        // At capacity (5), oldest lowest-severity message (info1) is evicted.
        assertTrue(manager.show(incoming))

        // Evicted dedupeKey ("i1") is immediately reusable.
        val reInfo1 = AppSnackbarMessage(text = "info-1-again", severity = AppSnackbarSeverity.Info, dedupeKey = "i1")
        assertTrue(manager.show(reInfo1)) // Evicts info2 (next oldest Info)

        val delivered = buildList {
            while (true) {
                val next = manager.tryNextMessage() ?: break
                add(next.text)
                manager.onFinished(next)
            }
        }
        assertEquals(listOf("warn-1", "success-1", "warn-2", "success-2", "info-1-again"), delivered)
    }

    @Test
    fun errorPreemptsActiveNonErrorAndJumpsAheadOfQueuedNonErrors() = runTest {
        val manager = AppSnackbarManager()
        val activeInfo = AppSnackbarMessage(text = "info-active", severity = AppSnackbarSeverity.Info, dedupeKey = "active-info")
        val queuedInfo = AppSnackbarMessage(text = "info-queued", severity = AppSnackbarSeverity.Info)
        val urgentError = AppSnackbarMessage(text = "error-urgent", severity = AppSnackbarSeverity.Error, dedupeKey = "err-1")

        assertTrue(manager.show(activeInfo))
        assertSame(activeInfo, manager.tryNextMessage())
        var dismissedCount = 0
        assertTrue(manager.registerDismissHandler(activeInfo) { dismissedCount++ })

        assertTrue(manager.show(queuedInfo))
        assertEquals(0, dismissedCount)

        // Error preempts active non-error and moves ahead of queued non-error messages.
        assertTrue(manager.show(urgentError))
        assertEquals(1, dismissedCount)

        // Preempted message's dedupeKey is released even before stale onFinished arrives.
        manager.onFinished(activeInfo)

        assertSame(urgentError, manager.tryNextMessage())
        var errorDismissedCount = 0
        assertTrue(manager.registerDismissHandler(urgentError) { errorDismissedCount++ })

        // A second error does NOT preempt an already-active error.
        val secondError = AppSnackbarMessage(text = "error-second", severity = AppSnackbarSeverity.Error)
        assertTrue(manager.show(secondError))
        assertEquals(0, errorDismissedCount)

        manager.onFinished(urgentError)
        assertSame(secondError, manager.tryNextMessage())
        manager.onFinished(secondError)
        assertSame(queuedInfo, manager.tryNextMessage())
        manager.onFinished(queuedInfo)
    }

    @Test
    fun dismissCurrentDismissesOnlyActiveMessageAndKeepsQueuedMessages() = runTest {
        val manager = AppSnackbarManager()
        val first = AppSnackbarMessage(text = "first", dedupeKey = "k1")
        val second = AppSnackbarMessage(text = "second", dedupeKey = "k2")

        assertTrue(manager.show(first))
        assertTrue(manager.show(second))

        assertSame(first, manager.tryNextMessage())
        var dismissedCount = 0
        assertTrue(manager.registerDismissHandler(first) { dismissedCount++ })

        assertTrue(manager.dismissCurrent())
        assertEquals(1, dismissedCount)
        assertFalse(manager.dismissCurrent())

        // Dismissed active message's dedupeKey is cleaned up; queued second remains intact.
        assertSame(second, manager.tryNextMessage())
        assertTrue(manager.show(first))
        manager.onFinished(second)
        assertSame(first, manager.tryNextMessage())
        manager.onFinished(first)
    }

    @Test
    fun clearDismissesActiveClearsPendingAndResetsDeduplication() = runTest {
        val manager = AppSnackbarManager()
        val first = AppSnackbarMessage(text = "first", dedupeKey = "k1")
        val second = AppSnackbarMessage(text = "second", dedupeKey = "k2")

        assertTrue(manager.show(first))
        assertTrue(manager.show(second))

        assertSame(first, manager.tryNextMessage())
        var dismissedCount = 0
        assertTrue(manager.registerDismissHandler(first) { dismissedCount++ })

        manager.clear()
        assertEquals(1, dismissedCount)
        assertNull(manager.tryNextMessage())

        // Both active and queued dedupeKeys are cleaned up after clear().
        assertTrue(manager.show(first))
        assertTrue(manager.show(second))
        assertSame(first, manager.tryNextMessage())
        manager.onFinished(first)
        assertSame(second, manager.tryNextMessage())
        manager.onFinished(second)
    }

    @Test
    fun fullQueueRejectsLowerPriorityIncomingMessagePreservesActionableErrorAndReleasesDedupeKey() = runTest {
        val manager = AppSnackbarManager(maxQueueSize = 1)
        var actionInvoked = false
        val actionableError = AppSnackbarMessage(
            text = "同步失败，请重试",
            severity = AppSnackbarSeverity.Error,
            actionLabel = "重试",
            duration = SnackbarDuration.Long,
            dedupeKey = "sync-error",
            onAction = { actionInvoked = true },
        )
        val lowerInfo = AppSnackbarMessage(
            text = "后台检查完成",
            severity = AppSnackbarSeverity.Info,
            dedupeKey = "bg-info",
        )

        assertTrue(manager.show(actionableError))
        assertFalse(manager.show(lowerInfo))

        // Actionable Error is preserved intact with its recovery action.
        val deliveredError = manager.tryNextMessage()
        assertSame(actionableError, deliveredError)
        assertEquals("重试", deliveredError?.actionLabel)
        deliveredError?.onAction?.invoke()
        assertTrue(actionInvoked)
        manager.onFinished(deliveredError!!)

        // Rejected message's dedupeKey was released and can be reused once capacity frees up.
        assertTrue(manager.show(lowerInfo))
        assertSame(lowerInfo, manager.tryNextMessage())
        manager.onFinished(lowerInfo)
    }

    @Test
    fun fullQueueRejectsStrictlyLowerPriorityAndEvictsOldestOnEqualPriority() = runTest {
        val manager = AppSnackbarManager(maxQueueSize = 2)
        val error1 = AppSnackbarMessage(text = "error-1", severity = AppSnackbarSeverity.Error, dedupeKey = "e1")
        val warn1 = AppSnackbarMessage(text = "warn-1", severity = AppSnackbarSeverity.Warning, dedupeKey = "w1")
        val info1 = AppSnackbarMessage(text = "info-1", severity = AppSnackbarSeverity.Info, dedupeKey = "i1")
        val warn2 = AppSnackbarMessage(text = "warn-2", severity = AppSnackbarSeverity.Warning, dedupeKey = "w2")

        assertTrue(manager.show(error1))
        assertTrue(manager.show(warn1))

        // Info is strictly lower than both Error and Warning -> rejected, dedupeKey released.
        assertFalse(manager.show(info1))

        // Warning matches the lowest queued severity (Warning) -> evicts oldest Warning (warn1).
        assertTrue(manager.show(warn2))

        val delivered = buildList {
            while (true) {
                val next = manager.tryNextMessage() ?: break
                add(next.text)
                manager.onFinished(next)
            }
        }
        assertEquals(listOf("error-1", "warn-2"), delivered)

        // Rejected info1's dedupeKey ("i1") and evicted warn1's dedupeKey ("w1") are both reusable.
        assertTrue(manager.show(info1))
        assertTrue(manager.show(warn1))
    }

    @Test
    fun modalDialogScopePausesPendingMessagesAndResumesWithoutDuplicates() = runTest {
        val manager = AppSnackbarManager()
        val dialogToken = Any()
        val background = AppSnackbarMessage(
            text = "Background sync failed",
            severity = AppSnackbarSeverity.Error,
            dedupeKey = "bg-sync",
        )

        manager.enterModalDialogScope(dialogToken)
        assertTrue(manager.isPausedForModalDialog)
        assertTrue(manager.show(background))
        assertNull(manager.tryNextMessage())

        val awaited = async { manager.awaitNextMessage() }
        advanceUntilIdle()
        assertFalse(awaited.isCompleted, "awaitNextMessage must remain paused while modal dialog is open")

        manager.exitModalDialogScope(dialogToken)
        advanceUntilIdle()
        assertFalse(manager.isPausedForModalDialog)
        assertTrue(awaited.isCompleted)
        val delivered = awaited.await()
        assertSame(background, delivered)
        manager.onFinished(delivered)

        // Resumed message is delivered exactly once (no duplicate delivery).
        assertNull(manager.tryNextMessage())
    }

    @Test
    fun nestedModalDialogScopesStayPausedUntilAllExitAndPreservePriorityAndDedupe() = runTest {
        val manager = AppSnackbarManager()
        val outerDialog = Any()
        val innerDialog = Any()
        val info = AppSnackbarMessage(text = "info", severity = AppSnackbarSeverity.Info, dedupeKey = "k-info")
        val duplicateInfo = AppSnackbarMessage(text = "info-dup", severity = AppSnackbarSeverity.Info, dedupeKey = "k-info")
        val error = AppSnackbarMessage(text = "error", severity = AppSnackbarSeverity.Error, dedupeKey = "k-err")

        manager.enterModalDialogScope(outerDialog)
        manager.enterModalDialogScope(innerDialog)

        assertTrue(manager.show(info))
        assertFalse(manager.show(duplicateInfo))
        assertTrue(manager.show(error))

        // Exiting only the inner dialog keeps the manager paused.
        manager.exitModalDialogScope(innerDialog)
        assertTrue(manager.isPausedForModalDialog)
        assertNull(manager.tryNextMessage())

        // Exiting the outer dialog resumes delivery with error priority intact.
        manager.exitModalDialogScope(outerDialog)
        assertFalse(manager.isPausedForModalDialog)

        val first = manager.tryNextMessage()
        assertSame(error, first)
        manager.onFinished(first!!)

        val second = manager.tryNextMessage()
        assertSame(info, second)
        manager.onFinished(second!!)

        assertNull(manager.tryNextMessage())
    }

    @Test
    fun defaultDurationResolvesToLongForErrorsAndActionableMessagesAndShortOtherwise() {
        assertEquals(
            SnackbarDuration.Short,
            AppSnackbarMessage(text = "info", severity = AppSnackbarSeverity.Info).duration,
        )
        assertEquals(
            SnackbarDuration.Short,
            AppSnackbarMessage(text = "success", severity = AppSnackbarSeverity.Success).duration,
        )
        assertEquals(
            SnackbarDuration.Short,
            AppSnackbarMessage(text = "warning", severity = AppSnackbarSeverity.Warning).duration,
        )
        assertEquals(
            SnackbarDuration.Long,
            AppSnackbarMessage(text = "error", severity = AppSnackbarSeverity.Error).duration,
        )

        for (severity in AppSnackbarSeverity.entries) {
            assertEquals(
                SnackbarDuration.Long,
                AppSnackbarMessage(
                    text = "actionable-${severity.name}",
                    severity = severity,
                    actionLabel = "Retry",
                ).duration,
                "Expected SnackbarDuration.Long for actionable $severity snackbar",
            )
        }
    }

    @Test
    fun explicitDurationOverrideIsPreservedRegardlessOfSeverityOrAction() {
        assertEquals(
            SnackbarDuration.Short,
            AppSnackbarMessage(
                text = "short-error",
                severity = AppSnackbarSeverity.Error,
                duration = SnackbarDuration.Short,
            ).duration,
        )
        assertEquals(
            SnackbarDuration.Indefinite,
            AppSnackbarMessage(
                text = "indefinite-error",
                severity = AppSnackbarSeverity.Error,
                actionLabel = "Retry",
                duration = SnackbarDuration.Indefinite,
            ).duration,
        )
        assertEquals(
            SnackbarDuration.Short,
            AppSnackbarMessage(
                text = "short-actionable-warning",
                severity = AppSnackbarSeverity.Warning,
                actionLabel = "Retry",
                duration = SnackbarDuration.Short,
            ).duration,
        )
        assertEquals(
            SnackbarDuration.Long,
            AppSnackbarMessage(
                text = "long-info",
                severity = AppSnackbarSeverity.Info,
                duration = SnackbarDuration.Long,
            ).duration,
        )
    }

    @Test
    fun appSnackbarVisualsAlwaysReportsWithDismissActionTrue() {
        for (severity in AppSnackbarSeverity.entries) {
            val actionless = AppSnackbarVisuals(
                message = "msg-${severity.name}",
                actionLabel = null,
                duration = defaultSnackbarDuration(severity, null),
                severity = severity,
            )
            assertTrue(actionless.withDismissAction)
            assertEquals(severity, actionless.severity)
            assertNull(actionless.actionLabel)

            val actionable = AppSnackbarVisuals(
                message = "action-${severity.name}",
                actionLabel = "Retry",
                duration = defaultSnackbarDuration(severity, "Retry"),
                severity = severity,
            )
            assertTrue(actionable.withDismissAction)
            assertEquals(severity, actionable.severity)
            assertEquals("Retry", actionable.actionLabel)
            assertEquals(SnackbarDuration.Long, actionable.duration)
        }
    }
}
