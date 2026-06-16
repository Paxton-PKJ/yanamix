import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.gradle.api.tasks.JavaExec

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
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutinesSwing)

    implementation(libs.compose.uiToolingPreview)
}

val unpackWindowsLibmpv = ":shared:video-player:video-player-backend-mpv:unpackWindowsLibmpv"
val windowsLibmpvBinDir = rootProject.layout.projectDirectory.dir(
    "shared/video-player/video-player-backend-mpv/build/generated/libmpv/windows-x86_64/bin",
)

tasks.withType<JavaExec>().configureEach {
    dependsOn(unpackWindowsLibmpv)
    jvmArgs("-Dyanamix.mpv.windows.dll=${windowsLibmpvBinDir.file("libmpv-2.dll").asFile.absolutePath}")
    environment(
        "PATH",
        windowsLibmpvBinDir.asFile.absolutePath + System.getProperty("path.separator") + System.getenv("PATH").orEmpty(),
    )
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
