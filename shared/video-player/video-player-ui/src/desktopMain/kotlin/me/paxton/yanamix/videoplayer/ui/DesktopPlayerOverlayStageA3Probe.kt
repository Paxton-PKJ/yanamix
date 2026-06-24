package me.paxton.yanamix.videoplayer.ui

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import javax.swing.JFrame

internal fun runStageA3ComposeContainerProbe(
    overlayFrame: JFrame,
    probeSession: PlayerOverlayProbeSession?,
) {
    if (!PROBE_ENABLED) return

    val root = runCatching {
        val composePanel = overlayFrame.javaClass.findField("composePanel").get(overlayFrame)
        val composeContainer = composePanel.javaClass.findField("_composeContainer").get(composePanel)
        StageA3ProbeRoot(composePanel, composeContainer)
    }.getOrElse { error ->
        probeSession?.logEvent(
            event = "stage-a3-resolve-error",
            sequence = null,
            fields = mapOf("exception" to error.stackTraceToString()),
        )
        return
    }

    probeSession?.logEvent(
        event = "stage-a3-root",
        sequence = null,
        fields = mapOf(
            "composePanelClass" to root.composePanel.javaClass.name,
            "composeContainerClass" to root.composeContainer.javaClass.name,
            "composeContainerIdentity" to System.identityHashCode(root.composeContainer),
        ),
    )

    val visited = HashSet<Int>()
    probeObject(
        probeSession = probeSession,
        path = "composeContainer",
        instance = root.composeContainer,
        visited = visited,
        depth = 0,
    )
}

private fun probeObject(
    probeSession: PlayerOverlayProbeSession?,
    path: String,
    instance: Any?,
    visited: MutableSet<Int>,
    depth: Int,
) {
    if (instance == null) {
        probeSession?.logEvent(
            event = "stage-a3-object",
            sequence = null,
            fields = mapOf(
                "path" to path,
                "instanceClass" to null,
                "status" to "null",
            ),
        )
        return
    }

    val identity = System.identityHashCode(instance)
    if (!visited.add(identity)) {
        probeSession?.logEvent(
            event = "stage-a3-object",
            sequence = null,
            fields = mapOf(
                "path" to path,
                "instanceClass" to instance.javaClass.name,
                "identity" to identity,
                "status" to "already-visited",
            ),
        )
        return
    }

    probeSession?.logEvent(
        event = "stage-a3-object",
        sequence = null,
        fields = mapOf(
            "path" to path,
            "instanceClass" to instance.javaClass.name,
            "identity" to identity,
            "status" to "enumerating",
        ),
    )

    for (method in instance.javaClass.allDeclaredMethods()) {
        probeMethod(probeSession, path, instance, method)
    }

    for (field in instance.javaClass.allDeclaredFields()) {
        probeField(probeSession, path, instance, field)
    }

    // Stage A3 is scoped to ComposeContainer plus one suspicious down-drill layer
    // and the scene path exposed by mediator, as requested for this experiment.
    if (depth >= 2) return

    for (field in instance.javaClass.allDeclaredFields()) {
        if (!field.isSuspiciousDownField()) continue
        val child = runCatching {
            field.isAccessible = true
            field.get(instance).unwrapLazy()
        }.getOrNull()
        val childPath = "$path.${field.name}"
        probeSession?.logEvent(
            event = "stage-a3-down-field",
            sequence = null,
            fields = mapOf(
                "path" to childPath,
                "ownerClass" to field.declaringClass.name,
                "fieldName" to field.name,
                "fieldType" to field.type.name,
                "valueClass" to child?.javaClass?.name,
                "valueIdentity" to child?.let { System.identityHashCode(it) },
            ),
        )
        probeObject(probeSession, childPath, child, visited, depth + 1)
    }
}

