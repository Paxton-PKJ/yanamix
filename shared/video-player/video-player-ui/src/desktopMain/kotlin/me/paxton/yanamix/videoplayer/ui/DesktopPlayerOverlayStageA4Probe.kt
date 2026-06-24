package me.paxton.yanamix.videoplayer.ui

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import javax.swing.JFrame

internal fun runStageA4SceneBytecodeProbe(
    overlayFrame: JFrame,
    probeSession: PlayerOverlayProbeSession?,
) {
    if (!PROBE_ENABLED) return

    val resolved = runCatching {
        val composePanel = overlayFrame.javaClass.findStageA4Field("composePanel").get(overlayFrame)
        val composeContainer = composePanel.javaClass.findStageA4Field("_composeContainer").get(composePanel)
        val mediator = composeContainer.javaClass.findStageA4Field("mediator").get(composeContainer)
        val sceneDelegateField = mediator.javaClass.findStageA4Field("scene\$delegate")
        val sceneDelegate = sceneDelegateField.get(mediator) as Lazy<*>
        val scene = sceneDelegate.value ?: error("Compose scene delegate returned null")
        StageA4ResolvedScene(
            composePanel = composePanel,
            composeContainer = composeContainer,
            mediator = mediator,
            sceneDelegateField = sceneDelegateField,
            scene = scene,
            sizeField = scene.javaClass.findStageA4FieldOrNull("size"),
        )
    }

    val scene = resolved.getOrElse { error ->
        probeSession?.logEvent(
            event = "stage-a4-resolve-error",
            sequence = null,
            fields = mapOf("exception" to error.stackTraceToString()),
        )
        return
    }

    probeSession?.logEvent(
        event = "stage-a4-scene-root",
        sequence = null,
        fields = mapOf(
            "composePanelClass" to scene.composePanel.javaClass.name,
            "composeContainerClass" to scene.composeContainer.javaClass.name,
            "mediatorClass" to scene.mediator.javaClass.name,
            "sceneDelegateFieldDeclaringClass" to scene.sceneDelegateField.declaringClass.name,
            "sceneDelegateFieldName" to scene.sceneDelegateField.name,
            "sceneDelegateFieldType" to scene.sceneDelegateField.type.name,
            "sceneDelegateFieldGenericType" to scene.sceneDelegateField.genericType.typeName,
            "sceneClass" to scene.scene.javaClass.name,
            "sceneIdentity" to System.identityHashCode(scene.scene),
            "sizeFieldFound" to (scene.sizeField != null),
            "sizeFieldDeclaringClass" to scene.sizeField?.declaringClass?.name,
            "sizeFieldType" to scene.sizeField?.type?.name,
            "sizeFieldGenericType" to scene.sizeField?.genericType?.typeName,
            "sizeFieldModifiers" to scene.sizeField?.modifiers?.let(Modifier::toString),
        ),
    )

    scene.sizeField?.let { field ->
        probeSession?.logEvent(
            event = "stage-a4-size-field",
            sequence = null,
            fields = mapOf(
                "declaringClass" to field.declaringClass.name,
                "name" to field.name,
                "type" to field.type.name,
                "genericType" to field.genericType.typeName,
                "modifiers" to Modifier.toString(field.modifiers),
            ),
        )
    }

    val candidateMethods = scene.scene.javaClass.allStageA4DeclaredMethods()
        .filter { it.isStageA4SizeCandidate() }

    probeSession?.logEvent(
        event = "stage-a4-candidates",
        sequence = null,
        fields = mapOf(
            "sceneClass" to scene.scene.javaClass.name,
            "candidateCount" to candidateMethods.size,
            "candidateSignatures" to candidateMethods.map { it.toGenericString() },
        ),
    )

    for (method in candidateMethods) {
        val bytecode = runCatching {
            StageA4ClassFileParser(method.declaringClass.stageA4ClassBytes())
                .methodBytecode(method.name, method.stageA4Descriptor())
        }.getOrElse { error ->
            StageA4MethodBytecode(
                bytecodeHex = null,
                instructions = emptyList(),
                referencedSymbols = emptyList(),
                parseError = error.stackTraceToString(),
            )
        }
        val verdict = bytecode.verdict()
        probeSession?.logEvent(
            event = "stage-a4-method-bytecode",
            sequence = null,
            fields = mapOf(
                "sceneClass" to scene.scene.javaClass.name,
                "declaringClass" to method.declaringClass.name,
                "name" to method.name,
                "signature" to method.toGenericString(),
                "descriptor" to method.stageA4Descriptor(),
                "modifiers" to Modifier.toString(method.modifiers),
                "parameterTypes" to method.parameterTypes.map { it.name },
                "returnType" to method.returnType.name,
                "bytecodeHex" to bytecode.bytecodeHex,
                "bytecode" to bytecode.instructions,
                "referencedSymbols" to bytecode.referencedSymbols,
                "parseError" to bytecode.parseError,
                "callsSkikoOrAwtResize" to verdict.callsSkikoOrAwtResize,
                "matchedSkikoOrAwtResizeSymbols" to verdict.matchedSymbols,
                "verdict" to verdict.verdict,
                "verdictReason" to verdict.reason,
            ),
        )
    }
}

