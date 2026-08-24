import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.gradle.api.tasks.JavaExec
import java.io.File
import java.util.Properties

plugins {
    id("yanamix.jvm.desktop")
    id("yanamix.compose.multiplatform")
}

dependencies {
    implementation(project(":shared:app-shell"))
    implementation(project(":shared:data"))
    implementation(project(":shared:platform:desktop"))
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

    // MediaMP Windows x64 native runtime（libmpv/ffmpeg/mediampv.dll，GPLv3）：仅运行期需要，
    // MpvMediampPlayer 首次创建时从该 classpath jar 零配置解包 DLL。与旧后端的 Paxton-PKJ LGPL
    // libmpv 互不冲突——单次进程只初始化被选后端。
    runtimeOnly(libs.mediamp.mpv.runtime.windows.x64)

    testImplementation(kotlin("test"))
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
val desktopCacheDir = localProperties.getProperty("yanamix.desktop.cacheDir")
    ?.takeIf { it.isNotBlank() }
    ?.let { configuredPath ->
        File(configuredPath).let { file ->
            if (file.isAbsolute) file else rootProject.file(configuredPath)
        }.absolutePath
    }

tasks.withType<JavaExec>().configureEach {
    dependsOn(unpackWindowsLibmpv)
    jvmArgs("-Dyanamix.mpv.windows.dll=${windowsLibmpvBinDir.file("libmpv-2.dll").asFile.absolutePath}")
    desktopCacheDir?.let { jvmArgs("-Dyanamix.desktop.cacheDir=$it") }
    // 播放器后端切换透传：`gradlew :app:desktop:run -Pyanamix.player.backend=mpv` 切回旧 --wid 后端；
    // 缺省走 main.kt 的默认（mediamp）。providers.gradleProperty 为配置缓存友好写法（属性值
    // 变化会正确失效缓存），argument provider 在执行期求值。
    val backendProperty = providers.gradleProperty("yanamix.player.backend")
    // 临时性能实验透传（缺陷 ④ blur 单变量 A/B/C）：
    // `gradlew :app:desktop:run -Pyanamix.experiment.blurDp=0`。不传即完全不覆盖生产取值。
    // 与上面 backend 同一写法（配置缓存友好，执行期求值）。实验结束后连同 BlurExperiment 一起删除。
    // 逐站点 blur 覆盖：名字与 BlurExperiment.BlurSite.propertySuffix 一一对应。
    val experimentProperties = listOf(
        "yanamix.experiment.blurDp",
        "yanamix.experiment.blurDp.shell",
        "yanamix.experiment.blurDp.libraryHero",
        "yanamix.experiment.blurDp.personPhoto",
        "yanamix.experiment.solidContent",
        // 缺陷 C2 归因（CardRenderExperiment）：卡片级离屏合成开关 + 按路由停图。
        "yanamix.experiment.noImages",
        "yanamix.experiment.imageFilter",
        // ADR-0051 A/B（StorageDispatcherExperiment）：仓储读写复原到调用方（主线程）调度器。
        "yanamix.experiment.storageMainThread",
    ).map { name -> name to providers.gradleProperty(name) }
    jvmArgumentProviders.add(
        CommandLineArgumentProvider {
            buildList {
                backendProperty.orNull?.let { add("-Dyanamix.player.backend=$it") }
                experimentProperties.forEach { (name, provider) ->
                    provider.orNull?.let { add("-D$name=$it") }
                }
            }
        },
    )
    environment(
        "PATH",
        windowsLibmpvBinDir.asFile.absolutePath + System.getProperty("path.separator") + System.getenv("PATH").orEmpty(),
    )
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

        nativeDistributions {
            appResourcesRootDir.set(appResourcesRoot)
            // SQLDelight 桌面缓存走 JdbcSqliteDriver（见 shared/data desktop CacheDriverFactory），
            // 依赖 java.sql.DriverManager。jlink 生成的精简运行时默认不含 java.sql，导致内嵌 JRE
            // 启动即报 "failed to launch jvm / java/sql/DriverManager"。以下模块为 Gradle
            // suggestModules 任务对本应用运行时依赖的检测结果，显式声明后 jlink 才会纳入。
            modules("java.instrument", "java.management", "java.sql", "jdk.unsupported")
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "me.paxton.yanamix"
            packageVersion = "1.0.0"
        }
    }
}
