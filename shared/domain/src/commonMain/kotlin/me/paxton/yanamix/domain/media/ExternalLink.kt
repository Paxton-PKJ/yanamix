package me.paxton.yanamix.domain.media

/**
 * 媒体条目的外部链接（Emby BaseItemDto.ExternalUrls 原样透传）。
 * [name] 为服务端返回的展示名（如 IMDb、TheMovieDb、Trakt），[url] 为对应外链地址。
 * 不自造 URL 模板；name/url 任一为空的项在映射层被丢弃。
 */
data class ExternalLink(
    val name: String,
    val url: String,
)
