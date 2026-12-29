plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.serialization")
    alias(libs.plugins.sqldelight)
    id("yanamix.sqldelight.sqlite-worker")
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.data"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.datasource.datasourceApi)
            implementation(projects.shared.domain)
            implementation(projects.shared.platform.api)
            implementation(projects.shared.playback.playbackResolver)
            implementation(projects.shared.playback.playbackSession)
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            implementation(libs.ktor.client.core)
            implementation(projects.shared.danmaku.danmakuApi)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.koin.core)
            implementation(libs.sqldelight.coroutines)
        }
        androidMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        getByName("desktopMain") {
            dependencies {
                implementation(libs.ktor.client.okhttp)
            }
        }
        androidMain.dependencies {
            implementation(libs.sqldelight.driver.android)
        }
        getByName("desktopMain") {
            dependencies {
                implementation(libs.sqldelight.driver.jvm)
            }
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
            implementation(projects.shared.playback.playbackTesting)
            implementation(projects.shared.danmaku.danmakuTesting)
        }
    }
}

// Gradle 默认不把命令行 `-D` 透传给 fork 出来的测试 JVM，故显式转发这一个属性。
// 用途：`DerivedReadCostBenchmarkTest` 是代价基线而非行为测试（最大一档要发 6 万条 SQL），
// 默认跳过、按需开启，不进每次全量门禁。只转发这一个具名属性，不做通配转发。
tasks.withType<Test>().configureEach {
    providers.systemProperty("yanamix.bench.derivedRead").orNull?.let { value ->
        systemProperty("yanamix.bench.derivedRead", value)
    }
}

sqldelight {
    databases {
        create("YanamixCache") {
            packageName.set("me.paxton.yanamix.data.cache")
            schemaOutputDirectory.set(
                layout.projectDirectory.dir("src/commonMain/sqldelight/databases"),
            )
            migrationOutputDirectory.set(
                layout.buildDirectory.dir("generated/sqldelight/migrations"),
            )
            deriveSchemaFromMigrations.set(false)
            verifyMigrations.set(true)
        }
    }
}
