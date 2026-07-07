package me.paxton.yanamix.videoplayer.ui

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import javax.swing.JFrame

internal fun runStageA6FlushDispatcherProbe(
    overlayFrame: JFrame,
    probeSession: PlayerOverlayProbeSession?,
) {
    if (!PROBE_ENABLED) return

    val roots = runCatching {
        val composePanel = overlayFrame.javaClass.stageA6Field("composePanel").get(overlayFrame)
        val composeContainer = composePanel.javaClass.stageA6Field("_composeContainer").get(composePanel)
        val mediator = composeContainer.javaClass.stageA6Field("mediator").get(composeContainer)
        val sceneDelegate = mediator.javaClass.stageA6Field("scene\$delegate").get(mediator) as Lazy<*>
        val scene = sceneDelegate.value ?: error("Compose scene delegate returned null")
        StageA6Roots(
            overlayFrame = overlayFrame,
            composePanel = composePanel,
            composeContainer = composeContainer,
            mediator = mediator,
            scene = scene,
        )
    }.getOrElse { error ->
        probeSession?.logEvent(
            event = "stage-a6-resolve-error",
            sequence = null,
            fields = mapOf("exception" to error.stackTraceToString()),
        )
        return
    }

    probeSession?.logEvent(
        event = "stage-a6-root",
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

    val found = linkedMapOf<Int, StageA6FoundObject>()
    val visited = HashSet<Int>()
    scanStageA6Object(probeSession, "ComposeContainer", roots.composeContainer, visited, found)
    scanStageA6Object(probeSession, "ComposeSceneMediator", roots.mediator, visited, found)
    scanStageA6Object(probeSession, "ComposeScene", roots.scene, visited, found)
    scanStageA6ApplicationStatics(probeSession, roots, found)

    val flushDispatchers = found.values
        .filter { it.instance.javaClass.name == STAGE_A6_FLUSH_DISPATCHER_CLASS }
        .distinctBy { System.identityHashCode(it.instance) }
    val recomposers = found.values
        .filter { it.instance.javaClass.name == STAGE_A6_RECOMPOSER_CLASS }
        .distinctBy { System.identityHashCode(it.instance) }

    probeSession?.logEvent(
        event = "stage-a6-summary",
        sequence = null,
        fields = mapOf(
            "foundCount" to found.size,
            "flushDispatcherIdentities" to flushDispatchers.map { System.identityHashCode(it.instance) },
            "flushDispatcherPaths" to flushDispatchers.map { it.path },
            "recomposerIdentities" to recomposers.map { System.identityHashCode(it.instance) },
            "recomposerPaths" to recomposers.map { it.path },
        ),
    )

    val classLoader = roots.scene.javaClass.classLoader
    val flushClass = runCatching {
        Class.forName(STAGE_A6_FLUSH_DISPATCHER_CLASS, false, classLoader)
    }.getOrNull()
    if (flushClass != null) {
        probeStageA6FlushClass(probeSession, flushClass)
    } else {
        probeSession?.logEvent(
            event = "stage-a6-flush-class",
            sequence = null,
            fields = mapOf(
                "className" to STAGE_A6_FLUSH_DISPATCHER_CLASS,
                "status" to "not-found",
            ),
        )
    }

    for (dispatcher in flushDispatchers) {
        probeStageA6FlushDispatcherInstance(probeSession, dispatcher)
    }
    for (recomposer in recomposers) {
        probeStageA6RecomposerDriverCandidates(probeSession, recomposer)
    }
}

private fun scanStageA6Object(
    probeSession: PlayerOverlayProbeSession?,
    path: String,
    instance: Any?,
    visited: MutableSet<Int>,
    found: MutableMap<Int, StageA6FoundObject>,
) {
    if (instance == null) return
    val clazz = instance.javaClass
    val identity = System.identityHashCode(instance)
    if (!visited.add(identity)) return

    if (clazz.name.stageA6IsTargetClass()) {
        found.putIfAbsent(identity, StageA6FoundObject(path = path, instance = instance))
    }

    probeSession?.logEvent(
        event = "stage-a6-scan-object",
        sequence = null,
        fields = mapOf(
            "path" to path,
            "className" to clazz.name,
            "identity" to identity,
            "target" to clazz.name.stageA6IsTargetClass(),
        ),
    )

    for (field in clazz.stageA6AllFields()) {
        val value = readStageA6Field(instance, field)
        probeSession?.logEvent(
            event = "stage-a6-scan-field",
            sequence = null,
            fields = mapOf(
                "path" to path,
                "declaringClass" to field.declaringClass.name,
                "fieldName" to field.name,
                "fieldType" to field.type.name,
                "genericType" to field.genericType.typeName,
                "modifiers" to Modifier.toString(field.modifiers),
                "valueClass" to value.valueClass,
                "valueIdentity" to value.valueIdentity,
                "valueError" to value.error,
                "fieldRole" to stageA6FieldRole(field),
                "traversalCandidate" to field.stageA6TraversalCandidate(value.valueClass),
            ),
        )
        val fieldValue = value.value ?: continue
        if (fieldValue.javaClass.name.stageA6IsTargetClass()) {
            found.putIfAbsent(
                System.identityHashCode(fieldValue),
                StageA6FoundObject(path = "$path.${field.name}", instance = fieldValue),
            )
        }
        if (field.stageA6TraversalCandidate(value.valueClass)) {
            scanStageA6Object(
                probeSession = probeSession,
                path = "$path.${field.name}",
                instance = fieldValue,
                visited = visited,
                found = found,
            )
        }
    }
}

private fun scanStageA6ApplicationStatics(
    probeSession: PlayerOverlayProbeSession?,
    roots: StageA6Roots,
    found: MutableMap<Int, StageA6FoundObject>,
) {
    val classNames = linkedSetOf(
        STAGE_A6_FLUSH_DISPATCHER_CLASS,
        STAGE_A6_RECOMPOSER_CLASS,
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
                event = "stage-a6-static-class",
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
            event = "stage-a6-static-class",
            sequence = null,
            fields = mapOf(
                "className" to className,
                "status" to "found",
                "classLoader" to clazz.classLoader?.toString(),
            ),
        )
        for (field in clazz.stageA6AllFields().filter { Modifier.isStatic(it.modifiers) }) {
            val value = readStageA6StaticField(field)
            probeSession?.logEvent(
                event = "stage-a6-static-field",
                sequence = null,
                fields = mapOf(
                    "className" to className,
                    "declaringClass" to field.declaringClass.name,
                    "fieldName" to field.name,
                    "fieldType" to field.type.name,
                    "genericType" to field.genericType.typeName,
                    "modifiers" to Modifier.toString(field.modifiers),
                    "valueClass" to value.valueClass,
                    "valueIdentity" to value.valueIdentity,
                    "valueError" to value.error,
                    "fieldRole" to stageA6FieldRole(field),
                ),
            )
            val fieldValue = value.value ?: continue
            if (fieldValue.javaClass.name.stageA6IsTargetClass()) {
                found.putIfAbsent(
                    System.identityHashCode(fieldValue),
                    StageA6FoundObject(path = "$className.${field.name}", instance = fieldValue),
                )
            }
        }
    }
}

