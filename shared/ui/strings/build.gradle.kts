plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
    id("yanamix.compose.desktop-test")
}

compose.resources {
    publicResClass = true
    packageOfResClass = "me.paxton.yanamix.ui.strings"
    generateResClass = always
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.domain)
            implementation(libs.compose.runtime)
            implementation(libs.compose.ui)
            api(libs.compose.components.resources)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
        desktopTest.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.compose.material3)
        }
    }
}
