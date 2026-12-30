package me.paxton.yanamix.ui.foundation.state

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixTonalButton
import me.paxton.yanamix.ui.foundation.i18n.presentDomainErrorCode
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.ui.strings.asString
import me.paxton.yanamix.ui.strings.common_retry
import me.paxton.yanamix.ui.strings.error_icon_pack_blank_icon_name
import me.paxton.yanamix.ui.strings.error_icon_pack_blank_pack_name
import me.paxton.yanamix.ui.strings.error_icon_pack_blank_source_url
import me.paxton.yanamix.ui.strings.error_icon_pack_changed_during_caching
import me.paxton.yanamix.ui.strings.error_icon_pack_changed_during_update
import me.paxton.yanamix.ui.strings.error_icon_pack_download_failed
import me.paxton.yanamix.ui.strings.error_icon_pack_json_parse_failed
import me.paxton.yanamix.ui.strings.error_icon_pack_local_storage_failed
import me.paxton.yanamix.ui.strings.error_icon_pack_missing_icon_url
import me.paxton.yanamix.ui.strings.error_icon_pack_not_found_id
import me.paxton.yanamix.ui.strings.error_icon_pack_occupied_by_servers
import me.paxton.yanamix.ui.strings.error_icon_pack_request_failed
import me.paxton.yanamix.ui.strings.error_membership_foreign_ref
import me.paxton.yanamix.ui.strings.error_membership_incomplete_episode_details
import me.paxton.yanamix.ui.strings.error_membership_missing_series_context
import me.paxton.yanamix.ui.strings.error_membership_non_media_item
import org.jetbrains.compose.resources.stringResource

/**
 * Resolves a [DomainError] into a [UiText] suitable for UI display, preferring a typed
 * [DomainErrorCode] resource when present and falling back to [DomainError.message].
 */
fun DomainError.toUiText(): UiText = when (val errorCode = code) {
    DomainErrorCode.IconPackBlankSourceUrl -> UiText.Resource(Res.string.error_icon_pack_blank_source_url)
    is DomainErrorCode.IconPackNotFound -> UiText.Resource(Res.string.error_icon_pack_not_found_id, errorCode.packId)
    is DomainErrorCode.IconPackOccupiedByServers -> UiText.Plural(
        Res.plurals.error_icon_pack_occupied_by_servers,
        errorCode.serverCount,
        errorCode.serverCount,
    )
    DomainErrorCode.IconPackJsonParseFailed -> UiText.Resource(Res.string.error_icon_pack_json_parse_failed)
    DomainErrorCode.IconPackBlankName -> UiText.Resource(Res.string.error_icon_pack_blank_pack_name)
    DomainErrorCode.IconPackBlankIconName -> UiText.Resource(Res.string.error_icon_pack_blank_icon_name)
    is DomainErrorCode.IconPackMissingIconUrl -> UiText.Resource(
        Res.string.error_icon_pack_missing_icon_url,
        errorCode.iconName,
    )
    is DomainErrorCode.IconPackRequestFailed -> if (errorCode.httpStatusCode == null) {
        UiText.Resource(Res.string.error_icon_pack_request_failed)
    } else {
        UiText.Raw(presentDomainErrorCode(errorCode))
    }
    is DomainErrorCode.IconPackIconDownloadFailed -> if (errorCode.httpStatusCode == null) {
        UiText.Resource(Res.string.error_icon_pack_download_failed)
    } else {
        UiText.Raw(presentDomainErrorCode(errorCode))
    }
    DomainErrorCode.IconPackLocalStorageFailed -> UiText.Resource(Res.string.error_icon_pack_local_storage_failed)
    DomainErrorCode.IconPackChangedDuringCaching -> UiText.Resource(Res.string.error_icon_pack_changed_during_caching)
    DomainErrorCode.IconPackChangedDuringUpdate -> UiText.Resource(Res.string.error_icon_pack_changed_during_update)
    DomainErrorCode.MembershipNonMediaItem -> UiText.Resource(Res.string.error_membership_non_media_item)
    DomainErrorCode.MembershipForeignMediaRef -> UiText.Resource(Res.string.error_membership_foreign_ref)
    DomainErrorCode.MembershipIncompleteDetails -> UiText.Resource(
        Res.string.error_membership_incomplete_episode_details,
    )
    DomainErrorCode.MembershipMissingSeriesContext -> UiText.Resource(
        Res.string.error_membership_missing_series_context,
    )
    is DomainErrorCode.ServerLogoutLocalClearFailed,
    is DomainErrorCode.ServerDeleteLocalFailed,
    DomainErrorCode.ServerStorageFailure,
    is DomainErrorCode.IconPackIconNotFound,
    DomainErrorCode.MembershipMissingHttpDate,
    DomainErrorCode.MembershipIncompletePage,
    DomainErrorCode.DanmakuNoEnabledSources,
    DomainErrorCode.DanmakuAllSourcesSearchFailed,
    is DomainErrorCode.DanmakuProviderNotFound,
    DomainErrorCode.DanmakuMissingProviderAddress,
    DomainErrorCode.DanmakuInvalidEpisodeId,
    is DomainErrorCode.DanmakuProviderHttpFailure,
    DomainErrorCode.DanmakuProviderBusinessFailure,
    DomainErrorCode.DanmakuProviderRequestFailure,
    DomainErrorCode.DanmakuBindingSaveFailed,
    -> UiText.Raw(presentDomainErrorCode(errorCode))
    null -> UiText.Raw(message)
}

@Composable
fun DomainError.toLocalizedMessage(): String = toUiText().asString()

/**
 * 错误页。[secondaryActionText] 与 [onSecondaryAction] 同时非空时，在「重试」旁加一个次要动作（如播放器的
 * 「退出播放」），文案由调用方通过 Compose 字符串资源提供；缺省不显示，既有调用方不变。
 */
@Composable
fun ErrorState(
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    secondaryActionText: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(spacingM),
        ) {
            Text(
                text = "!",
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(modifier = Modifier.height(spacingS))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val secondary = if (secondaryActionText != null && onSecondaryAction != null) {
                secondaryActionText to onSecondaryAction
            } else {
                null
            }
            if (onRetry != null || secondary != null) {
                Spacer(modifier = Modifier.height(spacingM))
                Row(horizontalArrangement = Arrangement.spacedBy(spacingS)) {
                    if (onRetry != null) {
                        YanamixButton(text = stringResource(Res.string.common_retry), onClick = onRetry)
                    }
                    secondary?.let { (text, onClick) ->
                        YanamixTonalButton(text = text, onClick = onClick)
                    }
                }
            }
        }
    }
}
