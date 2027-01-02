package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import me.paxton.yanamix.data.settings.SettingsRepository
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.feature.aggregatehistory.AggregateHistoryStateHolder
import me.paxton.yanamix.feature.favorites.AggregateFavoritesStateHolder
import me.paxton.yanamix.feature.favorites.FavoritesStateHolder
import me.paxton.yanamix.feature.library.LibraryStateHolder
import me.paxton.yanamix.feature.library.LibraryWorkloadDiagnostics
import me.paxton.yanamix.feature.search.AggregateSearchStateHolder
import me.paxton.yanamix.feature.search.SearchStateHolder
import me.paxton.yanamix.feature.servermanagement.ServerIconPresentation
import me.paxton.yanamix.feature.servermanagement.ServerManagementStateHolder
import me.paxton.yanamix.feature.servermanagement.ServerCardDetailsCacheStoreImpl
import me.paxton.yanamix.feature.settings.SettingsStateHolder
import me.paxton.yanamix.feature.settings.SettingsWriteErrors
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.data.cache.CacheCleaner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.AppSnackbarMessage
import me.paxton.yanamix.ui.foundation.component.AppSnackbarSeverity
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString

internal class AppRootPageHolders(
    val serverManagementHolder: ServerManagementStateHolder,
    val libraryHolder: LibraryStateHolder?,
    val searchHolder: Lazy<SearchStateHolder?>,
    val favoritesHolder: Lazy<FavoritesStateHolder?>,
    val aggregateHistoryHolder: AggregateHistoryStateHolder?,
    val aggregateSearchHolder: AggregateSearchStateHolder?,
    val aggregateFavoritesHolder: AggregateFavoritesStateHolder?,
    val settingsHolder: Lazy<SettingsStateHolder>,
)

