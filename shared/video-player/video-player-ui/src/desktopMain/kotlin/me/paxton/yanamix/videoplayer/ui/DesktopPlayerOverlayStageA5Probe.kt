package me.paxton.yanamix.videoplayer.ui

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import javax.swing.JFrame
import kotlin.coroutines.CoroutineContext

internal fun runStageA5RecomposerDispatcherProbe(
    overlayFrame: JFrame,
    probeSession: PlayerOverlayProbeSession?,
) {
    if (!PROBE_ENABLED) return

    val resolved = runCatching {
        val composePanel = overlayFrame.javaClass.stageA5Field("composePanel").get(overlayFrame)
        val composeContainer = composePanel.javaClass.stageA5Field("_composeContainer").get(composePanel)
        val mediator = composeContainer.javaClass.stageA5Field("mediator").get(composeContainer)
        val sceneDelegateField = mediator.javaClass.stageA5Field("scene\$delegate")
        val sceneDelegate = sceneDelegateField.get(mediator) as Lazy<*>
        val scene = sceneDelegate.value ?: error("Compose scene delegate returned null")
        StageA5ResolvedRoots(
            overlayFrame = overlayFrame,
            composePanel = composePanel,
            composeContainer = composeContainer,
            mediator = mediator,
            scene = scene,
        )
    }

    val roots = resolved.getOrElse { error ->
        probeSession?.logEvent(
            event = "stage-a5-resolve-error",
            sequence = null,
            fields = mapOf("exception" to error.stackTraceToString()),
        )
        return
    }

    probeSession?.logEvent(
        event = "stage-a5-root",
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

    val recomposers = LinkedHashMap<Int, StageA5FoundRecomposer>()
    val visited = HashSet<Int>()
    scanObjectForRecomposers(
        probeSession = probeSession,
        path = "ComposeContainer",
        instance = roots.composeContainer,
        source = "compose-container",
        visited = visited,
        recomposers = recomposers,
    )
    scanObjectForRecomposers(
        probeSession = probeSession,
        path = "ComposeSceneMediator",
        instance = roots.mediator,
        source = "mediator",
        visited = visited,
        recomposers = recomposers,
    )
    scanObjectForRecomposers(
        probeSession = probeSession,
        path = "ComposeScene",
        instance = roots.scene,
        source = "scene",
        visited = visited,
        recomposers = recomposers,
    )
    scanApplicationGlobalRecomposers(
        probeSession = probeSession,
        roots = roots,
        recomposers = recomposers,
    )

    probeSession?.logEvent(
        event = "stage-a5-recomposer-summary",
        sequence = null,
        fields = mapOf(
            "count" to recomposers.size,
            "identityHashes" to recomposers.keys.toList(),
            "classes" to recomposers.values.map { it.instance.javaClass.name },
            "paths" to recomposers.values.map { it.path },
            "sources" to recomposers.values.map { it.source },
        ),
    )

    for (recomposer in recomposers.values) {
        probeRecomposerInstance(probeSession, recomposer)
    }
}

private fun scanObjectForRecomposers(
    probeSession: PlayerOverlayProbeSession?,
    path: String,
    instance: Any?,
    source: String,
    visited: MutableSet<Int>,
    recomposers: MutableMap<Int, StageA5FoundRecomposer>,
) {
    if (instance == null) return
    val identity = System.identityHashCode(instance)
    if (!visited.add(identity)) return

    if (instance.javaClass.name.contains("Recomposer")) {
        recomposers.putIfAbsent(
            identity,
            StageA5FoundRecomposer(
                source = source,
                path = path,
                instance = instance,
            ),
        )
    }

    probeSession?.logEvent(
        event = "stage-a5-scan-object",
        sequence = null,
        fields = mapOf(
            "source" to source,
            "path" to path,
            "className" to instance.javaClass.name,
            "identity" to identity,
        ),
    )

    for (field in instance.javaClass.stageA5AllFields()) {
        val fieldInfo = readStageA5Field(instance, field)
        probeSession?.logEvent(
            event = "stage-a5-scan-field",
            sequence = null,
            fields = mapOf(
                "source" to source,
                "path" to path,
                "declaringClass" to field.declaringClass.name,
                "fieldName" to field.name,
                "fieldType" to field.type.name,
                "genericType" to field.genericType.typeName,
                "modifiers" to Modifier.toString(field.modifiers),
                "valueClass" to fieldInfo.valueClass,
                "valueIdentity" to fieldInfo.valueIdentity,
                "valueError" to fieldInfo.error,
                "candidate" to field.isStageA5TraversalCandidate(fieldInfo.valueClass),
            ),
        )
        val value = fieldInfo.value ?: continue
        if (fieldInfo.valueClass?.contains("Recomposer") == true) {
            recomposers.putIfAbsent(
                System.identityHashCode(value),
                StageA5FoundRecomposer(
                    source = source,
                    path = "$path.${field.name}",
                    instance = value,
                ),
            )
        }
        if (field.isStageA5TraversalCandidate(fieldInfo.valueClass)) {
            scanObjectForRecomposers(
                probeSession = probeSession,
                path = "$path.${field.name}",
                instance = value,
                source = source,
                visited = visited,
                recomposers = recomposers,
            )
        }
    }
}

private fun scanApplicationGlobalRecomposers(
    probeSession: PlayerOverlayProbeSession?,
    roots: StageA5ResolvedRoots,
    recomposers: MutableMap<Int, StageA5FoundRecomposer>,
) {
    val classNames = linkedSetOf(
        roots.overlayFrame.javaClass.name,
        roots.composePanel.javaClass.name,
        roots.composeContainer.javaClass.name,
        roots.mediator.javaClass.name,
        roots.scene.javaClass.name,
        "androidx.compose.ui.window.Application_desktopKt",
        "androidx.compose.ui.window.Window_desktopKt",
        "androidx.compose.ui.awt.ComposePanel",
        "androidx.compose.ui.awt.ComposeWindow",
        "androidx.compose.ui.scene.ComposeContainer",
        "androidx.compose.ui.scene.ComposeSceneMediator",
    )
    val classLoader = roots.scene.javaClass.classLoader
    for (className in classNames) {
        val clazz = runCatching { Class.forName(className, false, classLoader) }.getOrElse { error ->
            probeSession?.logEvent(
                event = "stage-a5-application-class",
                sequence = null,
                fields = mapOf(
                    "className" to className,
                    "status" to "not-found",
                    "error" to "${error.javaClass.name}:${error.message}",
                ),
            )
            continue
        }
        probeSession?.logEvent(
            event = "stage-a5-application-class",
            sequence = null,
            fields = mapOf(
                "className" to className,
                "status" to "found",
                "classLoader" to clazz.classLoader?.toString(),
            ),
        )
        for (field in clazz.stageA5AllFields().filter { Modifier.isStatic(it.modifiers) }) {
            val info = readStageA5StaticField(field)
            probeSession?.logEvent(
                event = "stage-a5-application-static-field",
                sequence = null,
                fields = mapOf(
                    "className" to className,
                    "declaringClass" to field.declaringClass.name,
                    "fieldName" to field.name,
                    "fieldType" to field.type.name,
                    "genericType" to field.genericType.typeName,
                    "modifiers" to Modifier.toString(field.modifiers),
                    "valueClass" to info.valueClass,
                    "valueIdentity" to info.valueIdentity,
                    "valueError" to info.error,
                ),
            )
            val value = info.value ?: continue
            if (info.valueClass?.contains("Recomposer") == true) {
                recomposers.putIfAbsent(
                    System.identityHashCode(value),
                    StageA5FoundRecomposer(
                        source = "application-global",
                        path = "$className.${field.name}",
                        instance = value,
                    ),
                )
            }
        }
    }
}

private fun probeRecomposerInstance(
    probeSession: PlayerOverlayProbeSession?,
    recomposer: StageA5FoundRecomposer,
) {
    val instance = recomposer.instance
    val identity = System.identityHashCode(instance)
    probeSession?.logEvent(
        event = "stage-a5-recomposer",
        sequence = null,
        fields = mapOf(
            "source" to recomposer.source,
            "path" to recomposer.path,
            "className" to instance.javaClass.name,
            "identity" to identity,
            "classLoader" to instance.javaClass.classLoader?.toString(),
        ),
    )

    for (field in instance.javaClass.stageA5AllFields()) {
        val info = readStageA5Field(instance, field)
        probeSession?.logEvent(
            event = "stage-a5-recomposer-field",
            sequence = null,
            fields = mapOf(
                "recomposerIdentity" to identity,
                "source" to recomposer.source,
                "path" to recomposer.path,
                "declaringClass" to field.declaringClass.name,
                "fieldName" to field.name,
                "fieldType" to field.type.name,
                "genericType" to field.genericType.typeName,
                "modifiers" to Modifier.toString(field.modifiers),
                "valueClass" to info.valueClass,
                "valueIdentity" to info.valueIdentity,
                "valueString" to info.value?.toString(),
                "valueError" to info.error,
            ),
        )
        val value = info.value
        if (value is CoroutineContext) {
            logCoroutineContextElements(
                probeSession = probeSession,
                recomposerIdentity = identity,
                contextPath = "${recomposer.path}.${field.name}",
                context = value,
            )
        }
    }

    for (method in instance.javaClass.stageA5AllMethods()) {
        val signature = method.toGenericString()
        val lower = signature.lowercase()
        probeSession?.logEvent(
            event = "stage-a5-recomposer-method",
            sequence = null,
            fields = mapOf(
                "recomposerIdentity" to identity,
                "source" to recomposer.source,
                "path" to recomposer.path,
                "declaringClass" to method.declaringClass.name,
                "name" to method.name,
                "signature" to signature,
                "descriptor" to method.stageA5Descriptor(),
                "modifiers" to Modifier.toString(method.modifiers),
                "parameterTypes" to method.parameterTypes.map { it.name },
                "returnType" to method.returnType.name,
                "suspendLike" to method.parameterTypes.any { it.name == "kotlin.coroutines.Continuation" },
                "candidateFrameRecomposeApply" to (
                    lower.contains("frame") ||
                        lower.contains("recompose") ||
                        lower.contains("apply")
                    ),
            ),
        )
    }
}

private fun logCoroutineContextElements(
    probeSession: PlayerOverlayProbeSession?,
    recomposerIdentity: Int,
    contextPath: String,
    context: CoroutineContext,
) {
    probeSession?.logEvent(
        event = "stage-a5-recomposer-context",
        sequence = null,
        fields = mapOf(
            "recomposerIdentity" to recomposerIdentity,
            "contextPath" to contextPath,
            "contextClass" to context.javaClass.name,
            "contextIdentity" to System.identityHashCode(context),
            "contextString" to context.toString(),
        ),
    )
    context.fold(Unit) { _, element ->
        val key = element.key
        probeSession?.logEvent(
            event = "stage-a5-recomposer-context-element",
            sequence = null,
            fields = mapOf(
                "recomposerIdentity" to recomposerIdentity,
                "contextPath" to contextPath,
                "elementClass" to element.javaClass.name,
                "elementIdentity" to System.identityHashCode(element),
                "elementKeyClass" to key.javaClass.name,
                "elementKeyString" to key.toString(),
                "toString" to element.toString(),
                "dispatcherCandidate" to element.isStageA5DispatcherCandidate(),
            ),
        )
        if (element.isStageA5DispatcherCandidate()) {
            probeDispatcherBytecode(
                probeSession = probeSession,
                recomposerIdentity = recomposerIdentity,
                contextPath = contextPath,
                dispatcher = element,
            )
        }
    }
}

private fun probeDispatcherBytecode(
    probeSession: PlayerOverlayProbeSession?,
    recomposerIdentity: Int,
    contextPath: String,
    dispatcher: Any,
) {
    val dispatcherClass = dispatcher.javaClass
    probeSession?.logEvent(
        event = "stage-a5-dispatcher",
        sequence = null,
        fields = mapOf(
            "recomposerIdentity" to recomposerIdentity,
            "contextPath" to contextPath,
            "dispatcherClass" to dispatcherClass.name,
            "dispatcherIdentity" to System.identityHashCode(dispatcher),
            "classLoader" to dispatcherClass.classLoader?.toString(),
            "toString" to dispatcher.toString(),
        ),
    )
    val methods = dispatcherClass.stageA5AllMethods()
        .filter { method ->
            method.name == "dispatch" ||
                method.name == "isDispatchNeeded" ||
                method.name.contains("dispatch", ignoreCase = true)
        }
    for (method in methods) {
        val bytecode = runCatching {
            StageA5ClassFileParser(method.declaringClass.stageA5ClassBytes())
                .methodReferencedSymbols(method.name, method.stageA5Descriptor())
        }.fold(
            onSuccess = { StageA5BytecodeEvidence(it, null) },
            onFailure = { StageA5BytecodeEvidence(emptyList(), it.stackTraceToString()) },
        )
        val verdict = bytecode.dispatcherVerdict(dispatcherClass.name)
        probeSession?.logEvent(
            event = "stage-a5-dispatcher-method-bytecode",
            sequence = null,
            fields = mapOf(
                "recomposerIdentity" to recomposerIdentity,
                "contextPath" to contextPath,
                "dispatcherClass" to dispatcherClass.name,
                "declaringClass" to method.declaringClass.name,
                "name" to method.name,
                "signature" to method.toGenericString(),
                "descriptor" to method.stageA5Descriptor(),
                "modifiers" to Modifier.toString(method.modifiers),
                "parameterTypes" to method.parameterTypes.map { it.name },
                "returnType" to method.returnType.name,
                "referencedSymbols" to bytecode.referencedSymbols,
                "parseError" to bytecode.parseError,
                "referencesEventQueue" to verdict.referencesEventQueue,
                "referencesSwingUtilities" to verdict.referencesSwingUtilities,
                "referencesToolkitEventQueue" to verdict.referencesToolkitEventQueue,
                "referencesInvokeLater" to verdict.referencesInvokeLater,
                "referencesExecutorOrThreadPool" to verdict.referencesExecutorOrThreadPool,
                "referencesCoroutineScheduler" to verdict.referencesCoroutineScheduler,
                "verdict" to verdict.verdict,
                "matchedSymbols" to verdict.matchedSymbols,
            ),
        )
    }
}

private fun Field.isStageA5TraversalCandidate(valueClass: String?): Boolean {
    val text = (
        name + " " +
            type.name + " " +
            genericType.typeName + " " +
            (valueClass ?: "")
        ).lowercase()
    return STAGE_A5_TRAVERSAL_TERMS.any { text.contains(it) } &&
        !type.isPrimitive &&
        type.name != "java.lang.String"
}

private fun Any.isStageA5DispatcherCandidate(): Boolean {
    var current: Class<*>? = javaClass
    while (current != null) {
        val name = current.name
        if (name.contains("Dispatcher") || name == "kotlinx.coroutines.CoroutineDispatcher") {
            return true
        }
        current = current.superclass
    }
    return false
}

private fun readStageA5Field(instance: Any, field: Field): StageA5FieldValue =
    runCatching {
        field.isAccessible = true
        field.get(instance)
    }.fold(
        onSuccess = { value ->
            StageA5FieldValue(
                value = value,
                valueClass = value?.javaClass?.name,
                valueIdentity = value?.let { System.identityHashCode(it) },
                error = null,
            )
        },
        onFailure = { error ->
            StageA5FieldValue(
                value = null,
                valueClass = null,
                valueIdentity = null,
                error = "${error.javaClass.name}:${error.message}",
            )
        },
    )

private fun readStageA5StaticField(field: Field): StageA5FieldValue =
    runCatching {
        field.isAccessible = true
        field.get(null)
    }.fold(
        onSuccess = { value ->
            StageA5FieldValue(
                value = value,
                valueClass = value?.javaClass?.name,
                valueIdentity = value?.let { System.identityHashCode(it) },
                error = null,
            )
        },
        onFailure = { error ->
            StageA5FieldValue(
                value = null,
                valueClass = null,
                valueIdentity = null,
                error = "${error.javaClass.name}:${error.message}",
            )
        },
    )

private fun Class<*>.stageA5Field(name: String): Field {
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

private fun Class<*>.stageA5AllFields(): List<Field> {
    val result = mutableListOf<Field>()
    var current: Class<*>? = this
    while (current != null && current != Any::class.java) {
        result += current.declaredFields
        current = current.superclass
    }
    return result.sortedWith(compareBy<Field> { it.declaringClass.name }.thenBy { it.name })
}

private fun Class<*>.stageA5AllMethods(): List<Method> {
    val result = mutableListOf<Method>()
    var current: Class<*>? = this
    while (current != null && current != Any::class.java) {
        result += current.declaredMethods
        current = current.superclass
    }
    return result.sortedWith(compareBy<Method> { it.declaringClass.name }.thenBy { it.name }.thenBy { it.toGenericString() })
}

private fun Class<*>.stageA5ClassBytes(): ByteArray {
    val resourceName = "${name.substringAfterLast('.')}.class"
    return getResourceAsStream(resourceName)?.use { it.readBytes() }
        ?: error("class bytes not found for $name")
}

private fun Method.stageA5Descriptor(): String =
    parameterTypes.joinToString(separator = "", prefix = "(", postfix = ")") { it.stageA5Descriptor() } +
        returnType.stageA5Descriptor()

private fun Class<*>.stageA5Descriptor(): String = when {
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

private fun StageA5BytecodeEvidence.dispatcherVerdict(dispatcherClassName: String): StageA5DispatcherVerdict {
    val matched = referencedSymbols
        .filter { symbol -> STAGE_A5_DISPATCHER_TERMS.any { term -> symbol.contains(term, ignoreCase = true) } }
        .distinct()
    val classNameHintsEdt = STAGE_A5_EDT_CLASS_TERMS.any { dispatcherClassName.contains(it, ignoreCase = true) }
    val referencesEventQueue = matched.any { it.contains("java/awt/EventQueue") || it.contains("java.awt.EventQueue") }
    val referencesSwingUtilities = matched.any { it.contains("SwingUtilities", ignoreCase = true) }
    val referencesToolkitEventQueue = matched.any {
        it.contains("Toolkit", ignoreCase = true) ||
            it.contains("getSystemEventQueue", ignoreCase = true)
    }
    val referencesInvokeLater = matched.any { it.contains("invokeLater", ignoreCase = true) }
    val referencesExecutorOrThreadPool = matched.any {
        it.contains("Executor", ignoreCase = true) ||
            it.contains("ThreadPool", ignoreCase = true) ||
            it.contains("java/util/concurrent", ignoreCase = true)
    }
    val referencesCoroutineScheduler = matched.any {
        it.contains("CoroutineScheduler", ignoreCase = true) ||
            it.contains("DefaultScheduler", ignoreCase = true) ||
            it.contains("kotlinx/coroutines/scheduling", ignoreCase = true)
    }
    val verdict = when {
        parseError != null -> "unknown-bytecode-parse-error"
        classNameHintsEdt || referencesEventQueue || referencesSwingUtilities ||
            referencesToolkitEventQueue || referencesInvokeLater -> "edt-bound"
        referencesExecutorOrThreadPool || referencesCoroutineScheduler -> "non-edt-threadpool"
        else -> "unknown"
    }
    return StageA5DispatcherVerdict(
        referencesEventQueue = referencesEventQueue,
        referencesSwingUtilities = referencesSwingUtilities,
        referencesToolkitEventQueue = referencesToolkitEventQueue,
        referencesInvokeLater = referencesInvokeLater,
        referencesExecutorOrThreadPool = referencesExecutorOrThreadPool,
        referencesCoroutineScheduler = referencesCoroutineScheduler,
        verdict = verdict,
        matchedSymbols = matched,
    )
}

private class StageA5ClassFileParser(private val bytes: ByteArray) {
    private var offset = 0
    private lateinit var constants: Array<StageA5CpInfo?>

    fun methodReferencedSymbols(methodName: String, methodDescriptor: String): List<String> {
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
        return emptyList()
    }

    private fun parseHeaderAndConstants() {
        val magic = u4().toLong() and 0xFFFF_FFFFL
        require(magic == 0xCAFEBABE.toLong()) { "not a class file" }
        u2()
        u2()
        val count = u2()
        constants = arrayOfNulls(count)
        var index = 1
        while (index < count) {
            when (val tag = u1()) {
                1 -> constants[index] = StageA5CpInfo.Utf8(string(u2()))
                3, 4 -> skip(4)
                5, 6 -> {
                    skip(8)
                    index++
                }
                7 -> constants[index] = StageA5CpInfo.ClassRef(u2())
                8 -> constants[index] = StageA5CpInfo.StringRef(u2())
                9, 10, 11 -> constants[index] = StageA5CpInfo.MemberRef(u2(), u2())
                12 -> constants[index] = StageA5CpInfo.NameAndType(u2(), u2())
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

    private fun parseCodeAttribute(): List<String> {
        u2()
        u2()
        val codeLength = u4()
        val codeStart = offset
        val codeEnd = offset + codeLength
        val referencedIndexes = bytecodeReferencedConstantIndexes(codeStart, codeEnd)
        offset = codeEnd
        val exceptionTableLength = u2()
        skip(exceptionTableLength * 8)
        repeat(u2()) {
            u2()
            skip(u4())
        }
        return referencedIndexes.mapNotNull { constantToSymbol(it) }.distinct()
    }

    private fun bytecodeReferencedConstantIndexes(start: Int, end: Int): List<Int> {
        val refs = mutableListOf<Int>()
        var pos = start
        while (pos < end) {
            val opcode = bytes[pos].toInt() and 0xFF
            when (opcode) {
                0x12 -> {
                    refs += bytes[pos + 1].toInt() and 0xFF
                    pos += 2
                }
                0x13, 0x14, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8,
                0xbb, 0xbd, 0xc0, 0xc1,
                -> {
                    refs += u2At(pos + 1)
                    pos += 3
                }
                0xb9, 0xba -> {
                    refs += u2At(pos + 1)
                    pos += 5
                }
                0xc5 -> {
                    refs += u2At(pos + 1)
                    pos += 4
                }
                0xaa -> {
                    val padding = (4 - ((pos + 1 - start) and 3)) and 3
                    val base = pos + 1 + padding
                    val low = i4At(base + 4)
                    val high = i4At(base + 8)
                    pos = base + 12 + ((high - low + 1) * 4)
                }
                0xab -> {
                    val padding = (4 - ((pos + 1 - start) and 3)) and 3
                    val base = pos + 1 + padding
                    val pairs = i4At(base + 4)
                    pos = base + 8 + (pairs * 8)
                }
                0xc4 -> {
                    val widenedOpcode = bytes[pos + 1].toInt() and 0xFF
                    pos += if (widenedOpcode == 0x84) 6 else 4
                }
                else -> pos += stageA5OpcodeLength(opcode)
            }
        }
        return refs
    }

    private fun constantToSymbol(index: Int): String? = when (val cp = constants.getOrNull(index)) {
        is StageA5CpInfo.Utf8 -> cp.value
        is StageA5CpInfo.ClassRef -> utf8(cp.nameIndex)
        is StageA5CpInfo.StringRef -> utf8(cp.stringIndex)
        is StageA5CpInfo.NameAndType -> "${utf8(cp.nameIndex)}${utf8(cp.descriptorIndex)}"
        is StageA5CpInfo.MemberRef -> {
            val owner = constantToSymbol(cp.classIndex)
            val nameAndType = constants[cp.nameAndTypeIndex] as? StageA5CpInfo.NameAndType
            val name = nameAndType?.let { utf8(it.nameIndex) }
            val descriptor = nameAndType?.let { utf8(it.descriptorIndex) }
            "$owner.$name$descriptor"
        }
        null -> null
    }

    private fun utf8(index: Int): String = (constants[index] as StageA5CpInfo.Utf8).value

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

private fun stageA5OpcodeLength(opcode: Int): Int = when (opcode) {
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

private data class StageA5ResolvedRoots(
    val overlayFrame: JFrame,
    val composePanel: Any,
    val composeContainer: Any,
    val mediator: Any,
    val scene: Any,
)

private data class StageA5FoundRecomposer(
    val source: String,
    val path: String,
    val instance: Any,
)

private data class StageA5FieldValue(
    val value: Any?,
    val valueClass: String?,
    val valueIdentity: Int?,
    val error: String?,
)

private data class StageA5BytecodeEvidence(
    val referencedSymbols: List<String>,
    val parseError: String?,
)

private data class StageA5DispatcherVerdict(
    val referencesEventQueue: Boolean,
    val referencesSwingUtilities: Boolean,
    val referencesToolkitEventQueue: Boolean,
    val referencesInvokeLater: Boolean,
    val referencesExecutorOrThreadPool: Boolean,
    val referencesCoroutineScheduler: Boolean,
    val verdict: String,
    val matchedSymbols: List<String>,
)

private sealed class StageA5CpInfo {
    data class Utf8(val value: String) : StageA5CpInfo()
    data class ClassRef(val nameIndex: Int) : StageA5CpInfo()
    data class StringRef(val stringIndex: Int) : StageA5CpInfo()
    data class NameAndType(val nameIndex: Int, val descriptorIndex: Int) : StageA5CpInfo()
    data class MemberRef(val classIndex: Int, val nameAndTypeIndex: Int) : StageA5CpInfo()
}

private val STAGE_A5_TRAVERSAL_TERMS = listOf(
    "recomposer",
    "composition",
    "context",
    "dispatcher",
    "coroutine",
    "frame",
    "scene",
    "mediator",
    "container",
    "owner",
    "window",
    "application",
)

private val STAGE_A5_EDT_CLASS_TERMS = listOf(
    "Swing",
    "Awt",
    "AWT",
    "Edt",
    "EDT",
)

private val STAGE_A5_DISPATCHER_TERMS = listOf(
    "java/awt/EventQueue",
    "java.awt.EventQueue",
    "javax/swing/SwingUtilities",
    "javax.swing.SwingUtilities",
    "java/awt/Toolkit",
    "java.awt.Toolkit",
    "getSystemEventQueue",
    "invokeLater",
    "invokeAndWait",
    "java/util/concurrent",
    "Executor",
    "ThreadPool",
    "CoroutineScheduler",
    "DefaultScheduler",
    "kotlinx/coroutines/scheduling",
)
