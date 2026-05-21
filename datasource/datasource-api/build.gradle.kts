plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.datasource.api"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared:domain"))
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}
