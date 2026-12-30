package me.paxton.yanamix.feature.servermanagement

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import me.paxton.yanamix.ui.foundation.i18n.appPluralStringResource
import yanamix.shared.ui.foundation.generated.resources.Res
import yanamix.shared.ui.foundation.generated.resources.server_alternate_lines_count
import kotlin.time.Clock
import kotlin.time.Instant
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import me.paxton.yanamix.ui.foundation.theme.ColorSuccess
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight

// Product requirement: List cards share one information-column slot so every tag column aligns.
// The existing 65% responsive cap below only compresses this preferred width on narrow layouts.
internal val ServerListInformationColumnWidth = 140.dp
internal val ServerListCollectionCountColumnWidth = 70.dp
private val ServerListTagColumnMaxWidth = 280.dp
private val ServerListColumnSpacing = 4.dp
private val ServerListTagColumnEndSpacing = 4.dp
// The count placeable already reaches the content boundary; this compensates the remaining
// rounded-card visual inset reported in the real List rendering without changing Grid spacing.
private val ServerListCollectionCountBottomOffset = 4.dp

private enum class ServerListCardSlot {
    Information,
    Counts,
    Tags,
}

@Composable
internal fun ServerListCardColumns(
    information: @Composable () -> Unit,
    counts: @Composable () -> Unit,
    tags: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    SubcomposeLayout(modifier = modifier) { constraints ->
        val informationWidth = serverListInformationColumnWidth(
            containerWidth = constraints.maxWidth,
            preferredWidth = ServerListInformationColumnWidth.roundToPx(),
        )
        val informationConstraints = constraints.copy(
            minWidth = informationWidth,
            maxWidth = informationWidth,
            minHeight = 0,
        )
        val informationPlaceable = subcompose(ServerListCardSlot.Information, information)
            .single()
            .measure(informationConstraints)
        val countsPlaceable = subcompose(ServerListCardSlot.Counts, counts)
            .single()
            .measure(informationConstraints)
        val countsSpacing = 6.dp.roundToPx()
        val layoutHeight = (informationPlaceable.height + countsSpacing + countsPlaceable.height)
            .coerceIn(constraints.minHeight, constraints.maxHeight)
        val columnSpacing = ServerListColumnSpacing.roundToPx()
        val endSpacing = ServerListTagColumnEndSpacing.roundToPx()
        val tagColumnWidth = serverListTagColumnWidth(
            containerWidth = constraints.maxWidth,
            informationWidth = informationWidth,
            columnSpacing = columnSpacing,
            endSpacing = endSpacing,
            preferredWidth = ServerListTagColumnMaxWidth.roundToPx(),
        )
        val tagsPlaceable = subcompose(ServerListCardSlot.Tags, tags)
            .singleOrNull()
            ?.measure(
                constraints.copy(
                    minWidth = tagColumnWidth,
                    maxWidth = tagColumnWidth,
                    minHeight = layoutHeight,
                    maxHeight = layoutHeight,
                ),
            )

        layout(width = constraints.maxWidth, height = layoutHeight) {
            informationPlaceable.placeRelative(x = 0, y = 0)
            countsPlaceable.placeRelative(
                x = 0,
                y = serverListBottomAlignedY(
                    containerHeight = layoutHeight,
                    contentHeight = countsPlaceable.height,
                    visualBottomOffset = ServerListCollectionCountBottomOffset.roundToPx(),
                ),
            )
            tagsPlaceable?.placeRelative(
                x = informationWidth + columnSpacing,
                y = 0,
            )
        }
    }
}

internal fun serverListInformationColumnWidth(
    containerWidth: Int,
    preferredWidth: Int,
): Int = minOf(
    preferredWidth,
    (containerWidth * 0.65f).roundToInt(),
)

internal fun serverListBottomAlignedY(
    containerHeight: Int,
    contentHeight: Int,
    visualBottomOffset: Int = 0,
): Int = containerHeight - contentHeight + visualBottomOffset

internal fun serverListTagColumnWidth(
    containerWidth: Int,
    informationWidth: Int,
    columnSpacing: Int,
    endSpacing: Int,
    preferredWidth: Int,
): Int = minOf(
    preferredWidth,
    (containerWidth - informationWidth - columnSpacing - endSpacing).coerceAtLeast(0),
)

