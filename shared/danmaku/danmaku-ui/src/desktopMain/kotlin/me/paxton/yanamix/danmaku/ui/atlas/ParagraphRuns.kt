package me.paxton.yanamix.danmaku.ui.atlas

import java.nio.file.Files
import org.jetbrains.skia.Font

/** JNI ABI is pinned to the checked-in Skia headers; source/version changes require pixel regression. */
internal object ParagraphRuns {
    init {
        check(System.getProperty("os.name").startsWith("Windows"))
        val version = Class.forName("org.jetbrains.skiko.Version")
        val instance = version.getField("INSTANCE").get(null)
        checkAtlasAbiVersions(version.getMethod("getSkiko").invoke(instance) as String,
            version.getMethod("getSkia").invoke(instance) as String)
        // Load the actual Skiko DLL before the bridge resolves its clone/finalizer exports.
        Font().close()
        val resource = "/native/windows-x64/yanamix-danmaku-atlas.dll"
        val bytes = checkNotNull(javaClass.getResourceAsStream(resource)) {
            "Missing Windows danmaku atlas native resource: $resource"
        }.use { it.readBytes() }
        val directory = Files.createTempDirectory("yanamix-danmaku-atlas-")
        val library = directory.resolve("yanamix-danmaku-atlas.dll")
        directory.toFile().deleteOnExit()
        library.toFile().deleteOnExit()
        Files.write(library, bytes)
        check(bytes.contentEquals(Files.readAllBytes(library)))
        System.load(library.toAbsolutePath().toString())
    }

    fun ensureLoaded() = Unit

    @JvmStatic external fun nCapture(paragraph: Long): Long
    @JvmStatic external fun nCounts(handle: Long): IntArray
    @JvmStatic external fun nOp(handle: Long, index: Int): FloatArray
    @JvmStatic external fun nTakePaint(handle: Long, index: Int): Long
    @JvmStatic external fun nTakeFont(handle: Long, index: Int): Long
    @JvmStatic external fun nRunInfo(handle: Long, index: Int): FloatArray
    @JvmStatic external fun nRunGlyphs(handle: Long, index: Int): ShortArray
    @JvmStatic external fun nRunPositions(handle: Long, index: Int): FloatArray
    @JvmStatic external fun nClose(handle: Long)
    @JvmStatic external fun nAlive(): IntArray
}

internal fun checkAtlasAbiVersions(skiko: String, skia: String) {
    check(skiko == "0.150.1" && skia == "m150-1f14f1166a") {
        "Danmaku atlas native ABI requires Skiko 0.150.1 / Skia m150-1f14f1166a; found $skiko / $skia"
    }
}
