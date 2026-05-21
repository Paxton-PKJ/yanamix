plugins {
    id("yanamix.kotlin.multiplatform")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.datasource.emby"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":datasource:datasource-api"))
            implementation(project(":shared:domain"))
            implementation(project(":shared:platform:api"))
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}