@Composable
internal fun ServerCardIdentity(
    server: ServerProfile,
    strings: ServerCardStatusStrings,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = server.name,
            style = MaterialTheme.typography.titleMedium,
            // 原为硬写 Bold，收敛到全局卡片主标题字重：本 identity 同时用于列表态与网格态服务器卡，
            // 与下方 bodySmall 低强调副标题拉开层级（见 cardTitleFontWeight）。
            fontWeight = cardTitleFontWeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = serverTypeSubtitle(server, strings),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun ServerCardMetadataRow(
    server: ServerProfile,
    details: ServerCardDetails,
    blocked: Boolean,
    usernameVisible: Boolean,
    lastPlayedVisible: Boolean,
    strings: ServerCardStatusStrings,
) {
    val username = (details.username as? ServerCardFieldState.Ready)?.value
    val showUsername = server.loggedIn && !blocked && usernameVisible && !username.isNullOrBlank()
    val authLabel = when {
        blocked -> strings.loginExpired
        !server.loggedIn -> strings.signedOut
        else -> null
    }
    val lastPlayed = if (server.loggedIn && lastPlayedVisible) {
        serverCardLastPlayedText(details.lastPlayedDate, Clock.System.now(), strings)
    } else {
        null
    }
    if (authLabel == null && !showUsername && lastPlayed == null) return

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (authLabel != null || showUsername) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(6.dp).background(
                        if (authLabel == null) ColorSuccess else MaterialTheme.colorScheme.error,
                        CircleShape,
                    ),
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = authLabel ?: username.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Spacer(Modifier.weight(1f))
        }
        lastPlayed?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (authLabel != null || showUsername) {
                    Modifier.weight(0.6f, fill = false)
                } else {
                    Modifier
                },
            )
        }
    }
}

internal data class ServerGridCardMetadataPresentation(
    val showSessionDot: Boolean,
    val text: String,
    val sessionBlocked: Boolean = false,
)

internal fun serverGridCardMetadataPresentation(
    server: ServerProfile,
    details: ServerCardDetails,
    usernameVisible: Boolean,
    lastPlayedVisible: Boolean,
    now: Instant,
    strings: ServerCardStatusStrings,
    blocked: Boolean = false,
): ServerGridCardMetadataPresentation? {
    val username = (details.username as? ServerCardFieldState.Ready)?.value
        ?.takeIf { server.loggedIn && !blocked && usernameVisible && it.isNotBlank() }
    val authLabel = when {
        blocked -> strings.loginExpired
        !server.loggedIn -> strings.signedOut
        else -> null
    }
    val lastPlayed = if (server.loggedIn && lastPlayedVisible) {
        serverCardLastPlayedText(details.lastPlayedDate, now, strings)
    } else {
        null
    }
    val text = listOfNotNull(authLabel ?: username, lastPlayed).joinToString(" | ")
    return text.takeIf { it.isNotEmpty() }?.let {
        ServerGridCardMetadataPresentation(
            showSessionDot = authLabel != null || username != null,
            sessionBlocked = authLabel != null,
            text = it,
        )
    }
}

