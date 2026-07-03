plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.ui.foundation"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.domain)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.components.resources)
            implementation(libs.compose.material.icons.extended)
            implementation(libs.coil.compose)
            implementation(libs.material.kolor)
            implementation(libs.kotlinx.coroutines.core)
        }
        androidMain.dependencies {
            // 封面取色 Android actual：androidx.palette 从 Bitmap 提取主导色（ADR-0031 §4.2）。
            implementation(libs.androidx.palette)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}
