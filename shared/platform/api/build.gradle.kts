plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.platform.api"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
        }
        // trace 传播（withNewTrace / withNewRequest）依赖 JVM ThreadLocal，actual 仅在 desktop/android
        // 提供，故其单元测试放 desktopTest（JVM）。
        getByName("desktopTest") {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}
