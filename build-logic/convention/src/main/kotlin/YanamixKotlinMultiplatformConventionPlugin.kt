import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

class YanamixKotlinMultiplatformConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.multiplatform")
        pluginManager.apply("com.android.kotlin.multiplatform.library")

        val moduleNamespace = defaultNamespace()
        val androidCompileSdk = version("android-compileSdk").toInt()
        val androidMinSdk = version("android-minSdk").toInt()
        extensions.configure<KotlinMultiplatformExtension> {
            jvm("desktop")

            targets.withType(KotlinMultiplatformAndroidLibraryTarget::class.java).configureEach {
                namespace = moduleNamespace
                compileSdk = androidCompileSdk
                minSdk = androidMinSdk
            }

            sourceSets.commonTest.dependencies {
                implementation(libs.findLibrary("kotlin-test").get())
            }
        }
    }
}
