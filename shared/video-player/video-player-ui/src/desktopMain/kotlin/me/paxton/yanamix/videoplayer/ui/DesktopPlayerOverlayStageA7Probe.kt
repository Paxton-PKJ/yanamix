package me.paxton.yanamix.videoplayer.ui

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import javax.swing.JFrame

internal fun runStageA7SkikoSurfaceProbe(
    overlayFrame: JFrame,
    probeSession: PlayerOverlayProbeSession?,
) {
    if (!PROBE_ENABLED) return

    val roots = runCatching {
        val composePanel = overlayFrame.javaClass.stageA7Field("composePanel").get(overlayFrame)
        val composeContainer = composePanel.javaClass.stageA7Field("_composeContainer").get(composePanel)
        val mediator = composeContainer.javaClass.stageA7Field("mediator").get(composeContainer)
        val sceneDelegate = mediator.javaClass.stageA7Field("scene\$delegate").get(mediator) as Lazy<*>
        val scene = sceneDelegate.value ?: error("Compose scene delegate returned null")
        StageA7Roots(
            overlayFrame = overlayFrame,
            composePanel = composePanel,
            composeContainer = composeContainer,
            mediator = mediator,
            scene = scene,
        )
    }.getOrElse { error ->
        probeSession?.logEvent(
            event = "stage-a7-resolve-error",
            sequence = null,
            fields = mapOf("exception" to error.stackTraceToString()),
        )
        return
    }

    probeSession?.logEvent(
        event = "stage-a7-root",
        sequence = null,
        fields = mapOf(
            "overlayFrameClass" to roots.overlayFrame.javaClass.name,
            "composePanelClass" to roots.composePanel.javaClass.name,
            "composeContainerClass" to roots.composeContainer.javaClass.name,
            "mediatorClass" to roots.mediator.javaClass.name,
            "sceneClass" to roots.scene.javaClass.name,
            "overlayFrameIdentity" to System.identityHashCode(roots.overlayFrame),
            "composePanelIdentity" to System.identityHashCode(roots.composePanel),
            "composeContainerIdentity" to System.identityHashCode(roots.composeContainer),
            "mediatorIdentity" to System.identityHashCode(roots.mediator),
            "sceneIdentity" to System.identityHashCode(roots.scene),
        ),
    )

    val found = linkedMapOf<Int, StageA7FoundObject>()
    val visited = HashSet<Int>()
    scanStageA7Object(probeSession, "ComposePanel", roots.composePanel, visited, found)
    scanStageA7Object(probeSession, "ComposeContainer", roots.composeContainer, visited, found)
    scanStageA7Object(probeSession, "ComposeSceneMediator", roots.mediator, visited, found)
    scanStageA7Object(probeSession, "ComposeScene", roots.scene, visited, found)

    val targets = found.values
        .distinctBy { System.identityHashCode(it.instance) }
        .sortedWith(compareBy<StageA7FoundObject> { it.role }.thenBy { it.path })

    probeSession?.logEvent(
        event = "stage-a7-summary",
        sequence = null,
        fields = mapOf(
            "targetCount" to targets.size,
            "skiaLayerPaths" to targets.filter { it.role == "skia-layer" }.map { it.path },
            "skiaLayerIdentities" to targets.filter { it.role == "skia-layer" }
                .map { System.identityHashCode(it.instance) },
            "redrawerPaths" to targets.filter { it.role == "redrawer" }.map { it.path },
            "redrawerIdentities" to targets.filter { it.role == "redrawer" }
                .map { System.identityHashCode(it.instance) },
            "surfaceRelatedPaths" to targets.filter { it.role in STAGE_A7_SURFACE_RELATED_ROLES }
                .map { "${it.role}:${it.path}" },
        ),
    )

    for (target in targets) {
        probeStageA7TargetObject(probeSession, target)
    }
}

