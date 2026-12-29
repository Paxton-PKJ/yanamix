plugins {
    `kotlin-dsl`
}

group = "me.paxton.yanamix.buildlogic"

dependencies {
    implementation(libs.android.gradlePlugin)
    implementation(libs.kotlin.gradlePlugin)
    implementation(libs.compose.gradlePlugin)
    implementation("app.cash.sqldelight:gradle-plugin:${libs.versions.sqldelight.get()}")
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "yanamix.android.application"
            implementationClass = "YanamixAndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "yanamix.android.library"
            implementationClass = "YanamixAndroidLibraryConventionPlugin"
        }
        register("kotlinMultiplatform") {
            id = "yanamix.kotlin.multiplatform"
            implementationClass = "YanamixKotlinMultiplatformConventionPlugin"
        }
        register("composeMultiplatform") {
            id = "yanamix.compose.multiplatform"
            implementationClass = "YanamixComposeMultiplatformConventionPlugin"
        }
        register("jvmDesktop") {
            id = "yanamix.jvm.desktop"
            implementationClass = "YanamixJvmDesktopConventionPlugin"
        }
        register("serialization") {
            id = "yanamix.serialization"
            implementationClass = "YanamixSerializationConventionPlugin"
        }
        register("quality") {
            id = "yanamix.quality"
            implementationClass = "YanamixQualityConventionPlugin"
        }
        register("sqlDelightSqliteWorker") {
            id = "yanamix.sqldelight.sqlite-worker"
            implementationClass = "YanamixSqlDelightSqliteWorkerConventionPlugin"
        }
    }
}