private fun probeStageA6FlushClass(
    probeSession: PlayerOverlayProbeSession?,
    flushClass: Class<*>,
) {
    probeStageA6ClassShape(probeSession, flushClass, "flush-dispatcher")
    val nestedClasses = linkedSetOf<Class<*>>()
    nestedClasses += flushClass.declaredClasses
    nestedClasses += stageA6ReferencedHelperClasses(flushClass)
    for (nested in nestedClasses.sortedBy { it.name }) {
        probeStageA6ClassShape(probeSession, nested, "flush-dispatcher-nested")
        probeStageA6AllMethodsBytecode(probeSession, nested, "flush-dispatcher-nested", null)
        for (field in nested.stageA6AllFields().filter { Modifier.isStatic(it.modifiers) }) {
            val value = readStageA6StaticField(field)
            probeSession?.logEvent(
                event = "stage-a6-flush-nested-static-field",
                sequence = null,
                fields = mapOf(
                    "className" to nested.name,
                    "declaringClass" to field.declaringClass.name,
                    "fieldName" to field.name,
                    "fieldType" to field.type.name,
                    "genericType" to field.genericType.typeName,
                    "modifiers" to Modifier.toString(field.modifiers),
                    "valueClass" to value.valueClass,
                    "valueIdentity" to value.valueIdentity,
                    "valueError" to value.error,
                    "fieldRole" to stageA6FieldRole(field),
                ),
            )
        }
    }
    probeStageA6AllMethodsBytecode(probeSession, flushClass, "flush-dispatcher", null)
    for (field in flushClass.stageA6AllFields().filter { Modifier.isStatic(it.modifiers) }) {
        val value = readStageA6StaticField(field)
        probeSession?.logEvent(
            event = "stage-a6-flush-static-field",
            sequence = null,
            fields = mapOf(
                "className" to flushClass.name,
                "declaringClass" to field.declaringClass.name,
                "fieldName" to field.name,
                "fieldType" to field.type.name,
                "genericType" to field.genericType.typeName,
                "modifiers" to Modifier.toString(field.modifiers),
                "valueClass" to value.valueClass,
                "valueIdentity" to value.valueIdentity,
                "valueError" to value.error,
                "fieldRole" to stageA6FieldRole(field),
            ),
        )
    }
}

