plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

// 应用版本号从 version catalog 的 `yanamix-app` 生成为 Kotlin 常量，供「关于」页在运行时展示。
// 生成而非硬编码：Android versionName、desktop packageVersion 与本常量同出一处，避免三处漂移。
val appVersion = libs.versions.yanamix.app.get()
val generateBuildInfoDir = layout.buildDirectory.dir("generated/yanamixBuildInfo/kotlin")
val generateYanamixBuildInfo by tasks.registering {
    val version = appVersion
    val outputDir = generateBuildInfoDir
    inputs.property("version", version)
    outputs.dir(outputDir)
    doLast {
        val packageDir = outputDir.get().asFile.resolve("me/paxton/yanamix/appshell")
        packageDir.mkdirs()
        packageDir.resolve("YanamixBuildInfo.kt").writeText(
            """
            |// 由 shared/app-shell/build.gradle.kts 的 generateYanamixBuildInfo 任务生成，请勿手工编辑。
            |package me.paxton.yanamix.appshell
            |
            |/** 应用版本号，来源 gradle/libs.versions.toml 的 `yanamix-app`。 */
            |internal const val YanamixAppVersion: String = "$version"
            |
            """.trimMargin(),
        )
    }
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.appshell"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.configure { kotlin.srcDir(generateYanamixBuildInfo) }
        commonMain.dependencies {
            implementation(projects.shared.domain)
            implementation(projects.shared.data)
            implementation(projects.shared.platform.api)
            implementation(projects.shared.ui.foundation)
            api(projects.shared.ui.adaptive)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(projects.shared.videoPlayer.videoPlayerBackendFake)
            implementation(projects.shared.feature.serverManagement)
            implementation(projects.shared.feature.iconManagement)
            implementation(projects.shared.feature.library)
            implementation(projects.shared.feature.libraryBrowser)
            implementation(projects.shared.feature.search)
            implementation(projects.shared.feature.favorites)
            implementation(projects.shared.feature.aggregateHistory)
            implementation(projects.shared.feature.details)
            implementation(projects.shared.feature.personDetails)
            implementation(projects.shared.feature.player)
            implementation(projects.shared.feature.settings)
            implementation(projects.shared.feature.logViewer)
            implementation(projects.shared.feature.diagnostics)
            implementation(projects.shared.danmaku.danmakuSourceDandanplay)
            implementation(projects.shared.danmaku.danmakuSourceDandanplayCompatible)
            api(libs.koin.core)
            implementation(libs.koin.compose)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.material.icons.extended)
            // JetBrains 多平台端仅发布 navigation3-ui；navigation3-runtime（NavKey/entry/entryProvider）
            // 由 ui 以 api 依赖 Google 组 androidx.navigation3:navigation3-runtime 传递暴露，无需另行声明。
            implementation(libs.androidx.navigation3.ui)
            implementation(libs.coil.core)
            implementation(libs.coil.compose)
            implementation(libs.coil.network.ktor)
            implementation(libs.ktor.client.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }

        desktopTest.dependencies {
            implementation(compose.desktop.currentOs)
            implementation("org.jetbrains.compose.ui:ui-test-junit4:${libs.versions.composeMultiplatform.get()}")
        }
    }
}
