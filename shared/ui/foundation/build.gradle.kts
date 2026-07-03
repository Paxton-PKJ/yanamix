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
        }
        // 字体文件导入选择器（rememberFontFilePicker）在 Android 侧用 SAF OpenDocument result launcher，
        // 需 activity-compose；桌面侧用 JDK AWT FileDialog，无需额外依赖（ADR-0034）。
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
        }
    }
}
