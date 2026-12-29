package me.paxton.yanamix.videoplayer.ui

import com.sun.jna.platform.win32.WinDef
import java.awt.Component
import java.awt.EventQueue
import java.lang.reflect.Field
import java.lang.reflect.Method
import javax.swing.JFrame

internal class OverlaySkikoSurfaceBridge private constructor(
    private val probeSession: PlayerOverlayProbeSession?,
    private val composePanel: Any,
    private val composeContainer: Any,
    private val mediator: Any,
    private val contentComponent: Any,
    private val clipComponents: Any,
    private val redrawerManager: Any,
    private val redrawer: Any,
    private val changeSizeMethod: Method,
    private val stateFields: Map<String, Field>,
    private val dimensionFields: List<Field>,
    private val surfaceAvailable: Boolean,
) {
    private val composePanelIdentity: Int = System.identityHashCode(composePanel)
    private val composeContainerIdentity: Int = System.identityHashCode(composeContainer)
    private val mediatorIdentity: Int = System.identityHashCode(mediator)
    private val contentComponentIdentity: Int = System.identityHashCode(contentComponent)
    private val clipComponentsIdentity: Int = System.identityHashCode(clipComponents)
    private val redrawerManagerIdentity: Int = System.identityHashCode(redrawerManager)
    private val redrawerIdentity: Int = System.identityHashCode(redrawer)

    fun changeSize(
        sequence: PlayerOverlayProbeSequence?,
        nativeWidth: Int,
        nativeHeight: Int,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        if (!SURFACE_ENABLED) {
            logSkipped(sequence, "surface-disabled", nativeWidth, nativeHeight, ownerHwnd, callbackHwnd)
            return
        }
        if (!surfaceAvailable) {
            logSkipped(sequence, "precheck-failed", nativeWidth, nativeHeight, ownerHwnd, callbackHwnd)
            return
        }

        val requestedWidth = surfaceRequestedWidth(nativeWidth)
        val requestedHeight = surfaceRequestedHeight(nativeHeight)
        val requestedSource = surfaceRequestedSource()
        val beforeThread = Thread.currentThread().name
        val beforeIsDispatchThread = EventQueue.isDispatchThread()
        val beforeState = readSurfaceState()
        probeSession?.logEvent(
            event = "surface-change-size",
            sequence = sequence,
            fields = mapOf(
                "phase" to "before",
                "status" to "calling",
                "threadName" to beforeThread,
                "isDispatchThread" to beforeIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "nativeWidth" to nativeWidth,
                "nativeHeight" to nativeHeight,
                "requestedSource" to requestedSource,
                "requestedWidth" to requestedWidth,
                "requestedHeight" to requestedHeight,
                "redrawerIdentity" to redrawerIdentity,
            ) + beforeState.toFields("before"),
        )

        var returned = false
        var returnValue: Any? = null
        var exception: Throwable? = null
        try {
            returnValue = changeSizeMethod.invoke(redrawer, requestedWidth, requestedHeight)
            returned = true
        } catch (error: Throwable) {
            exception = error
        }

        val afterThread = Thread.currentThread().name
        val afterIsDispatchThread = EventQueue.isDispatchThread()
        val afterState = readSurfaceState()
        probeSession?.logEvent(
            event = "surface-change-size",
            sequence = sequence,
            fields = mapOf(
                "phase" to "after",
                "status" to if (returned) "returned" else "error",
                "returned" to returned,
                "returnValue" to returnValue,
                "exception" to exception?.stackTraceToString(),
                "threadName" to afterThread,
                "isDispatchThread" to afterIsDispatchThread,
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "nativeWidth" to nativeWidth,
                "nativeHeight" to nativeHeight,
                "requestedSource" to requestedSource,
                "requestedWidth" to requestedWidth,
                "requestedHeight" to requestedHeight,
                "redrawerIdentity" to redrawerIdentity,
                "redrawerWidthMismatch" to afterState.redrawerWidth?.let { it != requestedWidth },
                "redrawerHeightMismatch" to afterState.redrawerHeight?.let { it != requestedHeight },
            ) + afterState.toFields("after"),
        )
    }

    private fun logSkipped(
        sequence: PlayerOverlayProbeSequence?,
        reason: String,
        nativeWidth: Int,
        nativeHeight: Int,
        ownerHwnd: WinDef.HWND,
        callbackHwnd: WinDef.HWND,
    ) {
        probeSession?.logEvent(
            event = "surface-change-size",
            sequence = sequence,
            fields = mapOf(
                "status" to "skipped",
                "reason" to reason,
                "threadName" to Thread.currentThread().name,
                "isDispatchThread" to EventQueue.isDispatchThread(),
                "ownerHwnd" to pointerValue(ownerHwnd),
                "callbackHwnd" to pointerValue(callbackHwnd),
                "nativeWidth" to nativeWidth,
                "nativeHeight" to nativeHeight,
                "requestedSource" to surfaceRequestedSource(),
                "requestedWidth" to surfaceRequestedWidth(nativeWidth),
                "requestedHeight" to surfaceRequestedHeight(nativeHeight),
                "redrawerIdentity" to redrawerIdentity,
            ),
        )
    }

    private fun readSurfaceState(): SurfaceStateSnapshot {
        val layer = stateFields["layer"]?.readSurfaceValue(redrawer)
        val dimensionValues = dimensionFields.associate { field ->
            field.name to field.readSurfaceValue(redrawer).surfaceLogValue()
        }
        val redrawerWidth = dimensionValues["width"] as? Int
        val redrawerHeight = dimensionValues["height"] as? Int
        return SurfaceStateSnapshot(
            swapChainInitialized = stateFields["isSwapChainInitialized"]?.readSurfaceValue(redrawer) as? Boolean,
            device = stateFields["device"]?.readSurfaceValue(redrawer) as? Long,
            adapterMemorySize = stateFields["adapterMemorySize"]?.readSurfaceValue(redrawer) as? Long,
            adapterName = stateFields["adapterName"]?.readSurfaceValue(redrawer) as? String,
            contextHandler = stateFields["contextHandler"]?.readSurfaceValue(redrawer),
            layer = layer,
            properties = stateFields["properties"]?.readSurfaceValue(redrawer),
            redrawerWidth = redrawerWidth,
            redrawerHeight = redrawerHeight,
            dimensionValues = dimensionValues,
            contentComponentSize = contentComponent.surfaceComponentSize(),
            clipComponentsSize = clipComponents.surfaceComponentSize(),
            layerSize = layer.surfaceComponentSize(),
        )
    }

    companion object {
        fun createOrNull(
            overlayFrame: JFrame,
            probeSession: PlayerOverlayProbeSession?,
        ): OverlaySkikoSurfaceBridge? {
            if (!SURFACE_ENABLED) return null

            val resolved = runCatching {
                val composePanel = overlayFrame.javaClass.overlayBridgeField("composePanel").get(overlayFrame)
                val composeContainer = composePanel.javaClass.overlayBridgeField("_composeContainer").get(composePanel)
                val mediator = composeContainer.javaClass.overlayBridgeField("mediator").get(composeContainer)
                val contentComponent = mediator.javaClass.overlayBridgeField("contentComponent\$receiver").get(mediator)
                val clipComponents = contentComponent.javaClass.overlayBridgeField("clipComponents\$receiver").get(contentComponent)
                val redrawerManager = clipComponents.javaClass.overlayBridgeField("redrawerManager").get(clipComponents)
                val redrawer = redrawerManager.javaClass.overlayBridgeField("redrawer").get(redrawerManager)
                val changeSizeMethod = redrawer.javaClass.overlayBridgeMethod(
                    "changeSize",
                    java.lang.Integer.TYPE,
                    java.lang.Integer.TYPE,
                )
                val stateFields = redrawer.javaClass.surfaceAllFields()
                    .filter { field ->
                        field.name in SURFACE_STATE_FIELD_NAMES
                    }
                    .associateBy { it.name }
                val dimensionFields = redrawer.javaClass.surfaceAllFields()
                    .filter { field ->
                        field.name.equals("width", ignoreCase = true) ||
                            field.name.equals("height", ignoreCase = true) ||
                            field.name.contains("size", ignoreCase = true)
                    }
                    .distinctBy { field -> field.declaringClass.name + "#" + field.name }
                SurfaceResolved(
                    composePanel = composePanel,
                    composeContainer = composeContainer,
                    mediator = mediator,
                    contentComponent = contentComponent,
                    clipComponents = clipComponents,
                    redrawerManager = redrawerManager,
                    redrawer = redrawer,
                    changeSizeMethod = changeSizeMethod,
                    stateFields = stateFields,
                    dimensionFields = dimensionFields,
                )
            }
            val resolveError = resolved.exceptionOrNull()
            val surfaceResolved = resolved.getOrNull()
                ?: run {
                    probeSession?.logEvent(
                        event = "skiko-surface-precheck",
                        sequence = null,
                        fields = mapOf(
                            "surfaceAvailable" to false,
                            "surfaceEnabled" to SURFACE_ENABLED,
                            "hardcodedSizeEnabled" to SURFACE_HARDCODED_SIZE_ENABLED,
                            "hardcodedWidth" to SURFACE_HARDCODED_WIDTH,
                            "hardcodedHeight" to SURFACE_HARDCODED_HEIGHT,
                            "resolveError" to resolveError?.stackTraceToString(),
                        ),
                    )
                    return null
                }

            val redrawerTypeOk = surfaceResolved.redrawer.javaClass.name == DIRECT3D_REDRAWER_CLASS_NAME
            val changeSizeMethodOk = surfaceResolved.changeSizeMethod.parameterTypes.contentEquals(
                arrayOf(java.lang.Integer.TYPE, java.lang.Integer.TYPE),
            ) && surfaceResolved.changeSizeMethod.returnType == java.lang.Boolean.TYPE
            val surfaceAvailable = redrawerTypeOk && changeSizeMethodOk
            val bridge = OverlaySkikoSurfaceBridge(
                probeSession = probeSession,
                composePanel = surfaceResolved.composePanel,
                composeContainer = surfaceResolved.composeContainer,
                mediator = surfaceResolved.mediator,
                contentComponent = surfaceResolved.contentComponent,
                clipComponents = surfaceResolved.clipComponents,
                redrawerManager = surfaceResolved.redrawerManager,
                redrawer = surfaceResolved.redrawer,
                changeSizeMethod = surfaceResolved.changeSizeMethod,
                stateFields = surfaceResolved.stateFields,
                dimensionFields = surfaceResolved.dimensionFields,
                surfaceAvailable = surfaceAvailable,
            )
            val precheckState = bridge.readSurfaceState()
            probeSession?.logEvent(
                event = "skiko-surface-precheck",
                sequence = null,
                fields = mapOf(
                    "surfaceAvailable" to surfaceAvailable,
                    "surfaceEnabled" to SURFACE_ENABLED,
                    "hardcodedSizeEnabled" to SURFACE_HARDCODED_SIZE_ENABLED,
                    "hardcodedWidth" to SURFACE_HARDCODED_WIDTH,
                    "hardcodedHeight" to SURFACE_HARDCODED_HEIGHT,
                    "redrawerTypeOk" to redrawerTypeOk,
                    "changeSizeMethodOk" to changeSizeMethodOk,
                    "path" to SURFACE_REDRAWER_PATH,
                    "composePanelClass" to surfaceResolved.composePanel.javaClass.name,
                    "composeContainerClass" to surfaceResolved.composeContainer.javaClass.name,
                    "mediatorClass" to surfaceResolved.mediator.javaClass.name,
                    "contentComponentClass" to surfaceResolved.contentComponent.javaClass.name,
                    "clipComponentsClass" to surfaceResolved.clipComponents.javaClass.name,
                    "redrawerManagerClass" to surfaceResolved.redrawerManager.javaClass.name,
                    "redrawerClass" to surfaceResolved.redrawer.javaClass.name,
                    "changeSizeDeclaringClass" to surfaceResolved.changeSizeMethod.declaringClass.name,
                    "changeSizeSignature" to surfaceResolved.changeSizeMethod.toGenericString(),
                    "changeSizeReturnType" to surfaceResolved.changeSizeMethod.returnType.name,
                    "stateFieldNames" to surfaceResolved.stateFields.keys,
                    "dimensionFieldNames" to surfaceResolved.dimensionFields.map { field ->
                        "${field.declaringClass.name}.${field.name}:${field.type.name}"
                    },
                    "composePanelIdentity" to bridge.composePanelIdentity,
                    "composeContainerIdentity" to bridge.composeContainerIdentity,
                    "mediatorIdentity" to bridge.mediatorIdentity,
                    "contentComponentIdentity" to bridge.contentComponentIdentity,
                    "clipComponentsIdentity" to bridge.clipComponentsIdentity,
                    "redrawerManagerIdentity" to bridge.redrawerManagerIdentity,
                    "redrawerIdentity" to bridge.redrawerIdentity,
                ) + precheckState.toFields("precheck"),
            )

            return bridge
        }
    }
}