@Composable
internal fun ServerGridCardMetadataRow(
    server: ServerProfile,
    details: ServerCardDetails,
    blocked: Boolean,
    usernameVisible: Boolean,
    lastPlayedVisible: Boolean,
    strings: ServerCardStatusStrings,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    val presentation = serverGridCardMetadataPresentation(
        server = server,
        details = details,
        usernameVisible = usernameVisible,
        lastPlayedVisible = lastPlayedVisible,
        now = Clock.System.now(),
        strings = strings,
        blocked = blocked,
    ) ?: return

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (presentation.showSessionDot) {
            Box(
                Modifier.size(6.dp).background(
                    if (presentation.sessionBlocked) MaterialTheme.colorScheme.error else ColorSuccess,
                    CircleShape,
                ),
            )
            Spacer(Modifier.width(3.dp))
        }
        Text(
            text = presentation.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun serverCardLastPlayedText(
    state: ServerCardFieldState<Instant?>,
    now: Instant,
    strings: ServerCardStatusStrings,
): String? {
    val lastPlayedDate = (state as? ServerCardFieldState.Ready)?.value ?: return null
    // “距离上次观看”在语义上不能为负；服务端/客户端时钟偏差导致未来时间时只归零展示，原始 Instant 不变。
    val days = (now - lastPlayedDate).inWholeDays.coerceAtLeast(0)
    return strings.lastPlayedDays(days)
}

internal fun serverCardMovieCountText(
    state: ServerCardFieldState<ServerCardCollectionCounts>,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String =
    (state as? ServerCardFieldState.Ready)?.value?.movieCount?.let {
        LocaleFormatters.formatInteger(it, language)
    } ?: "—"

internal fun serverCardSeriesCountText(
    state: ServerCardFieldState<ServerCardCollectionCounts>,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String =
    (state as? ServerCardFieldState.Ready)?.value?.seriesCount?.let {
        LocaleFormatters.formatInteger(it, language)
    } ?: "—"

@Composable
internal fun ServerCollectionCountsRow(
    state: ServerCardFieldState<ServerCardCollectionCounts>,
    strings: ServerCardStatusStrings,
    layout: ServerCollectionCountsLayout = ServerCollectionCountsLayout.SpaceBetween,
) {
    val movieCount = serverCardMovieCountText(state)
    val seriesCount = serverCardSeriesCountText(state)
    val equalColumns = layout == ServerCollectionCountsLayout.EqualColumns
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (equalColumns) {
            Arrangement.Start
        } else {
            Arrangement.SpaceBetween
        },
    ) {
        Row(
            modifier = if (equalColumns) Modifier.width(ServerListCollectionCountColumnWidth) else Modifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Movie,
                contentDescription = strings.movies,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(3.dp))
            Text(
                text = movieCount,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Tv,
                contentDescription = strings.series,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(3.dp))
            Text(
                text = seriesCount,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal enum class ServerCollectionCountsLayout {
    SpaceBetween,
    EqualColumns,
}

internal data class ServerCardStatusStrings(
    val aggregation: String,
    val pinned: String,
    val showUsername: String,
    val showLastPlayed: String,
    val signedOut: String = "Signed out",
    val loginExpired: String = "Login expired",
    val lastPlayedDays: (Long) -> String,
    val movies: String,
    val series: String,
    val type: (ServerType) -> String,
    val alternateLines: (Int) -> String,
)

internal fun serverCardStatusStrings(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): ServerCardStatusStrings =
    when (language) {
        AppDisplayLanguage.SimplifiedChinese -> ServerCardStatusStrings(
            aggregation = "聚合",
            pinned = "钉住",
            showUsername = "显示用户名",
            showLastPlayed = "显示上次观看时间",
            signedOut = "未登录",
            loginExpired = "登录失效",
            lastPlayedDays = { days -> "${LocaleFormatters.formatInteger(days.coerceAtLeast(0L), language)}天前" },
            movies = "电影数量",
            series = "剧集数量",
            type = { type ->
                when (type) {
                    ServerType.Emby -> "Emby"
                    ServerType.Jellyfin -> "Jellyfin"
                    ServerType.WebDav -> "WebDAV"
                    ServerType.Local -> "本地媒体"
                    ServerType.Unknown -> "未知"
                }
            },
            alternateLines = { "另有 ${LocaleFormatters.formatInteger(it, language)} 条备选线路" },
        )
        else -> ServerCardStatusStrings(
            aggregation = "Aggregate",
            pinned = "Pinned",
            showUsername = "Show username",
            showLastPlayed = "Show last watched",
            signedOut = "Signed out",
            loginExpired = "Login expired",
            lastPlayedDays = { days -> "${LocaleFormatters.formatInteger(days.coerceAtLeast(0L), language)}d ago" },
            movies = "Movie count",
            series = "Series count",
            type = { type ->
                when (type) {
                    ServerType.Emby -> "Emby"
                    ServerType.Jellyfin -> "Jellyfin"
                    ServerType.WebDav -> "WebDAV"
                    ServerType.Local -> "Local media"
                    ServerType.Unknown -> "Unknown"
                }
            },
            alternateLines = { "${LocaleFormatters.formatInteger(it, language)} alternate ${if (it == 1) "line" else "lines"}" },
        )
    }

@Composable
internal fun serverCardAlternateLinesText(count: Int): String =
    appPluralStringResource(Res.plurals.server_alternate_lines_count, count, count)

@Composable
internal fun rememberServerCardStatusStrings(server: ServerProfile): ServerCardStatusStrings {
    val base = serverCardStatusStrings()
    val alternateLinesCount = server.alternateLines.size
    val resolvedAlternateLines = if (alternateLinesCount > 0) {
        serverCardAlternateLinesText(alternateLinesCount)
    } else {
        null
    }
    return if (resolvedAlternateLines == null) {
        base
    } else {
        base.copy(
            alternateLines = { count ->
                if (count == alternateLinesCount) resolvedAlternateLines else base.alternateLines(count)
            },
        )
    }
}

internal fun serverCardLabels(
    server: ServerProfile,
    strings: ServerCardStatusStrings,
): List<String> = buildList {
    if (server.participatesInAggregation) add(strings.aggregation)
    if (server.pinnedToSidebar) add(strings.pinned)
    if (server.alternateLines.isNotEmpty()) add(strings.alternateLines(server.alternateLines.size))
}

internal fun serverCardSummary(
    server: ServerProfile,
    strings: ServerCardStatusStrings,
): String = serverCardLabels(server, strings).joinToString(" · ")

internal fun serverTypeSubtitle(
    server: ServerProfile,
    strings: ServerCardStatusStrings,
): String {
    val type = strings.type(server.type)
    val version = server.serverVersion?.trim()?.takeIf { it.isNotEmpty() }
    return if (version != null && (server.type == ServerType.Emby || server.type == ServerType.Jellyfin)) {
        "$type · $version"
    } else {
        type
    }
}
