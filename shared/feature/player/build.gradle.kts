plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.feature.player"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.domain)
            implementation(projects.shared.data)
            implementation(projects.shared.platform.api)
            implementation(projects.shared.ui.foundation)
            implementation(projects.shared.ui.adaptive)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(projects.shared.videoPlayer.videoPlayerUi)
            implementation(projects.shared.danmaku.danmakuApi)
            implementation(projects.shared.danmaku.danmakuUi)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.material.icons.extended)
            implementation(libs.compose.ui)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.shared.videoPlayer.videoPlayerBackendFake)
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
