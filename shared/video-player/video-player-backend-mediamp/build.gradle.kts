plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

// MediaMP 后端模块：本仓库唯一允许 import org.openani.mediamp.* 的位置
// （docs/01-initial-project-structure.md 播放器后端边界条款）。
// 依赖走 Maven Central 官方发布物（版本集中在 gradle/libs.versions.toml 的 mediamp），不复制 MediaMP 源码。
// 当前仅提供 Windows x64 的桌面实现；其他平台后续接入时在对应 source set 增加实现与 runtime 依赖即可。
kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.videoplayer.backend.mediamp"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            api(libs.koin.core)
            implementation(libs.kotlinx.coroutines.core)
            // Compose 编译器插件作用于本模块全部 target；commonMain 需 runtime 兜底
            // （desktopMain 的 MediampVideoSurface 为 @Composable，Android 端虽无 Composable
            // 也会被插件校验 classpath）。
            implementation(libs.compose.runtime)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlin.testJunit)
            implementation(libs.kotlinx.coroutines.test)
        }
        getByName("desktopMain") {
            dependencies {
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
                // 冒烟测试用真实 native runtime（zero-config classpath 提取），验证适配器against真实 libmpv。
                runtimeOnly(libs.mediamp.mpv.runtime.windows.x64)
            }
        }
    }
}
