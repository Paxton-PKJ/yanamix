import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element

plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
    id("yanamix.compose.desktop-test")
}

@CacheableTask
abstract class GenerateAppStringsTask : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val resourcesDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val rootDir = resourcesDir.get().asFile
        val expectedDirs = setOf("values", "values-zh-rCN", "values-zh-rTW")
        val actualValueDirs = rootDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("values") }
            ?.map { it.name }
            ?.toSet()
            ?: emptySet()

        val unexpectedDirs = actualValueDirs - expectedDirs
        if (unexpectedDirs.isNotEmpty()) {
            throw GradleException(
                "Unexpected or empty placeholder resource directories in ${rootDir.path}: ${unexpectedDirs.sorted()}. " +
                    "Only translated catalogs $expectedDirs are allowed.",
            )
        }
        val missingDirs = expectedDirs - actualValueDirs
        if (missingDirs.isNotEmpty()) {
            throw GradleException("Missing required resource directories in ${rootDir.path}: ${missingDirs.sorted()}")
        }

        val en = parseStringsXml(File(rootDir, "values/strings.xml"))
        val zhHans = parseStringsXml(File(rootDir, "values-zh-rCN/strings.xml"))
        val zhHant = parseStringsXml(File(rootDir, "values-zh-rTW/strings.xml"))

        validateParity("values-zh-rCN/strings.xml", en, zhHans)
        validateParity("values-zh-rTW/strings.xml", en, zhHant)

        val stringKeys = en.strings.keys.sorted()
        val pluralKeys = en.plurals.keys.sorted()

        for (key in pluralKeys) {
            val enForms = en.plurals.getValue(key)
            if ("one" !in enForms || "other" !in enForms) {
                throw GradleException("English plural '$key' must define both 'one' and 'other' quantities.")
            }
            if ("other" !in zhHans.plurals.getValue(key)) {
                throw GradleException("values-zh-rCN plural '$key' must define 'other' quantity.")
            }
            if ("other" !in zhHant.plurals.getValue(key)) {
                throw GradleException("values-zh-rTW plural '$key' must define 'other' quantity.")
            }
        }

        val outRoot = outputDir.get().asFile
        outRoot.deleteRecursively()
        val pkgDir = File(outRoot, "me/paxton/yanamix/ui/strings")
        pkgDir.mkdirs()

        File(pkgDir, "AppStringsGenerated.kt").writeText(
            buildGeneratedKotlin(
                stringKeys = stringKeys,
                pluralKeys = pluralKeys,
                en = en,
                zhHans = zhHans,
                zhHant = zhHant,
            ),
            Charsets.UTF_8,
        )
    }

    private data class ParsedCatalog(
        val strings: Map<String, String>,
        val plurals: Map<String, Map<String, String>>,
    )

    private fun parseStringsXml(file: File): ParsedCatalog {
        if (!file.isFile) {
            throw GradleException("Missing strings XML file: ${file.path}")
        }
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val doc = factory.newDocumentBuilder().parse(file)
        val root = doc.documentElement
        val strings = LinkedHashMap<String, String>()
        val plurals = LinkedHashMap<String, Map<String, String>>()

        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i) as? Element ?: continue
            when (node.tagName) {
                "string" -> {
                    val name = node.getAttribute("name").trim()
                    if (name.isEmpty()) {
                        throw GradleException("Found <string> without name attribute in ${file.path}")
                    }
                    if (name in strings) {
                        throw GradleException("Duplicate <string name=\"$name\"> in ${file.path}")
                    }
                    strings[name] = unescapeAndroidXmlString(node.textContent ?: "")
                }

                "plurals" -> {
                    val name = node.getAttribute("name").trim()
                    if (name.isEmpty()) {
                        throw GradleException("Found <plurals> without name attribute in ${file.path}")
                    }
                    if (name in plurals) {
                        throw GradleException("Duplicate <plurals name=\"$name\"> in ${file.path}")
                    }
                    val forms = LinkedHashMap<String, String>()
                    val itemNodes = node.childNodes
                    for (j in 0 until itemNodes.length) {
                        val item = itemNodes.item(j) as? Element ?: continue
                        if (item.tagName != "item") continue
                        val quantity = item.getAttribute("quantity").trim()
                        if (quantity.isEmpty()) {
                            throw GradleException("Found <item> without quantity in <plurals name=\"$name\"> (${file.path})")
                        }
                        if (quantity in forms) {
                            throw GradleException("Duplicate quantity '$quantity' in <plurals name=\"$name\"> (${file.path})")
                        }
                        forms[quantity] = unescapeAndroidXmlString(item.textContent ?: "")
                    }
                    plurals[name] = forms
                }
            }
        }
        return ParsedCatalog(strings = strings, plurals = plurals)
    }

    private fun validateParity(label: String, base: ParsedCatalog, target: ParsedCatalog) {
        val missingStrings = base.strings.keys - target.strings.keys
        val extraStrings = target.strings.keys - base.strings.keys
        if (missingStrings.isNotEmpty() || extraStrings.isNotEmpty()) {
            throw GradleException(
                "String key mismatch in $label: missing=${missingStrings.sorted()}, extra=${extraStrings.sorted()}",
            )
        }
        val missingPlurals = base.plurals.keys - target.plurals.keys
        val extraPlurals = target.plurals.keys - base.plurals.keys
        if (missingPlurals.isNotEmpty() || extraPlurals.isNotEmpty()) {
            throw GradleException(
                "Plurals key mismatch in $label: missing=${missingPlurals.sorted()}, extra=${extraPlurals.sorted()}",
            )
        }
    }

    private fun unescapeAndroidXmlString(raw: String): String {
        val unwrapped = if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            raw.substring(1, raw.length - 1)
        } else {
            raw
        }
        val sb = StringBuilder(unwrapped.length)
        var i = 0
        while (i < unwrapped.length) {
            val ch = unwrapped[i]
            if (ch == '\\' && i + 1 < unwrapped.length) {
                when (val next = unwrapped[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    '\\' -> sb.append('\\')
                    '\'' -> sb.append('\'')
                    '"' -> sb.append('"')
                    else -> {
                        sb.append('\\')
                        sb.append(next)
                    }
                }
                i += 2
            } else {
                sb.append(ch)
                i += 1
            }
        }
        return sb.toString()
    }

    private fun escapeKotlinStringLiteral(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '$' -> sb.append("\\$")
                else -> sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun buildGeneratedKotlin(
        stringKeys: List<String>,
        pluralKeys: List<String>,
        en: ParsedCatalog,
        zhHans: ParsedCatalog,
        zhHant: ParsedCatalog,
    ): String = buildString {
        appendLine("// Auto-generated at build time from shared/ui/strings/src/commonMain/composeResources/values*/strings.xml.")
        appendLine("// Do not edit manually.")
        appendLine("@file:Suppress(\"ConstPropertyName\", \"PropertyName\", \"MaxLineLength\", \"LargeClass\")")
        appendLine()
        appendLine("package me.paxton.yanamix.ui.strings")
        appendLine()
        appendLine("import me.paxton.yanamix.domain.settings.AppDisplayLanguage")
        appendLine()
        appendLine("/** Build-time generated typed `<string>` keys from `strings.xml`. */")
        appendLine("object AppStrings {")
        stringKeys.forEachIndexed { index, key ->
            appendLine("    val $key: AppStringKey = AppStringKey($index)")
        }
        appendLine("}")
        appendLine()
        appendLine("/** Build-time generated typed `<plurals>` keys from `strings.xml`. */")
        appendLine("object AppPlurals {")
        pluralKeys.forEachIndexed { index, key ->
            appendLine("    val $key: AppPluralKey = AppPluralKey($index)")
        }
        appendLine("}")
        appendLine()
        appendLine("internal object AppStringCatalog {")
        appendLine("    private val stringNames: Array<String> = createStringNames()")
        appendLine("    private val pluralNames: Array<String> = createPluralNames()")
        appendLine("    private val enStrings: Array<String> = createEnStrings()")
        appendLine("    private val zhHansStrings: Array<String> = createZhHansStrings()")
        appendLine("    private val zhHantStrings: Array<String> = createZhHantStrings()")
        appendLine("    private val enPluralOne: Array<String> = createEnPluralOne()")
        appendLine("    private val enPluralOther: Array<String> = createEnPluralOther()")
        appendLine("    private val zhHansPluralOther: Array<String> = createZhHansPluralOther()")
        appendLine("    private val zhHantPluralOther: Array<String> = createZhHantPluralOther()")
        appendLine()
        appendLine("    val stringCount: Int get() = stringNames.size")
        appendLine("    val pluralCount: Int get() = pluralNames.size")
        appendLine()
        appendLine("    fun stringKeyName(index: Int): String = stringNames[index]")
        appendLine("    fun pluralKeyName(index: Int): String = pluralNames[index]")
        appendLine()
        appendLine("    fun stringTemplate(language: AppDisplayLanguage, index: Int): String =")
        appendLine("        when (resolveAvailableStringLanguage(language)) {")
        appendLine("            AppDisplayLanguage.SimplifiedChinese -> zhHansStrings[index]")
        appendLine("            AppDisplayLanguage.TraditionalChinese -> zhHantStrings[index]")
        appendLine("            else -> enStrings[index]")
        appendLine("        }")
        appendLine()
        appendLine("    fun pluralTemplate(language: AppDisplayLanguage, index: Int, quantity: Int): String =")
        appendLine("        when (resolveAvailableStringLanguage(language)) {")
        appendLine("            AppDisplayLanguage.SimplifiedChinese -> zhHansPluralOther[index]")
        appendLine("            AppDisplayLanguage.TraditionalChinese -> zhHantPluralOther[index]")
        appendLine("            else -> if (quantity == 1) enPluralOne[index] else enPluralOther[index]")
        appendLine("        }")
        appendLine("}")
        appendLine()
        appendArrayFunction("createStringNames", stringKeys)
        appendArrayFunction("createPluralNames", pluralKeys)
        appendArrayFunction("createEnStrings", stringKeys.map { en.strings.getValue(it) })
        appendArrayFunction("createZhHansStrings", stringKeys.map { zhHans.strings.getValue(it) })
        appendArrayFunction("createZhHantStrings", stringKeys.map { zhHant.strings.getValue(it) })
        appendArrayFunction("createEnPluralOne", pluralKeys.map { en.plurals.getValue(it).getValue("one") })
        appendArrayFunction("createEnPluralOther", pluralKeys.map { en.plurals.getValue(it).getValue("other") })
        appendArrayFunction("createZhHansPluralOther", pluralKeys.map { zhHans.plurals.getValue(it).getValue("other") })
        appendArrayFunction("createZhHantPluralOther", pluralKeys.map { zhHant.plurals.getValue(it).getValue("other") })
    }

    private fun StringBuilder.appendArrayFunction(name: String, values: List<String>) {
        appendLine("private fun $name(): Array<String> = arrayOf(")
        for (value in values) {
            append("    ")
            append(escapeKotlinStringLiteral(value))
            appendLine(",")
        }
        appendLine(")")
        appendLine()
    }
}

val generateAppStrings = tasks.register<GenerateAppStringsTask>("generateAppStrings") {
    resourcesDir.set(layout.projectDirectory.dir("src/commonMain/composeResources"))
    outputDir.set(layout.buildDirectory.dir("generated/appStrings/commonMain/kotlin"))
}

kotlin {
    sourceSets {
        commonMain {
            kotlin.srcDir(generateAppStrings.map { it.outputDir })
            dependencies {
                api(projects.shared.domain)
                implementation(libs.compose.runtime)
            }
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
        desktopTest.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.compose.material3)
        }
    }
}
