package me.paxton.yanamix.data.playback

data class PlaybackLanguageOption(
    val code: String,
    val label: String,
)

object PlaybackLanguageSettings {
    const val preferredAudioLanguageKey = "playback.preferredAudioLanguage"
    const val preferredSubtitleLanguageKey = "playback.preferredSubtitleLanguage"

    val commonLanguageOptions: List<PlaybackLanguageOption> = listOf(
        PlaybackLanguageOption("zh-Hans", "简体中文"),
        PlaybackLanguageOption("zh-Hant", "繁体中文"),
        PlaybackLanguageOption("eng", "English"),
        PlaybackLanguageOption("jpn", "日本語"),
        PlaybackLanguageOption("kor", "한국어"),
        PlaybackLanguageOption("fra", "Français"),
        PlaybackLanguageOption("deu", "Deutsch"),
        PlaybackLanguageOption("spa", "Español"),
        PlaybackLanguageOption("por", "Português"),
        PlaybackLanguageOption("rus", "Русский"),
        PlaybackLanguageOption("ita", "Italiano"),
    )
}
