plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

// MediaMP 后端模块：本仓库唯一允许 import org.openani.mediamp.* 的位置
// （docs/01-initial-project-structure.md 播放器后端边界条款）。
// 依赖走 Maven Central 官方发布物（版本集中在 gradle/libs.versions.toml 的 mediamp），不复制 MediaMP 源码。
// Windows 使用 mpv Render API，Android 使用 ExoPlayer；上游实现只出现在对应平台 source set。
kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.videoplayer.backend.mediamp"
        withHostTest {}
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.domain)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            api(libs.koin.core)
            implementation(libs.kotlinx.coroutines.core)
            // 两个平台的 MediampVideoSurface 都使用 Compose；插件也会检查 commonMain 的 runtime。
            implementation(libs.compose.runtime)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.testJunit)
            implementation(libs.kotlinx.coroutines.test)
        }
        getByName("androidMain") {
            dependencies {
                implementation(libs.mediamp.api)
                implementation(libs.mediamp.exoplayer)
                implementation(libs.androidx.media3.exoplayer)
                implementation(libs.androidx.media3.exoplayer.hls)
                implementation(libs.androidx.media3.ui)
                implementation(libs.compose.ui)
            }
        }
        getByName("androidHostTest") {
            dependencies {
                implementation(libs.kotlin.testJunit)
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        getByName("desktopMain") {
            dependencies {
                implementation(projects.shared.platform.api)
                implementation(libs.mediamp.api)
                implementation(libs.mediamp.mpv)
                implementation(libs.compose.runtime)
                implementation(libs.compose.foundation)
                implementation(libs.compose.ui)
            }
        }
        getByName("desktopTest") {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotlinx.coroutines.test)
                // Test-only: end-to-end playback origin validation check across EmbyDatasource -> DefaultPlaybackResolver -> MediampLoadSession.
                implementation(projects.datasource.datasourceApi)
                implementation(projects.datasource.emby)
                implementation(projects.shared.domain)
                implementation(projects.shared.platform.api)
                implementation(projects.shared.playback.playbackResolver)
                // 真实 surface 夹具用公开 ComposeWindow + 公开 MediampVideoSurface 装配渲染环境
                // （MediaMP 0.5 Windows 首次 open 依赖实际 SkiaLayer redrawer，无 surface 会停在 Opening）。
                // 0.5.1 起上游把 compose-ui-test-junit4 从 desktopMain 移到 desktopTest（Compose 运行时
                // 本身仍在 desktopMain），下游测试须自行声明所需测试依赖，不能依赖偶然传递。
                implementation(compose.desktop.currentOs)
                // 夹具在 Swing EDT（Dispatchers.Swing）上创建/销毁窗口；ui-desktop 只传递 coroutines-core，
                // 该调度器需显式声明（与 app/desktop 的装配一致）。
                implementation(libs.kotlinx.coroutinesSwing)
                // 冒烟测试用真实 native runtime（zero-config classpath 提取），验证适配器against真实 libmpv。
                runtimeOnly(libs.mediamp.mpv.runtime.windows.x64)
            }
        }
    }
}

// 截图取证测试要按渲染后端各跑一例（默认 D3D 与 OpenGL）。Skiko 的后端由 `skiko.renderApi` 系统属性或
// `SKIKO_RENDER_API` 环境变量在**类初始化前**决定，Gradle 守护进程的 -D/环境变量不会自动进入 Test worker，
// 因此这里显式把宿主端的 `-Pyanamix.skiko.renderApi=...`（或 `YANAMIX_SKIKO_RENDER_API`）转发进 worker——
// 与 app/desktop 的图形矩阵测试同一口径。默认不设置时完全不注入，走 Skiko 自身默认（Windows 为 DIRECT3D）。
val requestedSkikoRenderApi: String? =
    (findProperty("yanamix.skiko.renderApi") as String?) ?: System.getenv("YANAMIX_SKIKO_RENDER_API")
tasks.withType<Test>().configureEach {
    if (!requestedSkikoRenderApi.isNullOrBlank()) {
        environment("SKIKO_RENDER_API", requestedSkikoRenderApi)
        systemProperty("skiko.renderApi", requestedSkikoRenderApi)
    }
}
