plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
    id("yanamix.compose.desktop-test")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // 只经由 data 层暴露的状态与动作类型工作（SyncQueueSnapshot / SyncQueueActions 适配器），
            // 不直接依赖 SQLDelight 或缓存实现——依赖方向见 stage plan §3。
            implementation(projects.shared.dataApi)
            implementation(projects.shared.domain)
            implementation(projects.shared.ui.foundation)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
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
