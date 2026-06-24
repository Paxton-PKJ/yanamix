package me.paxton.yanamix.videoplayer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.ArrayDeque
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.swing.JFrame

internal const val PROBE_ENABLED = false
internal const val PUMP_ENABLED = false
internal const val BRIDGE_ENABLED = false
internal const val FLUSH_ENABLED = false
internal const val SURFACE_ENABLED = false
internal const val SURFACE_HARDCODED_SIZE_ENABLED = false
internal const val SURFACE_HARDCODED_WIDTH = 1162
internal const val SURFACE_HARDCODED_HEIGHT = 800

internal const val TRIGGER_SETUP_INITIAL = "setup-initial"
internal const val TRIGGER_COMPOSE_BOUNDS = "compose-bounds"
internal const val TRIGGER_NATIVE_ENTER_SIZEMOVE = "native-enter-sizemove"
internal const val TRIGGER_NATIVE_WINDOWPOS = "native-windowpos"
internal const val TRIGGER_NATIVE_EXIT_SIZEMOVE = "native-exit-sizemove"
internal const val TRIGGER_NATIVE_SIZE_RESTORE = "native-size-restore"
internal const val TRIGGER_SHORTCUT_BYPASS_RESTORE = "shortcut-bypass-restore"

@Composable
internal fun PlayerOverlayProbeRoot(
    probeSession: PlayerOverlayProbeSession,
    content: @Composable () -> Unit,
) {
    val composableBodyThread = Thread.currentThread().name
    val mainSeqId = if (PUMP_ENABLED) {
        probeSession.pendingPumpSeqId.value
    } else {
        probeSession.lastInjectedSeqId()
    }
    val seqSource = if (PUMP_ENABLED) {
        "pump-state"
    } else {
        "bridge-injected"
    }
    SideEffect {
        val sideEffectThread = Thread.currentThread().name
        if (PROBE_ENABLED) {
            probeSession.onOverlayRecompose(
                mainSeqId = mainSeqId,
                seqSource = seqSource,
                composableBodyThread = composableBodyThread,
                sideEffectThread = sideEffectThread,
            )
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                if (PROBE_ENABLED) {
                    val position = coordinates.positionInWindow()
                    probeSession.onOverlayRootLayout(
                        x = position.x.toInt(),
                        y = position.y.toInt(),
                        width = coordinates.size.width,
                        height = coordinates.size.height,
                    )
                }
            },
    ) {
        content()
    }
}

internal class PlayerOverlayProbeSession {
    val pendingPumpSeqId = mutableStateOf(0L)

    private val eventCounter = AtomicLong(0L)
    private val sequenceCounter = AtomicLong(0L)
    private val pendingSeqsLock = Any()
    private val pendingSeqs = ArrayDeque<Long>()
    private val sequenceInfoById = LinkedHashMap<Long, PlayerOverlayProbeSequence>()

    @Volatile
    private var startNanos: Long = System.nanoTime()

    @Volatile
    private var frameClockPump: OverlayFrameClockPump? = null

    @Volatile
    private var activeSetWindowPosSequence: PlayerOverlayProbeSequence? = null

    @Volatile
    private var lastAppliedSequence: PlayerOverlayProbeSequence? = null

    @Volatile
    private var lastInjectedSeqId: Long = 0L

    @Volatile
    private var lastRecomposeToken: OverlayRecomposeToken? = null

    @Volatile
    private var activeFlushSequence: PlayerOverlayProbeSequence? = null

    @Volatile
    private var activeFlushThreadName: String? = null

    private val activeFlushRecomposeCounter = AtomicLong(0L)

    fun resetForOverlay(overlayFrame: JFrame) {
        startNanos = System.nanoTime()
        eventCounter.set(0L)
        sequenceCounter.set(0L)
        pendingPumpSeqId.value = 0L
        synchronized(pendingSeqsLock) {
            pendingSeqs.clear()
            sequenceInfoById.clear()
        }
        activeSetWindowPosSequence = null
        lastAppliedSequence = null
        lastInjectedSeqId = 0L
        lastRecomposeToken = null
        activeFlushSequence = null
        activeFlushThreadName = null
        activeFlushRecomposeCounter.set(0L)

        var frameClockResolveError: Throwable? = null
        frameClockPump = if (PUMP_ENABLED) {
            runCatching { OverlayFrameClockPump.create(overlayFrame) }
                .onFailure { frameClockResolveError = it }
                .getOrNull()
        } else {
            null
        }

        if (PROBE_ENABLED) {
            logEvent(
                event = "probe-session-reset",
                sequence = null,
                fields = mapOf(
                    "pumpEnabled" to PUMP_ENABLED,
                    "sceneSizeBridgeActive" to true,
                    "flushEnabled" to FLUSH_ENABLED,
                    "surfaceEnabled" to SURFACE_ENABLED,
                    "surfaceHardcodedSizeEnabled" to SURFACE_HARDCODED_SIZE_ENABLED,
                    "surfaceHardcodedWidth" to SURFACE_HARDCODED_WIDTH,
                    "surfaceHardcodedHeight" to SURFACE_HARDCODED_HEIGHT,
                    "frameClockIdentity" to frameClockPump?.identityHash,
                    "frameClockResolveError" to frameClockResolveError?.stackTraceToString(),
                ),
            )
        }
    }

