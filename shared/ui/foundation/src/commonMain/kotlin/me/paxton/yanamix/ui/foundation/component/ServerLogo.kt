package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.image.ImageLogScope

enum class ServerDefaultIconKind {
    Emby,
}

sealed interface ServerCardIconSource {
    data class Custom(val icon: ServerCustomIcon) : ServerCardIconSource
    data class Default(val kind: ServerDefaultIconKind) : ServerCardIconSource
}

fun serverCardIconSource(server: ServerProfile): ServerCardIconSource? =
    server.customIcon?.let { ServerCardIconSource.Custom(it) }
        ?: defaultServerIconKind(server.type)?.let { ServerCardIconSource.Default(it) }

fun defaultServerIconKind(type: ServerType): ServerDefaultIconKind? = when (type) {
    ServerType.Emby -> ServerDefaultIconKind.Emby
    ServerType.Jellyfin,
    ServerType.WebDav,
    ServerType.Local,
    ServerType.Unknown,
    -> null
}

fun String.toLocalImageModel(): String = when {
    startsWith("http://") || startsWith("https://") || startsWith("file://") -> this
    startsWith('/') -> "file://$this"
    else -> "file:///${replace('\\', '/')}"
}

internal fun serverLogoUsesFullSizeDecode(icon: ServerCardIconSource): Boolean =
    icon is ServerCardIconSource.Custom

@Composable
fun ServerLogo(
    icon: ServerCardIconSource,
    modifier: Modifier = Modifier,
    showContainer: Boolean = true,
) {
    when (icon) {
        is ServerCardIconSource.Custom -> AsyncMediaImage(
            url = icon.icon.localFilePath.toLocalImageModel(),
            contentDescription = icon.icon.iconName,
            modifier = modifier,
            contentScale = ContentScale.Fit,
            publicContentKey = icon.icon.localFilePath,
            // 同一 Logo 会在图标管理、卡片前导图和背景图等不同尺寸复用。若使用 constrained
            // memory key，先出现的小尺寸解码会在较大调用点被放大；本地 Logo 因此固定从原图解码。
            fullSize = serverLogoUsesFullSizeDecode(icon),
            // 显式类型：本地图标文件名是内容哈希，若让日志从 URL 派生类型，每张图标会各成一个类型、
            // 一批图标裂成一图一棵日志树（ADR-0048 决策 26）。
            logKind = ImageLogScope.KindServerIcon,
        )
        is ServerCardIconSource.Default -> ServerDefaultIcon(
            kind = icon.kind,
            modifier = modifier,
            showContainer = showContainer,
        )
    }
}

@Composable
fun ServerDefaultIcon(
    kind: ServerDefaultIconKind,
    modifier: Modifier = Modifier,
    showContainer: Boolean,
) {
    val markColor = when (kind) {
        ServerDefaultIconKind.Emby -> Color(0xFF52B54B)
    }
    val containerColor = when (kind) {
        ServerDefaultIconKind.Emby -> Color(0xFF101C16)
    }
    val logo = when (kind) {
        ServerDefaultIconKind.Emby -> embyLogo
    }
    val iconModifier = if (showContainer) {
        modifier
            .clip(MaterialTheme.shapes.medium)
            .background(containerColor)
            .padding(8.dp)
    } else {
        modifier
    }

    Image(
        imageVector = logo,
        contentDescription = null,
        modifier = iconModifier.fillMaxSize(),
        colorFilter = ColorFilter.tint(markColor),
    )
}

// Emby 官方品牌标志（来源：simple-icons，viewBox 0 0 24 24 单 path）。
// 以 ImageVector 内置于代码，ui.foundation 模块无 composeResources，代码内矢量为最简且跨平台一致的方案。
private val embyLogo: ImageVector by lazy {
    val pathData = PathParser().parsePathString(
        "M11.041 0c-.007 0-1.456 1.43-3.219 3.176L4.615 6.352l.512.513.512.512-2.819 " +
            "2.791L0 12.961l1.83 1.848c1.006 1.016 2.438 2.46 3.182 3.209l1.351 1.359.508-.496c.28-.273." +
            "515-.498.524-.498.008 0 1.266 1.264 2.794 2.808L12.97 24l.187-.182c.23-.225 5.007-4.95 " +
            "5.717-5.656l.52-.516-.502-.513c-.276-.282-.5-.52-.496-.53.003-.009 1.264-1.26 2.802-2.783 " +
            "1.538-1.522 2.8-2.776 2.803-2.785.005-.012-3.617-3.684-6.107-6.193L17.65 4.6l-.505.505c-." +
            "279.278-.517.501-.53.497-.013-.005-1.27-1.267-2.793-2.805A449.655 449.655 0 0011.041 0zM9." +
            "223 7.367c.091.038 7.951 4.608 7.957 4.627.003.013-1.781 1.056-3.965 2.32a999.898 999.898 " +
            "0 01-3.996 2.307c-.019.006-.026-1.266-.026-4.629 0-3.7.007-4.634.03-4.625Z",
    ).toNodes()
    ImageVector.Builder(
        name = "EmbyLogo",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).addPath(
        pathData = pathData,
        fill = SolidColor(Color.White),
    ).build()
}
