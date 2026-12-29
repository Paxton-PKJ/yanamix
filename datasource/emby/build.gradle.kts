plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.serialization")
}

kotlin {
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
        val jvmMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                implementation(libs.ktor.client.okhttp)
            }
        }
        getByName("androidMain").dependsOn(jvmMain)
        getByName("desktopMain").dependsOn(jvmMain)
        commonTest.dependencies {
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