private data class StageA4ResolvedScene(
    val composePanel: Any,
    val composeContainer: Any,
    val mediator: Any,
    val sceneDelegateField: Field,
    val scene: Any,
    val sizeField: Field?,
)

private data class StageA4MethodBytecode(
    val bytecodeHex: String?,
    val instructions: List<String>,
    val referencedSymbols: List<String>,
    val parseError: String?,
)

private data class StageA4Verdict(
    val callsSkikoOrAwtResize: Boolean,
    val matchedSymbols: List<String>,
    val verdict: String,
    val reason: String,
)

private fun StageA4MethodBytecode.verdict(): StageA4Verdict {
    val matched = referencedSymbols
        .filter { symbol -> STAGE_A4_FORBIDDEN_TERMS.any { term -> symbol.contains(term, ignoreCase = true) } }
        .distinct()
    return when {
        parseError != null -> StageA4Verdict(
            callsSkikoOrAwtResize = false,
            matchedSymbols = matched,
            verdict = "unknown",
            reason = "bytecode-parse-error",
        )
        matched.isNotEmpty() -> StageA4Verdict(
            callsSkikoOrAwtResize = true,
            matchedSymbols = matched,
            verdict = "not-clean",
            reason = "references-skiko-or-awt-resize",
        )
        else -> StageA4Verdict(
            callsSkikoOrAwtResize = false,
            matchedSymbols = emptyList(),
            verdict = "clean",
            reason = "no-direct-skiko-or-awt-resize-reference",
        )
    }
}

private fun Method.isStageA4SizeCandidate(): Boolean {
    val text = (
        name + " " +
            toGenericString() + " " +
            parameterTypes.joinToString(" ") { it.name } + " " +
            returnType.name
        ).lowercase()
    return STAGE_A4_SIZE_TERMS.any { text.contains(it) }
}

