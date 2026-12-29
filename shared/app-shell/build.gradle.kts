import java.util.Properties
import java.io.StringWriter
import org.gradle.api.tasks.bundling.Jar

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
            // 播放页全页锁态（PlayerPageLockState）由壳层持有并下发 PlayerRoute；该类型属播放器 UI 契约层。
            implementation(projects.shared.videoPlayer.videoPlayerUi)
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
            // 同步中心（ADR-0072）：壳层持 SyncCenterStateHolder 并把 side sheet 挂到导航壳之上。
            implementation(projects.shared.feature.syncCenter)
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
            // Full-app startup fixture opens the production driver in an exclusive temporary directory.
            implementation(libs.sqldelight.driver.jvm)
        }
    }
}

// Desktop run already consumes JARs. Use the same container shape for startup measurements:
// directory entries otherwise add filesystem lookups to every first class load on Windows.
val desktopCompilations = kotlin.targets.getByName("desktop").compilations
val desktopMainOutputs = desktopCompilations.getByName("main").output.allOutputs
val desktopTestOutputs = desktopCompilations.getByName("test").output.allOutputs
val desktopMainRuntimeJar = tasks.named<Jar>("desktopJar")
val desktopTestRuntimeJar by tasks.registering(Jar::class) {
    archiveFileName.set("app-shell-desktop-test-runtime.jar")
    destinationDirectory.set(layout.buildDirectory.dir("test-runtime"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(desktopTestOutputs)
}
val desktopTestTask = tasks.named<Test>("desktopTest")
val coldStartupMethod = "me.paxton.yanamix.appshell.diagnostics.LibraryAppColdStartupTest.fullApplicationColdStartupKeepsEdtResponsive"
desktopTestTask.configure {
    val originalClasspath = classpath
    classpath = files(
        desktopTestRuntimeJar.flatMap { it.archiveFile },
        desktopMainRuntimeJar.flatMap { it.archiveFile },
        originalClasspath.minus(desktopMainOutputs).minus(desktopTestOutputs),
    )
    // Ordinary functional tests must not accidentally warm the cold-start performance scenario.
    filter.excludeTestsMatching(coldStartupMethod)
}
tasks.register<Test>("libraryStartupPerformanceTest") {
    group = "verification"
    description = "Measures library startup input delivery in a fresh desktop JVM."
    testClassesDirs = desktopTestTask.get().testClassesDirs
    classpath = desktopTestTask.get().classpath
    javaLauncher.set(desktopTestTask.flatMap { it.javaLauncher })
    workingDir = desktopTestTask.get().workingDir
    useJUnit()
    filter.includeTestsMatching(coldStartupMethod)
    forkEvery = 1
    // Each explicit invocation must obtain a new cold JVM, including unchanged source runs.
    outputs.upToDateWhen { false }
}

// 启动工作负载探针（plan.md Task 1）：只把这两个具名属性精确透传到实际 Test worker。
// -D（Gradle JVM 系统属性）优先，-P（Gradle 项目属性）作为等价入口；不批量转发其他系统属性。
// Provider 在配置时读取，其值由 Gradle 配置缓存跟踪；无值时该属性不注入，生产默认关闭。
tasks.withType<Test>().configureEach {
    // The configuration cache otherwise retains the older worker environment. Track and
    // forward only this test-fixture selector, and verify its actual value in test output.
    environment(
        "YANAMIX_STARTUP_FIXTURE_CASE",
        providers.environmentVariable("YANAMIX_STARTUP_FIXTURE_CASE").orElse("full").get(),
    )
    environment(
        "YANAMIX_STARTUP_JFR",
        providers.environmentVariable("YANAMIX_STARTUP_JFR").orElse("false").get(),
    )
    val expectedProbeProperties = Properties()
    listOf("yanamix.probe.libraryStartup", "yanamix.probe.libraryStartup.outputDir").forEach { name ->
        val probePropertyValue =
            providers.systemProperty(name).orElse(providers.gradleProperty(name)).orNull
        if (probePropertyValue != null) {
            systemProperty(name, probePropertyValue)
            expectedProbeProperties.setProperty(name, probePropertyValue)
        }
    }
    val writer = StringWriter()
    expectedProbeProperties.store(writer, null)
    val encoded = writer.toString().lineSequence().filterNot { it.startsWith("#") }.joinToString("\n")
    environment("YANAMIX_TEST_LIBRARY_STARTUP_PROPERTIES", encoded)
}
