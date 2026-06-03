plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.serialization")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.data"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.datasource.datasourceApi)
            implementation(projects.shared.domain)
            implementation(projects.shared.platform.api)
            implementation(projects.shared.playback.playbackResolver)
            implementation(projects.shared.playback.playbackSession)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.koin.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(projects.shared.playback.playbackTesting)
        }
    }
}
