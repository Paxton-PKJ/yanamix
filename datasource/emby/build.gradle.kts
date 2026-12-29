plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.serialization")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.datasource.emby"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":datasource:datasource-api"))
            implementation(project(":shared:domain"))
            implementation(project(":shared:platform:api"))
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.contentNegotiation)
            implementation(libs.ktor.client.logging)
            implementation(libs.ktor.serialization.kotlinxJson)
            implementation(libs.koin.core)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        getByName("desktopMain") {
            dependencies {
                implementation(libs.ktor.client.okhttp)
            }
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }
        getByName("desktopTest") {
            dependencies {
                // Exercise the durable progress queue through the real Emby HTTP adapter.
                // Test-only: production datasource dependencies remain independent of shared:data.
                implementation(projects.shared.data)
                implementation(projects.shared.playback.playbackSession)
                implementation(projects.shared.videoPlayer.videoPlayerApi)
                implementation(libs.sqldelight.driver.jvm)
            }
        }
    }
}
