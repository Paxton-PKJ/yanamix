package me.paxton.yanamix.ui.foundation.i18n

import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.error.ServerStorageRollbackFailure
import me.paxton.yanamix.domain.error.ServerStorageRollbackTarget
import me.paxton.yanamix.domain.error.SyncErrorKind
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.diagnostics.DiagnosticExportErrorCode
import me.paxton.yanamix.ui.strings.AppPlurals
import me.paxton.yanamix.ui.strings.resolveAppPluralString
import me.paxton.yanamix.videoplayer.api.PlayerError
import me.paxton.yanamix.videoplayer.api.PlayerErrorCode

/**
 * Exhaustive UI error presenter for [DomainError], [DomainErrorCode], [SyncErrorKind],
 * [PlayerError], and [PlayerErrorCode].
 *
 * All user-facing error copy is formatted here for the active [AppDisplayLanguage], keeping
 * diagnostic [DomainError.message] and raw [PlayerError] backend causes out of user-facing banners.
 */
fun presentDomainError(
    error: DomainError,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    error.code?.let { return presentDomainErrorCode(it, language) }
    val isChinese = language == AppDisplayLanguage.SimplifiedChinese
    return when (error) {
        is DomainError.NotFound -> if (isChinese) "未找到内容" else "Not found"
        is DomainError.Unauthorized -> if (isChinese) "未授权，请重新登录" else "Unauthorized, please sign in again"
        is DomainError.PermissionDenied -> if (isChinese) "没有访问权限" else "Permission denied"
        is DomainError.Unsupported -> if (isChinese) "该服务器不支持此操作" else "Unsupported operation"
        is DomainError.Validation -> if (isChinese) "请求参数有误" else "Invalid request"
        is DomainError.ExternalFailure -> if (isChinese) "网络或服务端异常" else "Network or server error"
        is DomainError.NetworkFailure -> if (isChinese) "无法连接到服务器" else "Unable to reach server"
        is DomainError.ResponseFailure -> {
            val status = error.statusCode
            if (isChinese) {
                if (status != null) "服务器响应异常（HTTP $status）" else "服务器响应异常"
            } else {
                if (status != null) "Server returned an unexpected response (HTTP $status)" else "Unexpected server response"
            }
        }
        is DomainError.StorageFailure -> if (isChinese) "本地存储读写失败" else "Local storage error"
        is PlaybackError.MissingSession -> if (isChinese) "缺少有效的登录会话" else "Missing active session"
        is PlaybackError.ReporterUnsupported -> if (isChinese) "该服务器不支持播放进度上报" else "Playback reporting is not supported"
        is PlaybackError.AuthenticationExpired -> if (isChinese) "登录已过期，请重新登录" else "Session expired, please sign in again"
        is PlaybackError.NetworkFailure -> if (isChinese) "播放请求网络连接失败" else "Playback network error"
        is PlaybackError.ResponseFailure -> if (isChinese) "播放请求服务器响应异常" else "Playback server response error"
        is PlaybackError.ResolverFailure -> if (isChinese) "无法解析播放地址" else "Unable to resolve playback stream"
        is PlaybackError.StorageFailure -> if (isChinese) "播放数据本地存储失败" else "Playback local storage error"
    }
}