    fun newSequence(
        trigger: String,
        expectedRect: OverlayProbeRect? = null,
    ): PlayerOverlayProbeSequence {
        val sequence = PlayerOverlayProbeSequence(
            seqId = sequenceCounter.incrementAndGet(),
            trigger = trigger,
            expectedRect = expectedRect,
        )
        synchronized(pendingSeqsLock) {
            sequenceInfoById[sequence.seqId] = sequence
        }
        return sequence
    }

    fun updateExpectedRect(sequence: PlayerOverlayProbeSequence?, expectedRect: OverlayProbeRect?) {
        if (sequence != null && expectedRect != null) {
            sequence.expectedRect = expectedRect
        }
    }

    fun beginSetWindowPos(sequence: PlayerOverlayProbeSequence?) {
        activeSetWindowPosSequence = sequence
    }

    fun endSetWindowPos() {
        activeSetWindowPosSequence = null
    }

    fun markApplied(sequence: PlayerOverlayProbeSequence?) {
        if (sequence != null) {
            lastAppliedSequence = sequence
        }
    }

    fun markBridgeInjected(sequence: PlayerOverlayProbeSequence?) {
        if (sequence != null) {
            lastInjectedSeqId = sequence.seqId
        }
    }

    fun lastInjectedSeqId(): Long = lastInjectedSeqId

    fun sequenceForNativeCallback(): PlayerOverlayProbeSequence? =
        activeSetWindowPosSequence ?: lastAppliedSequence

    fun beginFlush(sequence: PlayerOverlayProbeSequence?) {
        activeFlushSequence = sequence
        activeFlushThreadName = Thread.currentThread().name
        activeFlushRecomposeCounter.set(0L)
    }

    fun endFlush(): Long {
        val count = activeFlushRecomposeCounter.get()
        activeFlushSequence = null
        activeFlushThreadName = null
        activeFlushRecomposeCounter.set(0L)
        return count
    }

    fun pumpFrame(
        sequence: PlayerOverlayProbeSequence?,
        nanos: Long,
        queueSizeFields: ((String) -> Map<String, Any?>)? = null,
    ) {
        if (sequence == null) return
        if (!PUMP_ENABLED) {
            if (PROBE_ENABLED) {
                logEvent(
                    event = "pump-frame",
                    sequence = sequence,
                    fields = mapOf(
                        "status" to "skipped",
                        "nanos" to nanos,
                    ) + readQueueSizeFields("queueBeforePump", queueSizeFields),
                )
            }
            return
        }

        appendPendingSeq(sequence.seqId)
        pendingPumpSeqId.value = sequence.seqId

        val pump = frameClockPump
        if (PROBE_ENABLED) {
            logEvent(
                event = "pump-frame",
                sequence = sequence,
                fields = mapOf(
                    "phase" to "before",
                    "status" to "calling",
                    "nanos" to nanos,
                    "frameClockIdentity" to pump?.identityHash,
                ) + readQueueSizeFields("queueBeforePump", queueSizeFields),
            )
        }
        if (pump == null) {
            if (PROBE_ENABLED) {
                logEvent(
                    event = "pump-frame",
                    sequence = sequence,
                    fields = mapOf(
                        "phase" to "after",
                        "status" to "error",
                        "nanos" to nanos,
                        "returned" to false,
                        "exception" to "frame clock pump is not resolved",
                    ) + readQueueSizeFields("queueAfterPump", queueSizeFields),
                )
            }
            return
        }

        try {
            pump.sendFrame(nanos)
            if (PROBE_ENABLED) {
                logEvent(
                    event = "pump-frame",
                    sequence = sequence,
                    fields = mapOf(
                        "phase" to "after",
                        "status" to "ok",
                        "nanos" to nanos,
                        "returned" to true,
                        "frameClockIdentity" to pump.identityHash,
                    ) + readQueueSizeFields("queueAfterPump", queueSizeFields),
                )
            }
        } catch (error: Throwable) {
            if (PROBE_ENABLED) {
                logEvent(
                    event = "pump-frame",
                    sequence = sequence,
                    fields = mapOf(
                        "phase" to "after",
                        "status" to "error",
                        "nanos" to nanos,
                        "returned" to false,
                        "frameClockIdentity" to pump.identityHash,
                        "exception" to error.stackTraceToString(),
                    ) + readQueueSizeFields("queueAfterPump", queueSizeFields),
                )
            }
        }
    }