private fun stageA6ReferencedHelperClasses(clazz: Class<*>): List<Class<*>> {
    val classLoader = clazz.classLoader
    val internalPrefix = clazz.name.replace('.', '/') + "$"
    val names = linkedSetOf<String>()
    for (method in clazz.stageA6AllMethods()) {
        val evidence = readStageA6MethodBytecode(method)
        for (symbol in evidence.referencedSymbols) {
            val owner = symbol.substringBefore('.', missingDelimiterValue = "")
            if (owner.startsWith(internalPrefix)) {
                names += owner.replace('/', '.')
            }
        }
    }
    return names.mapNotNull { name ->
        runCatching { Class.forName(name, false, classLoader) }.getOrNull()
    }
}

private fun probeStageA6ClassShape(
    probeSession: PlayerOverlayProbeSession?,
    clazz: Class<*>,
    role: String,
) {
    probeSession?.logEvent(
        event = "stage-a6-class-shape",
        sequence = null,
        fields = mapOf(
            "role" to role,
            "className" to clazz.name,
            "superclassChain" to clazz.stageA6SuperclassChain(),
            "interfaces" to clazz.interfaces.map { it.name },
            "modifiers" to Modifier.toString(clazz.modifiers),
            "classLoader" to clazz.classLoader?.toString(),
        ),
    )
}

private fun probeStageA6FlushDispatcherInstance(
    probeSession: PlayerOverlayProbeSession?,
    found: StageA6FoundObject,
) {
    val instance = found.instance
    val identity = System.identityHashCode(instance)
    probeSession?.logEvent(
        event = "stage-a6-flush-instance",
        sequence = null,
        fields = mapOf(
            "path" to found.path,
            "className" to instance.javaClass.name,
            "identity" to identity,
            "toString" to instance.toString(),
        ),
    )
    for (field in instance.javaClass.stageA6AllFields()) {
        val value = readStageA6Field(instance, field)
        probeSession?.logEvent(
            event = "stage-a6-flush-field",
            sequence = null,
            fields = mapOf(
                "dispatcherIdentity" to identity,
                "path" to found.path,
                "declaringClass" to field.declaringClass.name,
                "fieldName" to field.name,
                "fieldType" to field.type.name,
                "genericType" to field.genericType.typeName,
                "modifiers" to Modifier.toString(field.modifiers),
                "valueClass" to value.valueClass,
                "valueIdentity" to value.valueIdentity,
                "valueString" to value.value?.toString(),
                "valueError" to value.error,
                "fieldRole" to stageA6FieldRole(field),
            ),
        )
    }
}