fun presentDomainErrorCode(
    code: DomainErrorCode,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val isChinese = language == AppDisplayLanguage.SimplifiedChinese
    return when (code) {
        is DomainErrorCode.ServerLogoutLocalClearFailed -> formatRollbackStorageError(
            prefix = if (isChinese) "退出登录失败：无法清除本地 Emby 会话。" else "Failed to sign out: unable to clear local Emby session.",
            rollbackFailures = code.rollbackFailures,
            language = language,
        )
        is DomainErrorCode.ServerDeleteLocalFailed -> formatRollbackStorageError(
            prefix = if (isChinese) "删除服务器失败：无法清理本地 Emby 数据。" else "Failed to delete server: unable to clear local Emby data.",
            rollbackFailures = code.rollbackFailures,
            language = language,
        )
        DomainErrorCode.ServerStorageFailure ->
            if (isChinese) "服务器本地存储读写失败。" else "Failed to access local server storage."
        DomainErrorCode.IconPackBlankSourceUrl ->
            if (isChinese) "图标包链接不能为空。" else "Icon pack URL cannot be blank."
        DomainErrorCode.IconPackInvalidSourceUrl ->
            if (isChinese) "请输入有效的公开 http(s) 图标包链接。" else "Please enter a valid public http(s) icon pack URL."
        is DomainErrorCode.IconPackNotFound ->
            if (isChinese) "未找到指定的图标包。" else "Icon pack not found."
        is DomainErrorCode.IconPackIconNotFound ->
            if (isChinese) "所选图标已不在当前图标包中。" else "The selected icon is no longer in this icon pack."
        is DomainErrorCode.IconPackOccupiedByServers ->
            resolveAppPluralString(language, AppPlurals.icon_pack_occupied_by_servers, code.serverCount, code.serverCount)
        DomainErrorCode.IconPackJsonParseFailed ->
            if (isChinese) "图标包 JSON 解析失败。" else "Failed to parse icon pack JSON."
        DomainErrorCode.IconPackBlankName ->
            if (isChinese) "图标包名称不能为空。" else "Icon pack name cannot be blank."
        DomainErrorCode.IconPackBlankIconName ->
            if (isChinese) "图标包包含空图标名称。" else "Icon pack contains a blank icon name."
        is DomainErrorCode.IconPackMissingIconUrl ->
            if (isChinese) "图标「${code.iconName}」缺少图片链接。" else "Icon \"${code.iconName}\" is missing an image URL."
        is DomainErrorCode.IconPackInvalidIconUrl -> {
            val iconName = code.iconName?.takeIf { it.isNotBlank() }
            if (isChinese) {
                if (iconName != null) "图标「$iconName」的图片链接无效或不受支持。" else "图标的图片链接无效或不受支持。"
            } else {
                if (iconName != null) "Icon \"$iconName\" has an invalid or disallowed image URL." else "Icon has an invalid or disallowed image URL."
            }
        }
        is DomainErrorCode.IconPackPayloadTooLarge ->
            if (isChinese) "图标包或图标文件体积超出允许上限。" else "Icon pack or icon file exceeds the maximum allowed size."
        is DomainErrorCode.IconPackRequestFailed -> {
            val status = code.httpStatusCode
            if (isChinese) {
                if (status != null) "图标包请求失败（HTTP $status）。" else "图标包请求失败。"
            } else {
                if (status != null) "Failed to fetch icon pack (HTTP $status)." else "Failed to fetch icon pack."
            }
        }
        is DomainErrorCode.IconPackIconDownloadFailed -> {
            val status = code.httpStatusCode
            if (isChinese) {
                if (status != null) "图标图片下载失败（HTTP $status）。" else "图标图片下载失败。"
            } else {
                if (status != null) "Failed to download icon image (HTTP $status)." else "Failed to download icon image."
            }
        }
        DomainErrorCode.IconPackLocalStorageFailed ->
            if (isChinese) "图标包本地存储失败。" else "Failed to store icon pack locally."
        DomainErrorCode.IconPackChangedDuringCaching ->
            if (isChinese) "图标包在缓存期间已更新，请重试。" else "Icon pack changed while caching icons. Please try again."
        DomainErrorCode.IconPackChangedDuringUpdate ->
            if (isChinese) "图标包在更新期间已变更，请重试。" else "Icon pack changed while updating. Please try again."
        DomainErrorCode.MembershipNonMediaItem ->
            if (isChinese) "用户活动同步返回了非媒体条目。" else "User activity synchronization returned a non-media item."
        DomainErrorCode.MembershipForeignMediaRef ->
            if (isChinese) "成员同步返回了不属于当前服务器的媒体引用。" else "Membership synchronization returned a media reference from another server."
        DomainErrorCode.MembershipIncompleteDetails ->
            if (isChinese) "集详情补取未完整返回所请求的媒体引用。" else "Episode detail hydration did not return the complete requested reference set."
        DomainErrorCode.MembershipMissingSeriesContext ->
            if (isChinese) "集详情补取缺少完整且匹配的所属剧集上下文。" else "Episode hydration is missing complete matching series context."
        DomainErrorCode.MembershipMissingHttpDate ->
            if (isChinese) "成员同步响应缺少 HTTP Date 时间戳。" else "Membership response did not include HTTP Date."
        DomainErrorCode.MembershipIncompletePage ->
            if (isChinese) "成员同步分页在达到总条目数前提前结束。" else "Membership page ended before TotalRecordCount was reached."
        DomainErrorCode.DanmakuNoEnabledSources ->
            if (isChinese) "未启用任何弹幕源。" else "No enabled danmaku sources."
        DomainErrorCode.DanmakuAllSourcesSearchFailed ->
            if (isChinese) "所有弹幕源搜索均失败。" else "All danmaku sources failed to search."
        is DomainErrorCode.DanmakuProviderNotFound ->
            if (isChinese) "未找到弹幕源：${code.providerId}" else "Danmaku provider not found: ${code.providerId}"
        DomainErrorCode.DanmakuMissingProviderAddress ->
            if (isChinese) "弹幕源未配置服务器地址。" else "Danmaku provider address is not configured."
        DomainErrorCode.DanmakuInvalidEpisodeId ->
            if (isChinese) "无效的弹幕剧集标识。" else "Invalid danmaku episode ID."
        is DomainErrorCode.DanmakuProviderHttpFailure -> {
            val status = code.statusCode
            if (isChinese) {
                if (status != null) "弹幕源请求失败（HTTP $status）。" else "弹幕源请求失败。"
            } else {
                if (status != null) "Danmaku provider request failed (HTTP $status)." else "Danmaku provider request failed."
            }
        }
        DomainErrorCode.DanmakuProviderBusinessFailure ->
            if (isChinese) "弹幕源返回错误响应。" else "Danmaku provider returned an error."
        DomainErrorCode.DanmakuProviderRequestFailure ->
            if (isChinese) "弹幕源请求异常，请稍后重试。" else "Danmaku provider request failed. Please try again."
        DomainErrorCode.DanmakuBindingSaveFailed ->
            if (isChinese) "弹幕选集绑定保存失败。" else "Failed to save danmaku episode binding."
        DomainErrorCode.SyncQueueReadFailed ->
            if (isChinese) "读取待同步队列失败，请重试。" else "Failed to read sync queue. Please try again."
        DomainErrorCode.SyncQueueActionFailed ->
            if (isChinese) "同步队列操作失败，本地存储读写异常。" else "Failed to update sync queue due to a local storage error."
    }
}

