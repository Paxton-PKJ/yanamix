plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
    id("yanamix.compose.desktop-test")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.domain)
            implementation(projects.shared.dataApi)
            implementation(projects.shared.dataPlaybackApi)
            implementation(projects.shared.dataDanmakuApi)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(projects.shared.danmaku.danmakuApi)
            implementation(projects.shared.ui.foundation)
            implementation(projects.shared.ui.adaptive)
            implementation(projects.shared.platform.api)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.material.icons.extended)
            implementation(libs.compose.ui)
            implementation(libs.reorderable)
        }
        commonTest.dependencies {
            implementation(projects.shared.dataTesting)
            implementation(libs.kotlinx.coroutines.test)
        }
        desktopTest.dependencies {
            implementation(compose.desktop.currentOs)
        }
    }
}
