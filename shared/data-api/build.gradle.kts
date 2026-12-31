plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.shared.domain)
            api(projects.shared.platform.api)
            api(projects.shared.danmaku.danmakuApi)
            api(projects.shared.videoPlayer.videoPlayerApi)
            api(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