@Composable
internal fun rememberAppRootPageHolders(
    appScope: CoroutineScope,
    reportScopeFailure: (String, Throwable) -> Unit,
    serverRepo: ServerRepository,
    mediaRepo: MediaRepository,
    libraryCategoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    settingsStore: SettingsStore,
    serverCardDetailsCacheStore: ServerCardDetailsCacheStoreImpl,
    snackbarManager: AppSnackbarManager,
    activeServer: ServerProfile?,
    dataChangeBus: DataChangeBus,
    libraryWorkloadDiagnostics: LibraryWorkloadDiagnostics?,
    aggregateContentUseCase: AggregateContentUseCase,
    aggregationEnabled: Boolean,
    settingsRepository: SettingsRepository,
    cacheCleaner: CacheCleaner,
    settingsWriteErrors: SettingsWriteErrors,
): AppRootPageHolders {
    // Holder identity and its child Job change together; switching tabs retains this generation.
    val serverManagementPageScope = rememberHolderScope(
        appScope, "ServerManagement", serverRepo, mediaRepo, libraryCategoryPreferenceRepo, settingsStore,
        onFailure = reportScopeFailure,
    )
    val serverManagementHolder = remember(serverManagementPageScope) {
        ServerManagementStateHolder(
            serverRepo = serverRepo,
            mediaRepo = mediaRepo,
            categoryPreferenceRepo = libraryCategoryPreferenceRepo,
            cacheStore = serverCardDetailsCacheStore,
            scope = serverManagementPageScope,
            readIconPresentation = {
                settingsStore.readBoolean(ServerIconPresentationBackgroundKey).toServerIconPresentation()
            },
            writeIconPresentation = { presentation ->
                settingsStore.writeBoolean(
                    ServerIconPresentationBackgroundKey,
                    presentation == ServerIconPresentation.Background,
                )
            },
            readUsernameVisibleServerIds = {
                decodeUsernameVisibleServerIds(settingsStore.readString(ServerUsernameVisibilityKey))
            },
            writeUsernameVisibleServerIds = { serverIds ->
                settingsStore.writeString(
                    ServerUsernameVisibilityKey,
                    encodeUsernameVisibleServerIds(serverIds),
                )
            },
            readLastPlayedVisibleServerIds = {
                decodeLastPlayedVisibleServerIds(settingsStore.readString(ServerLastPlayedVisibilityKey))
            },
            writeLastPlayedVisibleServerIds = { serverIds ->
                settingsStore.writeString(
                    ServerLastPlayedVisibilityKey,
                    encodeLastPlayedVisibleServerIds(serverIds),
                )
            },
            readDisplayMode = {
                settingsStore.readString(ServerDisplayModeKey).toServerDisplayMode()
            },
            writeDisplayMode = { mode ->
                settingsStore.writeString(ServerDisplayModeKey, mode.name)
            },
            notifyCardRefreshFailed = { failure ->
                snackbarManager.show(
                    AppSnackbarMessage(
                        text = failure.message,
                        severity = AppSnackbarSeverity.Error,
                        dedupeKey = "server-card-refresh-failed:${failure.serverId.value}",
                    ),
                )
            },
            onSettingsReadFailure = { operation, error ->
                settingsWriteErrors.reportRead("ServerManagementStateHolder", operation, error)
            },
            onSettingsWriteFailure = { operation, error ->
                reportRootPageSettingsWriteFailure(
                    tag = "ServerManagementStateHolder",
                    operation = operation,
                    error = error,
                    settingsWriteErrors = settingsWriteErrors,
                    onShowSafeSnackbar = { text ->
                        appScope.launch {
                            snackbarManager.show(
                                AppSnackbarMessage(
                                    text = text,
                                    severity = AppSnackbarSeverity.Error,
                                    dedupeKey = "root-page-settings-write-failed:ServerManagementStateHolder:$operation",
                                ),
                            )
                        }
                    },
                )
            },
            onSanitizedWriteFailureLog = { operation, error ->
                settingsWriteErrors.logSanitizedWrite("ServerManagementStateHolder", operation, error)
            },
        )
    }
    // 同服切换账号时 activeServer?.id 与 loggedIn 均不变；订阅仓储真实会话代际变化（跳过初始发射，
    // 同账号切标签不触发额外回源），会话变化时即刻递增值以重建单服根页 Scope 并取消旧账号订阅。
    var activeServerSessionGeneration by remember(mediaRepo, activeServer?.id, activeServer?.loggedIn) {
        mutableStateOf(0L)
    }
    LaunchedEffect(mediaRepo, activeServer?.id, activeServer?.loggedIn) {
        val server = activeServer?.takeIf { it.loggedIn } ?: return@LaunchedEffect
        mediaRepo.observeSessionGeneration(server.id)
            .distinctUntilChanged()
            .drop(1)
            .collect {
                activeServerSessionGeneration += 1L
            }
    }
    val libraryPageScope = rememberHolderScope(
        appScope, "Library", mediaRepo, libraryCategoryPreferenceRepo, dataChangeBus,
        activeServer?.id, activeServer?.loggedIn, activeServerSessionGeneration, libraryWorkloadDiagnostics,
        onFailure = reportScopeFailure,
    )
    val libraryHolder = remember(libraryPageScope) {
        activeServer?.takeIf { it.loggedIn }?.let { server ->
            LibraryStateHolder(
                mediaRepo = mediaRepo,
                categoryPreferenceRepo = libraryCategoryPreferenceRepo,
                serverId = server.id,
                scope = libraryPageScope,
                dataChangeBus = dataChangeBus,
                diagnostics = libraryWorkloadDiagnostics,
            )
        }
    }
    // 根标签首次访问才创建，之后仍由壳层保留（docs/architecture/navigation.md）。
    // 未访问页的偏好、建议与缓存统计不参与媒体库启动；冻结本代服务器，避免延后创建时读到另一代。
    val searchPageScope = rememberHolderScope(
        appScope, "Search", mediaRepo, libraryCategoryPreferenceRepo, settingsStore,
        activeServer?.id, activeServer?.loggedIn, activeServerSessionGeneration, onFailure = reportScopeFailure,
    )
    val searchHolder = remember(searchPageScope) {
        val server = activeServer?.takeIf { it.loggedIn }
        lazy {
            server?.let {
                SearchStateHolder(
                    mediaRepo = mediaRepo,
                    categoryPreferenceRepo = libraryCategoryPreferenceRepo,
                    serverId = it.id,
                    scope = searchPageScope,
                    readSetting = settingsStore::readString,
                    writeSetting = settingsStore::writeString,
                    onSettingsReadFailure = { operation, error ->
                        settingsWriteErrors.reportRead("SearchStateHolder", operation, error)
                    },
                    onSettingsWriteFailure = { operation, error ->
                        reportRootPageSettingsWriteFailure(
                            tag = "SearchStateHolder",
                            operation = operation,
                            error = error,
                            settingsWriteErrors = settingsWriteErrors,
                            onShowSafeSnackbar = { text ->
                                appScope.launch {
                                    snackbarManager.show(
                                        AppSnackbarMessage(
                                            text = text,
                                            severity = AppSnackbarSeverity.Error,
                                            dedupeKey = "root-page-settings-write-failed:SearchStateHolder:$operation",
                                        ),
                                    )
                                }
                            },
                        )
                    },
                )
            }
        }
    }
    // 收藏页 Holder：与 searchHolder 同策略（根标签 Holder 上提壳层 appScope，切标签不销毁），
    // 依赖活动服务器；服务器切换时 activeServer?.id 变化触发重建（ADR-0037）。收藏结果需按媒体库分类偏好过滤，
    // 与 SearchStateHolder 一致注入 categoryPreferenceRepo；展示样式经 settingsStore 读写持久化。
    val favoritesPageScope = rememberHolderScope(
        appScope, "Favorites", mediaRepo, libraryCategoryPreferenceRepo, settingsStore, dataChangeBus,
        activeServer?.id, activeServer?.loggedIn, activeServerSessionGeneration, onFailure = reportScopeFailure,
    )
    val favoritesHolder = remember(favoritesPageScope) {
        val server = activeServer?.takeIf { it.loggedIn }
        lazy {
            server?.let {
                FavoritesStateHolder(
                    mediaRepo = mediaRepo,
                    serverId = it.id,
                    scope = favoritesPageScope,
                    dataChangeBus = dataChangeBus,
                    categoryPreferenceRepo = libraryCategoryPreferenceRepo,
                    readSetting = settingsStore::readString,
                    writeSetting = settingsStore::writeString,
                    onSettingsReadFailure = { operation, error ->
                        settingsWriteErrors.reportRead("FavoritesStateHolder", operation, error)
                    },
                    onSettingsWriteFailure = { operation, error ->
                        reportRootPageSettingsWriteFailure(
                            tag = "FavoritesStateHolder",
                            operation = operation,
                            error = error,
                            settingsWriteErrors = settingsWriteErrors,
                            onShowSafeSnackbar = { text ->
                                appScope.launch {
                                    snackbarManager.show(
                                        AppSnackbarMessage(
                                            text = text,
                                            severity = AppSnackbarSeverity.Error,
                                            dedupeKey = "root-page-settings-write-failed:FavoritesStateHolder:$operation",
                                        ),
                                    )
                                }
                            },
                        )
                    },
                )
            }
        }
    }
    // 聚合历史页 Holder（ADR-0042 §6）：内容跨「参与聚合」的多台服务器扇出，不绑定单一活动服务器，
    // 故不以 activeServer?.id 为键；仅在聚合模式开启时创建（关闭时顶层入口隐藏、无需 Holder）。
    // 根标签策略：Holder 上提壳层 appScope，切标签不销毁；订阅 DataChangeBus 做可见性边界重读。
    val aggregateHistoryPageScope = rememberHolderScope(
        appScope, "AggregateHistory", aggregateContentUseCase, dataChangeBus, aggregationEnabled,
        onFailure = reportScopeFailure,
    )
    val aggregateHistoryHolder = remember(aggregateHistoryPageScope) {
        if (aggregationEnabled) {
            AggregateHistoryStateHolder(
                aggregateContentUseCase = aggregateContentUseCase,
                scope = aggregateHistoryPageScope,
                dataChangeBus = dataChangeBus,
            )
        } else {
            null
        }
    }
    // 聚合搜索页 Holder（ADR-0042 §4）：聚合模式开启时替代单服务器搜索，内容跨「参与聚合」多台服务器扇出，
    // 不绑定单一活动服务器，故不以 activeServer?.id 为键；仅在聚合模式开启时创建（关闭时走单服务器 searchHolder）。
    // 根标签策略：Holder 上提壳层 appScope，切标签不销毁。搜索为一次性拉取、无可见性边界重读需求，不订阅 DataChangeBus。
    val aggregateSearchPageScope = rememberHolderScope(
        appScope, "Search", aggregateContentUseCase, aggregationEnabled, onFailure = reportScopeFailure,
    )
    val aggregateSearchHolder = remember(aggregateSearchPageScope) {
        if (aggregationEnabled) {
            AggregateSearchStateHolder(
                aggregateContentUseCase = aggregateContentUseCase,
                scope = aggregateSearchPageScope,
            )
        } else {
            null
        }
    }
    // 聚合收藏页 Holder（ADR-0042 §5）：聚合模式开启时替代单服务器收藏，类型标签在外、服务器分区在内，
    // 内容跨「参与聚合」多台服务器扇出，不绑定单一活动服务器，故不以 activeServer?.id 为键；
    // 仅在聚合模式开启时创建（关闭时走单服务器 favoritesHolder）。根标签策略：Holder 上提壳层 appScope，
    // 切标签不销毁；订阅 DataChangeBus 做可见性边界重读（收藏 / 已看变更标脏，对齐单服务器收藏页 ADR-0041）。
    val aggregateFavoritesPageScope = rememberHolderScope(
        appScope, "Favorites", aggregateContentUseCase, dataChangeBus, aggregationEnabled,
        onFailure = reportScopeFailure,
    )
    val aggregateFavoritesHolder = remember(aggregateFavoritesPageScope) {
        if (aggregationEnabled) {
            AggregateFavoritesStateHolder(
                aggregateContentUseCase = aggregateContentUseCase,
                scope = aggregateFavoritesPageScope,
                dataChangeBus = dataChangeBus,
            )
        } else {
            null
        }
    }
    // Settings 是根标签：Holder 用壳层 appScope 记忆（活在 AnimatedContent 之上，切标签不销毁），
    // 与 Library/Search/ServerManagement 根 Holder 同策略（ADR-0033 D2：根页 Holder 上提壳层）。
    val settingsPageScope = rememberHolderScope(
        appScope, "Settings", settingsStore, settingsRepository, cacheCleaner, onFailure = reportScopeFailure,
    )
    val settingsHolder = remember(settingsPageScope) {
        lazy {
            SettingsStateHolder(
                settingsStore = settingsStore,
                settingsRepository = settingsRepository,
                cacheMaintenance = cacheCleaner,
                scope = settingsPageScope,
                writeErrors = settingsWriteErrors,
            )
        }
    }

    return AppRootPageHolders(
        serverManagementHolder,
        libraryHolder,
        searchHolder,
        favoritesHolder,
        aggregateHistoryHolder,
        aggregateSearchHolder,
        aggregateFavoritesHolder,
        settingsHolder,
    )
}

/**
 * 根页设置/缓存写入失败的脱敏上报出口：
 * - 日志仅保留 tag、操作名与异常类型，不透传原始异常消息或 cause，避免泄露本机文件路径或凭据；
 * - Snackbar 仅展示安全本地化的「设置保存失败」提示，不暴露原始异常详情。
 */
internal fun reportRootPageSettingsWriteFailure(
    tag: String,
    operation: String,
    error: Throwable,
    settingsWriteErrors: SettingsWriteErrors,
    onShowSafeSnackbar: (String) -> Unit,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
) {
    settingsWriteErrors.logSanitizedWrite(tag, operation, error)
    onShowSafeSnackbar(resolveAppString(language, AppStrings.settings_save_failed))
}
