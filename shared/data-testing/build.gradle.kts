plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.data.testing"
    }

    sourceSets {
        commonMain.dependencies {
            api(projects.shared.dataApi)
            api(projects.shared.dataPlaybackApi)
            api(projects.shared.dataDanmakuApi)
            implementation(projects.shared.data)
            implementation(projects.shared.domain)
            implementation(projects.shared.platform.api)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(projects.shared.danmaku.danmakuApi)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.koin.core)
        }
    }
}