    fun onOverlayRecompose(
        mainSeqId: Long,
        seqSource: String,
        composableBodyThread: String,
        sideEffectThread: String,
    ) {
        val flushSequence = activeFlushSequence
        if (flushSequence != null) {
            activeFlushRecomposeCounter.incrementAndGet()
            logEvent(
                event = "flush-during-thread-check",
                sequence = flushSequence,
                fields = mapOf(
                    "phase" to "during",
                    "observed" to true,
                    "flushThreadName" to activeFlushThreadName,
                    "currentThreadName" to Thread.currentThread().name,
                    "mainSeqId" to mainSeqId,
                    "seqSource" to seqSource,
                    "composableBodyThread" to composableBodyThread,
                    "sideEffectThread" to sideEffectThread,
                ),
            )
        }
        val sequence = if (mainSeqId == 0L) {
            lastAppliedSequence
        } else {
            sequenceInfo(mainSeqId)
        }
        val token = OverlayRecomposeToken(
            sequence = sequence,
            mainSeqId = mainSeqId,
            seqSource = seqSource,
            coalescedWith = if (mainSeqId == 0L || seqSource != "pump-state") {
                emptyList()
            } else {
                drainPendingSeqsThrough(mainSeqId)
            },
            tokenSource = "recompose-locked",
        )
        lastRecomposeToken = token
        logEvent(
            event = "overlay-recompose",
            sequence = token.sequence,
            fields = mapOf(
                "mainSeqId" to token.mainSeqId,
                "seqSource" to token.seqSource,
                "tokenSource" to token.tokenSource,
                "composableBodyThread" to composableBodyThread,
                "sideEffectThread" to sideEffectThread,
                "coalesced_with" to token.coalescedWith,
                "expectedLeft" to token.sequence?.expectedRect?.leftPx,
                "expectedTop" to token.sequence?.expectedRect?.topPx,
                "expectedWidth" to token.sequence?.expectedRect?.widthPx,
                "expectedHeight" to token.sequence?.expectedRect?.heightPx,
            ),
        )
    }

    fun onOverlayRootLayout(x: Int, y: Int, width: Int, height: Int) {
        val token = lastRecomposeToken ?: bridgeLatestToken()
        logEvent(
            event = "overlay-root-layout",
            sequence = token?.sequence,
            fields = mapOf(
                "mainSeqId" to token?.mainSeqId,
                "seqSource" to token?.seqSource,
                "tokenSource" to token?.tokenSource,
                "coalesced_with" to (token?.coalescedWith ?: emptyList<Long>()),
                "expectedLeft" to token?.sequence?.expectedRect?.leftPx,
                "expectedTop" to token?.sequence?.expectedRect?.topPx,
                "expectedWidth" to token?.sequence?.expectedRect?.widthPx,
                "expectedHeight" to token?.sequence?.expectedRect?.heightPx,
                "x" to x,
                "y" to y,
                "width" to width,
                "height" to height,
            ),
        )
    }

    internal fun logEvent(
        event: String,
        sequence: PlayerOverlayProbeSequence?,
        fields: Map<String, Any?> = emptyMap(),
    ) {
        if (!PROBE_ENABLED) return
        val values = LinkedHashMap<String, Any?>()
        values["probe"] = "player-overlay"
        values["eventSeq"] = eventCounter.incrementAndGet()
        values["tMs"] = (System.nanoTime() - startNanos) / 1_000_000.0
        values["event"] = event
        values["trigger"] = sequence?.trigger
        values["seqId"] = sequence?.seqId
        values.putAll(fields)
        System.err.println(values.toJsonLine())
    }

    private fun appendPendingSeq(seqId: Long) {
        synchronized(pendingSeqsLock) {
            if (pendingSeqs.lastOrNull() != seqId) {
                pendingSeqs.addLast(seqId)
            }
        }
    }