private fun probeStageA6RecomposerDriverCandidates(
    probeSession: PlayerOverlayProbeSession?,
    found: StageA6FoundObject,
) {
    val instance = found.instance
    val identity = System.identityHashCode(instance)
    probeSession?.logEvent(
        event = "stage-a6-recomposer-instance",
        sequence = null,
        fields = mapOf(
            "path" to found.path,
            "className" to instance.javaClass.name,
            "identity" to identity,
            "toString" to instance.toString(),
        ),
    )
    for (method in instance.javaClass.stageA6AllMethods()) {
        val classification = stageA6RecomposerMethodClassification(method)
        val evidence = if (classification != "other") {
            readStageA6MethodBytecode(method)
        } else {
            StageA6BytecodeEvidence(emptyList(), null)
        }
        val verdict = stageA6BytecodeVerdict(evidence.referencedSymbols)
        probeSession?.logEvent(
            event = "stage-a6-recomposer-method",
            sequence = null,
            fields = mapOf(
                "recomposerIdentity" to identity,
                "path" to found.path,
                "declaringClass" to method.declaringClass.name,
                "name" to method.name,
                "signature" to method.toGenericString(),
                "descriptor" to method.stageA6Descriptor(),
                "modifiers" to Modifier.toString(method.modifiers),
                "parameterTypes" to method.parameterTypes.map { it.name },
                "returnType" to method.returnType.name,
                "suspendLike" to method.parameterTypes.any { it.name == "kotlin.coroutines.Continuation" },
                "classification" to classification,
                "referencedSymbols" to evidence.referencedSymbols,
                "parseError" to evidence.parseError,
                "bytecodeVerdict" to verdict.verdict,
                "matchedSymbols" to verdict.matchedSymbols,
                "referencesRunnableRun" to verdict.referencesRunnableRun,
                "referencesSwingOrAwt" to verdict.referencesSwingOrAwt,
                "referencesCoroutineDispatch" to verdict.referencesCoroutineDispatch,
                "referencesLaunch" to verdict.referencesLaunch,
            ),
        )
    }
}

private fun probeStageA6AllMethodsBytecode(
    probeSession: PlayerOverlayProbeSession?,
    clazz: Class<*>,
    role: String,
    ownerIdentity: Int?,
) {
    for (method in clazz.stageA6AllMethods()) {
        val evidence = readStageA6MethodBytecode(method)
        val verdict = stageA6BytecodeVerdict(evidence.referencedSymbols)
        probeSession?.logEvent(
            event = "stage-a6-method-bytecode",
            sequence = null,
            fields = mapOf(
                "role" to role,
                "ownerIdentity" to ownerIdentity,
                "declaringClass" to method.declaringClass.name,
                "className" to clazz.name,
                "name" to method.name,
                "signature" to method.toGenericString(),
                "descriptor" to method.stageA6Descriptor(),
                "modifiers" to Modifier.toString(method.modifiers),
                "parameterTypes" to method.parameterTypes.map { it.name },
                "returnType" to method.returnType.name,
                "classification" to stageA6FlushMethodClassification(method),
                "referencedSymbols" to evidence.referencedSymbols,
                "parseError" to evidence.parseError,
                "bytecodeVerdict" to verdict.verdict,
                "matchedSymbols" to verdict.matchedSymbols,
                "referencesRunnableRun" to verdict.referencesRunnableRun,
                "referencesSwingOrAwt" to verdict.referencesSwingOrAwt,
                "referencesCoroutineDispatch" to verdict.referencesCoroutineDispatch,
                "referencesLaunch" to verdict.referencesLaunch,
                "referencesArrayDeque" to verdict.referencesArrayDeque,
                "referencesThreadOrExecutor" to verdict.referencesThreadOrExecutor,
            ),
        )
    }
}

private fun readStageA6MethodBytecode(method: Method): StageA6BytecodeEvidence =
    runCatching {
        StageA6ClassFileParser(method.declaringClass.stageA6ClassBytes())
            .methodReferencedSymbols(method.name, method.stageA6Descriptor())
    }.fold(
        onSuccess = { StageA6BytecodeEvidence(it, null) },
        onFailure = { StageA6BytecodeEvidence(emptyList(), it.stackTraceToString()) },
    )