private data class SurfaceResolved(
    val composePanel: Any,
    val composeContainer: Any,
    val mediator: Any,
    val contentComponent: Any,
    val clipComponents: Any,
    val redrawerManager: Any,
    val redrawer: Any,
    val changeSizeMethod: Method,
    val stateFields: Map<String, Field>,
    val dimensionFields: List<Field>,
)

private data class SurfaceStateSnapshot(
    val swapChainInitialized: Boolean?,
    val device: Long?,
    val adapterMemorySize: Long?,
    val adapterName: String?,
    val contextHandler: Any?,
    val layer: Any?,
    val properties: Any?,
    val redrawerWidth: Int?,
    val redrawerHeight: Int?,
    val dimensionValues: Map<String, Any?>,
    val contentComponentSize: ProbeDimension,
    val clipComponentsSize: ProbeDimension,
    val layerSize: ProbeDimension,
) {
    fun toFields(prefix: String): Map<String, Any?> {
        val fields = LinkedHashMap<String, Any?>()
        fields["${prefix}SwapChainInitialized"] = swapChainInitialized
        fields["${prefix}Device"] = device
        fields["${prefix}AdapterMemorySize"] = adapterMemorySize
        fields["${prefix}AdapterName"] = adapterName
        fields["${prefix}ContextHandlerClass"] = contextHandler.surfaceLogClass()
        fields["${prefix}ContextHandlerIdentity"] = contextHandler.surfaceLogIdentity()
        fields["${prefix}ContextHandlerValue"] = contextHandler.surfaceLogValue()
        fields["${prefix}LayerClass"] = layer.surfaceLogClass()
        fields["${prefix}LayerIdentity"] = layer.surfaceLogIdentity()
        fields["${prefix}LayerValue"] = layer.surfaceLogValue()
        fields["${prefix}PropertiesClass"] = properties.surfaceLogClass()
        fields["${prefix}PropertiesIdentity"] = properties.surfaceLogIdentity()
        fields["${prefix}PropertiesValue"] = properties.surfaceLogValue()
        fields["${prefix}RedrawerWidth"] = redrawerWidth
        fields["${prefix}RedrawerHeight"] = redrawerHeight
        for ((name, value) in dimensionValues) {
            fields["${prefix}RedrawerDimension_$name"] = value
        }
        fields.putAll(contentComponentSize.toFields("${prefix}ContentComponent"))
        fields.putAll(clipComponentsSize.toFields("${prefix}ClipComponents"))
        fields.putAll(layerSize.toFields("${prefix}Layer"))
        return fields
    }
}