private fun probeMethod(
    probeSession: PlayerOverlayProbeSession?,
    path: String,
    instance: Any,
    method: Method,
) {
    val threadEvidence = MethodThreadEvidence.scan(method)
    val invocationPlan = method.invocationPlan()
    val invocationResult = if (invocationPlan.allowed) {
        runCatching {
            method.isAccessible = true
            method.invoke(instance)
        }.fold(
            onSuccess = { value ->
                "ok:${value?.javaClass?.name ?: "null"}"
            },
            onFailure = { error ->
                "error:${error.javaClass.name}:${error.message}"
            },
        )
    } else {
        "not-attempted:${invocationPlan.reason}"
    }

    probeSession?.logEvent(
        event = "stage-a3-method",
        sequence = null,
        fields = mapOf(
            "path" to path,
            "candidate" to method.isSizeCandidate(),
            "signature" to method.toGenericString(),
            "declaringClass" to method.declaringClass.name,
            "name" to method.name,
            "modifiers" to Modifier.toString(method.modifiers),
            "parameterTypes" to method.parameterTypes.joinToString("|") { it.name },
            "returnType" to method.returnType.name,
            "bytecodeScanScope" to threadEvidence.scope,
            "bytecodeScanError" to threadEvidence.error,
            "referencesEventQueue" to threadEvidence.referencesEventQueue,
            "referencesInvokeLater" to threadEvidence.referencesInvokeLater,
            "referencesIsDispatchThread" to threadEvidence.referencesIsDispatchThread,
            "referencesDispatchersMain" to threadEvidence.referencesDispatchersMain,
            "referencesAssertEdt" to threadEvidence.referencesAssertEdt,
            "matchedThreadSymbols" to threadEvidence.matchedSymbols.joinToString("|"),
            "sourceCommentEvidence" to "not-available-via-reflection",
            "probeInvokeAllowed" to invocationPlan.allowed,
            "probeInvokeReason" to invocationPlan.reason,
            "probeInvokeResult" to invocationResult,
        ),
    )
}

private fun probeField(
    probeSession: PlayerOverlayProbeSession?,
    path: String,
    instance: Any,
    field: Field,
) {
    val valueInfo = runCatching {
        field.isAccessible = true
        field.get(instance)
    }.fold(
        onSuccess = { value ->
            FieldValueInfo(
                valueClass = value?.unwrapLazy()?.javaClass?.name,
                valueIdentity = value?.unwrapLazy()?.let { System.identityHashCode(it) },
                error = null,
            )
        },
        onFailure = { error ->
            FieldValueInfo(
                valueClass = null,
                valueIdentity = null,
                error = "${error.javaClass.name}:${error.message}",
            )
        },
    )

    probeSession?.logEvent(
        event = "stage-a3-field",
        sequence = null,
        fields = mapOf(
            "path" to path,
            "candidate" to field.isSizeCandidate(),
            "downFieldCandidate" to field.isSuspiciousDownField(),
            "declaringClass" to field.declaringClass.name,
            "name" to field.name,
            "type" to field.type.name,
            "genericType" to field.genericType.typeName,
            "modifiers" to Modifier.toString(field.modifiers),
            "valueClass" to valueInfo.valueClass,
            "valueIdentity" to valueInfo.valueIdentity,
            "valueError" to valueInfo.error,
        ),
    )
}

private fun Method.invocationPlan(): InvocationPlan {
    val name = name
    val lower = name.lowercase()
    val hasForbiddenPrefix = listOf("set", "update", "apply", "resize", "reshape")
        .any { lower.startsWith(it) }
    val hasForbiddenName = listOf("mutate", "write", "inject")
        .any { lower.contains(it) }
    val hasForbiddenSizeParam = parameterTypes.any { type ->
        val typeName = type.name.lowercase()
        typeName.contains("size") ||
            typeName.contains("dimension") ||
            typeName.contains("bounds") ||
            typeName.contains("rect")
    }
    if (hasForbiddenPrefix || hasForbiddenName || hasForbiddenSizeParam) {
        return InvocationPlan(false, "forbidden-mutate-or-size")
    }
    if (parameterTypes.isNotEmpty()) {
        return InvocationPlan(false, "parameters-not-current-state-readable")
    }
    val allowed = lower == "getclass" ||
        lower.startsWith("get") ||
        lower.startsWith("is") ||
        lower.startsWith("check") ||
        lower.startsWith("peek") ||
        lower.startsWith("notify") ||
        lower.startsWith("fire") ||
        (lower.startsWith("dispatch") && lower.endsWith("event")) ||
        (lower.startsWith("on") && lower.endsWith("changed"))
    return if (allowed) {
        InvocationPlan(true, "whitelist-no-arg")
    } else {
        InvocationPlan(false, "not-whitelisted")
    }
}

private fun Method.isSizeCandidate(): Boolean {
    val text = (name + " " + parameterTypes.joinToString(" ") { it.name } + " " + returnType.name).lowercase()
    return SIZE_CANDIDATE_TERMS.any { text.contains(it) }
}

