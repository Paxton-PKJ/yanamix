package me.paxton.yanamix.feature.details

import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Public
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import yanamix.shared.feature.details.generated.resources.Res
import yanamix.shared.feature.details.generated.resources.logo_imdb
import yanamix.shared.feature.details.generated.resources.logo_musicbrainz
import yanamix.shared.feature.details.generated.resources.logo_tmdb
import yanamix.shared.feature.details.generated.resources.logo_trakt
import yanamix.shared.feature.details.generated.resources.logo_tvdb
import me.paxton.yanamix.domain.media.ExternalLink
import me.paxton.yanamix.domain.media.sanitizeExternalHttpUrl
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.theme.iconSizeSmall
import me.paxton.yanamix.ui.foundation.theme.readableNonTextOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.ui.strings.asString
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 外部链接栏：当前目标（电影/选中集/选中季，层级跟随简介）的 Emby ExternalUrls，
 * 每条链接一个按钮，按钮文字为服务端返回的 Name（IMDb / TheMovieDb / Trakt…）。
 * 单行放得下时横向排布；放不下时整体改为垂直排布（不换行折叠、不裁剪）。
 * 无任何链接时展示标题 + 空态文字（不整栏隐藏）。打开失败显式报错，不伪装成功。
 */
@Composable
internal fun ExternalLinksSection(
    links: List<ExternalLink>,
    modifier: Modifier = Modifier,
) {
    SectionTitle(appStringResource(AppStrings.details_external_links_title), modifier = modifier)
    Spacer(Modifier.height(spacingS))

    if (links.isEmpty()) {
        Text(
            text = appStringResource(AppStrings.details_external_links_empty),
            style = MaterialTheme.typography.bodySmall,
            // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
            color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
            modifier = modifier,
        )
        return
    }

    val uriHandler = LocalUriHandler.current
    val snackbarManager = LocalAppSnackbarManager.current
    var linkError by remember { mutableStateOf<UiText?>(null) }
    val linkErrorMessage = linkError?.asString()
    LaunchedEffect(snackbarManager, linkErrorMessage) {
        if (linkErrorMessage != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = linkErrorMessage,
                    severity = AppSnackbarSeverity.Error,
                    dedupeKey = "details-external-link-error",
                ),
            )
            linkError = null
        }
    }

    Column(modifier = modifier) {
        ExternalLinkButtons(
            links = links,
            onClick = { url -> linkError = openExternalUri(uriHandler, url) },
        )
    }
}

/**
 * 外部链接按钮组：先按单行横向排布测量总宽度，能容纳则保持单行；
 * 一行放不下时整体切换为垂直排布（每个按钮占一行、左对齐、按钮宽度自适应文字）。
 * 用 SubcomposeLayout 先量单行所需宽度，再据可用宽度决定横/竖排，避免按钮被裁剪或挤压。
 */
@Composable
private fun ExternalLinkButtons(
    links: List<ExternalLink>,
    onClick: (String) -> Unit,
) {
    val spacingPx = with(LocalDensity.current) { spacingS.roundToPx() }
    SubcomposeLayout(modifier = Modifier.fillMaxWidth()) { constraints ->
        val maxWidth = constraints.maxWidth
        val itemConstraints = Constraints(maxWidth = maxWidth)

        // 先量每个按钮的自然尺寸（单行时的理想宽度）。
        val rowMeasurables = subcompose("row") {
            links.forEach { link -> ExternalLinkButton(link = link, onClick = onClick) }
        }
        val rowPlaceables = rowMeasurables.map { it.measure(itemConstraints) }
        val rowWidth = rowPlaceables.sumOf { it.width } +
            spacingPx * (rowPlaceables.size - 1).coerceAtLeast(0)

        if (rowWidth <= maxWidth) {
            // 单行放得下：横向排布。
            val rowHeight = rowPlaceables.maxOfOrNull { it.height } ?: 0
            layout(width = maxWidth, height = rowHeight) {
                var x = 0
                rowPlaceables.forEach { placeable ->
                    placeable.placeRelative(x, 0)
                    x += placeable.width + spacingPx
                }
            }
        } else {
            // 单行放不下：整体改垂直排布，逐个换行、左对齐。
            val columnPlaceables = subcompose("column") {
                links.forEach { link -> ExternalLinkButton(link = link, onClick = onClick) }
            }.map { it.measure(itemConstraints) }
            val totalHeight = columnPlaceables.sumOf { it.height } +
                spacingPx * (columnPlaceables.size - 1).coerceAtLeast(0)
            layout(width = maxWidth, height = totalHeight) {
                var y = 0
                columnPlaceables.forEach { placeable ->
                    placeable.placeRelative(0, y)
                    y += placeable.height + spacingPx
                }
            }
        }
    }
}

