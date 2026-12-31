import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class YanamixAndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.application")
        pluginManager.apply("org.jetbrains.compose")
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")

        val nightlyCode = providers.gradleProperty("yanamix.nightlyVersionCode").orNull?.let { value ->
            // Android's install sequence limit is part of the approved Nightly contract.
            require(value.matches(Regex("[1-9][0-9]*")) &&
                value.toLongOrNull()?.let { it <= 2_100_000_000L } == true) {
                "yanamix.nightlyVersionCode must be a canonical integer in 1..2100000000"
            }
            value.toInt()
        }
        val nightlySource = providers.gradleProperty("yanamix.nightlySourceSha").orNull
        require((nightlyCode == null) == (nightlySource == null)) {
            "Set yanamix.nightlyVersionCode and yanamix.nightlySourceSha together"
        }
        val nightlyVersionName = nightlySource?.let { sha ->
            require(sha.matches(Regex("[0-9a-f]{40}"))) { "Nightly requires a full source commit SHA" }
            "${version("yanamix-app")}-nightly.${sha.take(12)}"
        }

        extensions.configure<ApplicationExtension> {
            namespace = "me.paxton.yanamix"
            compileSdk = version("android-compileSdk").toInt()

            defaultConfig {
                minSdk = version("android-minSdk").toInt()
                targetSdk = version("android-targetSdk").toInt()
                versionCode = version("yanamix-android-versionCode").toInt()
                versionName = version("yanamix-app")
            }
            if (nightlyCode != null) {
                buildFeatures.resValues = true
            }

            packaging {
                resources {
                    excludes += "/META-INF/{AL2.0,LGPL2.1}"
                }
            }

            buildTypes {
                getByName("release") {
                    isMinifyEnabled = false
                }
                // No Nightly tasks exist without an explicit, valid reserved sequence.
                if (nightlyCode != null) {
                    create("nightly") {
                        initWith(getByName("release"))
                        applicationIdSuffix = ".nightly"
                        isDebuggable = false
                        isMinifyEnabled = false
                        signingConfig = null
                        matchingFallbacks += "release"
                        resValue("string", "nightly_app_name", nightlyApplicationName())
                    }
                }
            }

            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_11
                targetCompatibility = JavaVersion.VERSION_11
            }
        }
        if (nightlyCode != null) {
            extensions.configure<ApplicationAndroidComponentsExtension> {
                onVariants(selector().withBuildType("nightly")) { variant ->
                    variant.outputs.forEach { output ->
                        output.versionCode.set(nightlyCode)
                        output.versionName.set(nightlyVersionName!!)
                    }
                }
            }
        }
    }
}

private fun nightlyApplicationName(): String = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> "Yanamix Nightly"
    AppDisplayLanguage.TraditionalChinese -> "Yanamix Nightly"
    AppDisplayLanguage.English -> "Yanamix Nightly"
    AppDisplayLanguage.Japanese -> "Yanamix Nightly"
    AppDisplayLanguage.Korean -> "Yanamix Nightly"
    AppDisplayLanguage.French -> "Yanamix Nightly"
    AppDisplayLanguage.German -> "Yanamix Nightly"
    AppDisplayLanguage.Spanish -> "Yanamix Nightly"
    AppDisplayLanguage.Portuguese -> "Yanamix Nightly"
    AppDisplayLanguage.Russian -> "Yanamix Nightly"
    AppDisplayLanguage.Italian -> "Yanamix Nightly"
}
