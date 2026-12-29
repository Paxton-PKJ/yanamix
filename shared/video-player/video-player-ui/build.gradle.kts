plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.videoplayer.ui"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(projects.shared.ui.foundation)
            implementation(projects.shared.ui.adaptive)
            implementation(projects.shared.ui.mediaselect)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.material.icons.extended)
            implementation(libs.compose.ui)
            implementation(libs.kotlinx.coroutines.core)
        }
        desktopMain.dependencies {
            implementation(libs.jna)
            implementation(libs.jna.platform)
        }
        getByName("desktopTest") {
            dependencies {
                implementation(libs.kotlin.test)
                // 离屏渲染真实像素，用于验证进度条缓冲段确实可见——曾出现「编译通过但被 Slider
                // 的 inactive track 完全遮住」的情况，只有实测像素能证伪这类问题。
                implementation(compose.desktop.currentOs)
                @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
                implementation(compose.uiTest)
                // 全页锁定用例需要一个可控 MediaPlayer（能力位、surface 绑定计数），复用既有 fake 后端，
                // 避免在 UI 模块里再养一份必然漂移的手写桩。
                implementation(projects.shared.videoPlayer.videoPlayerBackendFake)
            }
        }
    }
}
