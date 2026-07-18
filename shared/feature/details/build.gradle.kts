plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.feature.details"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()

        // AGP 9 + com.android.kotlin.multiplatform.library 默认关闭 Android 资源处理，
        // 导致 Compose Multiplatform 的 composeResources（此处的品牌 logo 矢量图）不会被打进
        // Android assets，运行时抛 MissingResourceException（见 JetBrains CMP-9547）。
        // 本模块的外链站点 logo 依赖 composeResources，因此必须显式开启资源处理，
        // 让 CopyResourcesToAndroidAssetsTask 拿到 outputDirectory 并把资源打进 APK。
        androidResources.enable = true
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.domain)
            implementation(projects.shared.data)
            implementation(projects.shared.ui.foundation)
            implementation(projects.shared.ui.adaptive)
            implementation(projects.shared.ui.mediaselect)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(projects.shared.platform.api)
            implementation(libs.compose.material.icons.extended)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.components.resources)
            implementation(libs.coil.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        desktopTest.dependencies {
            implementation(compose.desktop.currentOs)
            implementation("org.jetbrains.compose.ui:ui-test-junit4:${libs.versions.composeMultiplatform.get()}")
        }
    }
}