// 外部链接胶囊尺寸：小胶囊高度与内嵌 logo 图标直径（本栏局部样式，不属通用按钮规格）。
private val externalLinkPillHeight = 32.dp
private val externalLinkLogoSize = 18.dp

/**
 * 单个外部链接胶囊：描边 + 全圆角（非实心），左侧站点 logo + 站点名文字。
 * logo 走打包内置的站点矢量图（IMDb / TMDb / TheTVDB / Trakt / MusicBrainz，见 [externalLinkLogo]），
 * 加载方式与服务器图标同理（compose 资源 + painterResource）；未知站点回退通用链接图标。
 * 品牌名文字保留以保证可读性与无障碍语义。
 */
@Composable
private fun ExternalLinkButton(link: ExternalLink, onClick: (String) -> Unit) {
    val logo = externalLinkLogo(link.name)
    val outline = readableNonTextOnPageBackground(MaterialTheme.colorScheme.outline)
    val openLinkDescription = appStringResource(AppStrings.a11y_open_external_link, link.name)
    Row(
        modifier = Modifier
            .heightIn(min = externalLinkPillHeight)
            .clip(CircleShape)
            .border(width = 1.dp, color = outline, shape = CircleShape)
            .clickable(role = Role.Button) { onClick(link.url) }
            .semantics { contentDescription = openLinkDescription }
            .padding(horizontal = spacingM, vertical = spacingXS),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        ExternalLinkLogo(logo = logo)
        Text(
            text = link.name,
            style = MaterialTheme.typography.labelLarge,
            // 胶囊只有描边、无实底，文字直接压在页面背景上（ADR-0050）。
            color = readableOnPageBackground(MaterialTheme.colorScheme.onSurface),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 站点 logo：已知站点用打包内置的品牌矢量图（保留品牌原色，不做 tint），
 * 未知站点用通用链接图标（跟随主题着色）。
 */
@Composable
private fun ExternalLinkLogo(logo: DrawableResource?) {
    if (logo == null) {
        Icon(
            imageVector = Icons.Filled.Public,
            contentDescription = null,
            // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
            tint = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
            modifier = Modifier.size(iconSizeSmall),
        )
        return
    }
    Image(
        painter = painterResource(logo),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier.size(externalLinkLogoSize),
    )
}

/**
 * 由 Emby 返回的站点 Name 映射到打包内置的品牌矢量图。识别失败返回 null（用通用图标）。
 * 仅按站点名做大小写不敏感的包含匹配，不自造 URL，不依赖服务端未返回的字段。
 */
private fun externalLinkLogo(name: String): DrawableResource? {
    val normalized = name.lowercase()
    return when {
        "imdb" in normalized -> Res.drawable.logo_imdb
        "themoviedb" in normalized || "tmdb" in normalized || "moviedb" in normalized -> Res.drawable.logo_tmdb
        "thetvdb" in normalized || "tvdb" in normalized -> Res.drawable.logo_tvdb
        "trakt" in normalized -> Res.drawable.logo_trakt
        "musicbrainz" in normalized -> Res.drawable.logo_musicbrainz
        else -> null
    }
}

// 打开外链前强制校验 HTTP(S) 协议；拒绝或打开失败时返回可读错误文案（不吞异常、不伪装成功），成功返回 null。
internal fun openExternalUri(
    uriHandler: UriHandler,
    url: String,
): UiText? {
    val sanitizedUrl = sanitizeExternalHttpUrl(url)
        ?: return UiText.Resource(AppStrings.details_external_links_open_failed, url)
    return try {
        uriHandler.openUri(sanitizedUrl)
        null
    } catch (error: Throwable) {
        val reason = error.message ?: sanitizedUrl
        UiText.Resource(AppStrings.details_external_links_open_failed, reason)
    }
}
