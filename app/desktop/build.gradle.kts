import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.gradle.api.tasks.JavaExec
import java.io.File
import java.util.Properties
import org.gradle.jvm.tasks.Jar

plugins {
    id("yanamix.jvm.desktop")
    id("yanamix.compose.multiplatform")
}

dependencies {
    implementation(project(":shared:app-shell"))
    implementation(project(":shared:data"))
    implementation(project(":shared:platform:desktop"))
    implementation(project(":shared:danmaku:danmaku-ui"))
    implementation(project(":shared:video-player:video-player-api"))
    implementation(project(":shared:video-player:video-player-backend-mpv"))
    implementation(project(":shared:video-player:video-player-backend-mediamp"))
    implementation(project(":datasource:emby"))

    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutinesSwing)

    // Windows 自定义标题栏：通过 JNA 接管窗口过程（WM_NCCALCSIZE / WM_NCHITTEST），
    // 在隐藏系统标题栏的同时保留 DWM 提供的系统窗口动画、阴影、Aero Snap 与原生缩放。
    implementation(libs.jna)
    implementation(libs.jna.platform)

    // MediaMP Windows x64 native runtime（libmpv/ffmpeg/mediampv.dll）：仅运行期需要，
    // MpvMediampPlayer 首次创建时从该 classpath jar 零配置解包 DLL。0.5.1 的该制品发布声明为
    // Apache-2.0 + LGPL-2.1-or-later（0.3/0.4 的 GPLv3 声明不适用）。与旧后端的 Paxton-PKJ
    // LGPL libmpv 互不冲突——单次进程只初始化被选后端。
    runtimeOnly(libs.mediamp.mpv.runtime.windows.x64)

    testImplementation(kotlin("test"))
    testImplementation(project(":shared:data-testing"))
    // B3a 真实 PlayerRoute 生命周期集成测试（MediampPlayerRouteLifecycleTest）：组合生产 PlayerRoute，
    // 需要直接引用 feature:player 的公开 Composable，以及其签名里出现的 domain / platform-api 类型。
    // app-shell 对 feature:player 是 implementation 依赖（不传递），故此处显式声明测试所需的最小子集。
    testImplementation(project(":shared:feature:player"))
    testImplementation(project(":shared:domain"))
    testImplementation(project(":shared:danmaku:danmaku-api"))
    testImplementation(project(":shared:platform:api"))
    testImplementation(libs.junit)
    // A 轮记录的 Skiko 告警（Coil 3.5.0 的 skiko 依赖被提升到 0.150.1）不能只靠依赖图关闭：同窗测试
    // 用 Coil 3.5 在提升后的 Skiko 上真实解码本地图片并与 MediaMP surface 共存于同一 ComposeWindow。
    testImplementation(libs.coil.core)
    testImplementation(libs.coil.compose)
}

val unpackWindowsLibmpv = ":shared:video-player:video-player-backend-mpv:unpackWindowsLibmpv"
val windowsLibmpvBinDir = rootProject.layout.projectDirectory.dir(
    "shared/video-player/video-player-backend-mpv/build/generated/libmpv/windows-x86_64/bin",
)
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use(::load)
    }
}
// Skiko 0.150.1 FrameWatcher explicitly requests GC every 30s after >1000 frames.
// Retain that collection while avoiding G1Full on the rendering threads; see
// docs/adr/9b8c2284-ecfd-49f1-a85f-04112483fb36-desktop-concurrent-explicit-gc.md.
// Resolve explicit diagnostic overrides before Compose appends its launcher arguments.
// Otherwise a later default +flag can silently defeat an earlier baseline -flag.
val desktopGcConcurrent = providers.gradleProperty("yanamix.experiment.explicitGcMode").map { raw ->
    val mode = raw.trim().lowercase()
    require(mode == "baseline" || mode == "concurrent") { "explicitGcMode requires baseline or concurrent" }
    mode == "concurrent"
}.orElse(providers.gradleProperty("yanamix.diagnostics.concurrentGc").map { raw ->
    require(raw == "true" || raw == "false") { "diagnostic concurrentGc requires true or false" }
    raw == "true"
}.orElse(true))
val desktopGcJvmArgs = if (System.getProperty("os.name").startsWith("Windows"))
    listOf(if (desktopGcConcurrent.get()) "-XX:+ExplicitGCInvokesConcurrent" else "-XX:-ExplicitGCInvokesConcurrent") else emptyList()