fun presentSyncErrorKind(
    kind: SyncErrorKind,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val isChinese = language == AppDisplayLanguage.SimplifiedChinese
    return when (kind) {
        SyncErrorKind.Offline -> if (isChinese) "当前离线" else "Offline"
        SyncErrorKind.Blocked -> if (isChinese) "登录已失效" else "Session expired"
        SyncErrorKind.Validation -> if (isChinese) "请求参数无效" else "Invalid request"
        SyncErrorKind.Unsupported -> if (isChinese) "服务器不支持此操作" else "Unsupported operation"
        SyncErrorKind.StorageFailure -> if (isChinese) "本地存储失败" else "Local storage error"
        SyncErrorKind.NetworkFailure -> if (isChinese) "网络连接失败" else "Network error"
        SyncErrorKind.ResponseFailure -> if (isChinese) "服务器响应异常" else "Server response error"
        SyncErrorKind.Unauthorized -> if (isChinese) "未授权，请重新登录" else "Unauthorized"
        SyncErrorKind.PermissionDenied -> if (isChinese) "没有访问权限" else "Permission denied"
        SyncErrorKind.NotFound -> if (isChinese) "未找到目标内容" else "Not found"
        SyncErrorKind.ExternalFailure -> if (isChinese) "外部服务异常" else "External service error"
        SyncErrorKind.SupersededAuthenticationFailure ->
            if (isChinese) "认证状态已变更，等待重试" else "Authentication changed, retrying"
        SyncErrorKind.Unknown -> if (isChinese) "未知错误" else "Unknown error"
    }
}

fun presentSyncFailure(
    kind: SyncErrorKind,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val reason = presentSyncErrorKind(kind, language)
    return if (language == AppDisplayLanguage.SimplifiedChinese) {
        "同步失败：$reason"
    } else {
        "Sync failed: $reason"
    }
}

