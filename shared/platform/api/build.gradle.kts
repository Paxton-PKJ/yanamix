plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    sourceSets {
        val jvmMain by creating {
            dependsOn(commonMain.get())
        }
        getByName("androidMain").dependsOn(jvmMain)
        getByName("desktopMain").dependsOn(jvmMain)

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