private data class SurfaceFieldReadError(
    val stackTrace: String,
)

private fun Class<*>.surfaceAllFields(): List<Field> =
    generateSequence(this) { it.superclass }
        .takeWhile { it != Any::class.java }
        .flatMap { clazz -> clazz.declaredFields.asSequence() }
        .onEach { field -> field.isAccessible = true }
        .toList()

private fun Field.readSurfaceValue(instance: Any): Any? =
    runCatching {
        isAccessible = true
        get(instance)
    }.getOrElse { error ->
        SurfaceFieldReadError(error.stackTraceToString())
    }

private fun Any?.surfaceComponentSize(): ProbeDimension =
    when (this) {
        null -> ProbeDimension(width = null, height = null, raw = "null", error = null)
        is Component -> runCatching {
            ProbeDimension(
                width = width,
                height = height,
                raw = size.toString(),
                error = null,
            )
        }.getOrElse { error ->
            ProbeDimension(
                width = null,
                height = null,
                raw = null,
                error = error.stackTraceToString(),
            )
        }
        else -> ProbeDimension(
            width = null,
            height = null,
            raw = null,
            error = "not java.awt.Component: ${javaClass.name}",
        )
    }

private fun Any?.surfaceLogClass(): String? = when (this) {
    null -> null
    is SurfaceFieldReadError -> SurfaceFieldReadError::class.java.name
    else -> javaClass.name
}

