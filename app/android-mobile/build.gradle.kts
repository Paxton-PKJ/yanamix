plugins {
    id("yanamix.android.application")
}

dependencies {
    implementation(project(":shared:app-shell"))

    implementation(libs.androidx.activity.compose)

    implementation(libs.compose.uiToolingPreview)
    debugImplementation(libs.compose.uiTooling)
}