tasks.withType<Test>().configureEach { jvmArgs(desktopGcJvmArgs) }

val desktopCacheDir = localProperties.getProperty("yanamix.desktop.cacheDir")
    ?.takeIf { it.isNotBlank() }
    ?.let { configuredPath ->
        File(configuredPath).let { file ->
            if (file.isAbsolute) file else rootProject.file(configuredPath)
        }.absolutePath
    }

tasks.withType<JavaExec>().configureEach {
    val backendProperty = providers.gradleProperty("yanamix.player.backend")
    // 经典 Windows --wid 后端准备退役。显式选择 MediaMP 的开发进程只使用其 Maven runtime，
    // 不把另一套 libmpv/FFmpeg 放到 DLL 搜索路径。未指定时仍需尊重应用内持久化的后端选择。
    if (!backendProperty.orNull?.trim().equals("mediamp", ignoreCase = true)) {
        dependsOn(unpackWindowsLibmpv)
        jvmArgs("-Dyanamix.mpv.windows.dll=${windowsLibmpvBinDir.file("libmpv-2.dll").asFile.absolutePath}")
        environment(
            "PATH",
            windowsLibmpvBinDir.asFile.absolutePath + System.getProperty("path.separator") + System.getenv("PATH").orEmpty(),
        )
    }
    desktopCacheDir?.let { jvmArgs("-Dyanamix.desktop.cacheDir=$it") }
    val gcCandidateMode = providers.gradleProperty("yanamix.experiment.explicitGcMode")
    val captureProfile = providers.gradleProperty("yanamix.diagnostics.captureProfile")
    val unifiedCaptureDir = providers.gradleProperty("yanamix.diagnostics.captureDir")
    val unifiedCaptureMode = providers.gradleProperty("yanamix.diagnostics.captureMode")
    val skikoAgent = providers.gradleProperty("yanamix.diagnostics.skikoAgent")
    val diagnosticConcurrentGc = providers.gradleProperty("yanamix.diagnostics.concurrentGc")
    // 诊断自动播放场景（只随统一采集）：mediaId=<id>;startMs=<ms>;endMs=<ms>;segments=on,off,...
    val playbackScenario = providers.gradleProperty("yanamix.diagnostics.playbackScenario")
    val isApplicationRun = name == "run"
    val gcCandidateWorktree = rootProject.layout.projectDirectory.asFile.absolutePath
    // 弹幕/视频诊断实验透传：与上面 backend 同一写法（配置缓存友好，执行期求值），不传即不覆盖生产取值。
    // dev 已随启动卡顿收尾删除 blur/卡片/停图实验，这里只保留弹幕分支仍在读取的属性。
    val experimentProperties = listOf(
        // 弹幕运动模式单变量对照（临时诊断，见 danmaku-ui 的 DanmakuMotionMode）：
        // `gradlew :app:desktop:run -Pyanamix.experiment.danmakuMode=baseline|clock|preflight|both`，
        // 透传为同名 JVM 系统属性。不传即走生产默认（both）；非法显式值由 danmaku-ui 构造期显式报错。
        // 实验结束后连同 danmaku-ui 的模式分支、desktop/android actual 一并删除。
        "yanamix.experiment.danmakuMode",
        // Window VBlank is the default; this property retains an explicit Compose diagnostic override.
        "yanamix.experiment.danmakuFrameSource",
        // Ordinary Windows x64 Host uses atlas; explicit compose retains the comparison path.
        "yanamix.experiment.danmakuTextRenderer",
        // 弹幕原始帧探针（临时诊断，见 danmaku-ui 的 DanmakuFrameTrace）：
        // `gradlew :app:desktop:run -Pyanamix.experiment.danmakuTraceDir=<目录>`，透传为同名 JVM 系统属性。
        // 不传即不创建探针（默认关闭，零采样/零 IO）；显式空白/非法目录由 danmaku-ui 平台工厂期显式报错。
        // 实验结束后连同 danmaku-ui 的探针接口/desktop actual 一并删除。
        "yanamix.experiment.danmakuTraceDir",
        // 视频绘制层默认启用；保留旧属性供诊断对照（见 VideoDrawLayerExperiment）：
        // `gradlew :app:desktop:run -Pyanamix.experiment.videoDrawLayer=false` 可显式关闭。
        // 不传即默认启用；显式非法值由
        // video-player-ui 解析期显式报错。仅隔离视频节点自身 draw invalidation，不保证收益。
        // 普通启动不需要该属性。
        "yanamix.experiment.videoDrawLayer",
    ).map { name -> name to providers.gradleProperty(name) }
    jvmArgumentProviders.add(
        CommandLineArgumentProvider {
            buildList {
                if (isApplicationRun) {
                    unifiedCaptureDir.orNull?.let { directory ->
                        require(directory.isNotBlank()) { "yanamix.diagnostics.captureDir requires a directory" }
                        require(!gcCandidateMode.isPresent && !captureProfile.isPresent) {
                            "Unified capture cannot be combined with GC experiment properties"
                        }
                        add("-Dyanamix.diagnostics.captureDir=$directory")
                        unifiedCaptureMode.orNull?.let { mode ->
                            require(mode == "full" || mode == "light") { "diagnostic captureMode requires full or light" }
                            add("-Dyanamix.diagnostics.captureMode=$mode")
                        }
                        playbackScenario.orNull?.let { add("-Dyanamix.diagnostics.playbackScenario=$it") }
                        diagnosticConcurrentGc.orNull?.let { flag ->
                            require(flag == "true" || flag == "false") { "diagnostic concurrentGc requires true or false" }
                            add(if (flag == "true") "-XX:+ExplicitGCInvokesConcurrent" else "-XX:-ExplicitGCInvokesConcurrent")
                        }
                        skikoAgent.orNull?.let { agent ->
                            add("--add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED")
                            add("--add-exports=java.base/jdk.internal.org.objectweb.asm.commons=ALL-UNNAMED")
                            add("-javaagent:$agent=$directory")
                        }
                    }
                    require(!skikoAgent.isPresent || unifiedCaptureDir.isPresent) { "Skiko agent requires unified capture" }
                    require(!unifiedCaptureMode.isPresent || unifiedCaptureDir.isPresent) { "Capture mode requires unified capture" }
                    require(!diagnosticConcurrentGc.isPresent || unifiedCaptureDir.isPresent) { "diagnostic concurrentGc requires unified capture" }
                    require(!playbackScenario.isPresent || unifiedCaptureDir.isPresent) { "Playback scenario requires unified capture" }
                    captureProfile.orNull?.let { raw ->
                        val profile = raw.trim().lowercase()
                        require(profile == "gc" || profile == "stalls") {
                            "yanamix.diagnostics.captureProfile must be gc or stalls"
                        }
                        require(gcCandidateMode.isPresent) {
                            "yanamix.diagnostics.captureProfile requires yanamix.experiment.explicitGcMode"
                        }
                        add("-Dyanamix.diagnostics.captureProfile=$profile")
                    }
                    gcCandidateMode.orNull?.let { raw ->
                        val mode = raw.trim().lowercase()
                        require(mode == "baseline" || mode == "concurrent") {
                            "yanamix.experiment.explicitGcMode must be baseline or concurrent"
                        }
                        add(if (mode == "concurrent") "-XX:+ExplicitGCInvokesConcurrent" else "-XX:-ExplicitGCInvokesConcurrent")
                        add("-Dyanamix.experiment.explicitGcMode=$mode")
                        add("-Dyanamix.diagnostics.gcCandidateWorktree=$gcCandidateWorktree")
                    }
                }
                backendProperty.orNull?.let { add("-Dyanamix.player.backend=$it") }
                experimentProperties.forEach { (name, provider) ->
                    provider.orNull?.let { add("-D$name=$it") }
                }
            }
        },
    )
    // 启动探针（plan.md Task 1）：只透传这两个具名属性到实际 JavaExec JVM，不批量转发系统属性。
    // -D 优先，-P 等价；Provider 在配置时读取且由配置缓存跟踪，未设置时不注入（生产默认关闭）。
    listOf("yanamix.probe.libraryStartup", "yanamix.probe.libraryStartup.outputDir").forEach { name ->
        providers.systemProperty(name).orElse(providers.gradleProperty(name)).orNull?.let { value ->
            systemProperty(name, value)
        }
    }
}

