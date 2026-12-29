plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // api：PlayerMediaSource 等类型出现在本模块的公开签名上（versionTitle/versionTags、
            // MediaSelectSheet 参数），消费方需要能解析这些类型。
            api(projects.shared.videoPlayer.videoPlayerApi)
            implementation(projects.shared.ui.foundation)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
        }
    }
}
