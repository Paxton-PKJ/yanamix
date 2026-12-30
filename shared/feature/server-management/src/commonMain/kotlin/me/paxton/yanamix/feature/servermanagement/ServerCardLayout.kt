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
import kotlin.time.Clock
import kotlin.time.Instant
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.i18n.LocaleFormatters
import me.paxton.yanamix.ui.foundation.theme.ColorSuccess
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.applyPlatformLocale
import me.paxton.yanamix.ui.strings.currentAppDisplayLanguage
import me.paxton.yanamix.ui.strings.common_signed_out
import me.paxton.yanamix.ui.strings.server_card_aggregation
import me.paxton.yanamix.ui.strings.server_card_alternate_lines
import me.paxton.yanamix.ui.strings.server_card_last_played_days
import me.paxton.yanamix.ui.strings.server_card_login_expired
import me.paxton.yanamix.ui.strings.server_card_movies
import me.paxton.yanamix.ui.strings.server_card_pinned
import me.paxton.yanamix.ui.strings.server_card_series
import me.paxton.yanamix.ui.strings.server_card_show_last_played
import me.paxton.yanamix.ui.strings.server_card_show_username
import me.paxton.yanamix.ui.strings.server_type_local
import me.paxton.yanamix.ui.strings.server_type_unknown
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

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
    language: AppDisplayLanguage = currentAppDisplayLanguage(),
): String =
    (state as? ServerCardFieldState.Ready)?.value?.movieCount?.let {
        LocaleFormatters.formatInteger(it, language)
    } ?: "—"

internal fun serverCardSeriesCountText(
    state: ServerCardFieldState<ServerCardCollectionCounts>,
    language: AppDisplayLanguage = currentAppDisplayLanguage(),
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
    val language = LocalAppDisplayLanguage.current
    val movieCount = serverCardMovieCountText(state, language)
    val seriesCount = serverCardSeriesCountText(state, language)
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

@Composable
internal fun serverCardStatusStrings(): ServerCardStatusStrings {
    val language = LocalAppDisplayLanguage.current
    val lastPlayedDaysTemplate = stringResource(Res.string.server_card_last_played_days, "__DAYS__")
    val localLabel = stringResource(Res.string.server_type_local)
    val unknownLabel = stringResource(Res.string.server_type_unknown)
    val alternateLineOne = pluralStringResource(Res.plurals.server_card_alternate_lines, 1, "__COUNT__")
    val alternateLineOther = pluralStringResource(Res.plurals.server_card_alternate_lines, 2, "__COUNT__")
    return ServerCardStatusStrings(
        aggregation = stringResource(Res.string.server_card_aggregation),
        pinned = stringResource(Res.string.server_card_pinned),
        showUsername = stringResource(Res.string.server_card_show_username),
        showLastPlayed = stringResource(Res.string.server_card_show_last_played),
        signedOut = stringResource(Res.string.common_signed_out),
        loginExpired = stringResource(Res.string.server_card_login_expired),
        lastPlayedDays = { days ->
            lastPlayedDaysTemplate.replace(
                "__DAYS__",
                LocaleFormatters.formatInteger(days.coerceAtLeast(0L), language),
            )
        },
        movies = stringResource(Res.string.server_card_movies),
        series = stringResource(Res.string.server_card_series),
        type = { type ->
            when (type) {
                ServerType.Emby -> "Emby"
                ServerType.Jellyfin -> "Jellyfin"
                ServerType.WebDav -> "WebDAV"
                ServerType.Local -> localLabel
                ServerType.Unknown -> unknownLabel
            }
        },
        alternateLines = { count ->
            (if (count == 1) alternateLineOne else alternateLineOther).replace(
                "__COUNT__",
                LocaleFormatters.formatInteger(count, language),
            )
        },
    )
}

internal suspend fun resolveServerCardStatusStrings(
    language: AppDisplayLanguage? = null,
): ServerCardStatusStrings {
    if (language != null) {
        applyPlatformLocale(language)
    }
    val resolvedLanguage = language ?: currentAppDisplayLanguage()
    val lastPlayedDaysTemplate = getString(Res.string.server_card_last_played_days, "__DAYS__")
    val localLabel = getString(Res.string.server_type_local)
    val unknownLabel = getString(Res.string.server_type_unknown)
    val alternateLineOne = getPluralString(Res.plurals.server_card_alternate_lines, 1, "__COUNT__")
    val alternateLineOther = getPluralString(Res.plurals.server_card_alternate_lines, 2, "__COUNT__")
    return ServerCardStatusStrings(
        aggregation = getString(Res.string.server_card_aggregation),
        pinned = getString(Res.string.server_card_pinned),
        showUsername = getString(Res.string.server_card_show_username),
        showLastPlayed = getString(Res.string.server_card_show_last_played),
        signedOut = getString(Res.string.common_signed_out),
        loginExpired = getString(Res.string.server_card_login_expired),
        lastPlayedDays = { days ->
            lastPlayedDaysTemplate.replace(
                "__DAYS__",
                LocaleFormatters.formatInteger(days.coerceAtLeast(0L), resolvedLanguage),
            )
        },
        movies = getString(Res.string.server_card_movies),
        series = getString(Res.string.server_card_series),
        type = { type ->
            when (type) {
                ServerType.Emby -> "Emby"
                ServerType.Jellyfin -> "Jellyfin"
                ServerType.WebDav -> "WebDAV"
                ServerType.Local -> localLabel
                ServerType.Unknown -> unknownLabel
            }
        },
        alternateLines = { count ->
            (if (count == 1) alternateLineOne else alternateLineOther).replace(
                "__COUNT__",
                LocaleFormatters.formatInteger(count, resolvedLanguage),
            )
        },
    )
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
