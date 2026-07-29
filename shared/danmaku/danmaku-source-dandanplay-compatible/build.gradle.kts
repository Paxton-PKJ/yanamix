plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.serialization")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.danmaku.source.dandanplaycompatible"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.danmaku.danmakuApi)
            implementation(projects.shared.platform.api)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.contentNegotiation)
            implementation(libs.ktor.client.logging)
            implementation(libs.ktor.serialization.kotlinxJson)
            implementation(libs.koin.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
            implementation(projects.shared.danmaku.danmakuTesting)
        }
    }
}
