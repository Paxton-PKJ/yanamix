package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerEvent

/**
 * Pure host JVM regression tests for [createAndroidMediampExceptionHandler]:
 * verifies uncaught exception logging, non-blocking [PlayerEvent.ErrorOccurred] routing,
 * cancellation ignoring, and post-release gating without Android Context or Looper.
 */
class AndroidMediampExceptionHandlerTest {

    @Test
    fun uncaughtExceptionInActiveSessionLogsAndEmitsNonBlockingErrorOccurred() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()
        val sessionEpoch = epoch.begin()
        dispatcher.beginSession(sessionEpoch)

        val logged = mutableListOf<Pair<String, Throwable>>()
        val handler = createAndroidMediampExceptionHandler(
            eventDispatcher = dispatcher,
            currentSessionEpoch = { epoch.current },
            isReleased = { epoch.released },
            logError = { message, cause -> logged.add(message to cause) },
        )

        val received = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            received.add(dispatcher.events.first { it is PlayerEvent.ErrorOccurred })
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + handler)
        val failure = IllegalStateException("android-observer-boom")
        scope.launch { throw failure }

        collector.join()
        assertEquals(1, logged.size)
        assertTrue(logged.single().first.contains("android-observer-boom"))
        assertEquals(failure, logged.single().second)

        val errorEvent = assertIs<PlayerEvent.ErrorOccurred>(received.single())
        val backendFailure = assertIs<PlayerError.BackendFailure>(errorEvent.error)
        assertEquals("android-observer-boom", backendFailure.cause)
        assertEquals(errorEvent, dispatcher.currentSessionSnapshot().terminalEvent)
    }

    @Test
    fun uncaughtExceptionWithoutActiveSessionPublishesLifecycleErrorNonBlockingly() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()
        val logged = mutableListOf<Pair<String, Throwable>>()
        val handler = createAndroidMediampExceptionHandler(
            eventDispatcher = dispatcher,
            currentSessionEpoch = { epoch.current },
            isReleased = { epoch.released },
            logError = { message, cause -> logged.add(message to cause) },
        )

        // Pause a subscriber on a gate before the exception fires to prove emission is non-blocking.
        val subscriberGate = CompletableDeferred<Unit>()
        val received = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.events.collect { event ->
                subscriberGate.await()
                received.add(event)
                if (event is PlayerEvent.ErrorOccurred) {
                    throw CancellationException("done")
                }
            }
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + handler)
        scope.launch { throw IllegalStateException("android-lifecycle-boom") }

        // Handler completed synchronously without waiting for the paused subscriber.
        assertEquals(1, logged.size)
        assertTrue(received.isEmpty())

        subscriberGate.complete(Unit)
        collector.join()

        val errorEvent = assertIs<PlayerEvent.ErrorOccurred>(received.single())
        val backendFailure = assertIs<PlayerError.BackendFailure>(errorEvent.error)
        assertEquals("android-lifecycle-boom", backendFailure.cause)
    }

    @Test
    fun cancellationExceptionIsIgnoredByHandler() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()
        val sessionEpoch = epoch.begin()
        dispatcher.beginSession(sessionEpoch)

        val logged = mutableListOf<Pair<String, Throwable>>()
        val handler = createAndroidMediampExceptionHandler(
            eventDispatcher = dispatcher,
            currentSessionEpoch = { epoch.current },
            isReleased = { epoch.released },
            logError = { message, cause -> logged.add(message to cause) },
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + handler)
        scope.launch { throw CancellationException("caller-cancelled") }
        handler.handleException(scope.coroutineContext, CancellationException("direct-cancelled"))

        assertTrue(logged.isEmpty(), "CancellationException must not be logged as an uncaught error")
        assertTrue(
            dispatcher.replaySnapshot().none { it is PlayerEvent.ErrorOccurred },
            "CancellationException must not emit ErrorOccurred",
        )
    }

    @Test
    fun releasedPlayerLogsUncaughtExceptionWithoutEmittingPostReleaseError() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()
        epoch.release()

        val logged = mutableListOf<Pair<String, Throwable>>()
        val handler = createAndroidMediampExceptionHandler(
            eventDispatcher = dispatcher,
            currentSessionEpoch = { epoch.current },
            isReleased = { epoch.released },
            logError = { message, cause -> logged.add(message to cause) },
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + handler)
        scope.launch { throw IllegalStateException("post-release-boom") }

        assertEquals(1, logged.size)
        assertTrue(logged.single().first.contains("post-release-boom"))
        assertTrue(
            dispatcher.replaySnapshot().none { it is PlayerEvent.ErrorOccurred },
            "Released player must not emit ErrorOccurred after release",
        )
    }

    @Test
    fun uncaughtExceptionForwardsToBackgroundFailureCallbackAndEmitsErrorOccurred() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()
        val sessionEpoch = epoch.begin()
        dispatcher.beginSession(sessionEpoch)

        val fallbackLogged = mutableListOf<Pair<String, Throwable>>()
        val routed = mutableListOf<Pair<String, Throwable>>()
        val handler = createAndroidMediampExceptionHandler(
            eventDispatcher = dispatcher,
            currentSessionEpoch = { epoch.current },
            isReleased = { epoch.released },
            logError = { message, cause -> fallbackLogged.add(message to cause) },
            onBackgroundFailure = { message, cause -> routed.add(message to cause) },
        )

        val received = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            received.add(dispatcher.events.first { it is PlayerEvent.ErrorOccurred })
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + handler)
        val failure = IllegalStateException("android-routed-boom")
        scope.launch { throw failure }
        scope.launch { throw CancellationException("android-ignored-cancel") }

        collector.join()
        assertEquals(1, routed.size)
        assertTrue(routed.single().first.contains("android-routed-boom"))
        assertEquals(failure, routed.single().second)
        assertTrue(fallbackLogged.isEmpty(), "Fallback logError should not fire when onBackgroundFailure succeeds")

        val errorEvent = assertIs<PlayerEvent.ErrorOccurred>(received.single())
        val backendFailure = assertIs<PlayerError.BackendFailure>(errorEvent.error)
        assertEquals("android-routed-boom", backendFailure.cause)
    }

    @Test
    fun throwingBackgroundFailureCallbackFallsBackToLogErrorAndStillEmitsErrorOccurred() = runTest {
        val dispatcher = AndroidMediampEventDispatcher()
        val epoch = AndroidMediampMediaPlayerEpoch()
        val sessionEpoch = epoch.begin()
        dispatcher.beginSession(sessionEpoch)

        val fallbackLogged = mutableListOf<Pair<String, Throwable>>()
        val handler = createAndroidMediampExceptionHandler(
            eventDispatcher = dispatcher,
            currentSessionEpoch = { epoch.current },
            isReleased = { epoch.released },
            logError = { message, cause -> fallbackLogged.add(message to cause) },
            onBackgroundFailure = { _, _ -> error("callback unavailable") },
        )

        val received = mutableListOf<PlayerEvent>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            received.add(dispatcher.events.first { it is PlayerEvent.ErrorOccurred })
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + handler)
        val failure = IllegalStateException("android-fallback-boom")
        scope.launch { throw failure }

        collector.join()
        assertEquals(1, fallbackLogged.size)
        assertEquals(failure, fallbackLogged.single().second)
        assertIs<PlayerEvent.ErrorOccurred>(received.single())
    }
}
