plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.serialization")
    alias(libs.plugins.sqldelight)
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.data"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.datasource.datasourceApi)
            implementation(projects.shared.domain)
            implementation(projects.shared.platform.api)
            implementation(projects.shared.playback.playbackResolver)
            implementation(projects.shared.playback.playbackSession)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(libs.ktor.client.core)
            implementation(projects.shared.danmaku.danmakuApi)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.koin.core)
            implementation(libs.sqldelight.coroutines)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        getByName("desktopMain") {
            dependencies {
                implementation(libs.ktor.client.okhttp)
            }
        }
        androidMain.dependencies {
            implementation(libs.sqldelight.driver.android)
        }
        getByName("desktopMain") {
            dependencies {
                implementation(libs.sqldelight.driver.jvm)
            }
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
            implementation(projects.shared.playback.playbackTesting)
            implementation(projects.shared.danmaku.danmakuTesting)
        }
    }
}

sqldelight {
    databases {
        create("YanamixCache") {
            packageName.set("me.paxton.yanamix.data.cache")
        }
    }
}
