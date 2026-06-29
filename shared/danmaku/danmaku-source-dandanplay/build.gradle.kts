plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.serialization")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.danmaku.source.dandanplay"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.danmaku.danmakuApi)
            implementation(projects.shared.platform.api)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