// 图形测试的 Skiko 渲染后端选择：Gradle daemon 的 -D 与环境变量**不会**自动进入 Test worker，这里显式
// 把宿主端 `YANAMIX_SKIKO_RENDER_API`（或 `-Pyanamix.skiko.renderApi=...`）转发成 worker 的
// `SKIKO_RENDER_API` 环境变量与 `skiko.renderApi` 系统属性——两者都是 Skiko 的公开配置入口。默认不设置
// 时完全不注入，走 Skiko 自身默认（Windows 为 DIRECT3D）。
val requestedSkikoRenderApi: String? =
    (findProperty("yanamix.skiko.renderApi") as String?) ?: System.getenv("YANAMIX_SKIKO_RENDER_API")
tasks.withType<Test>().configureEach {
    if (!requestedSkikoRenderApi.isNullOrBlank()) {
        environment("SKIKO_RENDER_API", requestedSkikoRenderApi)
        systemProperty("skiko.renderApi", requestedSkikoRenderApi)
    }
}

// Explicit controlled playback comparisons use the same production Host/JAR and separate JVMs.
// These tasks never launch main(), load a user profile, or enter the ordinary test task by accident.
val atlasCaptureAgentClasses = layout.buildDirectory.dir("atlas-capture-agent/classes")
val atlasCaptureAgentSource = providers.gradleProperty("yanamix.atlas.agentSource")
    .map { File(it) }.orElse(rootProject.layout.projectDirectory.file("tools/diagnostics/SkikoAgent.java").asFile)
