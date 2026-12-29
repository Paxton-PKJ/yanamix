package me.paxton.yanamix.videoplayer.ui

import com.sun.jna.platform.win32.WinDef
import java.awt.EventQueue
import java.lang.reflect.Field
import java.lang.reflect.Method
import javax.swing.JFrame
import kotlin.coroutines.CoroutineContext

internal class OverlayFlushDispatcherBridge private constructor(
    private val probeSession: PlayerOverlayProbeSession?,
    private val sceneRecomposer: Any,
    private val flushDispatcher: Any,
    private val flushMethod: Method,
    private val immediateTasksField: Field?,
    private val flushAvailable: Boolean,
    private val relatedRecomposers: List<FlushRecomposerInfo>,
) {
    private val sceneRecomposerIdentity: Int = System.identityHashCode(sceneRecomposer)
    private val flushDispatcherIdentity: Int = System.identityHashCode(flushDispatcher)

    fun queueSizeFields(prefix: String): Map<String, Any?> =
        readFlushDispatcherQueueSize().toFields(prefix)

    fun flush(
        sequence: PlayerOverlayProbeSequence?,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        if (!FLUSH_ENABLED) {
            logSkipped(sequence, "flush-disabled", ownerHwnd, callbackHwnd)
            return
        }
        if (!flushAvailable) {
            logSkipped(sequence, "precheck-failed", ownerHwnd, callbackHwnd)
            return
        }

        val beforeThread = Thread.currentThread().name
        val beforeIsDispatchThread = EventQueue.isDispatchThread()
        val queueBeforeFlush = queueSizeFields("queueBeforeFlush")
        probeSession?.beginFlush(sequence)
        probeSession?.logEvent(
            event = "flush-called",
            sequence = sequence,
            fields = mapOf(
                "phase" to "before",
                "status" to "calling",
                "threadName" to beforeThread,
                "isDispatchThread" to beforeIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "sceneRecomposerIdentity" to sceneRecomposerIdentity,
                "flushDispatcherIdentity" to flushDispatcherIdentity,
            ) + queueBeforeFlush,
        )

        var returned = false
        var exception: Throwable? = null
        try {
            flushMethod.invoke(flushDispatcher)
            returned = true
        } catch (error: Throwable) {
            exception = error
        }

        val recomposeDuringFlush = probeSession?.endFlush() ?: 0L
        val afterThread = Thread.currentThread().name
        val afterIsDispatchThread = EventQueue.isDispatchThread()
        val queueAfterFlush = queueSizeFields("queueAfterFlush")
        if (recomposeDuringFlush == 0L) {
            probeSession?.logEvent(
                event = "flush-during-thread-check",
                sequence = sequence,
                fields = mapOf(
                    "phase" to "after",
                    "observed" to false,
                    "flushThreadName" to beforeThread,
                    "currentThreadName" to afterThread,
                    "sceneRecomposerIdentity" to sceneRecomposerIdentity,
                    "flushDispatcherIdentity" to flushDispatcherIdentity,
                ),
            )
        }
        probeSession?.logEvent(
            event = "flush-called",
            sequence = sequence,
            fields = mapOf(
                "phase" to "after",
                "status" to if (returned) "returned" else "error",
                "returned" to returned,
                "exception" to exception?.stackTraceToString(),
                "threadName" to afterThread,
                "isDispatchThread" to afterIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "sceneRecomposerIdentity" to sceneRecomposerIdentity,
                "flushDispatcherIdentity" to flushDispatcherIdentity,
                "recomposeDuringFlush" to recomposeDuringFlush,
            ) + queueAfterFlush,
        )
    }

    private fun readFlushDispatcherQueueSize(): ProbeQueueSize {
        val field = immediateTasksField
            ?: return ProbeQueueSize(
                size = null,
                valueClass = null,
                valueIdentity = null,
                error = "immediateTasks field not resolved",
            )
        return runCatching {
            val value = field.get(flushDispatcher)
            val reflectedSize = value?.javaClass?.methods
                ?.firstOrNull { method ->
                    method.name == "size" &&
                        method.parameterTypes.isEmpty() &&
                        method.returnType == java.lang.Integer.TYPE
                }
                ?.invoke(value) as? Int
            ProbeQueueSize(
                size = (value as? Collection<*>)?.size ?: reflectedSize,
                valueClass = value?.javaClass?.name,
                valueIdentity = value?.let { System.identityHashCode(it) },
                error = null,
            )
        }.getOrElse { error ->
            ProbeQueueSize(
                size = null,
                valueClass = null,
                valueIdentity = null,
                error = error.stackTraceToString(),
            )
        }
    }

    private fun logSkipped(
        sequence: PlayerOverlayProbeSequence?,
        reason: String,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        probeSession?.logEvent(
            event = "flush-called",
            sequence = sequence,
            fields = mapOf(
                "status" to "skipped",
                "reason" to reason,
                "threadName" to Thread.currentThread().name,
                "isDispatchThread" to EventQueue.isDispatchThread(),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "sceneRecomposerIdentity" to sceneRecomposerIdentity,
                "flushDispatcherIdentity" to flushDispatcherIdentity,
            ) + queueSizeFields("queueAtFlushSkipped"),
        )
    }

    companion object {
        fun createOrNull(
            overlayFrame: JFrame,
            probeSession: PlayerOverlayProbeSession?,
        ): OverlayFlushDispatcherBridge? {
            if (!FLUSH_ENABLED) return null

            val resolved = runCatching {
                val composePanel = overlayFrame.javaClass.overlayBridgeField("composePanel").get(overlayFrame)
                val composeContainer = composePanel.javaClass.overlayBridgeField("_composeContainer").get(composePanel)
                val mediator = composeContainer.javaClass.overlayBridgeField("mediator").get(composeContainer)
                val sceneDelegate = mediator.javaClass.overlayBridgeField("scene\$delegate").get(mediator) as Lazy<*>
                val scene = sceneDelegate.value ?: error("Compose scene delegate returned null")
                val composeSceneRecomposer = scene.javaClass.overlayBridgeField("recomposer").get(scene)
                    ?: error("Compose scene recomposer wrapper is null")
                val sceneRecomposer = compositionParentRecomposer(scene)
                    ?: composeSceneRecomposerActualRecomposer(composeSceneRecomposer)
                    ?: error("Overlay scene androidx.compose.runtime.Recomposer not found")
                val flushDispatcher = sceneRecomposer.flushDispatcher()
                    ?: error("FlushCoroutineDispatcher not found in scene recomposer effectCoroutineContext")
                val flushMethod = flushDispatcher.javaClass.overlayBridgeMethod("flush")
                val immediateTasksField = flushDispatcher.javaClass.overlayBridgeField("immediateTasks")
                val relatedRecomposers = relatedOverlayRecomposers(scene, composeSceneRecomposer, sceneRecomposer)
                FlushResolved(
                    scene = scene,
                    sceneRecomposer = sceneRecomposer,
                    flushDispatcher = flushDispatcher,
                    flushMethod = flushMethod,
                    immediateTasksField = immediateTasksField,
                    relatedRecomposers = relatedRecomposers,
                )
            }

            val resolveError = resolved.exceptionOrNull()
            val flushResolved = resolved.getOrNull()
            if (flushResolved == null) {
                probeSession?.logEvent(
                    event = "flush-dispatcher-precheck",
                    sequence = null,
                    fields = mapOf(
                        "flushAvailable" to false,
                        "resolveError" to resolveError?.stackTraceToString(),
                    ),
                )
                return null
            }

            val sceneRecomposerTypeOk = flushResolved.sceneRecomposer.javaClass.name == RECOMPOSER_CLASS_NAME
            val flushDispatcherTypeOk = flushResolved.flushDispatcher.javaClass.name == FLUSH_DISPATCHER_CLASS_NAME
            val flushMethodOk = flushResolved.flushMethod.parameterTypes.isEmpty() &&
                flushResolved.flushMethod.returnType == Void.TYPE
            val flushAvailable = sceneRecomposerTypeOk && flushDispatcherTypeOk && flushMethodOk
            val precheckQueueSize = OverlayFlushDispatcherBridge(
                probeSession = probeSession,
                sceneRecomposer = flushResolved.sceneRecomposer,
                flushDispatcher = flushResolved.flushDispatcher,
                flushMethod = flushResolved.flushMethod,
                immediateTasksField = flushResolved.immediateTasksField,
                flushAvailable = flushAvailable,
                relatedRecomposers = flushResolved.relatedRecomposers,
            ).queueSizeFields("precheckQueue")
            val flushIdentities = flushResolved.relatedRecomposers.map { it.flushDispatcherIdentity }
            val nonNullFlushIdentities = flushIdentities.filterNotNull()
            probeSession?.logEvent(
                event = "flush-dispatcher-precheck",
                sequence = null,
                fields = mapOf(
                    "sceneRecomposerTypeOk" to sceneRecomposerTypeOk,
                    "flushDispatcherTypeOk" to flushDispatcherTypeOk,
                    "flushMethodOk" to flushMethodOk,
                    "flushAvailable" to flushAvailable,
                    "sceneClass" to flushResolved.scene.javaClass.name,
                    "sceneRecomposerClass" to flushResolved.sceneRecomposer.javaClass.name,
                    "flushDispatcherClass" to flushResolved.flushDispatcher.javaClass.name,
                    "flushMethodDeclaringClass" to flushResolved.flushMethod.declaringClass.name,
                    "flushMethodSignature" to flushResolved.flushMethod.toGenericString(),
                    "immediateTasksFieldOk" to true,
                    "immediateTasksFieldDeclaringClass" to flushResolved.immediateTasksField.declaringClass.name,
                    "immediateTasksFieldType" to flushResolved.immediateTasksField.type.name,
                    "sceneIdentity" to System.identityHashCode(flushResolved.scene),
                    "sceneRecomposerIdentity" to System.identityHashCode(flushResolved.sceneRecomposer),
                    "flushDispatcherIdentity" to System.identityHashCode(flushResolved.flushDispatcher),
                    "relatedRecomposerLabels" to flushResolved.relatedRecomposers.map { it.label },
                    "relatedRecomposerIdentities" to flushResolved.relatedRecomposers.map { it.recomposerIdentity },
                    "relatedFlushDispatcherIdentities" to flushIdentities,
                    "relatedFlushDispatcherClasses" to flushResolved.relatedRecomposers.map { it.flushDispatcherClass },
                    "relatedRecomposersShareFlushDispatcher" to (
                        nonNullFlushIdentities.isNotEmpty() &&
                            nonNullFlushIdentities.distinct().size == 1
                    ),
                ) + precheckQueueSize,
            )

            return OverlayFlushDispatcherBridge(
                probeSession = probeSession,
                sceneRecomposer = flushResolved.sceneRecomposer,
                flushDispatcher = flushResolved.flushDispatcher,
                flushMethod = flushResolved.flushMethod,
                immediateTasksField = flushResolved.immediateTasksField,
                flushAvailable = flushAvailable,
                relatedRecomposers = flushResolved.relatedRecomposers,
            )
        }

        private fun relatedOverlayRecomposers(
            scene: Any,
            composeSceneRecomposer: Any,
            selectedRecomposer: Any,
        ): List<FlushRecomposerInfo> {
            val result = linkedMapOf<Int, FlushRecomposerInfo>()
            fun add(label: String, recomposer: Any?) {
                if (recomposer == null || recomposer.javaClass.name != RECOMPOSER_CLASS_NAME) return
                val flush = recomposer.flushDispatcher()
                result.putIfAbsent(
                    System.identityHashCode(recomposer),
                    FlushRecomposerInfo(
                        label = label,
                        recomposerIdentity = System.identityHashCode(recomposer),
                        flushDispatcherIdentity = flush?.let { System.identityHashCode(it) },
                        flushDispatcherClass = flush?.javaClass?.name,
                    ),
                )
            }
            add("selected-overlay-recomposer", selectedRecomposer)
            add("scene.composition.observerHolder.parent", compositionParentRecomposer(scene))
            add("scene.recomposer.actual", composeSceneRecomposerActualRecomposer(composeSceneRecomposer))
            return result.values.toList()
        }

        private fun compositionParentRecomposer(scene: Any): Any? =
            runCatching {
                val composition = scene.javaClass.overlayBridgeField("composition").get(scene)
                val observerHolder = composition.javaClass.overlayBridgeField("observerHolder").get(composition)
                observerHolder.javaClass.overlayBridgeField("parent").get(observerHolder)
            }.getOrNull()

        private fun composeSceneRecomposerActualRecomposer(composeSceneRecomposer: Any): Any? =
            findNestedRecomposer(
                instance = composeSceneRecomposer,
                visited = HashSet(),
            )

        private fun findNestedRecomposer(
            instance: Any?,
            visited: MutableSet<Int>,
        ): Any? {
            if (instance == null) return null
            val identity = System.identityHashCode(instance)
            if (!visited.add(identity)) return null
            if (instance.javaClass.name == RECOMPOSER_CLASS_NAME) return instance
            for (field in instance.javaClass.stageB3TraversalFields()) {
                val value = runCatching {
                    field.isAccessible = true
                    field.get(instance)
                }.getOrNull()
                val found = findNestedRecomposer(value, visited)
                if (found != null) return found
            }
            return null
        }

        private fun Class<*>.stageB3TraversalFields(): List<java.lang.reflect.Field> =
            generateSequence(this) { it.superclass }
                .takeWhile { it != Any::class.java }
                .flatMap { it.declaredFields.asSequence() }
                .filter { field ->
                    val text = (
                        field.name + " " +
                            field.type.name + " " +
                            field.genericType.typeName
                        ).lowercase()
                    !field.type.isPrimitive &&
                        field.type.name != "java.lang.String" &&
                        (
                            text.contains("recomposer") ||
                                text.contains("coroutine") ||
                                text.contains("context") ||
                                text.contains("job") ||
                                text.contains("handler") ||
                                text.contains("completion")
                            )
                }
                .toList()
    }
}

