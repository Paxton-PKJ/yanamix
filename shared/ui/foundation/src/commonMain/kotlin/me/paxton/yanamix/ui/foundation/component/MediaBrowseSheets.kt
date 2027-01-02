package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.ui.foundation.accessibility.StatusLiveRegionRole
import me.paxton.yanamix.ui.foundation.accessibility.statusLiveRegion
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

/**
 * 媒体结果展示样式（收藏 / 搜索 / 库浏览共用口径）。
 * storageValue 与搜索页 / 收藏页历史键一致。
 */
enum class MediaCardDisplayStyle(val storageValue: String) {
    List("list"),
    PosterGrid("poster_grid"),
    BackdropCards("backdrop_cards"),
    BannerCards("banner_cards");

    companion object {
        fun fromStorageValue(value: String): MediaCardDisplayStyle? =
            entries.firstOrNull { it.storageValue == value }
    }
}

/** 播放状态筛选（收藏 / 库内收藏等复用）。 */
enum class MediaPlaybackFilter { All, Unwatched, InProgress, Watched }

/**
 * 媒体结果筛选态（收藏筛选面板同构：类型/标签/年份/年代/分级/播放状态）。
 */
data class MediaItemFilterState(
    val selectedGenres: Set<String> = emptySet(),
    val selectedTags: Set<String> = emptySet(),
    val selectedYears: Set<Int> = emptySet(),
    val selectedYearDecades: Set<Int> = emptySet(),
    val selectedRatings: Set<String> = emptySet(),
    val playback: MediaPlaybackFilter = MediaPlaybackFilter.All,
)

data class MediaItemFilterOptions(
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val years: List<Int> = emptyList(),
    val yearDecades: List<Int> = emptyList(),
    val ratings: List<String> = emptyList(),
)

/**
 * 卡片样式选择 sheet 内容（收藏 / 搜索 / 库浏览共用）。
 * 外层由调用方包 [YanamixModalSheet]。
 */
@Composable
fun MediaCardDisplayStyleSheet(
    selected: MediaCardDisplayStyle,
    onSelect: (MediaCardDisplayStyle) -> Unit,
    title: String = mediaBrowseSheetStrings().display,
    label: (MediaCardDisplayStyle) -> String = mediaBrowseSheetStrings()::displayStyleLabel,
) {
    Column(verticalArrangement = Arrangement.spacedBy(spacingXS)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .padding(horizontal = spacingL, vertical = spacingS)
                .semantics { heading() },
        )
        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            MediaCardDisplayStyle.entries.forEach { style ->
                YanamixSelectionRow(
                    title = label(style),
                    selected = style == selected,
                    onClick = { onSelect(style) },
                )
            }
        }
        Spacer(modifier = Modifier.height(spacingL))
    }
}

/**
 * 媒体筛选 sheet 内容（收藏 / 搜索 / 库浏览共用：多选行 + 子弹窗）。
 * 外层由调用方包 [YanamixModalSheet]。
 *
 * @param showPlaybackFilter 是否显示播放状态字段（库「全部」可关，收藏与搜索可开）。
 * @param onReset 点击重置按钮时的附加回调（例如重置搜索页独有的「仅收藏」开关）。
 * @param extraControls 播放状态与元信息多选行之间的可选扩展控件槽位（例如搜索页「仅收藏」开关）。
 * @param optionsLoadingMessage 非空时替代元信息多选行显示异步筛选项加载态文案。
 * @param optionsErrorMessage 非空时替代元信息多选行显示异步筛选项错误态文案。
 */
