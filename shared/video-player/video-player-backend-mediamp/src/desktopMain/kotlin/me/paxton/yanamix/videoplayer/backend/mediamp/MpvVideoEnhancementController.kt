package me.paxton.yanamix.videoplayer.backend.mediamp

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode
import org.openani.mediamp.mpv.MPVHandle

internal class MpvVideoEnhancementController(
    private val handle: MPVHandle,
    private val diagnostic: (String) -> Unit = {},
) {
    private var requestedMode = VideoEnhancementMode.Off
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var videoWidth: Int? = null
    private var videoHeight: Int? = null
    private var appliedShaders = emptyList<Path>()
    private var appliedMode = VideoEnhancementMode.Off
    val mode: VideoEnhancementMode get() = requestedMode
    private var originalProperties: Map<String, String>? = null

    fun setMode(next: VideoEnhancementMode) {
        requestedMode = next
        applyIfReady("mode")
    }
    fun setViewport(width: Int, height: Int) {
        viewportWidth = width
        viewportHeight = height
        applyIfReady("viewport")
    }
    fun setVideoSize(width: Int?, height: Int?) {
        videoWidth = width
        videoHeight = height
        applyIfReady("video")
    }

    fun restore() {
        removeShaders()
        originalProperties?.forEach { (name, value) -> handle.setPropertyString(name, value) }
        originalProperties = null
        appliedMode = VideoEnhancementMode.Off
    }

    private fun applyIfReady(trigger: String) {
        val target = if (requestedMode != VideoEnhancementMode.Off && needsUpscale()) requestedMode else VideoEnhancementMode.Off
        val state = "trigger=$trigger requested=$requestedMode effective=$target " +
            "video=${videoWidth}x${videoHeight} viewport=${viewportWidth}x${viewportHeight}"
        System.err.println("[Yanamix anime4k] $state")
        diagnostic(state)
        if (target == VideoEnhancementMode.Off) {
            if (appliedShaders.isNotEmpty()) restore()
            return
        }
        if (appliedShaders.isNotEmpty() && appliedMode == target) return
        if (appliedShaders.isNotEmpty()) restore()
        if (originalProperties == null) {
            originalProperties = enhancementProperties.associateWith { name ->
                requireNotNull(handle.getPropertyString(name)) { "mpv property is unavailable: $name" }
            }
        }
        (fullProperties + ("deband" to "no")).forEach { (name, value) ->
            check(handle.setPropertyString(name, value)) { "mpv rejected video enhancement property $name=$value" }
        }
        val names = if (target == VideoEnhancementMode.Performance) performanceShaders else qualityShaders
        val successfulShaders = mutableListOf<Path>()
        appliedShaders = successfulShaders
        names.map(::shaderPath).forEach { path ->
            val accepted = handle.command("change-list", "glsl-shaders", "append", path.toString())
            val message = "shader-append accepted=$accepted path=$path"
            System.err.println("[Yanamix anime4k] $message")
            diagnostic(message)
            check(accepted) { "mpv rejected Anime4K shader: $path" }
            successfulShaders.add(path)
        }
        appliedMode = target
    }

    private fun needsUpscale(): Boolean {
        val width = videoWidth ?: return false
        val height = videoHeight ?: return false
        if (width <= 0 || height <= 0 || viewportWidth <= 0 || viewportHeight <= 0) return false
        return minOf(viewportWidth.toDouble() / width, viewportHeight.toDouble() / height) > 1.0
    }

    private fun removeShaders() {
        appliedShaders.asReversed().forEach { path ->
            val accepted = handle.command("change-list", "glsl-shaders", "remove", path.toString())
            val message = "shader-remove accepted=$accepted path=$path"
            System.err.println("[Yanamix anime4k] $message")
            diagnostic(message)
            check(accepted) { "mpv failed to remove Anime4K shader: $path" }
        }
        appliedShaders = emptyList()
    }

    private fun shaderPath(name: String): Path {
        val root = Path.of(System.getProperty("java.io.tmpdir"), "yanamix-anime4k")
        root.createDirectories()
        val target = root.resolve(name)
        requireNotNull(javaClass.getResourceAsStream("/shaders/$name")) { "Anime4K shader resource is missing: $name" }.use {
            Files.copy(it, target, StandardCopyOption.REPLACE_EXISTING)
        }
        return target.toAbsolutePath()
    }

    private companion object {
        val enhancementProperties = listOf("correct-downscaling", "linear-downscaling", "sigmoid-upscaling", "scale", "dscale", "cscale", "scale-antiring", "dscale-antiring", "deband", "deband-iterations", "deband-threshold", "deband-range", "deband-grain")
        val fullProperties = mapOf("correct-downscaling" to "yes", "linear-downscaling" to "yes", "sigmoid-upscaling" to "yes", "scale" to "ewa_lanczossharp", "dscale" to "ewa_lanczossharp", "cscale" to "ewa_lanczossharp", "scale-antiring" to "0.7", "dscale-antiring" to "0.7", "deband" to "yes", "deband-iterations" to "1", "deband-threshold" to "32", "deband-range" to "16", "deband-grain" to "0")
        val performanceShaders = listOf("Anime4K_Restore_CNN_S.glsl")
        val qualityShaders = listOf("Anime4K_Clamp_Highlights.glsl", "Anime4K_Restore_CNN_VL.glsl", "Anime4K_Upscale_CNN_x2_VL.glsl", "Anime4K_AutoDownscalePre_x2.glsl", "Anime4K_AutoDownscalePre_x4.glsl", "Anime4K_Upscale_CNN_x2_M.glsl")
    }
}
