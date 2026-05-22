rootProject.name = "Yanamix"
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    includeBuild("build-logic")

    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

include(
    ":app:android-mobile",
    ":app:android-tv",
    ":app:desktop",

    ":shared:app-shell",
    ":shared:domain",
    ":shared:data",
    ":shared:platform:api",
    ":shared:platform:android",
    ":shared:platform:desktop",
    ":shared:video-player:video-player-api",

    ":datasource:datasource-api",
    ":datasource:emby",
)
