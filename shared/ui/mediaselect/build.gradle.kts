plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // versionTitle、versionTags 和 versionDisplayNames 的公开签名使用 MediaSourceInfo。
            api(projects.shared.videoPlayer.videoPlayerApi)
            implementation(projects.shared.ui.foundation)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
        }
    }
}
