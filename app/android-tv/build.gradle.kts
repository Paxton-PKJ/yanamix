plugins {
    id("yanamix.android.application")
}

dependencies {
    implementation(project(":shared:app-shell"))
    implementation(project(":shared:platform:android"))
    implementation(project(":shared:video-player:video-player-backend-mpv"))
    implementation(project(":datasource:emby"))

    implementation(libs.androidx.activity.compose)

    implementation(libs.compose.uiToolingPreview)
    debugImplementation(libs.compose.uiTooling)
}
