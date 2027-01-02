package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import me.paxton.yanamix.domain.settings.MediaImageQuality
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.formContentWidth
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.YanamixSegmentedControl
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.appStringResource

@Composable
fun MediaLibrarySettingsScreen(
    state: MediaLibrarySettingsUiState,
    onQualitySelected: (MediaImageQuality) -> Unit,
    onDismissError: () -> Unit,
) {
    val strings = mediaLibrarySettingsStrings()
    val snackbarManager = LocalAppSnackbarManager.current
    val writeErrorText = state.writeError?.let { error -> "${strings.saveFailed}: $error" }
    LaunchedEffect(snackbarManager, writeErrorText) {
        if (writeErrorText != null && snackbarManager != null) {
            snackbarManager.show(
                AppSnackbarMessage(
                    text = writeErrorText,
                    severity = AppSnackbarSeverity.Error,
                    dedupeKey = "media-library-settings-write-error",
                ),
            )
            onDismissError()
        }
    }
    val listState = rememberLazyListState()

    // 宽窗下限宽居中：超宽时设置行不再左右拉满；窄于 FormContentMaxWidth 时仍全宽。见 FormContentWidth。
    FormContentHost {
    LazyColumn(
        modifier = Modifier
            .formContentWidth(),
        state = listState,
        contentPadding = PaddingValues(bottom = spacingL),
    ) {
        // 页面标题已上移至 PageBackAction 顶栏与返回同行。

        item("quality-header") {
            SettingsSectionHeader(title = strings.imageQuality)
            YanamixSegmentedControl(
                options = MediaImageQuality.entries,
                selected = state.quality,
                label = strings::qualityLabel,
                onSelected = onQualitySelected,
                modifier = Modifier.padding(horizontal = spacingM),
            )
            Text(
                text = strings.qualitySummary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = spacingM, vertical = spacingS),
            )
        }
    }
    }
}

internal data class MediaLibrarySettingsStrings(
    val title: String,
    val imageQuality: String,
    val high: String,
    val medium: String,
    val low: String,
    // 说明文本不随档位变化：三档共享同一句「更高画质更清晰但占用更多流量与内存」说明——
    // 本页三档为同一取舍维度（清晰度↔开销）的强弱，一句话即可覆盖，无需 Aggregation 那种按 preset 分文案。
    val qualitySummary: String,
    val saveFailed: String,
    val dismiss: String,
) {
    fun qualityLabel(quality: MediaImageQuality): String = when (quality) {
        MediaImageQuality.High -> high
        MediaImageQuality.Medium -> medium
        MediaImageQuality.Low -> low
    }
}

@Composable
internal fun mediaLibrarySettingsStrings(): MediaLibrarySettingsStrings =
    MediaLibrarySettingsStrings(
        title = appStringResource(AppStrings.settings_media_library_title),
        imageQuality = appStringResource(AppStrings.settings_media_library_summary),
        high = appStringResource(AppStrings.media_library_quality_high),
        medium = appStringResource(AppStrings.media_library_quality_medium),
        low = appStringResource(AppStrings.media_library_quality_low),
        qualitySummary = appStringResource(AppStrings.media_library_quality_summary),
        saveFailed = appStringResource(AppStrings.settings_save_failed),
        dismiss = appStringResource(AppStrings.common_dismiss),
    )