private fun scanStageA7Object(
    probeSession: PlayerOverlayProbeSession?,
    path: String,
    instance: Any?,
    visited: MutableSet<Int>,
    found: MutableMap<Int, StageA7FoundObject>,
) {
    if (instance == null) return
    val clazz = instance.javaClass
    val identity = System.identityHashCode(instance)
    if (!visited.add(identity)) return

    val role = stageA7ClassRole(clazz.name)
    if (role != "other") {
        found.putIfAbsent(identity, StageA7FoundObject(path = path, instance = instance, role = role))
    }

    probeSession?.logEvent(
        event = "stage-a7-scan-object",
        sequence = null,
        fields = mapOf(
            "path" to path,
            "className" to clazz.name,
            "identity" to identity,
            "role" to role,
            "target" to (role != "other"),
            "classLoader" to clazz.classLoader?.toString(),
            "codeSource" to clazz.stageA7CodeSource(),
        ),
    )

    for (field in clazz.stageA7AllFields()) {
        val value = readStageA7Field(instance, field)
        val fieldRole = stageA7FieldRole(field)
        val traversalCandidate = field.stageA7TraversalCandidate(value.valueClass, fieldRole)
        probeSession?.logEvent(
            event = "stage-a7-scan-field",
            sequence = null,
            fields = mapOf(
                "path" to path,
                "declaringClass" to field.declaringClass.name,
                "fieldName" to field.name,
                "fieldType" to field.type.name,
                "genericType" to field.genericType.typeName,
                "modifiers" to Modifier.toString(field.modifiers),
                "fieldRole" to fieldRole,
                "valueClass" to value.valueClass,
                "valueIdentity" to value.valueIdentity,
                "valueError" to value.error,
                "valueSkippedReason" to value.skippedReason,
                "traversalCandidate" to traversalCandidate,
            ),
        )

        val fieldValue = value.value ?: continue
        val valueRole = stageA7ClassRole(fieldValue.javaClass.name)
        if (valueRole != "other") {
            found.putIfAbsent(
                System.identityHashCode(fieldValue),
                StageA7FoundObject(path = "$path.${field.name}", instance = fieldValue, role = valueRole),
            )
        }
        if (traversalCandidate) {
            scanStageA7FieldValue(
                probeSession = probeSession,
                path = "$path.${field.name}",
                value = fieldValue,
                visited = visited,
                found = found,
            )
        }
    }
}

private fun scanStageA7FieldValue(
    probeSession: PlayerOverlayProbeSession?,
    path: String,
    value: Any,
    visited: MutableSet<Int>,
    found: MutableMap<Int, StageA7FoundObject>,
) {
    when (value) {
        is Iterable<*> -> {
            probeSession?.logEvent(
                event = "stage-a7-scan-collection",
                sequence = null,
                fields = mapOf(
                    "path" to path,
                    "collectionClass" to value.javaClass.name,
                ),
            )
            value.forEachIndexed { index, item ->
                if (item != null && item.javaClass.stageA7MayContainTarget()) {
                    scanStageA7Object(probeSession, "$path[$index]", item, visited, found)
                }
            }
        }
        is Map<*, *> -> {
            probeSession?.logEvent(
                event = "stage-a7-scan-map",
                sequence = null,
                fields = mapOf(
                    "path" to path,
                    "mapClass" to value.javaClass.name,
                ),
            )
            value.entries.forEach { entry ->
                val item = entry.value
                if (item != null && item.javaClass.stageA7MayContainTarget()) {
                    scanStageA7Object(probeSession, "$path[${entry.key}]", item, visited, found)
                }
            }
        }
        else -> scanStageA7Object(probeSession, path, value, visited, found)
    }
}

private fun probeStageA7TargetObject(
    probeSession: PlayerOverlayProbeSession?,
    target: StageA7FoundObject,
) {
    val clazz = target.instance.javaClass
    probeSession?.logEvent(
        event = "stage-a7-target-object",
        sequence = null,
        fields = mapOf(
            "path" to target.path,
            "role" to target.role,
            "className" to clazz.name,
            "identity" to System.identityHashCode(target.instance),
            "classLoader" to clazz.classLoader?.toString(),
            "codeSource" to clazz.stageA7CodeSource(),
            "superclassChain" to clazz.stageA7SuperclassChain(),
            "interfaces" to clazz.interfaces.map { it.name },
        ),
    )

    for (field in clazz.stageA7AllFields()) {
        val value = readStageA7Field(target.instance, field)
        probeSession?.logEvent(
            event = "stage-a7-target-field",
            sequence = null,
            fields = mapOf(
                "path" to target.path,
                "targetRole" to target.role,
                "declaringClass" to field.declaringClass.name,
                "fieldName" to field.name,
                "fieldType" to field.type.name,
                "genericType" to field.genericType.typeName,
                "modifiers" to Modifier.toString(field.modifiers),
                "fieldRole" to stageA7FieldRole(field),
                "valueClass" to value.valueClass,
                "valueIdentity" to value.valueIdentity,
                "valueError" to value.error,
                "valueSkippedReason" to value.skippedReason,
            ),
        )
    }

    for (method in clazz.stageA7AllMethods()) {
        val classification = method.stageA7MethodClassification()
        probeSession?.logEvent(
            event = "stage-a7-target-method",
            sequence = null,
            fields = mapOf(
                "path" to target.path,
                "targetRole" to target.role,
                "declaringClass" to method.declaringClass.name,
                "methodName" to method.name,
                "signature" to method.toGenericString(),
                "descriptor" to method.stageA7Descriptor(),
                "modifiers" to Modifier.toString(method.modifiers),
                "parameterTypes" to method.parameterTypes.map { it.name },
                "returnType" to method.returnType.name,
                "classification" to classification,
                "bytecodeScanCandidate" to method.stageA7ShouldScanBytecode(classification),
            ),
        )

        if (method.stageA7ShouldScanBytecode(classification)) {
            probeStageA7MethodBytecode(probeSession, target, method, classification)
        }
    }
}

