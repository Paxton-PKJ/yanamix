package me.paxton.yanamix.domain.media

data class MediaImage(
    // 约束显示（卡片/网格/rail）用：数据源可为其附带服务端尺寸参数（MaxWidth/MaxHeight/Quality），
    // 返回接近显示框的缩略图，避免客户端对原图做低质量解码期降采样导致发糊。
    val url: String,
    // hero/全幅大图用：始终指向服务端原图（无尺寸参数）。fullSize 消费点（详情页/库首页 hero、
    // 离屏预热）必须使用本字段，否则会被 url 的尺寸上限限制成小图而糊。缺省与 url 相同。
    val fullSizeUrl: String = url,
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