private fun stageA6FlushMethodClassification(method: Method): String {
    val name = method.name.lowercase()
    return when {
        STAGE_A6_SYNC_FLUSH_TERMS.any { name.contains(it) } -> "sync-flush-candidate"
        STAGE_A6_STATE_QUERY_TERMS.any { name.contains(it) } -> "state-query-candidate"
        STAGE_A6_STATE_MUTATION_TERMS.any { name.contains(it) } -> "state-mutation-or-scheduling"
        else -> "other"
    }
}

private fun stageA6RecomposerMethodClassification(method: Method): String {
    val signature = method.toGenericString().lowercase()
    return when {
        signature.contains("runrecompose") ||
            signature.contains("recompose") ||
            signature.contains("applychanges") ||
            signature.contains("frame") -> "recompose-frame-apply-candidate"
        method.parameterTypes.any { it.name == "kotlin.coroutines.Continuation" } -> "suspend-candidate"
        else -> "other"
    }
}

private fun stageA6BytecodeVerdict(symbols: List<String>): StageA6BytecodeVerdict {
    val matched = symbols
        .filter { symbol -> STAGE_A6_BYTECODE_TERMS.any { term -> symbol.contains(term, ignoreCase = true) } }
        .distinct()
    val referencesRunnableRun = matched.any {
        it.contains("java/lang/Runnable.run", ignoreCase = true) ||
            it.endsWith(".run()V", ignoreCase = true)
    }
    val referencesSwingOrAwt = matched.any {
        it.contains("SwingUtilities", ignoreCase = true) ||
            it.contains("java/awt", ignoreCase = true) ||
            it.contains("javax/swing", ignoreCase = true) ||
            it.contains("EventQueue", ignoreCase = true) ||
            it.contains("Toolkit", ignoreCase = true)
    }
    val referencesCoroutineDispatch = matched.any {
        it.contains("CoroutineDispatcher", ignoreCase = true) ||
            it.contains(".dispatch(", ignoreCase = true) ||
            it.contains("dispatchYield", ignoreCase = true)
    }
    val referencesLaunch = matched.any {
            it.contains("BuildersKt.launch", ignoreCase = true) ||
            it.contains("launch\$default", ignoreCase = true)
    }
    val referencesArrayDeque = matched.any {
        it.contains("ArrayDeque", ignoreCase = true)
    }
    val referencesThreadOrExecutor = matched.any {
        it.contains("Thread", ignoreCase = true) ||
            it.contains("Executor", ignoreCase = true) ||
            it.contains("CoroutineScheduler", ignoreCase = true)
    }
    val verdict = when {
        referencesSwingOrAwt -> "edt-or-awt-dispatch"
        referencesRunnableRun && !referencesLaunch && !referencesCoroutineDispatch -> "direct-runnable-run"
        referencesRunnableRun && referencesCoroutineDispatch -> "runs-runnable-and-may-dispatch"
        referencesLaunch -> "queued-then-coroutine-launch"
        referencesCoroutineDispatch -> "coroutine-dispatch"
        referencesArrayDeque -> "queue-access"
        referencesThreadOrExecutor -> "non-edt-thread-or-executor"
        else -> "unknown"
    }
    return StageA6BytecodeVerdict(
        matchedSymbols = matched,
        referencesRunnableRun = referencesRunnableRun,
        referencesSwingOrAwt = referencesSwingOrAwt,
        referencesCoroutineDispatch = referencesCoroutineDispatch,
        referencesLaunch = referencesLaunch,
        referencesArrayDeque = referencesArrayDeque,
        referencesThreadOrExecutor = referencesThreadOrExecutor,
        verdict = verdict,
    )
}

private fun stageA6FieldRole(field: Field): String {
    val text = (field.name + " " + field.type.name + " " + field.genericType.typeName).lowercase()
    return when {
        listOf("queue", "task", "tasks", "pending", "immediate", "delayed").any { text.contains(it) } -> "queue-or-task"
        text.contains("delegate") -> "delegate"
        text.contains("scope") -> "scope"
        text.contains("dispatcher") -> "dispatcher"
        text.contains("lock") -> "lock"
        text.contains("state") || text.contains("performing") -> "state"
        else -> "other"
    }
}