val compileAtlasCaptureAgent by tasks.registering(Exec::class) {
    inputs.file(atlasCaptureAgentSource)
    outputs.dir(atlasCaptureAgentClasses)
    val target = atlasCaptureAgentClasses.get().asFile
    doFirst { target.mkdirs() }
    commandLine("${System.getProperty("java.home")}/bin/javac.exe",
        "--add-exports", "java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED",
        "--add-exports", "java.base/jdk.internal.org.objectweb.asm.commons=ALL-UNNAMED",
        "-d", target.absolutePath, atlasCaptureAgentSource.get().absolutePath)
}
val atlasCaptureAgentJar by tasks.registering(Jar::class) {
    dependsOn(compileAtlasCaptureAgent)
    from(atlasCaptureAgentClasses)
    archiveFileName.set("atlas-playback-capture-agent.jar")
    destinationDirectory.set(layout.buildDirectory.dir("atlas-capture-agent"))
    manifest.attributes["Premain-Class"] = "yanamix.diagnostics.SkikoAgent"
}
tasks.named<Test>("test") { exclude("**/MediampAtlasPlaybackTest*", "**/AtlasCoroutineEnvironmentTest*") }
tasks.register<Test>("atlasCoroutineEnvironmentTest") {
    val ordinary = tasks.named<Test>("test").get()
    dependsOn("testClasses")
    testClassesDirs = ordinary.testClassesDirs
    classpath = ordinary.classpath
    filter.includeTestsMatching("me.paxton.yanamix.diagnostics.AtlasCoroutineEnvironmentTest")
    outputs.upToDateWhen { false }
}
tasks.withType<Test>().matching {
    it.name in setOf("atlasPlaybackCompose", "atlasPlaybackDefault", "atlasCoroutineEnvironmentTest")
}.configureEach {
    // Gradle Test enables -ea, which also enables coroutines' auto debug mode.
    // Ordinary run has assertions disabled. Keep test assertions and align only
    // the coroutine debug setting; on remains a fresh-JVM diagnostic control.
    val coroutineDebug = providers.gradleProperty("yanamix.atlas.coroutineDebug").orElse("off").get()
    require(coroutineDebug == "off" || coroutineDebug == "on") { "atlas coroutineDebug requires off or on" }
    systemProperty("yanamix.atlas.expectedCoroutineDebug", coroutineDebug)
    systemProperty("kotlinx.coroutines.debug", coroutineDebug)
    providers.gradleProperty("yanamix.atlas.gpuResourceCacheLimit").orNull?.let { value ->
        require(value.toLongOrNull()?.let { it >= 0L } == true) { "atlas gpuResourceCacheLimit requires nonnegative bytes" }
        systemProperty("yanamix.atlas.expectedGpuResourceCacheLimit", value)
        // Explicit diagnostic only; absent leaves Skiko's ordinary policy intact.
        systemProperty("skiko.gpu.resourceCacheLimit", value)
    }
}
for ((taskName, mode) in listOf("atlasPlaybackCompose" to "compose", "atlasPlaybackDefault" to "atlas")) {
    tasks.register<Test>(taskName) {
        if (taskName == "atlasPlaybackDefault") mustRunAfter("atlasPlaybackCompose")
        val ordinary = tasks.named<Test>("test").get()
        dependsOn("testClasses", atlasCaptureAgentJar)
        testClassesDirs = ordinary.testClassesDirs
        classpath = ordinary.classpath
        filter.includeTestsMatching("me.paxton.yanamix.diagnostics.MediampAtlasPlaybackTest")
        val captureRoot = providers.gradleProperty("yanamix.atlas.captureRoot")
            .orElse(layout.buildDirectory.dir("atlas-playback-fixtures").map { it.asFile.absolutePath }).get()
        val directory = File(captureRoot, mode).absolutePath
        val captureDirectory = File(directory)
        doFirst {
            check(!captureDirectory.exists()) { "Preserve the previous playback capture; choose a new yanamix.atlas.captureRoot" }
            check(captureDirectory.mkdirs()) { "Cannot create playback capture directory: $captureDirectory" }
        }
        outputs.upToDateWhen { false }
        systemProperty("yanamix.atlas.captureDir", directory)
        systemProperty("yanamix.atlas.expected", mode)
        systemProperty("yanamix.atlas.seconds", providers.gradleProperty("yanamix.atlas.seconds").orElse("180").get())
        // Explicit first-use diagnostic inputs; ordinary playback and existing comparisons are unchanged.
        systemProperty("yanamix.atlas.corpus", providers.gradleProperty("yanamix.atlas.corpus").orElse("product").get())
        systemProperty("yanamix.atlas.rasterDetail", providers.gradleProperty("yanamix.atlas.rasterDetail").orElse("false").get())
        providers.gradleProperty("yanamix.atlas.initialWidthPrefetch").orNull?.let { value ->
            require(value == "true" || value == "false") { "atlas initialWidthPrefetch requires true or false" }
            systemProperty("yanamix.experiment.danmakuInitialWidthPrefetch", value)
        }
        providers.gradleProperty("yanamix.atlas.continuousWidthPrefetch").orNull?.let { value ->
            require(value == "true" || value == "false") { "atlas continuousWidthPrefetch requires true or false" }
            systemProperty("yanamix.experiment.danmakuContinuousWidthPrefetch", value)
        }
        providers.gradleProperty("yanamix.atlas.cohortWidthPrefetch").orNull?.let { value ->
            require(value == "true" || value == "false") { "atlas cohortWidthPrefetch requires true or false" }
            systemProperty("yanamix.experiment.danmakuCohortWidthPrefetch", value)
        }
        systemProperty("yanamix.atlas.media", providers.gradleProperty("yanamix.atlas.media")
            .orElse("").get())
        systemProperty("yanamix.atlas.presentMon", providers.gradleProperty("yanamix.atlas.presentMon")
            .orElse("").get())
        systemProperty("yanamix.atlas.pythonw", providers.gradleProperty("yanamix.atlas.pythonw").orElse("").get())
        systemProperty("yanamix.experiment.danmakuFrameSource", "vblank")
        systemProperty("yanamix.diagnostics.captureDir", directory)
        systemProperty("yanamix.diagnostics.captureMode", providers.gradleProperty("yanamix.atlas.captureMode").orElse("light").get())
        if (mode == "compose") systemProperty("yanamix.experiment.danmakuTextRenderer", "compose")
        providers.gradleProperty("yanamix.atlas.concurrentGc").orNull?.let { value ->
            require(value == "true" || value == "false") { "atlas concurrentGc requires true or false" }
            jvmArgs(if (value == "true") "-XX:+ExplicitGCInvokesConcurrent" else "-XX:-ExplicitGCInvokesConcurrent")
        }
        // Diagnostic control on the same fixture: retain JFR/frame/PresentMon capture
        // while omitting method instrumentation to quantify observer interference.
        val methodObserver = providers.gradleProperty("yanamix.atlas.methodObserver").orElse("true").get()
        require(methodObserver == "true" || methodObserver == "false") { "atlas methodObserver requires true or false" }
        systemProperty("yanamix.atlas.methodObserver", methodObserver)
        val requestedTailTrigger = providers.gradleProperty("yanamix.atlas.tailTrigger").orElse("false").get()
        require(requestedTailTrigger == "true" || requestedTailTrigger == "false") { "atlas tailTrigger requires true or false" }
        val tailTrigger = if (mode == "atlas") requestedTailTrigger else "false"
        require(tailTrigger != "true" || methodObserver == "true") { "tailTrigger requires the method observer" }
        doFirst {
            require(requestedTailTrigger != "true" || mode == "atlas") { "tailTrigger requires the atlas fixture" }
        }
        systemProperty("yanamix.atlas.tailTrigger", tailTrigger)
        if (methodObserver == "true") {
            jvmArgs("--add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED",
                "--add-exports=java.base/jdk.internal.org.objectweb.asm.commons=ALL-UNNAMED",
                "-javaagent:${atlasCaptureAgentJar.get().archiveFile.get().asFile.absolutePath}=$directory")
        }
    }

}

