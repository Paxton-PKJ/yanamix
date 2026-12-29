import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

/** Opt-in desktop UI tests; production Compose dependencies stay in their owning modules. */
class YanamixComposeDesktopTestConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("yanamix.kotlin.multiplatform")
        pluginManager.apply("yanamix.compose.multiplatform")

        extensions.configure<KotlinMultiplatformExtension> {
            sourceSets.named("desktopTest") {
                dependencies {
                    implementation(libs.findLibrary("compose-ui-test-junit4").get())
                }
            }
        }
    }
}