    private fun drainPendingSeqsThrough(targetSeqId: Long): List<Long> {
        val drained = mutableListOf<Long>()
        var found = false
        synchronized(pendingSeqsLock) {
            while (pendingSeqs.isNotEmpty()) {
                val seqId = pendingSeqs.removeFirst()
                drained += seqId
                sequenceInfoById.remove(seqId)
                if (seqId == targetSeqId) {
                    found = true
                    break
                }
            }
        }
        if (!found) {
            logEvent(
                event = "pending-seqs-mismatch",
                sequence = sequenceInfo(targetSeqId),
                fields = mapOf(
                    "mainSeqId" to targetSeqId,
                    "drained" to drained,
                ),
            )
        }
        return drained
    }

    private fun sequenceInfo(seqId: Long): PlayerOverlayProbeSequence? = synchronized(pendingSeqsLock) {
        sequenceInfoById[seqId]
    }

    private fun bridgeLatestToken(): OverlayRecomposeToken? {
        val seqId = lastInjectedSeqId.takeIf { it != 0L } ?: return null
        return OverlayRecomposeToken(
            sequence = sequenceInfo(seqId),
            mainSeqId = seqId,
            seqSource = "bridge-injected",
            coalescedWith = emptyList(),
            tokenSource = "bridge-latest",
        )
    }
}

private fun readQueueSizeFields(
    prefix: String,
    queueSizeFields: ((String) -> Map<String, Any?>)?,
): Map<String, Any?> = queueSizeFields?.invoke(prefix) ?: emptyMap()

internal data class PlayerOverlayProbeSequence(
    val seqId: Long,
    val trigger: String,
    @Volatile var expectedRect: OverlayProbeRect? = null,
)

internal data class OverlayProbeRect(
    val leftPx: Int,
    val topPx: Int,
    val widthPx: Int,
    val heightPx: Int,
)

private data class OverlayRecomposeToken(
    val sequence: PlayerOverlayProbeSequence?,
    val mainSeqId: Long,
    val seqSource: String,
    val coalescedWith: List<Long>,
    val tokenSource: String,
)

private class OverlayFrameClockPump private constructor(
    private val frameClock: Any,
    private val sendFrameMethod: Method,
) {
    val identityHash: Int = System.identityHashCode(frameClock)

    fun sendFrame(nanos: Long) {
        sendFrameMethod.invoke(frameClock, nanos)
    }

    companion object {
        fun create(overlayFrame: JFrame): OverlayFrameClockPump {
            val composePanel = overlayFrame.javaClass.field("composePanel").get(overlayFrame)
            val composeContainer = composePanel.javaClass.field("_composeContainer").get(composePanel)
            val mediator = composeContainer.javaClass.field("mediator").get(composeContainer)
            val sceneDelegate = mediator.javaClass.field("scene\$delegate").get(mediator) as Lazy<*>
            val scene = sceneDelegate.value ?: error("ComposeScene delegate returned null")
            val frameClock = scene.javaClass.field("frameClock").get(scene)
            val sendFrameMethod = frameClock.javaClass.declaredMethod("sendFrame", java.lang.Long.TYPE)
            return OverlayFrameClockPump(frameClock, sendFrameMethod)
        }
    }
}

private fun Class<*>.field(name: String): Field {
    var current: Class<*>? = this
    while (current != null) {
        try {
            return current.getDeclaredField(name).apply { isAccessible = true }
        } catch (_: NoSuchFieldException) {
            current = current.superclass
        }
    }
    error("Field $name not found in ${this.name}")
}

private fun Class<*>.declaredMethod(name: String, vararg parameterTypes: Class<*>): Method =
    getDeclaredMethod(name, *parameterTypes).apply { isAccessible = true }

private fun Map<String, Any?>.toJsonLine(): String = entries.joinToString(
    separator = ",",
    prefix = "{",
    postfix = "}",
) { (key, value) ->
    "\"${key.escapeJson()}\":${value.toJsonValue()}"
}

private fun Any?.toJsonValue(): String = when (this) {
    null -> "null"
    is Number,
    is Boolean,
    -> toString()
    is Iterable<*> -> joinToString(separator = ",", prefix = "[", postfix = "]") { item ->
        item.toJsonValue()
    }
    else -> "\"${toString().escapeJson()}\""
}

private fun String.escapeJson(): String = buildString(length) {
    for (char in this@escapeJson) {
        when (char) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(char)
        }
    }
}
