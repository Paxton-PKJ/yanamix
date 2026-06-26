package me.paxton.yanamix.domain.media

data class MediaImage(
    val url: String,
    val kind: MediaImageKind = MediaImageKind.Primary,
)

enum class MediaImageKind {
    Primary,
    Backdrop,
    Logo,
    LogoLight,
    Thumbnail,
    Banner,
}
