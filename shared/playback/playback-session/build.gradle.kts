plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.datasource.datasourceApi)
            implementation(projects.shared.domain)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
        }
        commonTest.dependencies {
            implementation(projects.shared.playback.playbackTesting)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
