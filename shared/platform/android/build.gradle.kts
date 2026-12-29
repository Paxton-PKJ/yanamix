plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.platform.android"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        withHostTest {}
    }

    sourceSets {
        androidMain.dependencies {
            implementation(projects.shared.platform.api)
            api(libs.koin.core)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.androidx.security.crypto)
        }
    }
}
