import java.util.Properties

plugins {
    id("yanamix.kotlin.multiplatform")
}

val paxtonLibmpvArtifactDir = rootProject.layout.projectDirectory.dir("docs/external/Paxton-PKJ/libmpv")
val generatedAndroidLibmpvDir = layout.buildDirectory.dir("generated/libmpv/android")
val generatedWindowsLibmpvDir = layout.buildDirectory.dir("generated/libmpv/windows-x86_64")
val generatedAndroidJniLibsDir = generatedAndroidLibmpvDir.map { it.dir("jniLibs") }
val androidGeneratedJniLibsSourceDir = layout.projectDirectory.dir("src/androidMain/jniLibs")
val androidNdkVersion = libs.versions.android.ndk.get()

fun androidSdkDir(): File {
    val localProperties = rootProject.file("local.properties")
    if (localProperties.isFile) {
        val properties = Properties()
        localProperties.inputStream().use(properties::load)
        val sdkDir = properties.getProperty("sdk.dir")?.replace("\\:", ":")
        if (!sdkDir.isNullOrBlank()) return file(sdkDir)
    }
    val environmentSdkDir = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
    require(!environmentSdkDir.isNullOrBlank()) {
        "Android SDK path is required to build the Android mpv JNI wrapper. Set sdk.dir in local.properties."
    }
    return file(environmentSdkDir)
}

val androidNdkDir = androidSdkDir().resolve("ndk/$androidNdkVersion")
val androidNdkHostTag = when {
    System.getProperty("os.name").contains("Windows", ignoreCase = true) -> "windows-x86_64"
    System.getProperty("os.name").contains("Linux", ignoreCase = true) -> "linux-x86_64"
    System.getProperty("os.name").contains("Mac", ignoreCase = true) -> "darwin-x86_64"
    else -> error("Unsupported host OS for Android mpv JNI wrapper build: ${System.getProperty("os.name")}")
}
val androidNdkBinDir = androidNdkDir.resolve("toolchains/llvm/prebuilt/$androidNdkHostTag/bin")
val androidMinSdk = libs.versions.android.minSdk.get()

data class AndroidMpvAbi(
    val abi: String,
    val clangPrefix: String,
    val ndkSysrootLibraryArch: String,
)

val androidMpvAbis = listOf(
    AndroidMpvAbi("arm64-v8a", "aarch64-linux-android", "aarch64-linux-android"),
    AndroidMpvAbi("armeabi-v7a", "armv7a-linux-androideabi", "arm-linux-androideabi"),
)

val unpackAndroidLibmpv by tasks.registering(Copy::class) {
    into(generatedAndroidLibmpvDir)

    from(zipTree(paxtonLibmpvArtifactDir.file("libmpv-lgpl-android-arm64-v8a.zip"))) {
        include("mpv-install-android-arm64-v8a/lib/*.so")
        include("ffmpeg-lgpl-android-arm64-v8a/lib/*.so")
        include("libplacebo-android-arm64-v8a/lib/*.so")
        eachFile {
            path = "jniLibs/arm64-v8a/$name"
        }
        includeEmptyDirs = false
    }
    from(zipTree(paxtonLibmpvArtifactDir.file("libmpv-lgpl-android-armeabi-v7a.zip"))) {
        include("mpv-install-android-armeabi-v7a/lib/*.so")
        include("ffmpeg-lgpl-android-armeabi-v7a/lib/*.so")
        include("libplacebo-android-armeabi-v7a/lib/*.so")
        eachFile {
            path = "jniLibs/armeabi-v7a/$name"
        }
        includeEmptyDirs = false
    }
    from(zipTree(paxtonLibmpvArtifactDir.file("libmpv-lgpl-android-arm64-v8a.zip"))) {
        include("mpv-install-android-arm64-v8a/include/**")
        eachFile {
            path = path.removePrefix("mpv-install-android-arm64-v8a/")
        }
        includeEmptyDirs = false
    }
    androidMpvAbis.forEach { abi ->
        from(
            androidNdkDir.resolve(
                "toolchains/llvm/prebuilt/$androidNdkHostTag/sysroot/usr/lib/${abi.ndkSysrootLibraryArch}/libc++_shared.so",
            ),
        ) {
            into("jniLibs/${abi.abi}")
        }
    }
}

val unpackWindowsLibmpv by tasks.registering(Copy::class) {
    from(zipTree(paxtonLibmpvArtifactDir.file("libmpv-lgpl-windows-x86_64.zip")))
    into(generatedWindowsLibmpvDir)
}

val compileAndroidMpvJniTasks = androidMpvAbis.map { abi ->
    tasks.register("compileAndroidMpvJni${abi.abi.replace("-", "").replace("_", "")}", Exec::class) {
        dependsOn(unpackAndroidLibmpv)

        val outputDir = generatedAndroidJniLibsDir.map { it.dir(abi.abi) }
        val wrapperSource = layout.projectDirectory.file("src/androidMain/cpp/yanamix_mpv_jni.cpp")
        val includeDir = generatedAndroidLibmpvDir.map { it.dir("include") }
        val clangExecutableName = "${abi.clangPrefix}${androidMinSdk}-clang++" +
            if (androidNdkHostTag.startsWith("windows")) ".cmd" else ""
        val clangExecutable = androidNdkBinDir.resolve(clangExecutableName)

        inputs.file(wrapperSource)
        inputs.dir(includeDir)
        outputs.file(outputDir.map { it.file("libyanamix_mpv.so") })

        doFirst {
            outputDir.get().asFile.mkdirs()
        }

        executable = clangExecutable.absolutePath
        args(
            "-shared",
            "-fPIC",
            "-std=c++17",
            "-DANDROID",
            "-I${includeDir.get().asFile.absolutePath}",
            "-L${outputDir.get().asFile.absolutePath}",
            wrapperSource.asFile.absolutePath,
            "-lmpv",
            "-lavcodec",
            "-llog",
            "-landroid",
            "-o",
            outputDir.get().file("libyanamix_mpv.so").asFile.absolutePath,
        )
    }
}

val syncAndroidMpvJniLibs by tasks.registering(Sync::class) {
    dependsOn(compileAndroidMpvJniTasks)
    from(generatedAndroidJniLibsDir)
    into(androidGeneratedJniLibsSourceDir)
}

kotlin {
    androidLibrary {
        namespace = "me.paxton.yanamix.videoplayer.backend.mpv"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        withHostTest {}
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.shared.videoPlayer.videoPlayerApi)
            api(libs.koin.core)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlin.testJunit)
            implementation(libs.kotlinx.coroutines.test)
        }
        getByName("desktopMain") {
            dependencies {
                implementation(libs.jna)
            }
        }
    }
}

tasks.matching { task ->
    task.name == "preBuild" ||
        task.name.contains("merge", ignoreCase = true) && task.name.contains("JniLib", ignoreCase = true) ||
        task.name.contains("strip", ignoreCase = true) && task.name.contains("DebugSymbols", ignoreCase = true)
}.configureEach {
    dependsOn(syncAndroidMpvJniLibs)
}