private fun Field.stageA6TraversalCandidate(valueClass: String?): Boolean {
    if (type.isPrimitive || type.name == "java.lang.String" || type.name == "java.lang.Class") return false
    val text = (
        name + " " +
            type.name + " " +
            genericType.typeName + " " +
            (valueClass ?: "")
        ).lowercase()
    return STAGE_A6_TRAVERSAL_TERMS.any { text.contains(it) }
}

private fun String.stageA6IsTargetClass(): Boolean =
    this == STAGE_A6_FLUSH_DISPATCHER_CLASS ||
        this == STAGE_A6_RECOMPOSER_CLASS ||
        contains("ComposeSceneRecomposer") ||
        contains("Recomposer")

private fun readStageA6Field(instance: Any, field: Field): StageA6FieldValue =
    runCatching {
        field.isAccessible = true
        field.get(instance)
    }.fold(
        onSuccess = { value ->
            StageA6FieldValue(
                value = value,
                valueClass = value?.javaClass?.name,
                valueIdentity = value?.let { System.identityHashCode(it) },
                error = null,
            )
        },
        onFailure = { error ->
            StageA6FieldValue(
                value = null,
                valueClass = null,
                valueIdentity = null,
                error = "${error.javaClass.name}:${error.message}",
            )
        },
    )

private fun readStageA6StaticField(field: Field): StageA6FieldValue =
    runCatching {
        field.isAccessible = true
        field.get(null)
    }.fold(
        onSuccess = { value ->
            StageA6FieldValue(
                value = value,
                valueClass = value?.javaClass?.name,
                valueIdentity = value?.let { System.identityHashCode(it) },
                error = null,
            )
        },
        onFailure = { error ->
            StageA6FieldValue(
                value = null,
                valueClass = null,
                valueIdentity = null,
                error = "${error.javaClass.name}:${error.message}",
            )
        },
    )

private fun Class<*>.stageA6Field(name: String): Field {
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

private fun Class<*>.stageA6AllFields(): List<Field> {
    val result = mutableListOf<Field>()
    var current: Class<*>? = this
    while (current != null && current != Any::class.java) {
        result += current.declaredFields
        current = current.superclass
    }
    return result.sortedWith(compareBy<Field> { it.declaringClass.name }.thenBy { it.name })
}

private fun Class<*>.stageA6AllMethods(): List<Method> {
    val result = mutableListOf<Method>()
    var current: Class<*>? = this
    while (current != null && current != Any::class.java) {
        result += current.declaredMethods
        current = current.superclass
    }
    return result.sortedWith(compareBy<Method> { it.declaringClass.name }.thenBy { it.name }.thenBy { it.toGenericString() })
}

private fun Class<*>.stageA6SuperclassChain(): List<String> {
    val result = mutableListOf<String>()
    var current: Class<*>? = superclass
    while (current != null) {
        result += current.name
        current = current.superclass
    }
    return result
}

private fun Class<*>.stageA6ClassBytes(): ByteArray {
    val resourceName = "${name.substringAfterLast('.')}.class"
    return getResourceAsStream(resourceName)?.use { it.readBytes() }
        ?: error("class bytes not found for $name")
}

private fun Method.stageA6Descriptor(): String =
    parameterTypes.joinToString(separator = "", prefix = "(", postfix = ")") { it.stageA6Descriptor() } +
        returnType.stageA6Descriptor()

private fun Class<*>.stageA6Descriptor(): String = when {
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

private data class StageA6Roots(
    val overlayFrame: JFrame,
    val composePanel: Any,
    val composeContainer: Any,
    val mediator: Any,
    val scene: Any,
)

private data class StageA6FoundObject(
    val path: String,
    val instance: Any,
)

private data class StageA6FieldValue(
    val value: Any?,
    val valueClass: String?,
    val valueIdentity: Int?,
    val error: String?,
)

private data class StageA6BytecodeEvidence(
    val referencedSymbols: List<String>,
    val parseError: String?,
)

private data class StageA6BytecodeVerdict(
    val matchedSymbols: List<String>,
    val referencesRunnableRun: Boolean,
    val referencesSwingOrAwt: Boolean,
    val referencesCoroutineDispatch: Boolean,
    val referencesLaunch: Boolean,
    val referencesArrayDeque: Boolean,
    val referencesThreadOrExecutor: Boolean,
    val verdict: String,
)

private class StageA6ClassFileParser(private val bytes: ByteArray) {
    private var offset = 0
    private lateinit var constants: Array<StageA6CpInfo?>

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
                1 -> constants[index] = StageA6CpInfo.Utf8(string(u2()))
                3, 4 -> skip(4)
                5, 6 -> {
                    skip(8)
                    index++
                }
                7 -> constants[index] = StageA6CpInfo.ClassRef(u2())
                8 -> constants[index] = StageA6CpInfo.StringRef(u2())
                9, 10, 11 -> constants[index] = StageA6CpInfo.MemberRef(u2(), u2())
                12 -> constants[index] = StageA6CpInfo.NameAndType(u2(), u2())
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
                else -> pos += stageA6OpcodeLength(opcode)
            }
        }
        return refs
    }

    private fun constantToSymbol(index: Int): String? = when (val cp = constants.getOrNull(index)) {
        is StageA6CpInfo.Utf8 -> cp.value
        is StageA6CpInfo.ClassRef -> utf8(cp.nameIndex)
        is StageA6CpInfo.StringRef -> utf8(cp.stringIndex)
        is StageA6CpInfo.NameAndType -> "${utf8(cp.nameIndex)}${utf8(cp.descriptorIndex)}"
        is StageA6CpInfo.MemberRef -> {
            val owner = constantToSymbol(cp.classIndex)
            val nameAndType = constants[cp.nameAndTypeIndex] as? StageA6CpInfo.NameAndType
            val name = nameAndType?.let { utf8(it.nameIndex) }
            val descriptor = nameAndType?.let { utf8(it.descriptorIndex) }
            "$owner.$name$descriptor"
        }
        null -> null
    }

    private fun utf8(index: Int): String = (constants[index] as StageA6CpInfo.Utf8).value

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

