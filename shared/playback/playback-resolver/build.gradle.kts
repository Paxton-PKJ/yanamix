plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.playback.resolver"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.datasource.datasourceApi)
            implementation(projects.shared.domain)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(projects.shared.playback.playbackTesting)
        }
    }
}
