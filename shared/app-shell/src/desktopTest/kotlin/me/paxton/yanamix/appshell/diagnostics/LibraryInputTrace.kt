package me.paxton.yanamix.appshell.diagnostics

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.scene.ComposeScene
import java.awt.EventQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Monotonic timestamps for actual EDT injection; no implicit UI idle wait before enqueue. */
@OptIn(androidx.compose.ui.InternalComposeUiApi::class)
internal class LibraryInputTrace {
    data class Event(val action: String, val point: String, val nanos: Long, val onEdt: Boolean)
    data class Span(val phase: String, val startNanos: Long, val endNanos: Long, val onEdt: Boolean)
    data class InputIdentity(val action: String)
    val events = ConcurrentLinkedQueue<Event>()
    val spans = ConcurrentLinkedQueue<Span>()
    val pointerEvents = AtomicInteger()
    val draws = AtomicInteger()
    val measures = AtomicInteger()
    val compositions = AtomicInteger()
    private val currentAction = AtomicLong()
    private val sequence = AtomicLong()
    private val actionNames = java.util.concurrent.ConcurrentHashMap<Long, String>()
    val recommendationGate = java.util.concurrent.atomic.AtomicReference<UiGate?>()

    class UiGate {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
    }

    fun span(phase: String, start: Long, end: Long) {
        spans += Span(phase, start, end, EventQueue.isDispatchThread())
        if (phase == "library.recommendation") recommendationGate.getAndSet(null)?.let { gate ->
            // Deliberate test-only blocking at the production Holder diagnostics boundary.
            record("negative-control", "recommendation-boundary-blocked")
            gate.entered.countDown()
            gate.release.await()
            record("negative-control", "recommendation-boundary-released")
        }
    }

    fun record(action: String, point: String) {
        events += Event(action, point, System.nanoTime(), EventQueue.isDispatchThread())
    }

    fun recordCurrent(point: String) = record(actionNames[currentAction.get()] ?: "unassigned", point)

    fun received(event: PointerEvent) {
        pointerEvents.incrementAndGet()
        // Replayed native identity survives main/dialog routing. Synthesized enter/exit is not
        // attributed to the last action; otherwise closing a popup fabricates a long input delay.
        val identity = event.nativeEvent as? InputIdentity
        record(identity?.action ?: "unassigned", "pointer-received/${event.type}")
    }

    fun drawn() {
        draws.incrementAndGet()
        record(actionNames[currentAction.get()] ?: "initial", "draw")
    }

    fun enqueue(scene: ComposeScene, action: String, position: Offset, scroll: Offset? = null, moveOnly: Boolean = false): CompletableFuture<Unit> {
        val id = sequence.incrementAndGet()
        actionNames[id] = action
        val identity = InputIdentity(action)
        val completion = CompletableFuture<Unit>()
        record(action, "submitted")
        EventQueue.invokeLater {
            currentAction.set(id)
            record(action, "dispatch-started")
            try {
                scene.sendPointerEvent(PointerEventType.Move, position, type = PointerType.Mouse, nativeEvent = identity)
                if (scroll != null) {
                    scene.sendPointerEvent(PointerEventType.Scroll, position, scrollDelta = scroll, type = PointerType.Mouse, nativeEvent = identity)
                } else if (!moveOnly) {
                    scene.sendPointerEvent(
                        PointerEventType.Press, position, type = PointerType.Mouse,
                        buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary,
                        nativeEvent = identity,
                    )
                    scene.sendPointerEvent(
                        PointerEventType.Release, position, type = PointerType.Mouse,
                        buttons = PointerButtons(), button = PointerButton.Primary,
                        nativeEvent = identity,
                    )
                }
                record(action, "dispatch-finished")
                completion.complete(Unit)
            } catch (error: Throwable) {
                completion.completeExceptionally(error)
            }
        }
        return completion
    }

    fun assertReceived(action: String, expectedType: PointerEventType = PointerEventType.Release) {
        val submitted = events.single { it.action == action && it.point == "submitted" }
        val dispatched = events.single { it.action == action && it.point == "dispatch-started" }
        val received = events.firstOrNull { it.action == action && it.point == "pointer-received/$expectedType" }
        check(received != null) {
            "Input $action/$expectedType was not observed in the actual Compose pointer path"
        }
        check(!submitted.onEdt && dispatched.onEdt && received.onEdt)
        check(submitted.nanos <= dispatched.nanos && dispatched.nanos <= received.nanos)
    }

    fun report() {
        println("[library-interaction] clock=System.nanoTime; no GPU present; state-observed is test observation, not commit time")
        println("[library-interaction] compositions=${compositions.get()} measures=${measures.get()} draws=${draws.get()}")
        events.forEach { e -> println("[library-interaction] action=${e.action} point=${e.point} nanos=${e.nanos} edt=${e.onEdt}") }
        spans.forEach { s -> println("[library-span] phase=${s.phase} start=${s.startNanos} end=${s.endNanos} edt=${s.onEdt}") }
        events.filter { it.point == "submitted" }.forEach { submitted ->
            val dispatched = events.single { it.action == submitted.action && it.point == "dispatch-started" }
            val received = events.firstOrNull { it.action == submitted.action && it.point.startsWith("pointer-received/") && !it.point.endsWith("Move") }
            println("[library-input-summary] action=${submitted.action} queue-ns=${dispatched.nanos-submitted.nanos} receive-ns=${received?.let { it.nanos-submitted.nanos }}")
        }
    }
}