fun presentAggregatePartitionError(
    error: DomainError,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val reason = presentDomainError(error, language)
    return if (language == AppDisplayLanguage.SimplifiedChinese) {
        "此服务器加载失败：$reason"
    } else {
        "Failed to load this server: $reason"
    }
}

/**
 * Exhaustive UI error presenter for [PlayerError].
 *
 * Delegates to [presentPlayerErrorCode] so raw backend [PlayerError.message] and `cause` strings
 * stay in diagnostic logs and never leak into user-facing player banners or error screens.
 */
fun presentPlayerError(
    error: PlayerError,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = presentPlayerErrorCode(error.code, language)

fun presentPlayerErrorCode(
    code: PlayerErrorCode,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val isChinese = language == AppDisplayLanguage.SimplifiedChinese
    return when (code) {
        PlayerErrorCode.MediaLoadFailed ->
            if (isChinese) "媒体加载失败，请稍后重试" else "Failed to load media. Please try again"
        PlayerErrorCode.PlaybackFailed ->
            if (isChinese) "播放失败，请稍后重试" else "Playback failed. Please try again"
        PlayerErrorCode.SurfaceBindingFailed ->
            if (isChinese) "视频画面初始化失败，请重试" else "Failed to initialize video surface. Please try again"
        PlayerErrorCode.UnsupportedOperation ->
            if (isChinese) "当前播放器不支持此操作" else "This operation is not supported by the current player"
        PlayerErrorCode.InvalidState ->
            if (isChinese) "当前播放状态无法执行此操作" else "This action is unavailable in the current playback state"
        PlayerErrorCode.BackendFailure ->
            if (isChinese) "播放器引擎异常，请稍后重试" else "Player engine error. Please try again"
    }
}

/**
 * Typed operational error codes for UI banners, snackbars, and error states across app shell,
 * settings, cache maintenance, server preferences, log viewers, and external links.
 */
enum class OperationalErrorCode {
    AppShellPageFailed,
    SettingsSaveFailed,
    CacheMeasureFailed,
    CacheClearFailed,
    ServerUsernameVisibilityLoadFailed,
    ServerUsernameVisibilitySaveFailed,
    ServerLastPlayedVisibilityLoadFailed,
    ServerLastPlayedVisibilitySaveFailed,
    ServerCardCacheDeleteFailed,
    LogViewerReadFailed,
    LogViewerClearFailed,
    MpvLogViewerReadFailed,
    MpvLogViewerClearFailed,
    ExternalLinkInvalidUrl,
    ExternalLinkOpenFailed,
}

/**
 * Exhaustive, bilingual UI error presenter for [OperationalErrorCode].
 */
fun presentOperationalError(
    code: OperationalErrorCode,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val isChinese = language == AppDisplayLanguage.SimplifiedChinese
    return when (code) {
        OperationalErrorCode.AppShellPageFailed ->
            if (isChinese) "页面发生错误，请稍后重试" else "A page error occurred. Please try again"
        OperationalErrorCode.SettingsSaveFailed ->
            if (isChinese) "本地存储写入失败，请重试" else "Failed to save to local storage. Please try again"
        OperationalErrorCode.CacheMeasureFailed ->
            if (isChinese) "无法访问本地缓存存储，请重试" else "Unable to access local cache storage. Please try again"
        OperationalErrorCode.CacheClearFailed ->
            if (isChinese) "无法清理本地缓存，请重试" else "Unable to clear local cache. Please try again"
        OperationalErrorCode.ServerUsernameVisibilityLoadFailed ->
            if (isChinese) "读取“显示用户名”设置失败，请稍后重试" else "Failed to read the show-username setting. Please try again"
        OperationalErrorCode.ServerUsernameVisibilitySaveFailed ->
            if (isChinese) "保存“显示用户名”设置失败，请稍后重试" else "Failed to save the show-username setting. Please try again"
        OperationalErrorCode.ServerLastPlayedVisibilityLoadFailed ->
            if (isChinese) "读取“显示上次观看时间”设置失败，请稍后重试" else "Failed to read the show-last-watched setting. Please try again"
        OperationalErrorCode.ServerLastPlayedVisibilitySaveFailed ->
            if (isChinese) "保存“显示上次观看时间”设置失败，请稍后重试" else "Failed to save the show-last-watched setting. Please try again"
        OperationalErrorCode.ServerCardCacheDeleteFailed ->
            if (isChinese) "服务器已删除，但本地服务器卡片缓存未能清理" else "The server was deleted, but its local card cache could not be removed"
        OperationalErrorCode.LogViewerReadFailed ->
            if (isChinese) "读取应用日志失败，请重试" else "Failed to read application logs. Please try again"
        OperationalErrorCode.LogViewerClearFailed ->
            if (isChinese) "清空应用日志失败，请重试" else "Failed to clear application logs. Please try again"
        OperationalErrorCode.MpvLogViewerReadFailed ->
            if (isChinese) "读取 mpv 日志失败，请重试" else "Failed to read mpv logs. Please try again"
        OperationalErrorCode.MpvLogViewerClearFailed ->
            if (isChinese) "清空 mpv 日志失败，请重试" else "Failed to clear mpv logs. Please try again"
        OperationalErrorCode.ExternalLinkInvalidUrl ->
            if (isChinese) "链接地址无效，无法打开" else "Unable to open link: invalid URL"
        OperationalErrorCode.ExternalLinkOpenFailed ->
            if (isChinese) "无法打开外部链接，请检查默认浏览器设置" else "Unable to open external link. Please check your browser settings"
    }
}

/**
 * Exhaustive, bilingual UI error presenter for [DiagnosticExportErrorCode].
 */
fun presentDiagnosticExportError(
    code: DiagnosticExportErrorCode,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val isChinese = language == AppDisplayLanguage.SimplifiedChinese
    return when (code) {
        DiagnosticExportErrorCode.LogFlushFailed ->
            if (isChinese) "导出诊断日志包失败：无法写入当前日志，请稍后重试" else "Failed to export diagnostic bundle: unable to flush current logs. Please try again"
        DiagnosticExportErrorCode.ExportDirectoryUnavailable ->
            if (isChinese) "导出诊断日志包失败：无法访问导出目录" else "Failed to export diagnostic bundle: export directory is unavailable"
        DiagnosticExportErrorCode.ShareHandlerUnavailable ->
            if (isChinese) "导出诊断日志包失败：未找到可用的系统分享应用" else "Failed to export diagnostic bundle: no share handler is available"
        DiagnosticExportErrorCode.ExportFailed ->
            if (isChinese) "导出诊断日志包失败，请稍后重试" else "Failed to export diagnostic bundle. Please try again"
    }
}

private fun formatRollbackStorageError(
    prefix: String,
    rollbackFailures: List<ServerStorageRollbackFailure>,
    language: AppDisplayLanguage,
): String {
    if (rollbackFailures.isEmpty()) return prefix
    val isChinese = language == AppDisplayLanguage.SimplifiedChinese
    val formattedRollbacks = rollbackFailures
        .map { presentRollbackTarget(it.target, language) }
        .distinct()
        .joinToString(separator = if (isChinese) "；" else "; ")
    return if (isChinese) {
        "${prefix}回滚失败：$formattedRollbacks"
    } else {
        "$prefix Rollback failed: $formattedRollbacks"
    }
}

private fun presentRollbackTarget(
    target: ServerStorageRollbackTarget,
    language: AppDisplayLanguage,
): String {
    val isChinese = language == AppDisplayLanguage.SimplifiedChinese
    return when (target) {
        ServerStorageRollbackTarget.Token -> if (isChinese) "令牌回滚失败" else "token rollback failed"
        ServerStorageRollbackTarget.ServerRecord -> if (isChinese) "服务器记录回滚失败" else "server rollback failed"
        ServerStorageRollbackTarget.SidebarPin -> if (isChinese) "侧边栏钉选回滚失败" else "sidebar pin rollback failed"
        ServerStorageRollbackTarget.ActiveServer -> if (isChinese) "当前服务器回滚失败" else "active server rollback failed"
        ServerStorageRollbackTarget.PendingCleanupMarker -> if (isChinese) "待清理标记回滚失败" else "pending cleanup marker rollback failed"
    }
}
