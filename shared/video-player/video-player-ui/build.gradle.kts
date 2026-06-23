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
    }
}