private fun probeStageA7MethodBytecode(
    probeSession: PlayerOverlayProbeSession?,
    target: StageA7FoundObject,
    method: Method,
    classification: String,
) {
    val bytecode = runCatching {
        StageA7ClassFileParser(method.declaringClass.stageA7ClassBytes())
            .methodBytecode(method.name, method.stageA7Descriptor())
    }.getOrElse { error ->
        StageA7MethodBytecode(
            bytecodeHex = null,
            instructions = emptyList(),
            referencedSymbols = emptyList(),
            parseError = error.stackTraceToString(),
        )
    }
    val verdict = bytecode.stageA7Verdict()
    probeSession?.logEvent(
        event = "stage-a7-method-bytecode",
        sequence = null,
        fields = mapOf(
            "path" to target.path,
            "targetRole" to target.role,
            "declaringClass" to method.declaringClass.name,
            "methodName" to method.name,
            "signature" to method.toGenericString(),
            "descriptor" to method.stageA7Descriptor(),
            "classification" to classification,
            "bytecodeHex" to bytecode.bytecodeHex,
            "bytecode" to bytecode.instructions,
            "referencedSymbols" to bytecode.referencedSymbols,
            "parseError" to bytecode.parseError,
            "callsSyncRender" to verdict.callsSyncRender,
            "callsEdtDispatchOrAssert" to verdict.callsEdtDispatchOrAssert,
            "callsAwtResize" to verdict.callsAwtResize,
            "matchedSyncRenderSymbols" to verdict.matchedSyncRenderSymbols,
            "matchedEdtSymbols" to verdict.matchedEdtSymbols,
            "matchedAwtResizeSymbols" to verdict.matchedAwtResizeSymbols,
            "verdict" to verdict.verdict,
            "verdictReason" to verdict.reason,
        ),
    )
}

private fun stageA7ClassRole(className: String): String = when {
    className == "org.jetbrains.skiko.SkiaLayer" ||
        className.startsWith("org.jetbrains.skiko.SkiaLayer$") ||
        className.startsWith("androidx.compose.ui.scene.skia.WindowSkiaLayerComponent") -> "skia-layer"
    className.contains("Redrawer", ignoreCase = true) -> "redrawer"
    className.contains("Swap", ignoreCase = true) -> "swapchain"
    className.contains("BackBuffer", ignoreCase = true) -> "backbuffer"
    className.contains("Surface", ignoreCase = true) -> "surface"
    className.contains("ComposeLayer", ignoreCase = true) -> "compose-layer"
    className.contains("ComposeSceneMediator", ignoreCase = true) -> "mediator"
    className.contains("ComposeContainer", ignoreCase = true) -> "compose-container"
    else -> "other"
}

private fun stageA7FieldRole(field: Field): String {
    val text = "${field.name} ${field.type.name} ${field.genericType.typeName}".lowercase()
    return when {
        text.contains("skialayer") -> "skia-layer"
        text.contains("redrawer") -> "redrawer"
        text.contains("swap") -> "swapchain"
        text.contains("backbuffer") || text.contains("back_buffer") -> "backbuffer"
        text.contains("surface") -> "surface"
        text.contains("bounds") -> "bounds"
        text.contains("size") -> "size"
        text.contains("component") -> "component"
        text.contains("content") -> "content"
        text.contains("layer") -> "layer"
        text.contains("scene") -> "scene"
        text.contains("mediator") -> "mediator"
        text.contains("container") -> "container"
        text.contains("delegate") -> "delegate"
        else -> "other"
    }
}

private fun Method.stageA7MethodClassification(): String {
    val text = (
        name + " " +
            toGenericString() + " " +
            parameterTypes.joinToString(" ") { it.name } + " " +
            returnType.name
        ).lowercase()
    return when {
        text.contains("reshape") -> "reshape-candidate"
        text.contains("resize") -> "resize-candidate"
        text.contains("setsize") || text.contains("set-size") -> "set-size-candidate"
        text.contains("bounds") -> "bounds-candidate"
        text.contains("surface") -> "surface-candidate"
        text.contains("swap") || text.contains("backbuffer") -> "buffer-candidate"
        text.contains("render") || text.contains("redraw") -> "render-candidate"
        text.contains("size") -> "size-candidate"
        else -> "other"
    }
}