@Composable
fun MediaItemFilterSheet(
    filter: MediaItemFilterState,
    options: MediaItemFilterOptions,
    onApply: (MediaItemFilterState) -> Unit,
    onConfirm: () -> Unit,
    showPlaybackFilter: Boolean = true,
    strings: MediaBrowseSheetStrings = mediaBrowseSheetStrings(),
    onReset: (() -> Unit)? = null,
    extraControls: (@Composable () -> Unit)? = null,
    optionsLoadingMessage: String? = null,
    optionsErrorMessage: String? = null,
) {
    var draftFilter by remember(filter) { mutableStateOf(filter) }
    var activePicker by remember { mutableStateOf<MediaFilterPicker?>(null) }
    val optionsReady = optionsLoadingMessage == null && optionsErrorMessage == null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = spacingL),
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL, vertical = spacingS),
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.filter,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            YanamixTextButton(
                text = strings.resetDefaults,
                onClick = {
                    draftFilter = MediaItemFilterState()
                    onReset?.invoke()
                },
            )
            YanamixButton(
                text = strings.confirm,
                onClick = {
                    onApply(draftFilter)
                    onConfirm()
                },
            )
        }
        if (showPlaybackFilter) {
            MediaPlaybackField(
                playback = draftFilter.playback,
                strings = strings,
                onPlaybackChange = { draftFilter = draftFilter.copy(playback = it) },
            )
        }
        extraControls?.invoke()
        val snackbarManager = LocalAppSnackbarManager.current
        LaunchedEffect(snackbarManager, optionsErrorMessage) {
            if (optionsErrorMessage != null && snackbarManager != null) {
                snackbarManager.show(
                    AppSnackbarMessage(
                        text = optionsErrorMessage,
                        severity = AppSnackbarSeverity.Error,
                        dedupeKey = "media-browse-filter-options-error",
                    ),
                )
            }
        }
        when {
            optionsLoadingMessage != null -> Text(
                text = optionsLoadingMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(horizontal = spacingL, vertical = spacingM)
                    .statusLiveRegion(StatusLiveRegionRole.Progress),
            )
            optionsErrorMessage != null -> Unit
            else -> {
                MediaFilterPickerRow(
                    title = strings.genres,
                    selectedLabels = options.genres.filter { it in draftFilter.selectedGenres },
                    onClick = { activePicker = MediaFilterPicker.Genres },
                )
                MediaFilterPickerRow(
                    title = strings.tags,
                    selectedLabels = options.tags.filter { it in draftFilter.selectedTags },
                    onClick = { activePicker = MediaFilterPicker.Tags },
                )
                MediaFilterPickerRow(
                    title = strings.years,
                    selectedLabels = options.yearDecades
                        .filter { it in draftFilter.selectedYearDecades }
                        .map { strings.decadeLabel(it) } +
                        options.years.filter { it in draftFilter.selectedYears }.map { it.toString() },
                    onClick = { activePicker = MediaFilterPicker.Years },
                )
                MediaFilterPickerRow(
                    title = strings.officialRating,
                    selectedLabels = options.ratings.filter { it in draftFilter.selectedRatings },
                    onClick = { activePicker = MediaFilterPicker.Ratings },
                )
            }
        }
    }

    if (optionsReady) {
        when (activePicker) {
            MediaFilterPicker.Genres -> MediaMultiSelectDialog(
                title = strings.genres,
                items = options.genres,
                selectedItems = draftFilter.selectedGenres,
                confirmText = strings.confirm,
                onSelectionChange = { draftFilter = draftFilter.copy(selectedGenres = it) },
                onDismiss = { activePicker = null },
            )
            MediaFilterPicker.Tags -> MediaMultiSelectDialog(
                title = strings.tags,
                items = options.tags,
                selectedItems = draftFilter.selectedTags,
                confirmText = strings.confirm,
                onSelectionChange = { draftFilter = draftFilter.copy(selectedTags = it) },
                onDismiss = { activePicker = null },
            )
            MediaFilterPicker.Years -> MediaYearDialog(
                decades = options.yearDecades,
                years = options.years,
                selectedDecades = draftFilter.selectedYearDecades,
                selectedYears = draftFilter.selectedYears,
                strings = strings,
                onDecadeSelectionChange = { draftFilter = draftFilter.copy(selectedYearDecades = it) },
                onYearSelectionChange = { draftFilter = draftFilter.copy(selectedYears = it) },
                onDismiss = { activePicker = null },
            )
            MediaFilterPicker.Ratings -> MediaMultiSelectDialog(
                title = strings.officialRating,
                items = options.ratings,
                selectedItems = draftFilter.selectedRatings,
                confirmText = strings.confirm,
                onSelectionChange = { draftFilter = draftFilter.copy(selectedRatings = it) },
                onDismiss = { activePicker = null },
            )
            null -> Unit
        }
    }
}

