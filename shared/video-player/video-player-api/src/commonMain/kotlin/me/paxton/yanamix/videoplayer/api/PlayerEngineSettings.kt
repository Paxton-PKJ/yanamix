package me.paxton.yanamix.videoplayer.api

/** User-controlled settings consumed by concrete player backends at player creation time. */
data class PlayerEngineSettings(
    val videoEnhancementMode: VideoEnhancementMode = VideoEnhancementMode.Off,
    val mpvOptionsText: String = "",
)

enum class VideoEnhancementMode {
    Off,
    Performance,
    Quality,
}

data class MpvOption(
    val name: String,
    val value: String,
)

sealed interface MpvOptionsParseResult {
    data class Success(val options: List<MpvOption>) : MpvOptionsParseResult
    data class Invalid(val lineNumber: Int, val line: String) : MpvOptionsParseResult
}

fun parseMpvOptions(text: String): MpvOptionsParseResult {
    val options = mutableListOf<MpvOption>()
    for ((index, rawLine) in text.lineSequence().withIndex()) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        val separator = line.indexOf('=')
        if (separator <= 0) return MpvOptionsParseResult.Invalid(index + 1, rawLine)
        val name = line.substring(0, separator).trim()
        val value = line.substring(separator + 1).trim()
        if (name.isEmpty() || value.isEmpty()) return MpvOptionsParseResult.Invalid(index + 1, rawLine)
        options += MpvOption(name, value)
    }
    return MpvOptionsParseResult.Success(options)
}

/** Backend-only extraction. The editor deliberately does not call this validator. */
fun extractMpvOptionsForBackend(text: String): List<MpvOption> = text.lineSequence().mapNotNull { rawLine ->
    val line = rawLine.trim()
    if (line.isEmpty()) return@mapNotNull null
    val separator = line.indexOf('=')
    if (separator <= 0) return@mapNotNull null
    val name = line.substring(0, separator).trim()
    val value = line.substring(separator + 1).trim()
    if (name.isEmpty() || value.isEmpty()) null else MpvOption(name, value)
}.toList()

interface VideoEnhancementHost {
    fun setVideoEnhancementViewport(width: Int, height: Int)
    fun setVideoEnhancementVideoSize(width: Int?, height: Int?)
}