private fun Any?.surfaceLogIdentity(): Int? = when (this) {
    null,
    is SurfaceFieldReadError,
    -> null
    else -> System.identityHashCode(this)
}

private fun Any?.surfaceLogValue(): Any? = when (this) {
    null -> null
    is Number,
    is Boolean,
    is String,
    -> this
    is SurfaceFieldReadError -> this.stackTrace
    else -> "${javaClass.name}@${System.identityHashCode(this)}"
}

private fun surfaceRequestedSource(): String =
    if (SURFACE_HARDCODED_SIZE_ENABLED) "hardcoded" else "native"

private fun surfaceRequestedWidth(nativeWidth: Int): Int =
    if (SURFACE_HARDCODED_SIZE_ENABLED) SURFACE_HARDCODED_WIDTH else nativeWidth

private fun surfaceRequestedHeight(nativeHeight: Int): Int =
    if (SURFACE_HARDCODED_SIZE_ENABLED) SURFACE_HARDCODED_HEIGHT else nativeHeight

private const val DIRECT3D_REDRAWER_CLASS_NAME = "org.jetbrains.skiko.redrawer.Direct3DRedrawer"
private const val SURFACE_REDRAWER_PATH =
    "ComposePanel._composeContainer.mediator.contentComponent\$receiver.clipComponents\$receiver.redrawerManager.redrawer"

private val SURFACE_STATE_FIELD_NAMES = setOf(
    "adapterMemorySize",
    "adapterName",
    "contextHandler",
    "device",
    "isSwapChainInitialized",
    "layer",
    "properties",
)
