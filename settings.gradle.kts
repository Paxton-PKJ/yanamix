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
    ":shared:data-api",
    ":shared:data-playback-api",
    ":shared:data-danmaku-api",
    ":shared:data",
    ":shared:data-testing",
    ":shared:platform:api",
    ":shared:platform:android",
    ":shared:platform:desktop",
    ":shared:playback:playback-resolver",
    ":shared:playback:playback-session",
    ":shared:playback:playback-testing",
    ":shared:danmaku:danmaku-api",
    ":shared:danmaku:danmaku-ui",
    ":shared:danmaku:danmaku-source-dandanplay",
    ":shared:danmaku:danmaku-source-dandanplay-compatible",
    ":shared:danmaku:danmaku-testing",
    ":shared:video-player:video-player-api",
    ":shared:video-player:video-player-backend-fake",
    ":shared:video-player:video-player-backend-mediamp",
    ":shared:video-player:video-player-ui",

    ":shared:ui:strings",
    ":shared:ui:foundation",
    ":shared:ui:adaptive",
    ":shared:ui:mediaselect",

    ":shared:feature:server-management",
    ":shared:feature:aggregation-support",
    ":shared:feature:library",
    ":shared:feature:library-browser",
    ":shared:feature:search",
    ":shared:feature:favorites",
    ":shared:feature:aggregate-history",
    ":shared:feature:details",
    ":shared:feature:person-details",
    ":shared:feature:player",
    ":shared:feature:icon-management",
    ":shared:feature:settings",
    ":shared:feature:diagnostics",
    ":shared:feature:log-viewer",
    ":shared:feature:sync-center",

    ":datasource:datasource-api",
    ":datasource:emby",
)