private data class FlushResolved(
    val scene: Any,
    val sceneRecomposer: Any,
    val flushDispatcher: Any,
    val flushMethod: Method,
    val immediateTasksField: Field,
    val relatedRecomposers: List<FlushRecomposerInfo>,
)

private data class FlushRecomposerInfo(
    val label: String,
    val recomposerIdentity: Int,
    val flushDispatcherIdentity: Int?,
    val flushDispatcherClass: String?,
)

private data class ProbeQueueSize(
    val size: Int?,
    val valueClass: String?,
    val valueIdentity: Int?,
    val error: String?,
) {
    fun toFields(prefix: String): Map<String, Any?> = mapOf(
        "${prefix}Size" to size,
        "${prefix}ValueClass" to valueClass,
        "${prefix}ValueIdentity" to valueIdentity,
        "${prefix}Error" to error,
    )
}

private fun Any.flushDispatcher(): Any? {
    val context = runCatching {
        javaClass.overlayBridgeField("effectCoroutineContext").get(this) as? CoroutineContext
    }.getOrNull() ?: return null
    var dispatcher: Any? = null
    context.fold(Unit) { _, element ->
        if (element.javaClass.name == FLUSH_DISPATCHER_CLASS_NAME) {
            dispatcher = element
        }
    }
    return dispatcher
}

private const val RECOMPOSER_CLASS_NAME = "androidx.compose.runtime.Recomposer"
private const val FLUSH_DISPATCHER_CLASS_NAME = "androidx.compose.ui.platform.FlushCoroutineDispatcher"
