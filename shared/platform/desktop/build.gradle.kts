plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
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
