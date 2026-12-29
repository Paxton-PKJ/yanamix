plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
    id("yanamix.compose.desktop-test")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.platform.api)
            // mpv 后端日志源的数据契约（MpvLogStore / MpvLogEntry / MpvLogSink）。
            // 依赖的是播放器的**诊断契约**模块（叶子模块，仅依赖 coroutines），不是任何平台后端实现——
            // 故本模块不会因新增平台 mpv 后端而改动。
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(projects.shared.ui.foundation)
            implementation(libs.koin.compose)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.material.icons.core)
            implementation(libs.compose.material.icons.extended)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
        desktopTest.dependencies {
            implementation(compose.desktop.currentOs)
        }
    }
}
