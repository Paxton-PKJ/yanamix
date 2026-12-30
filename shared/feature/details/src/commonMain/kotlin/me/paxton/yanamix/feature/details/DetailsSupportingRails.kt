package me.paxton.yanamix.feature.details

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.ImageNotSupported
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.time.Duration
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.MediaCredit
import me.paxton.yanamix.domain.media.MediaChapter
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.SeasonSummary
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.ui.foundation.component.MediaPosterBadges
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusS
import me.paxton.yanamix.ui.foundation.theme.iconSizeLarge
import me.paxton.yanamix.ui.foundation.theme.readableOnPageBackground
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.details_chapter_fallback_title
import me.paxton.yanamix.ui.strings.details_chapter_no_image
import me.paxton.yanamix.ui.strings.details_chapter_section_title
import me.paxton.yanamix.ui.strings.details_credit_actor
import me.paxton.yanamix.ui.strings.details_credit_director
import me.paxton.yanamix.ui.strings.details_credit_guest_star
import me.paxton.yanamix.ui.strings.details_credit_no_image
import me.paxton.yanamix.ui.strings.details_credit_producer
import me.paxton.yanamix.ui.strings.details_credit_writer
import me.paxton.yanamix.ui.strings.details_season_favorite
import me.paxton.yanamix.ui.strings.details_season_favorited
import me.paxton.yanamix.ui.strings.details_season_mark_watched
import me.paxton.yanamix.ui.strings.details_season_unplayed_count
import me.paxton.yanamix.ui.strings.details_season_watched
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
private fun String.toCreditCategoryLabel(): String = when (this) {
    "Actor" -> stringResource(Res.string.details_credit_actor)
    "Director" -> stringResource(Res.string.details_credit_director)
    "Writer" -> stringResource(Res.string.details_credit_writer)
    "Producer" -> stringResource(Res.string.details_credit_producer)
    "GuestStar" -> stringResource(Res.string.details_credit_guest_star)
    else -> this
}

// 章节 rail：复用集卡片版式（200dp 宽、112dp 图）。点击某章节即从其起始位置起播。
@Composable
internal fun ChapterRail(
    chapters: List<MediaChapter>,
    onChapterClick: (MediaChapter) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        itemsIndexed(chapters) { index, chapter ->
            ChapterCard(
                chapter = chapter,
                index = index,
                onClick = { onChapterClick(chapter) },
            )
        }
    }
}

