plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
    id("yanamix.compose.desktop-test")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.domain)
            implementation(projects.shared.ui.foundation)
            implementation(projects.shared.ui.adaptive)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.coil.compose)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
        desktopTest.dependencies {
            implementation(compose.desktop.currentOs)
        }
    }
}
