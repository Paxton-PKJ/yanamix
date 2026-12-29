plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
    id("yanamix.compose.desktop-test")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
        }
        // 迟滞须经真实 AdaptiveScaffold 的测量验证（它记住上一次的档位），纯函数测试证明不了接线。
        desktopTest.dependencies {
            implementation(compose.desktop.currentOs)
        }
    }
}
