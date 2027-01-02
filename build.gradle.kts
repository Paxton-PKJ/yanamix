plugins {
    // this is necessary to avoid the plugins to be loaded multiple times
    // in each subproject's classloader
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.androidMultiplatformLibrary) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.kotlinJvm) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.kotlinSerialization) apply false
}

// 架构边界门禁：feature 模块不得依赖 :shared:data（SQLDelight / Ktor / Real* 实现），
// 如需数据层契约应依赖 :shared:data-api、:shared:data-playback-api 或 :shared:data-danmaku-api。
subprojects {
    if (path.startsWith(":shared:feature:")) {
        configurations.configureEach {
            val configurationName = name
            dependencies.whenObjectAdded {
                if (this is org.gradle.api.artifacts.ProjectDependency && this.path == ":shared:data") {
                    throw GradleException(
                        "Feature module ${project.path} must not depend on :shared:data " +
                            "(declared in configuration '$configurationName'). " +
                            "Depend on :shared:data-api, :shared:data-playback-api, or :shared:data-danmaku-api instead."
                    )
                }
            }
        }
    }
}

tasks.register<Exec>("checkUiI18n") {
    group = "verification"
    description = "Verify UI modules contain no unexempted hardcoded CJK UI strings and shared/ui/strings Compose resource bundles stay in parity."
    val isWindows = System.getProperty("os.name").lowercase().contains("windows")
    val command = mutableListOf(if (isWindows) "python" else "python3", "tools/ci/check_ui_i18n.py")
    providers.gradleProperty("uiI18nBaseRef").orNull
        ?.takeIf { it.isNotBlank() }
        ?.let { baseRef ->
            command += listOf("--base-ref", baseRef)
        }
    commandLine(command)
}

tasks.register<Exec>("checkLoggingBypasses") {
    group = "verification"
    description = "Verify production Kotlin sources contain no unallowlisted direct logging bypasses."
    val isWindows = System.getProperty("os.name").lowercase().contains("windows")
    val command = mutableListOf(if (isWindows) "python" else "python3", "tools/ci/check_logging_bypasses.py")
    providers.gradleProperty("loggingBypassBaseRef").orNull
        ?.takeIf { it.isNotBlank() }
        ?.let { baseRef ->
            command += listOf("--base-ref", baseRef)
        }
    commandLine(command)
}