private fun stageA6OpcodeLength(opcode: Int): Int = when (opcode) {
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

private sealed class StageA6CpInfo {
    data class Utf8(val value: String) : StageA6CpInfo()
    data class ClassRef(val nameIndex: Int) : StageA6CpInfo()
    data class StringRef(val stringIndex: Int) : StageA6CpInfo()
    data class NameAndType(val nameIndex: Int, val descriptorIndex: Int) : StageA6CpInfo()
    data class MemberRef(val classIndex: Int, val nameAndTypeIndex: Int) : StageA6CpInfo()
}

private const val STAGE_A6_FLUSH_DISPATCHER_CLASS = "androidx.compose.ui.platform.FlushCoroutineDispatcher"
private const val STAGE_A6_RECOMPOSER_CLASS = "androidx.compose.runtime.Recomposer"

private val STAGE_A6_TRAVERSAL_TERMS = listOf(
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
    "scope",
    "task",
)

private val STAGE_A6_SYNC_FLUSH_TERMS = listOf(
    "flush",
    "drain",
    "runall",
    "processall",
    "tick",
    "advance",
    "run",
)

private val STAGE_A6_STATE_QUERY_TERMS = listOf(
    "haspending",
    "isempty",
    "empty",
    "size",
    "count",
)

private val STAGE_A6_STATE_MUTATION_TERMS = listOf(
    "enqueue",
    "submit",
    "schedule",
    "dispatch",
    "send",
    "post",
    "add",
)

private val STAGE_A6_BYTECODE_TERMS = listOf(
    "java/lang/Runnable.run",
    "run()V",
    "javax/swing/SwingUtilities",
    "java/awt/EventQueue",
    "java/awt/Toolkit",
    "invokeLater",
    "invokeAndWait",
    "kotlinx/coroutines/CoroutineDispatcher",
    ".dispatch(",
    "dispatchYield",
    "kotlinx/coroutines/BuildersKt.launch",
    "launch\$default",
    "kotlin/collections/ArrayDeque",
    "java/lang/Thread",
    "java/util/concurrent",
    "Executor",
    "CoroutineScheduler",
)
