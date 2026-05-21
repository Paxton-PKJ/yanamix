import org.gradle.api.Plugin
import org.gradle.api.Project

class YanamixJvmDesktopConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.jvm")
    }
}
