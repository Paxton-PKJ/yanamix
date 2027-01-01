plugins {
    id("yanamix.android.application")
}

android {
    defaultConfig {
        applicationId = "me.paxton.yanamix"
    }
}

dependencies {
    implementation(project(":shared:app-shell"))
    implementation(project(":shared:data"))
    implementation(project(":shared:platform:android"))
    implementation(project(":shared:video-player:video-player-api"))
    implementation(project(":shared:video-player:video-player-backend-mediamp"))
    implementation(project(":datasource:emby"))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.compose.ui)

    testImplementation(libs.kotlin.testJunit)
}
