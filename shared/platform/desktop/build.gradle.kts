plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.platform.desktop"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        getByName("desktopMain") {
            dependencies {
                implementation(project(":shared:platform:api"))
                api(libs.koin.core)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.jna)
                implementation(libs.jna.platform)
            }
        }
    }
}
