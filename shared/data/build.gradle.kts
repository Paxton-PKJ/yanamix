plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.data"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.domain)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(libs.koin.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}