fun List<MediaItem>.toMediaItemFilterOptions(): MediaItemFilterOptions {
    val years = mapNotNull { it.productionYear }.distinct().sortedDescending()
    return MediaItemFilterOptions(
        genres = flatMap { it.genres }.filter { it.isNotBlank() }.distinct().sorted(),
        tags = flatMap { it.tags }.filter { it.isNotBlank() }.distinct().sorted(),
        years = years,
        yearDecades = years.toYearDecades(),
        ratings = mapNotNull { it.contentRating?.takeIf { r -> r.isNotBlank() } }.distinct().sorted(),
    )
}

fun List<MediaItem>.applyMediaItemFilter(filter: MediaItemFilterState): List<MediaItem> =
    if (filter == MediaItemFilterState()) {
        this
    } else {
        filter { item -> item.matchesMediaItemFilter(filter) }
    }

fun MediaItem.matchesMediaItemFilter(filter: MediaItemFilterState): Boolean =
    (filter.selectedGenres.isEmpty() || genres.any { it in filter.selectedGenres }) &&
        (filter.selectedTags.isEmpty() || tags.any { it in filter.selectedTags }) &&
        matchesYearFilter(filter) &&
        (filter.selectedRatings.isEmpty() || contentRating in filter.selectedRatings) &&
        matchesPlayback(filter.playback)

private fun MediaItem.matchesYearFilter(filter: MediaItemFilterState): Boolean {
    if (filter.selectedYears.isEmpty() && filter.selectedYearDecades.isEmpty()) return true
    val year = productionYear ?: return false
    return year in filter.selectedYears || year.toYearDecade() in filter.selectedYearDecades
}

fun MediaItem.matchesPlayback(filter: MediaPlaybackFilter): Boolean = when (filter) {
    MediaPlaybackFilter.All -> true
    MediaPlaybackFilter.Unwatched ->
        watchedState == null || watchedState?.status == WatchStatus.Unwatched
    MediaPlaybackFilter.InProgress -> watchedState?.status == WatchStatus.InProgress
    MediaPlaybackFilter.Watched -> watchedState?.status == WatchStatus.Watched
}

private fun Int.toYearDecade(): Int = this / 10 * 10

fun Iterable<Int>.toYearDecades(): List<Int> =
    map { it.toYearDecade() }.distinct().sortedDescending()

private enum class MediaFilterPicker { Genres, Tags, Years, Ratings }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaPlaybackField(
    playback: MediaPlaybackFilter,
    strings: MediaBrowseSheetStrings,
    onPlaybackChange: (MediaPlaybackFilter) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val currentValue = strings.playbackFieldValue(playback)
    val stateDesc = appStringResource(
        if (expanded) AppStrings.a11y_state_value_expanded else AppStrings.a11y_state_value_collapsed,
        currentValue,
    )
    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL)) {
        Column(verticalArrangement = Arrangement.spacedBy(spacingXS)) {
            Text(
                text = strings.playbackStatus,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            YanamixActionSurface(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
                role = Role.DropdownList,
                contentDescription = strings.playbackStatus,
                stateDescription = stateDesc,
                shape = RoundedCornerShape(cornerRadiusM),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                contentPadding = PaddingValues(horizontal = spacingM, vertical = spacingM),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = currentValue,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(imageVector = Icons.Filled.ArrowDropDown, contentDescription = null)
                }
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            MediaPlaybackFilter.entries.forEach { item ->
                val isSelected = item == playback
                DropdownMenuItem(
                    text = { Text(strings.playbackFieldValue(item)) },
                    onClick = {
                        onPlaybackChange(item)
                        expanded = false
                    },
                    modifier = Modifier.semantics { selected = isSelected },
                )
            }
        }
    }
}

