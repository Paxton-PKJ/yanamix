import org.gradle.api.tasks.Copy
import org.gradle.jvm.tasks.Jar

plugins {
    id("yanamix.kotlin.multiplatform")
    id("yanamix.compose.multiplatform")
}

// The Windows JNI bridge is built from checked-in source/ABI-pinned headers.
// It travels inside the module JAR; normal playback never consults docs or init scripts.
val atlasNativeResources = layout.buildDirectory.dir("generated/atlas-native-resources")
val buildWindowsDanmakuAtlas by tasks.registering(Exec::class) {
    onlyIf { System.getProperty("os.name").startsWith("Windows") }
    inputs.dir("src/desktopMain/cpp")
    outputs.dir(atlasNativeResources)
    commandLine(
        "powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
        layout.projectDirectory.file("src/desktopMain/cpp/build-native.ps1").asFile.absolutePath,
        "-JavaHome", System.getProperty("java.home"),
        "-OutputDirectory", atlasNativeResources.get().dir("native/windows-x64").asFile.absolutePath,
    )
}
tasks.matching { it.name == "desktopProcessResources" }.configureEach {
    dependsOn(buildWindowsDanmakuAtlas)
    (this as Copy).from(atlasNativeResources) { include("**/*.dll") }
    from("src/desktopMain/cpp/skia/LICENSE") { into("META-INF/licenses/danmaku-atlas-skia") }
}

// Dedicated test JVM hook observes the real Direct3D draw callback. It is absent from application resources.
val atlasGpuAgentClasses = layout.buildDirectory.dir("atlas-gpu-agent/classes")
val compileAtlasGpuAgent by tasks.registering(Exec::class) {
    inputs.file("src/desktopTest/agent/AtlasGpuTestAgent.java")
    outputs.dir(atlasGpuAgentClasses)
    val classesDirectory = atlasGpuAgentClasses.get().asFile
    doFirst { classesDirectory.mkdirs() }
    commandLine(
        "${System.getProperty("java.home")}/bin/javac.exe",
        "--add-exports", "java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED",
        "-d", atlasGpuAgentClasses.get().asFile.absolutePath,
        layout.projectDirectory.file("src/desktopTest/agent/AtlasGpuTestAgent.java").asFile.absolutePath,
    )
}
val atlasGpuAgentJar by tasks.registering(Jar::class) {
    dependsOn(compileAtlasGpuAgent)
    from(atlasGpuAgentClasses)
    archiveFileName.set("atlas-gpu-test-agent.jar")
    destinationDirectory.set(layout.buildDirectory.dir("atlas-gpu-agent"))
    manifest.attributes["Premain-Class"] = "AtlasGpuTestAgent"
}
tasks.named<Test>("desktopTest") {
    exclude("**/DesktopAtlasGpuTest*", "**/DesktopAtlasDrawTypePreparationTest*")
}
// The class-loading regression needs a cold process; another raster test may already
// have resolved Compose's Brush return type before this test starts recording.
tasks.register<Test>("desktopAtlasDrawTypePreparationTest") {
    val ordinary = tasks.named<Test>("desktopTest").get()
    dependsOn("desktopTestClasses")
    testClassesDirs = ordinary.testClassesDirs
    classpath = ordinary.classpath
    javaLauncher.set(ordinary.javaLauncher)
    filter.includeTestsMatching("me.paxton.yanamix.danmaku.ui.DesktopAtlasDrawTypePreparationTest")
    systemProperty("yanamix.atlas.classPreparationDirectory", layout.buildDirectory.dir("diagnostics/class-preparation").get().asFile.absolutePath)
}
tasks.register<Test>("desktopAtlasGpuTest") {
    val ordinary = tasks.named<Test>("desktopTest").get()
    dependsOn("desktopTestClasses", atlasGpuAgentJar)
    testClassesDirs = ordinary.testClassesDirs
    classpath = ordinary.classpath
    filter.includeTestsMatching("me.paxton.yanamix.danmaku.ui.DesktopAtlasGpuTest")
    jvmArgs("-Xverify:all", "--add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED",
        "-javaagent:${atlasGpuAgentJar.get().archiveFile.get().asFile.absolutePath}")
    systemProperty("yanamix.atlas.gpuAgentOutput", layout.buildDirectory.file("atlas-gpu-agent/transform.properties").get().asFile.absolutePath)
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.danmaku.ui"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.danmaku.danmakuApi)
            implementation(projects.shared.ui.foundation)
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        desktopTest.dependencies {
            // Real raster text tests need the host Skiko native runtime; no window is opened.
            implementation(compose.desktop.currentOs)
        }
    }
}
