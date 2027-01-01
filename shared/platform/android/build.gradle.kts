plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    androidLibrary {
        withHostTest {}
    }

    sourceSets {
        androidMain.dependencies {
            implementation(projects.shared.platform.api)
            api(libs.koin.core)
            implementation(libs.androidx.core.ktx)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.androidx.security.crypto)
        }
    }
}