private fun Method.stageA7ShouldScanBytecode(classification: String): Boolean =
    classification != "other" &&
        !Modifier.isAbstract(modifiers) &&
        !Modifier.isNative(modifiers)

private fun Field.stageA7TraversalCandidate(valueClass: String?, fieldRole: String): Boolean {
    if (valueClass == null) return false
    if (stageA7ClassRole(valueClass) != "other") return true
    if (fieldRole != "other" && valueClass.stageA7PackageCanContainTarget()) return true
    val text = "${name} ${type.name} ${genericType.typeName} $valueClass".lowercase()
    return STAGE_A7_TRAVERSAL_TERMS.any { text.contains(it) } &&
        valueClass.stageA7PackageCanContainTarget()
}

private fun Class<*>.stageA7MayContainTarget(): Boolean =
    stageA7ClassRole(name) != "other" || name.stageA7PackageCanContainTarget()

private fun String.stageA7PackageCanContainTarget(): Boolean =
    startsWith("androidx.compose.") ||
        startsWith("org.jetbrains.") ||
        contains("Compose") ||
        contains("Skia") ||
        contains("Skiko") ||
        contains("Redrawer")

private fun StageA7MethodBytecode.stageA7Verdict(): StageA7BytecodeVerdict {
    val syncRender = referencedSymbols.stageA7Matched(STAGE_A7_SYNC_RENDER_TERMS)
    val edt = referencedSymbols.stageA7Matched(STAGE_A7_EDT_TERMS)
    val awtResize = referencedSymbols.stageA7Matched(STAGE_A7_AWT_RESIZE_TERMS)
    return when {
        parseError != null -> StageA7BytecodeVerdict(
            callsSyncRender = syncRender.isNotEmpty(),
            callsEdtDispatchOrAssert = edt.isNotEmpty(),
            callsAwtResize = awtResize.isNotEmpty(),
            matchedSyncRenderSymbols = syncRender,
            matchedEdtSymbols = edt,
            matchedAwtResizeSymbols = awtResize,
            verdict = "unknown",
            reason = "bytecode-parse-error",
        )
        syncRender.isNotEmpty() -> StageA7BytecodeVerdict(
            callsSyncRender = true,
            callsEdtDispatchOrAssert = edt.isNotEmpty(),
            callsAwtResize = awtResize.isNotEmpty(),
            matchedSyncRenderSymbols = syncRender,
            matchedEdtSymbols = edt,
            matchedAwtResizeSymbols = awtResize,
            verdict = "not-clean-sync-render",
            reason = "references-synchronous-render-or-gpu-present",
        )
        edt.isNotEmpty() -> StageA7BytecodeVerdict(
            callsSyncRender = false,
            callsEdtDispatchOrAssert = true,
            callsAwtResize = awtResize.isNotEmpty(),
            matchedSyncRenderSymbols = emptyList(),
            matchedEdtSymbols = edt,
            matchedAwtResizeSymbols = awtResize,
            verdict = "edt-bound",
            reason = "references-edt-dispatch-or-assertion",
        )
        awtResize.isNotEmpty() -> StageA7BytecodeVerdict(
            callsSyncRender = false,
            callsEdtDispatchOrAssert = false,
            callsAwtResize = true,
            matchedSyncRenderSymbols = emptyList(),
            matchedEdtSymbols = emptyList(),
            matchedAwtResizeSymbols = awtResize,
            verdict = "awt-resize-path",
            reason = "references-awt-component-resize",
        )
        else -> StageA7BytecodeVerdict(
            callsSyncRender = false,
            callsEdtDispatchOrAssert = false,
            callsAwtResize = false,
            matchedSyncRenderSymbols = emptyList(),
            matchedEdtSymbols = emptyList(),
            matchedAwtResizeSymbols = emptyList(),
            verdict = "static-clean",
            reason = "no-direct-sync-render-edt-or-awt-resize-reference",
        )
    }
}

private fun List<String>.stageA7Matched(terms: List<String>): List<String> =
    filter { symbol -> terms.any { term -> symbol.contains(term, ignoreCase = true) } }.distinct()

private fun readStageA7Field(instance: Any, field: Field): StageA7FieldValue =
    if (!field.stageA7ShouldReadValue()) {
        StageA7FieldValue(
            value = null,
            valueClass = null,
            valueIdentity = null,
            error = null,
            skippedReason = "jdk-inherited-field",
        )
    } else {
    runCatching {
        field.isAccessible = true
        val value = field.get(instance)
        StageA7FieldValue(
            value = value,
            valueClass = value?.javaClass?.name,
            valueIdentity = value?.let(System::identityHashCode),
            error = null,
            skippedReason = null,
        )
    }.getOrElse { error ->
        StageA7FieldValue(
            value = null,
            valueClass = null,
            valueIdentity = null,
            error = error.stackTraceToString(),
            skippedReason = null,
        )
    }
    }

