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
            implementation(projects.shared.danmaku.danmakuApi)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.koin.core)
            implementation(libs.sqldelight.coroutines)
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
