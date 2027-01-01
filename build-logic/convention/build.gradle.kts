plugins {
    `kotlin-dsl`
}

group = "me.paxton.yanamix.buildlogic"

// Compile the existing language policy itself so launcher labels follow the same
// locked AppDisplayLanguage as runtime UI, without a second language setting.
val appLanguagePolicy = objects.sourceDirectorySet("appLanguagePolicy", "Shared app language policy").apply {
    srcDir("../../shared/domain/src/commonMain/kotlin")
    include("me/paxton/yanamix/domain/settings/AppDisplayLanguage.kt")
}
kotlin.sourceSets.named("main") {
    kotlin.source(appLanguagePolicy)
}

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
        register("kotlinMultiplatform") {
            id = "yanamix.kotlin.multiplatform"
            implementationClass = "YanamixKotlinMultiplatformConventionPlugin"
        }
        register("composeMultiplatform") {
            id = "yanamix.compose.multiplatform"
            implementationClass = "YanamixComposeMultiplatformConventionPlugin"
        }
        register("composeDesktopTest") {
            id = "yanamix.compose.desktop-test"
            implementationClass = "YanamixComposeDesktopTestConventionPlugin"
        }
        register("jvmDesktop") {
            id = "yanamix.jvm.desktop"
            implementationClass = "YanamixJvmDesktopConventionPlugin"
        }
        register("serialization") {
            id = "yanamix.serialization"
            implementationClass = "YanamixSerializationConventionPlugin"
        }
        register("sqlDelightSqliteWorker") {
            id = "yanamix.sqldelight.sqlite-worker"
            implementationClass = "YanamixSqlDelightSqliteWorkerConventionPlugin"
        }
    }
}
