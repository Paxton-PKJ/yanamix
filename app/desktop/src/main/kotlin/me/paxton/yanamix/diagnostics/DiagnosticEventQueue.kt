package me.paxton.yanamix.diagnostics

import java.awt.AWTEvent
import java.awt.EventQueue
import java.awt.Frame
import java.awt.Window
import java.awt.event.ComponentEvent
import java.awt.event.WindowEvent
import java.awt.event.KeyEvent
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong
import jdk.jfr.Event
import jdk.jfr.Label
import jdk.jfr.Name

@Name("yanamix.AwtDispatch")
@Label("AWT enqueue / dispatch boundaries (not GPU completion)")
internal class AwtDispatchEvent : Event() {
    @JvmField var captureId = ""
    @JvmField var ticket = 0L
    @JvmField var eventClass = ""
    @JvmField var eventId = 0
    @JvmField var postedObserved = false
    @JvmField var postedNano = 0L
    @JvmField var enteredNano = 0L
    @JvmField var exitedNano = 0L
    @JvmField var failed = false
}

@Name("yanamix.UserStutter")
@Label("User pressed F8 after perceiving a stutter; includes human reaction delay")
internal class UserStutterEvent : Event() {
    @JvmField var captureId = ""
    @JvmField var sequence = 0L
    @JvmField var observedNano = 0L
}

@Name("yanamix.WindowState")
@Label("Root window state around dispatch; visibility is not proof of no occlusion")
internal class WindowStateEvent : Event() {
    @JvmField var captureId = ""
    @JvmField var sequence = 0L
    @JvmField var phase = ""
    @JvmField var eventId = 0
    @JvmField var windowIdentityHash = 0
    @JvmField var ownerIdentityHash = 0
    @JvmField var nanoBefore = 0L
    @JvmField var nanoAfter = 0L
    @JvmField var visible = false
    @JvmField var showing = false
    @JvmField var displayable = false
    @JvmField var focused = false
    @JvmField var active = false
    @JvmField var extendedState = -1
    @JvmField var x = 0
    @JvmField var y = 0
    @JvmField var width = 0
    @JvmField var height = 0
    @JvmField var screenPresent = false
    @JvmField var screen = ""
    @JvmField var screenX = 0
    @JvmField var screenY = 0
    @JvmField var screenWidth = 0
    @JvmField var screenHeight = 0
    @JvmField var dispatchFailed = false
}

/** Only installed in explicit diagnostic runs. Coalesced events need not dispatch:
 * weak keys avoid retaining them. Missing post records stay explicitly unknown.
 * No key text, mouse coordinates or event.toString() are recorded.
 */
internal class DiagnosticEventQueue(private val captureId: String, private val traceDispatch: Boolean = true) : EventQueue() {
    private data class Post(val ticket: Long, val nano: Long)
    private val posted = WeakHashMap<AWTEvent, Post>()
    private val tickets = AtomicLong()
    private var markerSequence = 0L
    private var windowSequence = 0L

    override fun postEvent(event: AWTEvent) {
        if (traceDispatch) synchronized(posted) { posted[event] = Post(tickets.incrementAndGet(), System.nanoTime()) }
        super.postEvent(event)
    }

    override fun dispatchEvent(event: AWTEvent) {
        val window = event.source as? Window
        val isWindowState = window != null && (event is WindowEvent ||
            event is ComponentEvent && event.id in ComponentEvent.COMPONENT_FIRST..ComponentEvent.COMPONENT_LAST)
        if (!isWindowState) {
            dispatchCaptured(event)
            return
        }
        val sequence = ++windowSequence
        val source = checkNotNull(window)
        snapshotWindow(source, event, sequence, "before", false)
        var failed = false
        try {
            dispatchCaptured(event)
        } catch (failure: Throwable) {
            failed = true
            throw failure
        } finally {
            snapshotWindow(source, event, sequence, "after", failed)
        }
    }

    private fun snapshotWindow(window: Window, event: AWTEvent, sequence: Long, phase: String, failed: Boolean) {
        val trace = WindowStateEvent()
        if (!trace.isEnabled) return
        trace.nanoBefore = System.nanoTime()
        trace.begin()
        trace.captureId = captureId
        trace.sequence = sequence
        trace.phase = phase
        trace.eventId = event.id
        trace.windowIdentityHash = System.identityHashCode(window)
        trace.ownerIdentityHash = window.owner?.let(System::identityHashCode) ?: 0
        trace.visible = window.isVisible
        trace.showing = window.isShowing
        trace.displayable = window.isDisplayable
        trace.focused = window.isFocused
        trace.active = window.isActive
        trace.extendedState = (window as? Frame)?.extendedState ?: -1
        val bounds = window.bounds
        trace.x = bounds.x; trace.y = bounds.y; trace.width = bounds.width; trace.height = bounds.height
        window.graphicsConfiguration?.let { configuration ->
            trace.screenPresent = true
            trace.screen = configuration.device.getIDstring()
            val screen = configuration.bounds
            trace.screenX = screen.x; trace.screenY = screen.y; trace.screenWidth = screen.width; trace.screenHeight = screen.height
        }
        trace.dispatchFailed = failed
        trace.nanoAfter = System.nanoTime()
        trace.commit()
    }

    private fun dispatchCaptured(event: AWTEvent) {
        if (!traceDispatch) {
            // Retain optional F8 without allocating an event/ticket for every AWT dispatch.
            markStutter(event, if (event is KeyEvent) System.nanoTime() else 0L)
            super.dispatchEvent(event)
            return
        }
        val entered = System.nanoTime()
        val post = synchronized(posted) { posted.remove(event) }
        val trace = AwtDispatchEvent().also {
            it.captureId = captureId
            it.ticket = post?.ticket ?: 0L
            it.postedObserved = post != null
            it.postedNano = post?.nano ?: 0L
            it.enteredNano = entered
            it.eventClass = event.javaClass.name
            it.eventId = event.id
            it.begin()
        }
        markStutter(event, entered)
        try {
            super.dispatchEvent(event)
        } catch (failure: Throwable) {
            trace.failed = true
            throw failure
        } finally {
            trace.exitedNano = System.nanoTime()
            trace.commit()
        }
    }

    private fun markStutter(event: AWTEvent, entered: Long) {
        if (event is KeyEvent && event.id == KeyEvent.KEY_PRESSED && event.keyCode == KeyEvent.VK_F8) {
            UserStutterEvent().also {
                it.captureId = captureId
                it.sequence = ++markerSequence
                it.observedNano = entered
                it.commit()
            }
        }
    }

    fun uninstall() {
        // EventQueue.pop is internally synchronized; it restores the prior queue.
        pop()
    }
}
