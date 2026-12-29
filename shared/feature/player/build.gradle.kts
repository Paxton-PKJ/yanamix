plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.feature.player"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.domain)
            implementation(projects.shared.data)
            implementation(projects.shared.platform.api)
            implementation(projects.shared.ui.foundation)
            implementation(projects.shared.ui.adaptive)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(projects.shared.videoPlayer.videoPlayerUi)
            implementation(projects.shared.danmaku.danmakuApi)
            implementation(projects.shared.danmaku.danmakuUi)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.material.icons.extended)
            implementation(libs.compose.ui)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.shared.videoPlayer.videoPlayerBackendFake)
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        // 截图默认保存到系统「图片」目录下的本应用文件夹：桌面实现用 JNA 的 Known Folder API 解析
        // （尊重 OneDrive / 图片目录重定向），故仅 desktopMain 需要 jna-platform，**不进 commonMain**。
        desktopMain.dependencies {
            implementation(libs.jna.platform)
        }
        // 桌面端平台保存器的文件级语义（原子替换、原件保全、不加扩展名）必须真写文件才测得出来，
        // 故需要 desktopTest 源集；不需要额外的运行期依赖。
        getByName("desktopTest") {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotlinx.coroutines.test)
                // 全页锁定外壳（PlayerPageLockFrame）要在 error / loading 内容下离屏渲染，验证解除入口不丢。
                implementation(compose.desktop.currentOs)
                @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
                implementation(compose.uiTest)
            }
        }
    }
}
