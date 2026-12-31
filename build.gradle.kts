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
// 如需数据层契约应依赖 :shared:data-api。
subprojects {
    if (path.startsWith(":shared:feature:")) {
        configurations.configureEach {
            val configurationName = name
            dependencies.whenObjectAdded {
                if (this is org.gradle.api.artifacts.ProjectDependency && this.path == ":shared:data") {
                    throw GradleException(
                        "Feature module ${project.path} must not depend on :shared:data " +
                            "(declared in configuration '$configurationName'). Depend on :shared:data-api instead."
                    )
                }
            }
        }
    }
}