@Composable
private fun ChapterCard(
    chapter: MediaChapter,
    index: Int,
    onClick: () -> Unit,
) {
    val title = chapter.title?.takeIf { it.isNotBlank() }
        ?: stringResource(Res.string.details_chapter_fallback_title, index + 1)
    YanamixHighlightableCard(
        onClick = onClick,
        modifier = Modifier.width(200.dp),
        contentDescription = title,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "chapterImageScale",
        )
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp)
                    .graphicsLayer {
                        scaleX = imageScale
                        scaleY = imageScale
                        shape = RoundedCornerShape(cornerRadiusM)
                        clip = true
                        // 离屏合成只在缩放态挂，见 MediaPoster 同处说明与 ADR-0030 v1.13。
                        compositingStrategy = if (imageScale != 1f) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val url = chapter.imageUrl
                if (url != null) {
                    AsyncMediaImage(
                        url = url,
                        contentDescription = title,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    // 无章节图：居中渲染「无图」图标占位，明确表示该章节无缩略图（不留空白格）。
                    Icon(
                        imageVector = Icons.Filled.ImageNotSupported,
                        contentDescription = stringResource(Res.string.details_chapter_no_image),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(iconSizeLarge),
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                // 卡片主标题统一加重字重，与下方时间戳副标题拉开层级（见 cardTitleFontWeight）。
                fontWeight = cardTitleFontWeight,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacingXS),
            )
            // 副标题：章节起始时间戳（H:MM:SS / M:SS），与集卡片副标题同层级。
            Text(
                text = formatChapterTimestamp(chapter.startPosition),
                style = MaterialTheme.typography.bodySmall,
                // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun CreditRail(
    credits: List<MediaCredit>,
    onPersonClick: (PersonRef) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        items(credits) { credit ->
            CreditCard(credit = credit, onPersonClick = onPersonClick)
        }
    }
}

@Composable
private fun CreditCard(
    credit: MediaCredit,
    onPersonClick: (PersonRef) -> Unit,
) {
    // 有完整 personRef 才可点击跳转人物页；否则保留展示但不可点击、不伪造跳转。
    val personRef = credit.personRef
    YanamixHighlightableCard(
        onClick = { personRef?.let { onPersonClick(it) } },
        enabled = personRef != null,
        contentDescription = credit.name,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "creditImageScale",
        )
        Column(
            modifier = Modifier.width(120.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .width(120.dp)
                    .height(180.dp)
                    .graphicsLayer {
                        scaleX = imageScale
                        scaleY = imageScale
                        shape = RoundedCornerShape(cornerRadiusM)
                        clip = true
                        // 离屏合成只在缩放态挂，见 MediaPoster 同处说明与 ADR-0030 v1.13。
                        compositingStrategy = if (imageScale != 1f) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                val imageUrl = credit.image?.url
                if (imageUrl != null) {
                    AsyncMediaImage(
                        url = imageUrl,
                        contentDescription = credit.name,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Text(
                        text = stringResource(Res.string.details_credit_no_image),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = credit.name,
                style = MaterialTheme.typography.titleSmall,
                // 卡片主标题统一加重字重，与下方角色名 / 分类副标题拉开层级（见 cardTitleFontWeight）。
                fontWeight = cardTitleFontWeight,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacingXS).fillMaxWidth(),
            )
            credit.role?.let { role ->
                Text(
                    text = role,
                    style = MaterialTheme.typography.bodySmall,
                    // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                    color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            credit.category?.toCreditCategoryLabel()?.let { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    // 直接压在 hero 图 / 毛玻璃页面背景上，按真实背景对比度自适应（ADR-0050）。
                    color = readableOnPageBackground(MaterialTheme.colorScheme.onSurfaceVariant),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
internal fun SeasonRail(
    seasons: List<SeasonSummary>,
    selectedSeasonNumber: Int?,
    seasonWatchedOverrides: Map<me.paxton.yanamix.domain.id.MediaId, Boolean>,
    watchedOperationSeasonId: me.paxton.yanamix.domain.id.MediaId?,
    watchedButtonsEnabled: Boolean,
    onSelectSeason: (Int?) -> Unit,
    onToggleSeasonFavorite: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    onToggleSeasonWatched: (me.paxton.yanamix.domain.id.MediaId) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        items(seasons, key = { it.id.value }) { season ->
            SeasonCard(
                season = season,
                watched = seasonWatchedOverrides[season.id] ?: (season.watchedState?.status == WatchStatus.Watched),
                explicitlyUnwatched = seasonWatchedOverrides[season.id]?.not() == true ||
                    season.watchedState?.status == WatchStatus.Unwatched,
                selected = season.seasonNumber == selectedSeasonNumber,
                onClick = { onSelectSeason(season.seasonNumber) },
                onToggleFavorite = { onToggleSeasonFavorite(season.id) },
                onToggleWatched = { onToggleSeasonWatched(season.id) },
                watchedOperationSeasonId = watchedOperationSeasonId,
                watchedButtonEnabled = watchedButtonsEnabled,
            )
        }
    }
}

@Composable
private fun SeasonCard(
    season: SeasonSummary,
    watched: Boolean,
    explicitlyUnwatched: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleWatched: () -> Unit,
    watchedOperationSeasonId: me.paxton.yanamix.domain.id.MediaId?,
    watchedButtonEnabled: Boolean,
) {
    val posterUrl = season.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url
    val defaultTextColor = detailsNeutralForeground()
    val cardFocusRequester = remember { FocusRequester() }
    YanamixHighlightableCard(
        onClick = onClick,
        modifier = Modifier.focusRequester(cardFocusRequester),
        contentDescription = season.title,
        color = Color.Transparent,
        contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
        allowNestedHighlightClaim = true,
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "seasonImageScale",
        )
        Column(
            modifier = Modifier.width(120.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .graphicsLayer {
                        scaleX = imageScale
                        scaleY = imageScale
                        shape = RoundedCornerShape(cornerRadiusM)
                        clip = true
                        // 离屏合成只在缩放态挂，见 MediaPoster 同处说明与 ADR-0030 v1.13。
                        compositingStrategy = if (imageScale != 1f) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                if (posterUrl != null) {
                    AsyncMediaImage(
                        url = posterUrl,
                        contentDescription = season.title,
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                DetailsCardCornerButton(
                    onClick = onToggleFavorite,
                    focusReturnRequester = cardFocusRequester,
                    contentDescription = stringResource(
                        if (season.isFavorite) Res.string.details_season_favorited else Res.string.details_season_favorite,
                        season.title,
                    ),
                    icon = if (season.isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    tint = if (season.isFavorite) Color(0xFFE53935) else Color.White,
                    modifier = Modifier.align(Alignment.TopStart),
                )
                DetailsCardCornerButton(
                    onClick = onToggleWatched,
                    focusReturnRequester = cardFocusRequester,
                    contentDescription = stringResource(
                        if (watched) Res.string.details_season_watched else Res.string.details_season_mark_watched,
                        season.title,
                    ),
                    icon = if (watched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
                    tint = if (watched) MaterialTheme.colorScheme.primary else Color.White,
                    modifier = Modifier.align(Alignment.TopEnd),
                    enabled = watchedButtonEnabled && watchedOperationSeasonId == null,
                    loading = watchedOperationSeasonId == season.id,
                )
                val unplayedCount = season.unplayedItemCount
                if (explicitlyUnwatched && unplayedCount != null && unplayedCount > 0) {
                    SeasonUnplayedCountBadge(
                        count = unplayedCount,
                        contentDescription = pluralStringResource(
                            Res.plurals.details_season_unplayed_count,
                            unplayedCount,
                            unplayedCount,
                        ),
                        modifier = Modifier.align(Alignment.BottomEnd),
                    )
                }
                MediaPosterBadges(
                    episodeCount = null,
                    communityRating = season.communityRating,
                )
            }
            Text(
                text = season.title,
                style = MaterialTheme.typography.bodyMedium,
                // 卡片主标题统一加重字重，与其余卡片主标题同口径（见 cardTitleFontWeight）。
                fontWeight = cardTitleFontWeight,
                color = if (selected) MaterialTheme.colorScheme.primary else defaultTextColor,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = spacingXS).fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SeasonUnplayedCountBadge(
    count: Int,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .padding(spacingXS)
            .height(24.dp)
            .widthIn(min = 28.dp)
            .clip(RoundedCornerShape(cornerRadiusS))
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = spacingS)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            maxLines = 1,
        )
    }
}

// 章节起始时间戳：Duration → H:MM:SS（有小时）/ M:SS（无小时）。语言无关的时间码，两侧一致。
private fun formatChapterTimestamp(position: Duration): String {
    val totalSeconds = position.inWholeSeconds
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    } else {
        "$minutes:${seconds.toString().padStart(2, '0')}"
    }
}
