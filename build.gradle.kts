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

tasks.register<Exec>("checkUiI18n") {
    group = "verification"
    description = "Verify UI modules contain no unexempted hardcoded CJK strings and Compose string bundles stay in parity."
    val isWindows = System.getProperty("os.name").lowercase().contains("windows")
    commandLine(if (isWindows) "python" else "python3", "tools/ci/check_ui_i18n.py")
}