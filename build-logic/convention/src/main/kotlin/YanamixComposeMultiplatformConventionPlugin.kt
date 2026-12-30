import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

class YanamixComposeMultiplatformConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.compose")
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")

        pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            extensions.configure<KotlinMultiplatformExtension> {
                sourceSets.commonMain.dependencies {
                    implementation(libs.findLibrary("compose-components-resources").get())
                }
            }
        }

        pluginManager.withPlugin("com.android.kotlin.multiplatform.library") {
            extensions.configure<KotlinMultiplatformExtension> {
                targets.withType(KotlinMultiplatformAndroidLibraryTarget::class.java).configureEach {
                    // AGP 9 + com.android.kotlin.multiplatform.library disables Android resource
                    // processing by default, which prevents Compose Multiplatform composeResources
                    // from being packaged into Android assets (JetBrains CMP-9547).
                    androidResources.enable = true
                }
            }
        }

        // Align JVM tests with AppLanguageSettings.defaultDisplayLanguage (zh-CN) so
        // isolated Compose string-resource tests run deterministically regardless of host OS locale.
        tasks.withType<Test>().configureEach {
            systemProperty("user.language", "zh")
            systemProperty("user.country", "CN")
        }
    }
}
