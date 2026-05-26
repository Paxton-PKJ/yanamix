plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.appshell"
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
            implementation(projects.shared.videoPlayer.videoPlayerBackendFake)
            implementation(projects.shared.feature.serverManagement)
            implementation(projects.shared.feature.library)
            implementation(projects.shared.feature.search)
            implementation(projects.shared.feature.details)
            implementation(projects.shared.feature.player)
            implementation(projects.shared.feature.settings)
            implementation(projects.shared.feature.diagnostics)
            implementation(libs.koin.core)
            implementation(libs.koin.compose)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}