private fun Field.stageA7ShouldReadValue(): Boolean {
    val declaring = declaringClass.name
    return !declaring.startsWith("java.") &&
        !declaring.startsWith("javax.") &&
        !declaring.startsWith("sun.") &&
        !declaring.startsWith("com.sun.")
}

private fun Class<*>.stageA7Field(name: String): Field {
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

private fun Class<*>.stageA7AllFields(): List<Field> {
    val result = mutableListOf<Field>()
    var current: Class<*>? = this
    while (current != null && current != Any::class.java) {
        result += runCatching { current.declaredFields.toList() }.getOrDefault(emptyList())
        current = current.superclass
    }
    return result.sortedWith(compareBy<Field> { it.declaringClass.name }.thenBy { it.name })
}

private fun Class<*>.stageA7AllMethods(): List<Method> {
    val result = mutableListOf<Method>()
    var current: Class<*>? = this
    while (current != null && current != Any::class.java) {
        result += runCatching { current.declaredMethods.toList() }.getOrDefault(emptyList())
        current = current.superclass
    }
    return result.sortedWith(compareBy<Method> { it.declaringClass.name }.thenBy { it.name }.thenBy { it.toGenericString() })
}

private fun Class<*>.stageA7SuperclassChain(): List<String> {
    val result = mutableListOf<String>()
    var current: Class<*>? = this
    while (current != null) {
        result += current.name
        current = current.superclass
    }
    return result
}

private fun Class<*>.stageA7CodeSource(): String? =
    runCatching { protectionDomain?.codeSource?.location?.toExternalForm() }.getOrNull()

private fun Class<*>.stageA7ClassBytes(): ByteArray {
    val resourceName = "${name.substringAfterLast('.')}.class"
    return getResourceAsStream(resourceName)?.use { it.readBytes() }
        ?: error("class bytes not found for $name")
}

private fun Method.stageA7Descriptor(): String =
    parameterTypes.joinToString(separator = "", prefix = "(", postfix = ")") { it.stageA7Descriptor() } +
        returnType.stageA7Descriptor()

private fun Class<*>.stageA7Descriptor(): String = when {
    this == Void.TYPE -> "V"
    this == java.lang.Boolean.TYPE -> "Z"
    this == java.lang.Byte.TYPE -> "B"
    this == java.lang.Character.TYPE -> "C"
    this == java.lang.Short.TYPE -> "S"
    this == java.lang.Integer.TYPE -> "I"
    this == java.lang.Float.TYPE -> "F"
    this == java.lang.Long.TYPE -> "J"
    this == java.lang.Double.TYPE -> "D"
    isArray -> name.replace('.', '/')
    else -> "L${name.replace('.', '/')};"
}

private data class StageA7Roots(
    val overlayFrame: JFrame,
    val composePanel: Any,
    val composeContainer: Any,
    val mediator: Any,
    val scene: Any,
)

private data class StageA7FoundObject(
    val path: String,
    val instance: Any,
    val role: String,
)

private data class StageA7FieldValue(
    val value: Any?,
    val valueClass: String?,
    val valueIdentity: Int?,
    val error: String?,
    val skippedReason: String?,
)

private data class StageA7MethodBytecode(
    val bytecodeHex: String?,
    val instructions: List<String>,
    val referencedSymbols: List<String>,
    val parseError: String?,
)

private data class StageA7BytecodeVerdict(
    val callsSyncRender: Boolean,
    val callsEdtDispatchOrAssert: Boolean,
    val callsAwtResize: Boolean,
    val matchedSyncRenderSymbols: List<String>,
    val matchedEdtSymbols: List<String>,
    val matchedAwtResizeSymbols: List<String>,
    val verdict: String,
    val reason: String,
)

private data class StageA7Instruction(
    val offset: Int,
    val opcodeName: String,
    val operand: String?,
    val symbol: String?,
)

private class StageA7ClassFileParser(private val bytes: ByteArray) {
    private var offset = 0
    private lateinit var constants: Array<StageA7CpInfo?>

    fun methodBytecode(methodName: String, methodDescriptor: String): StageA7MethodBytecode {
        parseHeaderAndConstants()
        skipClassHeader()
        skipFields()
        val methodCount = u2()
        repeat(methodCount) {
            u2()
            val name = utf8(u2())
            val descriptor = utf8(u2())
            val attributes = u2()
            repeat(attributes) {
                val attrName = utf8(u2())
                val attrLength = u4()
                if (name == methodName && descriptor == methodDescriptor && attrName == "Code") {
                    return parseCodeAttribute()
                }
                skip(attrLength)
            }
        }
        return StageA7MethodBytecode(
            bytecodeHex = null,
            instructions = emptyList(),
            referencedSymbols = emptyList(),
            parseError = "method code not found: $methodName$methodDescriptor",
        )
    }

    private fun parseHeaderAndConstants() {
        val magic = u4().toLong() and 0xFFFF_FFFFL
        require(magic == 0xCAFEBABEL) { "not a class file" }
        u2()
        u2()
        val count = u2()
        constants = arrayOfNulls(count)
        var index = 1
        while (index < count) {
            when (val tag = u1()) {
                1 -> constants[index] = StageA7CpInfo.Utf8(string(u2()))
                3, 4 -> skip(4)
                5, 6 -> {
                    skip(8)
                    index++
                }
                7 -> constants[index] = StageA7CpInfo.ClassRef(u2())
                8 -> constants[index] = StageA7CpInfo.StringRef(u2())
                9, 10, 11 -> constants[index] = StageA7CpInfo.MemberRef(u2(), u2())
                12 -> constants[index] = StageA7CpInfo.NameAndType(u2(), u2())
                15 -> skip(3)
                16 -> skip(2)
                17, 18 -> skip(4)
                19, 20 -> skip(2)
                else -> error("unknown constant pool tag $tag")
            }
            index++
        }
    }

    private fun skipClassHeader() {
        u2()
        u2()
        u2()
        repeat(u2()) { u2() }
    }

    private fun skipFields() {
        repeat(u2()) {
            u2()
            u2()
            u2()
            repeat(u2()) {
                u2()
                skip(u4())
            }
        }
    }

    private fun parseCodeAttribute(): StageA7MethodBytecode {
        u2()
        u2()
        val codeLength = u4()
        val codeStart = offset
        val codeEnd = offset + codeLength
        val codeBytes = bytes.copyOfRange(codeStart, codeEnd)
        val instructions = bytecodeInstructions(codeStart, codeEnd)
        offset = codeEnd
        val exceptionTableLength = u2()
        skip(exceptionTableLength * 8)
        repeat(u2()) {
            u2()
            skip(u4())
        }
        return StageA7MethodBytecode(
            bytecodeHex = codeBytes.joinToString(" ") { byte -> "%02x".format(byte.toInt() and 0xFF) },
            instructions = instructions.map { instruction ->
                buildString {
                    append("%04d".format(instruction.offset))
                    append(": ")
                    append(instruction.opcodeName)
                    if (instruction.operand != null) {
                        append(' ')
                        append(instruction.operand)
                    }
                    if (instruction.symbol != null) {
                        append(" // ")
                        append(instruction.symbol)
                    }
                }
            },
            referencedSymbols = instructions.mapNotNull { it.symbol }.distinct(),
            parseError = null,
        )
    }

    private fun bytecodeInstructions(start: Int, end: Int): List<StageA7Instruction> {
        val result = mutableListOf<StageA7Instruction>()
        var pos = start
        while (pos < end) {
            val opcode = bytes[pos].toInt() and 0xFF
            val relativeOffset = pos - start
            val name = stageA7OpcodeName(opcode)
            when (opcode) {
                0x12 -> {
                    val index = bytes[pos + 1].toInt() and 0xFF
                    result += instruction(relativeOffset, name, "cp#$index", index)
                    pos += 2
                }
                0x13, 0x14, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8,
                0xbb, 0xbd, 0xc0, 0xc1,
                -> {
                    val index = u2At(pos + 1)
                    result += instruction(relativeOffset, name, "cp#$index", index)
                    pos += 3
                }
                0xb9, 0xba -> {
                    val index = u2At(pos + 1)
                    result += instruction(relativeOffset, name, "cp#$index", index)
                    pos += 5
                }
                0xc5 -> {
                    val index = u2At(pos + 1)
                    result += instruction(relativeOffset, name, "cp#$index dims=${bytes[pos + 3].toInt() and 0xFF}", index)
                    pos += 4
                }
                0xaa -> {
                    val padding = (4 - ((pos + 1 - start) and 3)) and 3
                    val base = pos + 1 + padding
                    val low = i4At(base + 4)
                    val high = i4At(base + 8)
                    result += StageA7Instruction(relativeOffset, name, "low=$low high=$high", null)
                    pos = base + 12 + ((high - low + 1) * 4)
                }
                0xab -> {
                    val padding = (4 - ((pos + 1 - start) and 3)) and 3
                    val base = pos + 1 + padding
                    val pairs = i4At(base + 4)
                    result += StageA7Instruction(relativeOffset, name, "pairs=$pairs", null)
                    pos = base + 8 + (pairs * 8)
                }
                0xc4 -> {
                    val widenedOpcode = bytes[pos + 1].toInt() and 0xFF
                    result += StageA7Instruction(relativeOffset, name, stageA7OpcodeName(widenedOpcode), null)
                    pos += if (widenedOpcode == 0x84) 6 else 4
                }
                else -> {
                    result += StageA7Instruction(relativeOffset, name, null, null)
                    pos += stageA7OpcodeLength(opcode)
                }
            }
        }
        return result
    }

    private fun instruction(offset: Int, opcodeName: String, operand: String, constantIndex: Int): StageA7Instruction =
        StageA7Instruction(
            offset = offset,
            opcodeName = opcodeName,
            operand = operand,
            symbol = constantToSymbol(constantIndex),
        )

    private fun constantToSymbol(index: Int): String? = when (val cp = constants.getOrNull(index)) {
        is StageA7CpInfo.Utf8 -> cp.value
        is StageA7CpInfo.ClassRef -> utf8(cp.nameIndex)
        is StageA7CpInfo.StringRef -> utf8(cp.stringIndex)
        is StageA7CpInfo.NameAndType -> "${utf8(cp.nameIndex)}${utf8(cp.descriptorIndex)}"
        is StageA7CpInfo.MemberRef -> {
            val owner = constantToSymbol(cp.classIndex)
            val nameAndType = constants[cp.nameAndTypeIndex] as? StageA7CpInfo.NameAndType
            val name = nameAndType?.let { utf8(it.nameIndex) }
            val descriptor = nameAndType?.let { utf8(it.descriptorIndex) }
            "$owner.$name$descriptor"
        }
        null -> null
    }

    private fun utf8(index: Int): String = (constants[index] as StageA7CpInfo.Utf8).value

    private fun u1(): Int = bytes[offset++].toInt() and 0xFF

    private fun u2(): Int {
        val value = u2At(offset)
        offset += 2
        return value
    }

    private fun u4(): Int {
        val value = i4At(offset)
        offset += 4
        return value
    }

    private fun string(length: Int): String {
        val value = bytes.copyOfRange(offset, offset + length).toString(Charsets.UTF_8)
        offset += length
        return value
    }

    private fun skip(length: Int) {
        offset += length
    }

    private fun u2At(pos: Int): Int =
        ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)

    private fun i4At(pos: Int): Int =
        ((bytes[pos].toInt() and 0xFF) shl 24) or
            ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
            ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
            (bytes[pos + 3].toInt() and 0xFF)
}

