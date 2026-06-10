import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("yanamix.jvm.desktop")
    id("yanamix.compose.multiplatform")
}

dependencies {
    implementation(project(":shared:app-shell"))
    implementation(project(":shared:platform:desktop"))
    implementation(project(":shared:video-player:video-player-backend-mpv"))
    implementation(project(":datasource:emby"))

    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutinesSwing)

    implementation(libs.compose.uiToolingPreview)
}

compose.desktop {
    application {
        mainClass = "me.paxton.yanamix.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "me.paxton.yanamix"
            packageVersion = "1.0.0"
        }
    }
}
