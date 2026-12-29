import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun Project.version(name: String): String = libs.findVersion(name).get().requiredVersion

internal fun Project.defaultNamespace(): String {
    val segments = path.removePrefix(":").split(':').let {
        if (it.first() == "shared") it.drop(1) else it
    }
    // Grouped modules repeat their parent in the leaf name (for example playback-session).
    val namespaceSegments = segments.mapIndexed { index, segment ->
        val name = if (index == 0) segment else segment.removePrefix("${segments[index - 1]}-")
        name.replace("-", "")
    }
    return "me.paxton.yanamix.${namespaceSegments.joinToString(".")}"
}