private sealed class StageA7CpInfo {
    data class Utf8(val value: String) : StageA7CpInfo()
    data class ClassRef(val nameIndex: Int) : StageA7CpInfo()
    data class StringRef(val stringIndex: Int) : StageA7CpInfo()
    data class NameAndType(val nameIndex: Int, val descriptorIndex: Int) : StageA7CpInfo()
    data class MemberRef(val classIndex: Int, val nameAndTypeIndex: Int) : StageA7CpInfo()
}

private val STAGE_A7_SURFACE_RELATED_ROLES = setOf(
    "surface",
    "swapchain",
    "backbuffer",
)

private val STAGE_A7_TRAVERSAL_TERMS = listOf(
    "skia",
    "skiko",
    "redrawer",
    "surface",
    "swap",
    "backbuffer",
    "back_buffer",
    "layer",
    "component",
    "content",
    "canvas",
    "scene",
    "mediator",
    "container",
    "delegate",
    "window",
)

private val STAGE_A7_SYNC_RENDER_TERMS = listOf(
    "renderImmediately",
    "redrawImmediately",
    "makeCurrent",
    "swapBuffers",
    ".present(",
)

private val STAGE_A7_EDT_TERMS = listOf(
    "javax/swing/SwingUtilities.invokeLater",
    "javax.swing.SwingUtilities.invokeLater",
    "javax/swing/SwingUtilities.invokeAndWait",
    "javax.swing.SwingUtilities.invokeAndWait",
    "javax/swing/SwingUtilities.isEventDispatchThread",
    "javax.swing.SwingUtilities.isEventDispatchThread",
    "java/awt/EventQueue.invokeLater",
    "java.awt.EventQueue.invokeLater",
    "java/awt/EventQueue.isDispatchThread",
    "java.awt.EventQueue.isDispatchThread",
    "checkIsDispatchThread",
    "assertEDT",
)