// 免安装发行版（createDistributable / packageDistributionForCurrentOS）不会经由 run 任务注入 dll 路径，
// 因此把整套 Windows libmpv 运行时 dll 同步进 Compose appResources 的 windows-x64 子目录。Compose Desktop
// 仅在 Windows 目标打包时纳入该子目录，运行时经 compose.application.resources.dir 暴露（见 WindowsMpvNativeApi）。
val appResourcesRoot = layout.buildDirectory.dir("appResources")
val syncWindowsLibmpvAppResources by tasks.registering(Sync::class) {
    dependsOn(unpackWindowsLibmpv)
    from(windowsLibmpvBinDir)
    into(appResourcesRoot.map { it.dir("windows-x64") })
}

tasks.matching { it.name == "prepareAppResources" }.configureEach {
    dependsOn(syncWindowsLibmpvAppResources)
}

compose.desktop {
    application {
        mainClass = "me.paxton.yanamix.MainKt"
        jvmArgs += desktopGcJvmArgs

        nativeDistributions {
            appResourcesRootDir.set(appResourcesRoot)
            // SQLDelight 桌面缓存走 JdbcSqliteDriver（见 shared/data desktop CacheDriverFactory），
            // 依赖 java.sql.DriverManager。jlink 生成的精简运行时默认不含 java.sql，导致内嵌 JRE
            // 启动即报 "failed to launch jvm / java/sql/DriverManager"。以下模块为 Gradle
            // suggestModules 任务对本应用运行时依赖的检测结果，显式声明后 jlink 才会纳入。
            modules("java.instrument", "java.management", "java.sql", "jdk.unsupported")
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "me.paxton.yanamix"
            packageVersion = libs.versions.yanamix.app.get()
        }
    }
}