private fun Class<*>.findStageA4Field(name: String): Field {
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

private fun Class<*>.findStageA4FieldOrNull(name: String): Field? =
    runCatching { findStageA4Field(name) }.getOrNull()

private fun Class<*>.allStageA4DeclaredMethods(): List<Method> {
    val result = mutableListOf<Method>()
    var current: Class<*>? = this
    while (current != null && current != Any::class.java) {
        result += current.declaredMethods
        current = current.superclass
    }
    return result.sortedWith(compareBy<Method> { it.declaringClass.name }.thenBy { it.name }.thenBy { it.toGenericString() })
}

private class StageA4ClassFileParser(private val bytes: ByteArray) {
    private var offset = 0
    private lateinit var constants: Array<StageA4CpInfo?>

    fun methodBytecode(methodName: String, methodDescriptor: String): StageA4MethodBytecode {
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
        return StageA4MethodBytecode(
            bytecodeHex = null,
            instructions = emptyList(),
            referencedSymbols = emptyList(),
            parseError = "method code not found: $methodName$methodDescriptor",
        )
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
                1 -> constants[index] = StageA4CpInfo.Utf8(string(u2()))
                3, 4 -> skip(4)
                5, 6 -> {
                    skip(8)
                    index++
                }
                7 -> constants[index] = StageA4CpInfo.ClassRef(u2())
                8 -> constants[index] = StageA4CpInfo.StringRef(u2())
                9, 10, 11 -> constants[index] = StageA4CpInfo.MemberRef(u2(), u2())
                12 -> constants[index] = StageA4CpInfo.NameAndType(u2(), u2())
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

    private fun parseCodeAttribute(): StageA4MethodBytecode {
        u2() // max_stack
        u2() // max_locals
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
        return StageA4MethodBytecode(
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

    private fun bytecodeInstructions(start: Int, end: Int): List<StageA4Instruction> {
        val result = mutableListOf<StageA4Instruction>()
        var pos = start
        while (pos < end) {
            val opcode = bytes[pos].toInt() and 0xFF
            val relativeOffset = pos - start
            val name = stageA4OpcodeName(opcode)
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
                    result += StageA4Instruction(relativeOffset, name, "low=$low high=$high", null)
                    pos = base + 12 + ((high - low + 1) * 4)
                }
                0xab -> {
                    val padding = (4 - ((pos + 1 - start) and 3)) and 3
                    val base = pos + 1 + padding
                    val pairs = i4At(base + 4)
                    result += StageA4Instruction(relativeOffset, name, "pairs=$pairs", null)
                    pos = base + 8 + (pairs * 8)
                }
                0xc4 -> {
                    val widenedOpcode = bytes[pos + 1].toInt() and 0xFF
                    result += StageA4Instruction(relativeOffset, name, stageA4OpcodeName(widenedOpcode), null)
                    pos += if (widenedOpcode == 0x84) 6 else 4
                }
                else -> {
                    result += StageA4Instruction(relativeOffset, name, null, null)
                    pos += stageA4OpcodeLength(opcode)
                }
            }
        }
        return result
    }

    private fun instruction(offset: Int, opcodeName: String, operand: String, constantIndex: Int): StageA4Instruction =
        StageA4Instruction(
            offset = offset,
            opcodeName = opcodeName,
            operand = operand,
            symbol = constantToSymbol(constantIndex),
        )

    private fun constantToSymbol(index: Int): String? = when (val cp = constants.getOrNull(index)) {
        is StageA4CpInfo.Utf8 -> cp.value
        is StageA4CpInfo.ClassRef -> utf8(cp.nameIndex)
        is StageA4CpInfo.StringRef -> utf8(cp.stringIndex)
        is StageA4CpInfo.NameAndType -> "${utf8(cp.nameIndex)}${utf8(cp.descriptorIndex)}"
        is StageA4CpInfo.MemberRef -> {
            val owner = constantToSymbol(cp.classIndex)
            val nameAndType = constants[cp.nameAndTypeIndex] as? StageA4CpInfo.NameAndType
            val name = nameAndType?.let { utf8(it.nameIndex) }
            val descriptor = nameAndType?.let { utf8(it.descriptorIndex) }
            "$owner.$name$descriptor"
        }
        null -> null
    }

    private fun utf8(index: Int): String = (constants[index] as StageA4CpInfo.Utf8).value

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

private data class StageA4Instruction(
    val offset: Int,
    val opcodeName: String,
    val operand: String?,
    val symbol: String?,
)

private sealed class StageA4CpInfo {
    data class Utf8(val value: String) : StageA4CpInfo()
    data class ClassRef(val nameIndex: Int) : StageA4CpInfo()
    data class StringRef(val stringIndex: Int) : StageA4CpInfo()
    data class NameAndType(val nameIndex: Int, val descriptorIndex: Int) : StageA4CpInfo()
    data class MemberRef(val classIndex: Int, val nameAndTypeIndex: Int) : StageA4CpInfo()
}

private fun Class<*>.stageA4ClassBytes(): ByteArray {
    val resourceName = "${name.substringAfterLast('.')}.class"
    return getResourceAsStream(resourceName)?.use { it.readBytes() }
        ?: error("class bytes not found for $name")
}

private fun Method.stageA4Descriptor(): String =
    parameterTypes.joinToString(separator = "", prefix = "(", postfix = ")") { it.stageA4Descriptor() } +
        returnType.stageA4Descriptor()

private fun Class<*>.stageA4Descriptor(): String = when {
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

private fun stageA4OpcodeLength(opcode: Int): Int = when (opcode) {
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

private fun stageA4OpcodeName(opcode: Int): String = STAGE_A4_OPCODE_NAMES[opcode] ?: "opcode_0x%02x".format(opcode)

private val STAGE_A4_SIZE_TERMS = listOf(
    "size",
    "resize",
    "dimension",
    "bounds",
    "container",
)

private val STAGE_A4_FORBIDDEN_TERMS = listOf(
    "org/jetbrains/skiko",
    "org.jetbrains.skiko",
    "SkiaLayer",
    "AWTRedrawer",
    "Direct3DRedrawer",
    "renderImmediately",
    "java/awt/Component.setSize",
    "java.awt.Component.setSize",
    "java/awt/Component.setBounds",
    "java.awt.Component.setBounds",
    "java/awt/Component.resize",
    "java.awt.Component.resize",
    "java/awt/Component.reshape",
    "java.awt.Component.reshape",
)

private val STAGE_A4_OPCODE_NAMES = mapOf(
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
