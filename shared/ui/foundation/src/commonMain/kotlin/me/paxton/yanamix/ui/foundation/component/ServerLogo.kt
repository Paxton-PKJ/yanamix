package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage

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
    val markHighlightColor = when (kind) {
        ServerDefaultIconKind.Emby -> Color(0xFF75D662)
    }
    val containerColor = when (kind) {
        ServerDefaultIconKind.Emby -> Color(0xFF101C16)
    }
    val iconModifier = if (showContainer) {
        modifier
            .clip(MaterialTheme.shapes.medium)
            .background(containerColor)
            .padding(8.dp)
    } else {
        modifier
    }

    Canvas(modifier = iconModifier.fillMaxSize()) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = min(size.width, size.height) * 0.46f
        val outer = Path()
        repeat(6) { index ->
            val angle = -PI / 2.0 + index * PI / 3.0
            val point = Offset(
                x = center.x + (cos(angle) * radius).toFloat(),
                y = center.y + (sin(angle) * radius).toFloat(),
            )
            if (index == 0) {
                outer.moveTo(point.x, point.y)
            } else {
                outer.lineTo(point.x, point.y)
            }
        }
        outer.close()
        drawPath(path = outer, color = markColor)

        val inner = Path()
        repeat(6) { index ->
            val angle = -PI / 2.0 + index * PI / 3.0
            val point = Offset(
                x = center.x + (cos(angle) * radius * 0.56f).toFloat(),
                y = center.y + (sin(angle) * radius * 0.56f).toFloat(),
            )
            if (index == 0) {
                inner.moveTo(point.x, point.y)
            } else {
                inner.lineTo(point.x, point.y)
            }
        }
        inner.close()
        drawPath(path = inner, color = containerColor)
        drawCircle(
            color = markHighlightColor,
            radius = radius * 0.18f,
            center = center,
        )
    }
}