private fun Field.isSizeCandidate(): Boolean {
    val text = (name + " " + type.name + " " + genericType.typeName).lowercase()
    return SIZE_CANDIDATE_TERMS.any { text.contains(it) }
}

private fun Field.isSuspiciousDownField(): Boolean {
    val text = (name + " " + type.name + " " + genericType.typeName).lowercase()
    return DOWN_FIELD_TERMS.any { text.contains(it) }
}

private fun Any?.unwrapLazy(): Any? =
    if (this is Lazy<*>) value else this

private fun Class<*>.findField(name: String): Field {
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

private fun Class<*>.allDeclaredMethods(): List<Method> {
    val result = mutableListOf<Method>()
    var current: Class<*>? = this
    while (current != null && current != Any::class.java) {
        result += current.declaredMethods
        current = current.superclass
    }
    return result.sortedWith(compareBy<Method> { it.declaringClass.name }.thenBy { it.name }.thenBy { it.toGenericString() })
}

private fun Class<*>.allDeclaredFields(): List<Field> {
    val result = mutableListOf<Field>()
    var current: Class<*>? = this
    while (current != null && current != Any::class.java) {
        result += current.declaredFields
        current = current.superclass
    }
    return result.sortedWith(compareBy<Field> { it.declaringClass.name }.thenBy { it.name })
}

private data class StageA3ProbeRoot(
    val composePanel: Any,
    val composeContainer: Any,
)

private data class InvocationPlan(
    val allowed: Boolean,
    val reason: String,
)

private data class FieldValueInfo(
    val valueClass: String?,
    val valueIdentity: Int?,
    val error: String?,
)

private data class MethodThreadEvidence(
    val scope: String,
    val referencesEventQueue: Boolean,
    val referencesInvokeLater: Boolean,
    val referencesIsDispatchThread: Boolean,
    val referencesDispatchersMain: Boolean,
    val referencesAssertEdt: Boolean,
    val matchedSymbols: List<String>,
    val error: String?,
) {
    companion object {
        fun scan(method: Method): MethodThreadEvidence {
            val result = runCatching { ClassBytecode.scanMethod(method) }
            return result.getOrElse { error ->
                val fallbackSymbols = method.declaringClass.classByteStringSymbols()
                fromSymbols("declaring-class-fallback", fallbackSymbols, "${error.javaClass.name}:${error.message}")
            }
        }

        fun fromSymbols(scope: String, symbols: List<String>, error: String? = null): MethodThreadEvidence {
            val matched = symbols.filter { symbol ->
                THREAD_SYMBOL_TERMS.any { term -> symbol.contains(term, ignoreCase = true) }
            }.distinct()
            return MethodThreadEvidence(
                scope = scope,
                referencesEventQueue = matched.any { it.contains("java/awt/EventQueue") || it.contains("java.awt.EventQueue") },
                referencesInvokeLater = matched.any { it.contains("invokeLater", ignoreCase = true) },
                referencesIsDispatchThread = matched.any { it.contains("isDispatchThread", ignoreCase = true) },
                referencesDispatchersMain = matched.any {
                    it.contains("Dispatchers", ignoreCase = true) || it.contains("Main", ignoreCase = true)
                },
                referencesAssertEdt = matched.any {
                    it.contains("assertEDT", ignoreCase = true) ||
                        it.contains("assertEdt", ignoreCase = true) ||
                        it.contains("checkEdt", ignoreCase = true)
                },
                matchedSymbols = matched,
                error = error,
            )
        }
    }
}

private object ClassBytecode {
    fun scanMethod(method: Method): MethodThreadEvidence {
        val bytes = method.declaringClass.classBytes()
        val parser = ClassFileParser(bytes)
        val symbols = parser.methodReferencedSymbols(
            methodName = method.name,
            methodDescriptor = method.descriptor(),
        )
        return MethodThreadEvidence.fromSymbols("method-code", symbols)
    }
}

private class ClassFileParser(private val bytes: ByteArray) {
    private var offset = 0
    private lateinit var constants: Array<CpInfo?>

    fun methodReferencedSymbols(methodName: String, methodDescriptor: String): List<String> {
        parseHeaderAndConstants()
        skipClassHeader()
        skipFields()
        val methodCount = u2()
        repeat(methodCount) {
            u2() // access_flags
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
        u2() // minor
        u2() // major
        val count = u2()
        constants = arrayOfNulls(count)
        var index = 1
        while (index < count) {
            when (val tag = u1()) {
                1 -> constants[index] = CpInfo.Utf8(string(u2()))
                3, 4 -> skip(4)
                5, 6 -> {
                    skip(8)
                    index++
                }
                7 -> constants[index] = CpInfo.ClassRef(u2())
                8 -> constants[index] = CpInfo.StringRef(u2())
                9, 10, 11 -> constants[index] = CpInfo.MemberRef(u2(), u2())
                12 -> constants[index] = CpInfo.NameAndType(u2(), u2())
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
        u2() // access_flags
        u2() // this_class
        u2() // super_class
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
        u2() // max_stack
        u2() // max_locals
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
                else -> pos += opcodeLength(opcode)
            }
        }
        return refs
    }

    private fun opcodeLength(opcode: Int): Int = when (opcode) {
        in 0x00..0x0f -> 1
        in 0x1a..0x35 -> 1
        in 0x3b..0x83 -> 1
        in 0x85..0x98 -> 1
        in 0xac..0xb1 -> 1
        0x10, 0x15, 0x16, 0x17, 0x18, 0x19, 0x36, 0x37, 0x38, 0x39, 0x3a,
        0xa9, 0xbc,
        -> 2
        0x11, 0x84, in 0x99..0xa8, 0xc6, 0xc7 -> 3
        0xc8, 0xc9 -> 5
        else -> 1
    }

    private fun constantToSymbol(index: Int): String? = when (val cp = constants.getOrNull(index)) {
        is CpInfo.Utf8 -> cp.value
        is CpInfo.ClassRef -> utf8(cp.nameIndex)
        is CpInfo.StringRef -> utf8(cp.stringIndex)
        is CpInfo.NameAndType -> "${utf8(cp.nameIndex)}${utf8(cp.descriptorIndex)}"
        is CpInfo.MemberRef -> {
            val owner = constantToSymbol(cp.classIndex)
            val nameAndType = constants[cp.nameAndTypeIndex] as? CpInfo.NameAndType
            val name = nameAndType?.let { utf8(it.nameIndex) }
            val descriptor = nameAndType?.let { utf8(it.descriptorIndex) }
            "$owner.$name$descriptor"
        }
        null -> null
    }

    private fun utf8(index: Int): String = (constants[index] as CpInfo.Utf8).value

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

private sealed class CpInfo {
    data class Utf8(val value: String) : CpInfo()
    data class ClassRef(val nameIndex: Int) : CpInfo()
    data class StringRef(val stringIndex: Int) : CpInfo()
    data class NameAndType(val nameIndex: Int, val descriptorIndex: Int) : CpInfo()
    data class MemberRef(val classIndex: Int, val nameAndTypeIndex: Int) : CpInfo()
}

private fun Class<*>.classBytes(): ByteArray {
    val resourceName = "${name.substringAfterLast('.')}.class"
    return getResourceAsStream(resourceName)?.use { it.readBytes() }
        ?: error("class bytes not found for $name")
}

private fun Class<*>.classByteStringSymbols(): List<String> =
    runCatching {
        val text = classBytes().toString(Charsets.ISO_8859_1)
        THREAD_SYMBOL_TERMS.filter { text.contains(it, ignoreCase = true) }
    }.getOrDefault(emptyList())

private fun Method.descriptor(): String =
    parameterTypes.joinToString(separator = "", prefix = "(", postfix = ")") { it.descriptor() } + returnType.descriptor()

private fun Class<*>.descriptor(): String = when {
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

private val SIZE_CANDIDATE_TERMS = listOf(
    "containersize",
    "windowsize",
    "scenesize",
    "onresize",
    "oncontainersize",
    "onwindowcontainer",
    "setsize",
    "resize",
    "dimension",
    "bounds",
)

private val DOWN_FIELD_TERMS = listOf(
    "mediator",
    "scene",
    "composescene",
    "container",
    "window",
)

private val THREAD_SYMBOL_TERMS = listOf(
    "java/awt/EventQueue",
    "java.awt.EventQueue",
    "invokeLater",
    "isDispatchThread",
    "assertEDT",
    "assertEdt",
    "checkEdt",
    "Dispatchers",
    "kotlinx/coroutines/Dispatchers",
    "Main",
)
