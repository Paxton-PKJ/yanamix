plugins {
    id("yanamix.android.application")
}

android {
    defaultConfig {
        applicationId = "me.paxton.yanamix.tv"
    }
}

dependencies {
    implementation(project(":shared:app-shell"))
    implementation(project(":shared:data"))
    implementation(project(":shared:platform:android"))
    implementation(project(":shared:video-player:video-player-backend-mpv"))
    implementation(project(":datasource:emby"))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
}
