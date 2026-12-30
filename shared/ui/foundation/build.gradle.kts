plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
    id("yanamix.compose.desktop-test")
}

kotlin {
    androidLibrary {
        // AGP 9 + com.android.kotlin.multiplatform.library 默认关闭 Android 资源处理，
        // 显式开启以确保 composeResources（字体与多语言字符串/复数 XML）被打进 Android APK。
        androidResources.enable = true
        withHostTest {}
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.domain)
            // 三端输入模型（LocalInputMode）：YanamixRefreshablePage 依据 InputMode 分派刷新入口（ADR-0043）。
            // adaptive 仅依赖 compose 基础库、不依赖 foundation，故此为无环下行依赖。
            implementation(projects.shared.ui.adaptive)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            api(libs.compose.components.resources)
            implementation(libs.compose.material.icons.extended)
            implementation(libs.coil.compose)
            implementation(libs.coil.network.core)
            implementation(libs.material.kolor)
            implementation(libs.kotlinx.coroutines.core)
            // 列表拖拽调序：sh.calvin.reorderable（Compose Multiplatform，支持 Android/Desktop）。
            // 替代此前手写的 detectDragGesturesAfterLongPress 方案，修复拖拽自动脱离问题。
            implementation(libs.reorderable)
        }
        androidMain.dependencies {
            // 封面取色 Android actual：androidx.palette 从 Bitmap 提取主导色（ADR-0031 §4.2）。
            implementation(libs.androidx.palette)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
        desktopTest.dependencies {
            implementation(compose.desktop.currentOs)
        }
        // 字体文件导入选择器（rememberFontFilePicker）在 Android 侧用 SAF OpenDocument result launcher，
        // 需 activity-compose；桌面侧用 JDK AWT FileDialog，无需额外依赖（ADR-0034）。
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
        }
    }
}

compose.resources {
    publicResClass = true
}
