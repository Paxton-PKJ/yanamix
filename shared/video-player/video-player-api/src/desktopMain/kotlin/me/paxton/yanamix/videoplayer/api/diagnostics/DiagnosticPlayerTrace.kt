package me.paxton.yanamix.videoplayer.api.diagnostics

import jdk.jfr.Event
import jdk.jfr.Name
import me.paxton.yanamix.videoplayer.api.PlayerEvent

@Name("yanamix.PlayerBoundary")
internal class PlayerBoundaryEvent : Event() {
    @JvmField var source = ""
    @JvmField var kind = ""
    @JvmField var nano = 0L
    @JvmField var completed = false
    @JvmField var invocationId = 0L
    @JvmField var phase = ""
    @JvmField var hasPosition = false
    @JvmField var positionNanos = 0L
    @JvmField var stateFrom: String? = null
    @JvmField var stateTo: String? = null
    @JvmField var hasBuffering = false
    @JvmField var buffering = false
    @JvmField var hasDownloadRate = false
    @JvmField var downloadBytesPerSecond = 0L
    @JvmField var hasSpeed = false
    @JvmField var speed = 0f
}

@Name("yanamix.EngineLog")
internal class EngineLogEvent : Event() {
    @JvmField var source = ""
    @JvmField var prefix = ""
    @JvmField var level = ""
    @JvmField var message = ""
    @JvmField var nano = 0L
}

/** Diagnostic observation only. Never prints player payloads, URLs or titles. */
object DiagnosticPlayerTrace {
    private val enabled = System.getProperty("yanamix.diagnostics.captureDir") != null
    private val sequence = java.util.concurrent.atomic.AtomicLong()

    /** True only inside a unified capture; backends gate diagnostic-only polling on it. */
    val isEnabled: Boolean get() = enabled

    fun begin(source: String, event: Any): Long {
        if (!enabled) return 0L
        val id = sequence.incrementAndGet()
        boundary(source, event, id, "begin", false)
        return id
    }

    fun end(source: String, event: Any, id: Long, completed: Boolean) {
        if (!enabled) return
        boundary(source, event, id, "end", completed)
    }

    private fun boundary(source: String, event: Any, id: Long, phase: String, completed: Boolean) {
        if (!enabled) return
        PlayerBoundaryEvent().also {
            it.source = source
            it.kind = event.javaClass.simpleName
            it.completed = completed
            it.invocationId = id
            it.phase = phase
            when (event) {
                is PlayerEvent.PositionChanged -> { it.hasPosition = true; it.positionNanos = event.position.position.inWholeNanoseconds }
                is PlayerEvent.SeekCompleted -> { it.hasPosition = true; it.positionNanos = event.position.position.inWholeNanoseconds }
                is PlayerEvent.PauseCheckpoint -> { it.hasPosition = true; it.positionNanos = event.position.position.inWholeNanoseconds }
                is PlayerEvent.StateChanged -> { it.stateFrom = event.from.name; it.stateTo = event.to.name }
                is PlayerEvent.BufferingChanged -> {
                    it.hasBuffering = true
                    it.buffering = event.buffering.isBuffering
                    event.buffering.downloadRateBytesPerSec?.let { rate ->
                        it.hasDownloadRate = true
                        it.downloadBytesPerSecond = rate
                    }
                }
                is PlayerEvent.SpeedChanged -> { it.hasSpeed = true; it.speed = event.speed.rate }
            }
            it.nano = System.nanoTime()
            it.commit()
        }
    }

    fun engineLog(source: String, prefix: String, level: String, message: String) {
        if (!enabled) return
        EngineLogEvent().also {
            it.source = source
            it.prefix = prefix
            it.level = level
            it.message = message
            it.nano = System.nanoTime()
            it.commit()
        }
    }
}
