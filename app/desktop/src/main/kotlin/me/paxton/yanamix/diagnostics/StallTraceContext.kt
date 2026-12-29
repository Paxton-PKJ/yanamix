package me.paxton.yanamix.diagnostics

import jdk.jfr.Enabled
import jdk.jfr.Event
import jdk.jfr.Label
import jdk.jfr.Name
import jdk.jfr.StackTrace

internal enum class StallTraceKind {
    CaptureStarted, AppLoopStarted, AppLoopReturned, AppLoopFailed,
    WindowFocus, FullscreenRequested, CloseRequested, WindowCompositionDisposed, CaptureClosing,
}

@Name("yanamix.StallContext")
@Label("Yanamix opt-in stall context")
@Enabled(false)
@StackTrace(false)
internal class StallContextEvent : Event() {
    @JvmField var captureId: String = ""
    @JvmField var kind: String = ""
    @JvmField var value: Boolean = false
}

/** Only low-frequency callbacks call this; default-off does not initialize JFR. */
internal object StallTraceContext {
    @Volatile private var activeId: String? = null
    val isActive: Boolean get() = activeId != null

    @Synchronized
    fun activate(captureId: String) {
        check(activeId == null) { "A stall trace context is already active" }
        activeId = captureId
    }

    @Synchronized
    fun deactivate(captureId: String) {
        if (activeId == captureId) activeId = null
    }

    fun mark(kind: StallTraceKind, value: Boolean = false) {
        val id = activeId ?: return
        StallContextEvent().also {
            it.captureId = id
            it.kind = kind.name
            it.value = value
            it.commit()
        }
    }
}
