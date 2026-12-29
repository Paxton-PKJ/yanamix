package me.paxton.yanamix.videoplayer.ui

import androidx.compose.ui.unit.IntSize
import com.sun.jna.platform.win32.WinDef
import java.awt.EventQueue
import java.lang.reflect.Method
import javax.swing.JFrame

internal class OverlayComposeSizeBridge private constructor(
    private val probeSession: PlayerOverlayProbeSession?,
    private val composePanel: Any,
    private val composeContainer: Any,
    private val mediator: Any,
    private val scene: Any,
    private val setSceneSizeMethod: Method,
    private val getSceneSizeMethod: Method,
    private val intSizePackedValueMethod: Method,
    private val intSizeWidthMethod: Method,
    private val intSizeHeightMethod: Method,
    private val bridgeAvailable: Boolean,
) {
    private val identityHash: Int = System.identityHashCode(composeContainer)
    private val mediatorIdentityHash: Int = System.identityHashCode(mediator)
    private val sceneIdentityHash: Int = System.identityHashCode(scene)

    fun setSceneSize(
        sequence: PlayerOverlayProbeSequence?,
        width: Int,
        height: Int,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        if (!bridgeAvailable) {
            logSkipped(sequence, "precheck-failed", ownerHwnd, callbackHwnd)
            return
        }

        probeSession?.markBridgeInjected(sequence)
        val beforeThread = Thread.currentThread().name
        val beforeIsDispatchThread = EventQueue.isDispatchThread()
        val beforeSceneSize = readSceneSize()
        probeSession?.logEvent(
            event = "bridge-call-thread",
            sequence = sequence,
            fields = mapOf(
                "phase" to "before",
                "threadName" to beforeThread,
                "isDispatchThread" to beforeIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
            ),
        )
        probeSession?.logEvent(
            event = "scene-set-size",
            sequence = sequence,
            fields = mapOf(
                "phase" to "before",
                "status" to "calling",
                "threadName" to beforeThread,
                "isDispatchThread" to beforeIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "composeContainerIdentity" to identityHash,
                "mediatorIdentity" to mediatorIdentityHash,
                "sceneIdentity" to sceneIdentityHash,
                "requestedWidth" to width,
                "requestedHeight" to height,
            ) + beforeSceneSize.toFields("beforeScene"),
        )
        var returned = false
        var exception: Throwable? = null
        try {
            setSceneSizeMethod.invoke(scene, IntSize(width, height))
            returned = true
        } catch (error: Throwable) {
            exception = error
        }

        val afterThread = Thread.currentThread().name
        val afterIsDispatchThread = EventQueue.isDispatchThread()
        val afterSceneSize = readSceneSize()
        probeSession?.logEvent(
            event = "scene-set-size",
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
                "composeContainerIdentity" to identityHash,
                "mediatorIdentity" to mediatorIdentityHash,
                "sceneIdentity" to sceneIdentityHash,
                "requestedWidth" to width,
                "requestedHeight" to height,
                "sceneWidthMismatch" to afterSceneSize.width?.let { it != width },
                "sceneHeightMismatch" to afterSceneSize.height?.let { it != height },
                "mismatch" to (
                    afterSceneSize.width?.let { it != width } == true ||
                        afterSceneSize.height?.let { it != height } == true
                    ),
            ) + afterSceneSize.toFields("afterScene"),
        )
        probeSession?.logEvent(
            event = "bridge-call-thread",
            sequence = sequence,
            fields = mapOf(
                "phase" to "after",
                "threadName" to afterThread,
                "isDispatchThread" to afterIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
            ),
        )
    }

    private fun readSceneSize(): ProbeDimension =
        runCatching {
            val intSize = getSceneSizeMethod.invoke(scene)
            if (intSize == null) {
                ProbeDimension(
                    width = null,
                    height = null,
                    raw = "null",
                    error = null,
                )
            } else {
                val packedValue = intSizePackedValueMethod.invoke(intSize) as Long
                ProbeDimension(
                    width = intSizeWidthMethod.invoke(null, packedValue) as Int,
                    height = intSizeHeightMethod.invoke(null, packedValue) as Int,
                    raw = intSize.toString(),
                    error = null,
                )
            }
        }.getOrElse { error ->
            ProbeDimension(
                width = null,
                height = null,
                raw = null,
                error = error.stackTraceToString(),
            )
        }

    private fun logSkipped(
        sequence: PlayerOverlayProbeSequence?,
        reason: String,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        probeSession?.logEvent(
            event = "scene-set-size",
            sequence = sequence,
            fields = mapOf(
                "status" to "skipped",
                "reason" to reason,
                "threadName" to Thread.currentThread().name,
                "isDispatchThread" to EventQueue.isDispatchThread(),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "composeContainerIdentity" to identityHash,
                "mediatorIdentity" to mediatorIdentityHash,
                "sceneIdentity" to sceneIdentityHash,
            ),
        )
    }

    companion object {
        fun createOrNull(
            overlayFrame: JFrame,
            probeSession: PlayerOverlayProbeSession?,
        ): OverlayComposeSizeBridge? {
            val resolved = runCatching {
                val composePanel = overlayFrame.javaClass.overlayBridgeField("composePanel").get(overlayFrame)
                val composeContainer = composePanel.javaClass.overlayBridgeField("_composeContainer").get(composePanel)
                val mediator = composeContainer.javaClass.overlayBridgeField("mediator").get(composeContainer)
                val sceneDelegate = mediator.javaClass.overlayBridgeField("scene\$delegate").get(mediator) as Lazy<*>
                val scene = sceneDelegate.value ?: error("Compose scene delegate returned null")
                val getSceneSizeMethod = scene.javaClass.overlayBridgeMethod("getSize-bOM6tXw")
                val intSizeClass = getSceneSizeMethod.returnType
                val setSceneSizeMethod = scene.javaClass.overlayBridgeMethod("setSize-fhxjrPA", intSizeClass)
                val intSizePackedValueMethod = intSizeClass.overlayBridgeMethod("getPackedValue")
                val intSizeWidthMethod = intSizeClass.overlayBridgeMethod("getWidth-impl", java.lang.Long.TYPE)
                val intSizeHeightMethod = intSizeClass.overlayBridgeMethod("getHeight-impl", java.lang.Long.TYPE)
                BridgeResolved(
                    composePanel = composePanel,
                    composeContainer = composeContainer,
                    mediator = mediator,
                    scene = scene,
                    setSceneSizeMethod = setSceneSizeMethod,
                    getSceneSizeMethod = getSceneSizeMethod,
                    intSizePackedValueMethod = intSizePackedValueMethod,
                    intSizeWidthMethod = intSizeWidthMethod,
                    intSizeHeightMethod = intSizeHeightMethod,
                )
            }
            val resolveError = resolved.exceptionOrNull()
            val bridgeResolved = resolved.getOrNull()
                ?: run {
                    logOverlayBridgeError(
                        "Compose scene size bridge could not be resolved.",
                        resolveError,
                    )
                    probeSession?.logEvent(
                        event = "compose-bridge-precheck",
                        sequence = null,
                        fields = mapOf(
                            "bridgeAvailable" to false,
                            "resolveError" to resolveError?.stackTraceToString(),
                        ),
                    )
                    return null
                }

            val sceneSize = OverlayComposeSizeBridge(
                probeSession = probeSession,
                composePanel = bridgeResolved.composePanel,
                composeContainer = bridgeResolved.composeContainer,
                mediator = bridgeResolved.mediator,
                scene = bridgeResolved.scene,
                setSceneSizeMethod = bridgeResolved.setSceneSizeMethod,
                getSceneSizeMethod = bridgeResolved.getSceneSizeMethod,
                intSizePackedValueMethod = bridgeResolved.intSizePackedValueMethod,
                intSizeWidthMethod = bridgeResolved.intSizeWidthMethod,
                intSizeHeightMethod = bridgeResolved.intSizeHeightMethod,
                bridgeAvailable = true,
            ).readSceneSize()
            val composeContainerTypeOk = bridgeResolved.composeContainer.javaClass.name == COMPOSE_CONTAINER_CLASS_NAME
            val sceneTypeOk = bridgeResolved.scene.javaClass.name == COMPOSE_SCENE_CLASS_NAME
            val bridgeAvailable = composeContainerTypeOk &&
                sceneTypeOk &&
                sceneSize.error == null
            if (!bridgeAvailable) {
                logOverlayBridgeError(
                    "Compose scene size bridge precheck failed: " +
                        "composeContainerTypeOk=$composeContainerTypeOk, " +
                        "sceneTypeOk=$sceneTypeOk, " +
                        "sceneSizeReadable=${sceneSize.error == null}.",
                    sceneSize.error?.let(::IllegalStateException),
                )
            }

            probeSession?.logEvent(
                event = "compose-bridge-precheck",
                sequence = null,
                fields = mapOf(
                    "composeContainerTypeOk" to composeContainerTypeOk,
                    "sceneTypeOk" to sceneTypeOk,
                    "setSceneSizeMethodOk" to true,
                    "getSceneSizeMethodOk" to true,
                    "mediatorOk" to true,
                    "sceneOk" to true,
                    "sceneSizeReadable" to (sceneSize.error == null),
                    "bridgeAvailable" to bridgeAvailable,
                    "composePanelClass" to bridgeResolved.composePanel.javaClass.name,
                    "composeContainerClass" to bridgeResolved.composeContainer.javaClass.name,
                    "mediatorClass" to bridgeResolved.mediator.javaClass.name,
                    "sceneClass" to bridgeResolved.scene.javaClass.name,
                    "setSceneSizeDeclaringClass" to bridgeResolved.setSceneSizeMethod.declaringClass.name,
                    "setSceneSizeSignature" to bridgeResolved.setSceneSizeMethod.toGenericString(),
                    "getSceneSizeDeclaringClass" to bridgeResolved.getSceneSizeMethod.declaringClass.name,
                    "getSceneSizeSignature" to bridgeResolved.getSceneSizeMethod.toGenericString(),
                    "intSizeClass" to bridgeResolved.getSceneSizeMethod.returnType.name,
                    "composeContainerIdentity" to System.identityHashCode(bridgeResolved.composeContainer),
                    "mediatorIdentity" to System.identityHashCode(bridgeResolved.mediator),
                    "sceneIdentity" to System.identityHashCode(bridgeResolved.scene),
                ) + sceneSize.toFields("precheckScene"),
            )

            return OverlayComposeSizeBridge(
                probeSession = probeSession,
                composePanel = bridgeResolved.composePanel,
                composeContainer = bridgeResolved.composeContainer,
                mediator = bridgeResolved.mediator,
                scene = bridgeResolved.scene,
                setSceneSizeMethod = bridgeResolved.setSceneSizeMethod,
                getSceneSizeMethod = bridgeResolved.getSceneSizeMethod,
                intSizePackedValueMethod = bridgeResolved.intSizePackedValueMethod,
                intSizeWidthMethod = bridgeResolved.intSizeWidthMethod,
                intSizeHeightMethod = bridgeResolved.intSizeHeightMethod,
                bridgeAvailable = bridgeAvailable,
            )
        }
    }
}

private data class BridgeResolved(
    val composePanel: Any,
    val composeContainer: Any,
    val mediator: Any,
    val scene: Any,
    val setSceneSizeMethod: Method,
    val getSceneSizeMethod: Method,
    val intSizePackedValueMethod: Method,
    val intSizeWidthMethod: Method,
    val intSizeHeightMethod: Method,
)

private const val COMPOSE_CONTAINER_CLASS_NAME = "androidx.compose.ui.scene.ComposeContainer"
private const val COMPOSE_SCENE_CLASS_NAME = "androidx.compose.ui.scene.CanvasLayersComposeSceneImpl"