private val STAGE_A7_AWT_RESIZE_TERMS = listOf(
    "java/awt/Component.setSize",
    "java.awt.Component.setSize",
    "java/awt/Component.setBounds",
    "java.awt.Component.setBounds",
    "java/awt/Component.resize",
    "java.awt.Component.resize",
    "java/awt/Component.reshape",
    "java.awt.Component.reshape",
)

private fun stageA7OpcodeLength(opcode: Int): Int = when (opcode) {
    in 0x00..0x0f -> 1
    in 0x1a..0x35 -> 1
    in 0x3b..0x83 -> 1
    in 0x85..0x98 -> 1
    in 0xac..0xb1 -> 1
    0xbe, 0xbf, 0xc2, 0xc3 -> 1
    0x10, 0x15, 0x16, 0x17, 0x18, 0x19, 0x36, 0x37, 0x38, 0x39, 0x3a,
    0xa9, 0xbc,
    -> 2
    0x11, 0x84, in 0x99..0xa8, 0xc6, 0xc7 -> 3
    0xc8, 0xc9 -> 5
    else -> 1
}

private fun stageA7OpcodeName(opcode: Int): String = STAGE_A7_OPCODE_NAMES[opcode] ?: "opcode_0x%02x".format(opcode)

private val STAGE_A7_OPCODE_NAMES = mapOf(
    0x00 to "nop",
    0x01 to "aconst_null",
    0x02 to "iconst_m1",
    0x03 to "iconst_0",
    0x04 to "iconst_1",
    0x05 to "iconst_2",
    0x06 to "iconst_3",
    0x07 to "iconst_4",
    0x08 to "iconst_5",
    0x09 to "lconst_0",
    0x0a to "lconst_1",
    0x10 to "bipush",
    0x11 to "sipush",
    0x12 to "ldc",
    0x13 to "ldc_w",
    0x14 to "ldc2_w",
    0x15 to "iload",
    0x16 to "lload",
    0x17 to "fload",
    0x18 to "dload",
    0x19 to "aload",
    0x1a to "iload_0",
    0x1b to "iload_1",
    0x1c to "iload_2",
    0x1d to "iload_3",
    0x1e to "lload_0",
    0x1f to "lload_1",
    0x20 to "lload_2",
    0x21 to "lload_3",
    0x2a to "aload_0",
    0x2b to "aload_1",
    0x2c to "aload_2",
    0x2d to "aload_3",
    0x36 to "istore",
    0x37 to "lstore",
    0x3a to "astore",
    0x3b to "istore_0",
    0x3c to "istore_1",
    0x3d to "istore_2",
    0x3e to "istore_3",
    0x3f to "lstore_0",
    0x40 to "lstore_1",
    0x41 to "lstore_2",
    0x42 to "lstore_3",
    0x4b to "astore_0",
    0x4c to "astore_1",
    0x4d to "astore_2",
    0x4e to "astore_3",
    0x57 to "pop",
    0x59 to "dup",
    0x60 to "iadd",
    0x61 to "ladd",
    0x64 to "isub",
    0x65 to "lsub",
    0x68 to "imul",
    0x69 to "lmul",
    0x6c to "idiv",
    0x6d to "ldiv",
    0x78 to "ishl",
    0x79 to "lshl",
    0x7a to "ishr",
    0x7b to "lshr",
    0x7e to "iand",
    0x7f to "land",
    0x80 to "ior",
    0x81 to "lor",
    0x84 to "iinc",
    0x85 to "i2l",
    0x88 to "l2i",
    0x99 to "ifeq",
    0x9a to "ifne",
    0x9b to "iflt",
    0x9c to "ifge",
    0x9d to "ifgt",
    0x9e to "ifle",
    0x9f to "if_icmpeq",
    0xa0 to "if_icmpne",
    0xa1 to "if_icmplt",
    0xa2 to "if_icmpge",
    0xa3 to "if_icmpgt",
    0xa4 to "if_icmple",
    0xa5 to "if_acmpeq",
    0xa6 to "if_acmpne",
    0xa7 to "goto",
    0xaa to "tableswitch",
    0xab to "lookupswitch",
    0xac to "ireturn",
    0xad to "lreturn",
    0xae to "freturn",
    0xaf to "dreturn",
    0xb0 to "areturn",
    0xb1 to "return",
    0xb2 to "getstatic",
    0xb3 to "putstatic",
    0xb4 to "getfield",
    0xb5 to "putfield",
    0xb6 to "invokevirtual",
    0xb7 to "invokespecial",
    0xb8 to "invokestatic",
    0xb9 to "invokeinterface",
    0xba to "invokedynamic",
    0xbb to "new",
    0xbc to "newarray",
    0xbd to "anewarray",
    0xbe to "arraylength",
    0xbf to "athrow",
    0xc0 to "checkcast",
    0xc1 to "instanceof",
    0xc2 to "monitorenter",
    0xc3 to "monitorexit",
    0xc4 to "wide",
    0xc5 to "multianewarray",
    0xc6 to "ifnull",
    0xc7 to "ifnonnull",
    0xc8 to "goto_w",
    0xc9 to "jsr_w",
)
