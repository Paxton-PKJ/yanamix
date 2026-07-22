package me.paxton.yanamix.feature.persondetails

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.SectionHeader
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS

@Composable
fun PersonDetailsScreen(
    state: PersonDetailsUiState,
    onRetry: () -> Unit,
    onRefresh: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    when (state) {
        is PersonDetailsUiState.Loading -> LoadingState(message = "正在加载人物详情…")
        is PersonDetailsUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        is PersonDetailsUiState.Content -> YanamixRefreshablePage(
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            // 刷新与返回同行由 app-shell PageBackAction.trailingAction 承载，抑制默认右上角浮层。
            showOverlayButton = false,
        ) {
            PersonDetailsContent(
                detail = state.detail,
                onMediaClick = onMediaClick,
                contentPadding = contentPadding,
            )
        }
    }
}

@Composable
private fun PersonDetailsContent(
    detail: PersonDetail,
    onMediaClick: (MediaRef) -> Unit,
    contentPadding: PaddingValues,
) {
    val layoutDirection = LocalLayoutDirection.current
    val startInset = contentPadding.calculateStartPadding(layoutDirection)
    val endInset = contentPadding.calculateEndPadding(layoutDirection)
    val bottomInset = contentPadding.calculateBottomPadding()
    val horizontal = Modifier.padding(start = startInset + spacingL, end = endInset + spacingL)
    val railPadding = PaddingValues(start = startInset + spacingL, end = endInset + spacingL)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val heroHeight = maxHeight * 0.55f

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            PersonHero(
                detail = detail,
                heroHeight = heroHeight,
                modifier = Modifier.fillMaxWidth().height(heroHeight),
            )

            // 简介为空时隐藏简介区，不显示占位。
            detail.overview?.let { overview ->
                Spacer(Modifier.height(spacingM))
                Text(
                    text = overview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = horizontal.then(Modifier.widthIn(max = 720.dp)),
                )
            }

            if (detail.movies.isNotEmpty()) {
                Spacer(Modifier.height(spacingL))
                SectionHeader(title = "参与电影", modifier = horizontal)
                Spacer(Modifier.height(spacingS))
                WorkRail(items = detail.movies, onMediaClick = onMediaClick, contentPadding = railPadding)
            }

            if (detail.series.isNotEmpty()) {
                Spacer(Modifier.height(spacingL))
                SectionHeader(title = "参与剧集", modifier = horizontal)
                Spacer(Modifier.height(spacingS))
                WorkRail(items = detail.series, onMediaClick = onMediaClick, contentPadding = railPadding)
            }

            // 电影与剧集都为空时，在作品区显示占位。
            if (detail.movies.isEmpty() && detail.series.isEmpty()) {
                Spacer(Modifier.height(spacingL))
                Text(
                    text = "暂无参与作品",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = horizontal,
                )
            }

            ExternalLinks(detail = detail, modifier = horizontal)

            Spacer(Modifier.height(bottomInset + 24.dp))
        }
    }
}

@Composable
private fun PersonHero(
    detail: PersonDetail,
    heroHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val photoUrl = detail.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
        ?: detail.images.firstOrNull()?.url

    Box(modifier = modifier) {
        if (photoUrl != null) {
            // 背景层：同一图片放大 + 模糊，模拟图片边缘色扩展填充。
            AsyncMediaImage(
                url = photoUrl,
                contentDescription = "",
                modifier = Modifier
                    .fillMaxSize()
                    .blur(48.dp),
                contentScale = ContentScale.Crop,
            )
            // 前景层：头像完整显示、不裁切。
            AsyncMediaImage(
                url = photoUrl,
                contentDescription = detail.name,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = spacingL),
                contentScale = ContentScale.Fit,
            )
        }

        val gradientColor = MaterialTheme.colorScheme.background
        Box(
            modifier = Modifier.fillMaxSize().drawWithCache {
                val brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, gradientColor.copy(alpha = 0.6f), gradientColor),
                    startY = size.height * 0.65f,
                    endY = size.height,
                )
                onDrawBehind { drawRect(brush) }
            },
        )

        Text(
            text = detail.name,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = spacingL, vertical = spacingL),
        )
    }
}

@Composable
private fun WorkRail(
    items: List<MediaItem>,
    onMediaClick: (MediaRef) -> Unit,
    contentPadding: PaddingValues,
) {
    YanamixMediaRail(
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        items(items.size, key = { items[it].ref.mediaId.value }) { index ->
            val media = items[index]
            YanamixActionSurface(
                onClick = { onMediaClick(media.ref) },
                contentDescription = media.title,
                color = MaterialTheme.colorScheme.surface,
                contentPadding = PaddingValues(0.dp),
            ) {
                MediaPoster(
                    images = media.images,
                    title = media.title,
                    subtitle = media.productionYear?.toString(),
                )
            }
        }
    }
}

@Composable
private fun ExternalLinks(
    detail: PersonDetail,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    val tmdbUrl = detail.tmdbUrl()
    val imdbUrl = detail.imdbUrl()
    // 两个 provider ID 都缺失时隐藏整个外部链接区，不显示占位。
    if (tmdbUrl == null && imdbUrl == null) return

    var linkError by remember { mutableStateOf<String?>(null) }

    Spacer(Modifier.height(spacingL))
    SectionHeader(title = "外部链接", modifier = modifier)
    Spacer(Modifier.height(spacingS))
    Column(modifier = modifier) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            tmdbUrl?.let { url ->
                YanamixButton(
                    text = "TMDB",
                    onClick = { linkError = openUri(uriHandler, url) },
                )
            }
            imdbUrl?.let { url ->
                YanamixButton(
                    text = "IMDb",
                    onClick = { linkError = openUri(uriHandler, url) },
                )
            }
        }
        // 打开失败显式展示错误信息，不伪装成功。
        linkError?.let { message ->
            Spacer(Modifier.height(spacingS))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

private fun openUri(uriHandler: UriHandler, url: String): String? = try {
    uriHandler.openUri(url)
    null
} catch (error: Throwable) {
    "无法打开链接：${error.message ?: url}"
}