@Composable
private fun MediaFilterPickerRow(
    title: String,
    selectedLabels: List<String>,
    onClick: () -> Unit,
) {
    YanamixActionSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        contentDescription = title,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(horizontal = spacingL, vertical = spacingM),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(spacingS)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Icon(imageVector = Icons.Filled.Add, contentDescription = null)
            }
            if (selectedLabels.isNotEmpty()) {
                Text(
                    text = selectedLabels.joinToString(appStringResource(AppStrings.common_list_separator)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MediaMultiSelectDialog(
    title: String,
    items: List<String>,
    selectedItems: Set<String>,
    confirmText: String,
    onSelectionChange: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(primaryText = confirmText, onPrimaryClick = onDismiss)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            items.forEach { item ->
                YanamixCheckboxRow(
                    title = item,
                    checked = item in selectedItems,
                    onCheckedChange = { checked ->
                        onSelectionChange(
                            if (checked) selectedItems + item else selectedItems - item,
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
        }
    }
}

@Composable
private fun MediaYearDialog(
    decades: List<Int>,
    years: List<Int>,
    selectedDecades: Set<Int>,
    selectedYears: Set<Int>,
    strings: MediaBrowseSheetStrings,
    onDecadeSelectionChange: (Set<Int>) -> Unit,
    onYearSelectionChange: (Set<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    YanamixDialog(
        title = strings.years,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(primaryText = strings.confirm, onPrimaryClick = onDismiss)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            Text(
                text = strings.decades,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .padding(horizontal = spacingL, vertical = spacingS)
                    .semantics { heading() },
            )
            decades.forEach { decade ->
                YanamixCheckboxRow(
                    title = strings.decadeLabel(decade),
                    checked = decade in selectedDecades,
                    onCheckedChange = { checked ->
                        onDecadeSelectionChange(
                            if (checked) selectedDecades + decade else selectedDecades - decade,
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
            Text(
                text = strings.years,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .padding(horizontal = spacingL, vertical = spacingS)
                    .semantics { heading() },
            )
            years.forEach { year ->
                YanamixCheckboxRow(
                    title = year.toString(),
                    checked = year in selectedYears,
                    onCheckedChange = { checked ->
                        onYearSelectionChange(
                            if (checked) selectedYears + year else selectedYears - year,
                        )
                    },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
            Spacer(modifier = Modifier.height(spacingL))
        }
    }
}

data class MediaBrowseSheetStrings(
    val filter: String,
    val display: String,
    val confirm: String,
    val resetDefaults: String,
    val genres: String,
    val tags: String,
    val years: String,
    val decades: String,
    val officialRating: String,
    val playbackStatus: String,
    val playbackAll: String,
    val playbackUnwatched: String,
    val playbackInProgress: String,
    val playbackWatched: String,
    val styleList: String,
    val stylePoster: String,
    val styleBackdrop: String,
    val styleBanner: String,
) {
    fun decadeLabel(decade: Int): String = "${decade}s"

    fun playbackFieldValue(playback: MediaPlaybackFilter): String = when (playback) {
        MediaPlaybackFilter.All -> playbackAll
        MediaPlaybackFilter.Unwatched -> playbackUnwatched
        MediaPlaybackFilter.InProgress -> playbackInProgress
        MediaPlaybackFilter.Watched -> playbackWatched
    }

    fun displayStyleLabel(style: MediaCardDisplayStyle): String = when (style) {
        MediaCardDisplayStyle.List -> styleList
        MediaCardDisplayStyle.PosterGrid -> stylePoster
        MediaCardDisplayStyle.BackdropCards -> styleBackdrop
        MediaCardDisplayStyle.BannerCards -> styleBanner
    }
}

@Composable
fun mediaBrowseSheetStrings(): MediaBrowseSheetStrings = MediaBrowseSheetStrings(
    filter = appStringResource(AppStrings.common_filter),
    display = appStringResource(AppStrings.common_display),
    confirm = appStringResource(AppStrings.common_confirm),
    resetDefaults = appStringResource(AppStrings.common_reset),
    genres = appStringResource(AppStrings.browse_genres),
    tags = appStringResource(AppStrings.browse_tags),
    years = appStringResource(AppStrings.browse_years),
    decades = appStringResource(AppStrings.browse_decades),
    officialRating = appStringResource(AppStrings.browse_official_rating),
    playbackStatus = appStringResource(AppStrings.browse_playback_status),
    playbackAll = appStringResource(AppStrings.common_all),
    playbackUnwatched = appStringResource(AppStrings.browse_playback_unwatched),
    playbackInProgress = appStringResource(AppStrings.browse_playback_in_progress),
    playbackWatched = appStringResource(AppStrings.browse_playback_watched),
    styleList = appStringResource(AppStrings.browse_style_list),
    stylePoster = appStringResource(AppStrings.browse_style_poster),
    styleBackdrop = appStringResource(AppStrings.browse_style_backdrop),
    styleBanner = appStringResource(AppStrings.browse_style_banner),
)
