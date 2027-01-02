package me.paxton.yanamix.feature.servermanagement

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import kotlin.coroutines.coroutineContext
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.reconcile
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError
import kotlin.time.Clock
import kotlin.time.Instant
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.resolveAppString

class ServerManagementStateHolder(
    private val serverRepo: ServerRepository,
    private val mediaRepo: MediaRepository,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val cacheStore: ServerCardDetailsCacheStore,
    private val scope: CoroutineScope,
    private val readIconPresentation: suspend () -> ServerIconPresentation,
    private val writeIconPresentation: suspend (ServerIconPresentation) -> Unit,
    private val readUsernameVisibleServerIds: suspend () -> Set<ServerId>,
    private val writeUsernameVisibleServerIds: suspend (Set<ServerId>) -> Unit,
    private val readLastPlayedVisibleServerIds: suspend () -> Set<ServerId> = { emptySet() },
    private val writeLastPlayedVisibleServerIds: suspend (Set<ServerId>) -> Unit = {},
    // 列表/网格（卡片模式）与图标模式同构：由 app-shell 注入 SettingsStore 读写，
    // 启动 load 时恢复，用户切换时先更新 UI 再异步持久化。
    private val readDisplayMode: suspend () -> ServerDisplayMode = { ServerDisplayMode.List },
    private val writeDisplayMode: suspend (ServerDisplayMode) -> Unit = {},
    // 卡片详情刷新失败的一次性提示：卡片保留旧值，失败只经此回调提示；app-shell 接到全局 snackbar。
    private val notifyCardRefreshFailed: suspend (ServerCardRefreshFailure) -> Unit = {},
    private val onSettingsReadFailure: (operation: String, error: Throwable) -> Unit = { _, _ -> },
    private val onSettingsWriteFailure: (operation: String, error: Throwable) -> Unit = { _, _ -> },
    private val onSanitizedWriteFailureLog: (operation: String, error: Throwable) -> Unit = { _, _ -> },
) {
    private val _state = MutableStateFlow<ServerManagementUiState>(ServerManagementUiState.Loading)
    val state: StateFlow<ServerManagementUiState> = _state.asStateFlow()

    // 「管理分类」弹窗当前对齐后的真实分类列表与偏好，供勾选/排序即时更新（ADR-0034）。
    // 仅在弹窗打开期间有效；关闭或切换服务器时重置。与 LibraryStateHolder 同思路：
    // 改动即时反映到弹窗 UI，随后异步持久化。
    private var categoryManagerServerId: ServerId? = null
    private var categoryManagerGeneration: Long = 0L
    private var cachedCategoryLibraries: List<LibrarySummary> = emptyList()
    private var cachedCategoryPreference: LibraryCategoryPreference = LibraryCategoryPreference.Empty
    private val usernameVisibilityWriteMutex = Mutex()
    private val lastPlayedVisibilityWriteMutex = Mutex()
    private val cardRefreshJobs = mutableMapOf<ServerId, Job>()
    private val cardRefreshGenerations = mutableMapOf<ServerId, Long>()
    private var nextCardRefreshGeneration: Long = 0L

    init {
        scope.launch { load() }
    }

    fun retry() {
        scope.launch { load() }
    }

    fun refreshAfterExternalChange() {
        scope.launch { load() }
    }

    /**
     * 刷新单个服务器的卡片信息（手动刷新）。
     * 强制从网络获取最新信息并更新缓存。
     */
    fun refreshServer(serverId: ServerId) {
        refreshServerCardDetails(serverId)
    }

    /**
     * 刷新所有服务器的卡片信息（手动刷新）。
     * 强制从网络获取最新信息并更新缓存。
     */
    fun refreshAllServers() {
        refreshAllServerCardDetails()
    }

    fun clearDialogMessage() {
        val current = _state.value
        if (current is ServerManagementUiState.Content && current.dialogMessage != null) {
            _state.value = current.copy(dialogMessage = null)
        }
    }

    fun clearMessage() {
        val current = _state.value
        if (current is ServerManagementUiState.Content && current.message != null) {
            _state.value = current.copy(message = null)
        }
    }

    fun clearTagEditorMessage() {
        val current = _state.value
        if (current is ServerManagementUiState.Content && current.tagEditor?.message != null) {
            _state.value = current.copy(tagEditor = current.tagEditor.copy(message = null))
        }
    }

    fun testConnection(serverUrl: String) {
        scope.launch {
            val previous = currentContent()
            val previousServers = previous?.servers.orEmpty()
            _state.value = previous?.copy(
                operation = ServerManagementOperation.TestingConnection,
                dialogMessage = null,
            ) ?: ServerManagementUiState.Content(
                servers = previousServers,
                operation = ServerManagementOperation.TestingConnection,
                displayMode = previous.displayModeOrDefault(),
                iconPresentation = previous.iconPresentationOrDefault(),
            )
            when (val result = serverRepo.testConnection(serverUrl)) {
                is DomainResult.Success -> {
                    val successText = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.server_test_connection_success)
                    val latest = currentContent() ?: previous
                    _state.value = latest?.copy(
                        operation = ServerManagementOperation.Idle,
                        dialogMessage = ServerManagementDialogMessage(
                            text = successText,
                            type = ServerManagementDialogMessageType.Success,
                        ),
                    ) ?: ServerManagementUiState.Content(
                        servers = previousServers,
                        dialogMessage = ServerManagementDialogMessage(
                            text = successText,
                            type = ServerManagementDialogMessageType.Success,
                        ),
                    )
                }
                is DomainResult.Failure -> {
                    val latest = currentContent() ?: previous
                    _state.value = latest?.copy(
                        operation = ServerManagementOperation.Idle,
                        dialogMessage = ServerManagementDialogMessage(
                            text = result.error.toDisplayMessage(),
                            type = ServerManagementDialogMessageType.Error,
                        ),
                    ) ?: ServerManagementUiState.Content(
                        servers = previousServers,
                        dialogMessage = ServerManagementDialogMessage(
                            text = result.error.toDisplayMessage(),
                            type = ServerManagementDialogMessageType.Error,
                        ),
                    )
                }
            }
        }
    }

    fun login(
        serverName: String,
        serverUrl: String,
        alternateLines: List<ServerConnectionLine>,
        username: String,
        password: String,
        onAuthenticated: (ServerProfile) -> Unit,
    ) {
        scope.launch {
            val previous = currentContent()
            val previousServers = previous?.servers.orEmpty()
            _state.value = previous?.copy(
                operation = ServerManagementOperation.LoggingIn,
                dialogMessage = null,
            ) ?: ServerManagementUiState.Content(
                servers = previousServers,
                operation = ServerManagementOperation.LoggingIn,
                displayMode = previous.displayModeOrDefault(),
                iconPresentation = previous.iconPresentationOrDefault(),
            )
            when (
                val result = serverRepo.login(
                    ServerLoginRequest(
                        serverUrl = serverUrl,
                        username = username,
                        password = password,
                        serverName = serverName.trim().takeIf { it.isNotBlank() },
                        alternateLines = alternateLines,
                    ),
                )
            ) {
                is DomainResult.Success -> {
                    val serverId = result.value.server.id
                    invalidateCardRefresh(serverId)
                    deleteCardDetailsCacheSafely(serverId)
                    load()
                    onAuthenticated(result.value.server)
                }
                is DomainResult.Failure -> {
                    val latest = currentContent() ?: previous
                    _state.value = latest?.copy(
                        operation = ServerManagementOperation.Idle,
                        dialogMessage = ServerManagementDialogMessage(
                            text = result.error.toDisplayMessage(),
                            type = ServerManagementDialogMessageType.Error,
                        ),
                    ) ?: ServerManagementUiState.Content(
                        servers = previousServers,
                        dialogMessage = ServerManagementDialogMessage(
                            text = result.error.toDisplayMessage(),
                            type = ServerManagementDialogMessageType.Error,
                        ),
                    )
                }
            }
        }
    }

    fun logout(server: ServerProfile, onLoggedOut: () -> Unit) {
        scope.launch {
            val previous = currentContent()
            val previousServers = previous?.servers.orEmpty()
            _state.value = previous?.copy(
                operation = ServerManagementOperation.LoggingOut,
                dialogMessage = null,
            ) ?: ServerManagementUiState.Content(
                servers = previousServers,
                operation = ServerManagementOperation.LoggingOut,
                displayMode = previous.displayModeOrDefault(),
                iconPresentation = previous.iconPresentationOrDefault(),
            )
            when (val result = serverRepo.logout(server.id)) {
                is DomainResult.Success -> {
                    invalidateCardRefresh(server.id)
                    deleteCardDetailsCacheSafely(server.id)
                    load(
                        message = resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.server_signed_out_message),
                        messageSeverity = ServerManagementMessageSeverity.Success,
                    )
                    onLoggedOut()
                }
                is DomainResult.Failure -> {
                    val latest = currentContent() ?: previous
                    _state.value = latest?.copy(
                        operation = ServerManagementOperation.Idle,
                        message = logoutFailedMessage(result.error),
                        messageSeverity = ServerManagementMessageSeverity.Error,
                    ) ?: ServerManagementUiState.Content(
                        servers = previousServers,
                        message = logoutFailedMessage(result.error),
                        messageSeverity = ServerManagementMessageSeverity.Error,
                    )
                }
            }
        }
    }

    fun updateServerPinnedToSidebar(
        server: ServerProfile,
        pinned: Boolean,
        onUpdated: () -> Unit,
    ) {
        val previous = currentContent() ?: return
        if (server.id in previous.sidebarPinUpdatesInProgress) return
        val previousPinned = previous.servers.firstOrNull { it.id == server.id }?.pinnedToSidebar ?: return
        if (previousPinned == pinned) return

        _state.value = previous.copy(
            servers = previous.servers.map { profile ->
                if (profile.id == server.id) profile.copy(pinnedToSidebar = pinned) else profile
            },
            dialogMessage = null,
            sidebarPinUpdatesInProgress = previous.sidebarPinUpdatesInProgress + server.id,
        )
        scope.launch {
            when (val result = serverRepo.updateServerPinnedToSidebar(server.id, pinned)) {
                is DomainResult.Success -> {
                    val latest = currentContent() ?: return@launch
                    _state.value = latest.copy(
                        sidebarPinUpdatesInProgress = latest.sidebarPinUpdatesInProgress - server.id,
                    )
                    onUpdated()
                }
                is DomainResult.Failure -> {
                    val latest = currentContent() ?: return@launch
                    _state.value = latest.copy(
                        servers = latest.servers.map { profile ->
                            if (profile.id == server.id) profile.copy(pinnedToSidebar = previousPinned) else profile
                        },
                        dialogMessage = ServerManagementDialogMessage(
                            text = sidebarPinSaveFailedMessage(result.error),
                            type = ServerManagementDialogMessageType.Error,
                        ),
                        sidebarPinUpdatesInProgress = latest.sidebarPinUpdatesInProgress - server.id,
                    )
                }
            }
        }
    }

    fun setUsernameVisible(serverId: ServerId, visible: Boolean) {
        val content = currentContent() ?: return
        val preference = content.usernameVisibility as? ServerUsernameVisibilityState.Ready ?: return
        if (serverId in content.usernameVisibilityUpdatesInProgress) return

        val previousVisible = serverId in preference.serverIds
        if (previousVisible == visible) return
        val updatedIds = preference.serverIds.toMutableSet().apply {
            if (visible) add(serverId) else remove(serverId)
        }.toSet()
        _state.value = content.copy(
            usernameVisibility = ServerUsernameVisibilityState.Ready(updatedIds),
            usernameVisibilityUpdatesInProgress = content.usernameVisibilityUpdatesInProgress + serverId,
        )

        scope.launch {
            try {
                usernameVisibilityWriteMutex.withLock {
                    val latestIds = (currentContent()?.usernameVisibility as? ServerUsernameVisibilityState.Ready)
                        ?.serverIds ?: return@withLock
                    writeUsernameVisibleServerIds(latestIds)
                }
                val latest = currentContent() ?: return@launch
                _state.value = latest.copy(
                    usernameVisibilityUpdatesInProgress = latest.usernameVisibilityUpdatesInProgress - serverId,
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                onSanitizedWriteFailureLog("writeUsernameVisibleServerIds", error)
                val latest = currentContent() ?: return@launch
                val latestPreference = latest.usernameVisibility as? ServerUsernameVisibilityState.Ready
                    ?: return@launch
                val rolledBackIds = latestPreference.serverIds.toMutableSet().apply {
                    if (previousVisible) add(serverId) else remove(serverId)
                }.toSet()
                _state.value = latest.copy(
                    usernameVisibility = ServerUsernameVisibilityState.Ready(rolledBackIds),
                    usernameVisibilityUpdatesInProgress = latest.usernameVisibilityUpdatesInProgress - serverId,
                    message = usernameVisibilitySaveFailedMessage(),
                )
            }
        }
    }

    fun activateServer(server: ServerProfile, onActivated: (ServerProfile) -> Unit) {
        scope.launch {
            val previous = currentContent()
            val previousServers = previous?.servers.orEmpty()
            when (val result = serverRepo.activateServer(server.id)) {
                is DomainResult.Success -> onActivated(server)
                is DomainResult.Failure -> {
                    val latest = currentContent() ?: previous
                    _state.value = latest?.copy(message = result.error.toDisplayMessage())
                        ?: ServerManagementUiState.Content(
                            servers = previousServers,
                            message = result.error.toDisplayMessage(),
                        )
                }
            }
        }
    }

    fun deleteServer(server: ServerProfile, onDeleted: (ServerProfile) -> Unit) {
        scope.launch {
            val previous = currentContent()
            val previousServers = previous?.servers.orEmpty()
            _state.value = previous?.copy(
                operation = ServerManagementOperation.Deleting,
                dialogMessage = null,
            ) ?: ServerManagementUiState.Content(
                servers = previousServers,
                operation = ServerManagementOperation.Deleting,
                displayMode = previous.displayModeOrDefault(),
                iconPresentation = previous.iconPresentationOrDefault(),
            )
            when (val result = serverRepo.deleteServer(server.id)) {
                is DomainResult.Success -> {
                    invalidateCardRefresh(server.id)
                    val cacheDeleteError = try {
                        cacheStore.delete(server.id)
                        null
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        onSanitizedWriteFailureLog("deleteServerCardDetailsCache", error)
                        serverCardCacheDeleteFailedMessage()
                    }
                    // 直接更新状态而不是走 load()→Loading→Content，
                    // 避免 Loading 闪烁中断 item 消失动画和网格重排动画。
                    val remainingServers = previousServers.filter { it.id != server.id }
                    val latest = currentContent() ?: previous
                    _state.value = latest?.copy(
                        servers = latest.servers.filter { it.id != server.id },
                        operation = ServerManagementOperation.Idle,
                        sidebarPinUpdatesInProgress = latest.sidebarPinUpdatesInProgress - server.id,
                        message = cacheDeleteError,
                    ) ?: ServerManagementUiState.Content(
                        servers = remainingServers,
                        message = cacheDeleteError,
                    )
                    onDeleted(server)
                }
                is DomainResult.Failure -> {
                    val latest = currentContent() ?: previous
                    _state.value = latest?.copy(
                        operation = ServerManagementOperation.Idle,
                        message = result.error.toDisplayMessage(),
                    ) ?: ServerManagementUiState.Content(
                        servers = previousServers,
                        message = result.error.toDisplayMessage(),
                    )
                }
            }
        }
    }

    fun setLastPlayedVisible(serverId: ServerId, visible: Boolean) {
        val content = currentContent() ?: return
        val preference = content.lastPlayedVisibility as? ServerLastPlayedVisibilityState.Ready ?: return
        if (serverId in content.lastPlayedVisibilityUpdatesInProgress) return
        val previousVisible = serverId in preference.serverIds
        if (previousVisible == visible) return
        val updatedIds = preference.serverIds.toMutableSet().apply {
            if (visible) add(serverId) else remove(serverId)
        }.toSet()
        _state.value = content.copy(
            lastPlayedVisibility = ServerLastPlayedVisibilityState.Ready(updatedIds),
            lastPlayedVisibilityUpdatesInProgress = content.lastPlayedVisibilityUpdatesInProgress + serverId,
        )

        scope.launch {
            try {
                lastPlayedVisibilityWriteMutex.withLock {
                    val latestIds = (currentContent()?.lastPlayedVisibility as? ServerLastPlayedVisibilityState.Ready)
                        ?.serverIds ?: return@withLock
                    writeLastPlayedVisibleServerIds(latestIds)
                }
                val latest = currentContent() ?: return@launch
                _state.value = latest.copy(
                    lastPlayedVisibilityUpdatesInProgress = latest.lastPlayedVisibilityUpdatesInProgress - serverId,
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                onSanitizedWriteFailureLog("writeLastPlayedVisibleServerIds", error)
                val latest = currentContent() ?: return@launch
                val latestPreference = latest.lastPlayedVisibility as? ServerLastPlayedVisibilityState.Ready
                    ?: return@launch
                val rolledBackIds = latestPreference.serverIds.toMutableSet().apply {
                    if (previousVisible) add(serverId) else remove(serverId)
                }.toSet()
                _state.value = latest.copy(
                    lastPlayedVisibility = ServerLastPlayedVisibilityState.Ready(rolledBackIds),
                    lastPlayedVisibilityUpdatesInProgress = latest.lastPlayedVisibilityUpdatesInProgress - serverId,
                    message = lastPlayedVisibilitySaveFailedMessage(),
                )
            }
        }
    }

    fun setDisplayMode(mode: ServerDisplayMode) {
        val current = _state.value
        if (current is ServerManagementUiState.Content) {
            _state.value = current.copy(displayMode = mode)
            scope.launch {
                try {
                    writeDisplayMode(mode)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    onSettingsWriteFailure("writeDisplayMode", error)
                }
            }
        }
    }

    fun setIconPresentation(presentation: ServerIconPresentation) {
        val current = _state.value
        if (current is ServerManagementUiState.Content) {
            _state.value = current.copy(iconPresentation = presentation)
            scope.launch {
                try {
                    writeIconPresentation(presentation)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Throwable) {
                    onSettingsWriteFailure("writeIconPresentation", error)
                }
            }
        }
    }

    fun reorderServers(orderedServerIds: List<ServerId>) {
        val previous = currentContent() ?: return
        val currentServerIds = previous.servers.map { it.id }
        if (orderedServerIds == currentServerIds) {
            return
        }
        val serversById = previous.servers.associateBy { it.id }
        if (orderedServerIds.size != currentServerIds.size || orderedServerIds.toSet() != currentServerIds.toSet()) {
            scope.launch {
                val latest = currentContent() ?: previous
                _state.value = latest.copy(
                    message = serverOrderSaveFailedMessage(
                        DomainError.Validation("Server order does not match current servers."),
                    ),
                )
            }
            return
        }
        val nextServers = orderedServerIds.map { id -> serversById.getValue(id) }
        _state.value = previous.copy(servers = nextServers, message = null)
        scope.launch {
            when (val result = serverRepo.reorderServers(orderedServerIds)) {
                is DomainResult.Success -> Unit
                is DomainResult.Failure -> applyReorderFailure(previous, orderedServerIds, result.error)
            }
        }
    }

    /**
     * 打开某服务器的「管理分类」弹窗（ADR-0034）：拉取该服务器的真实分类列表，
     * 读取并与偏好对齐，就绪后展示全部分类（含未勾选）供勾选/排序。
     *
     * 分类拉取失败（如未登录、网络异常）不伪造成功：以 [ServerCategoryManagerPhase.Error]
     * 暴露真实错误信息。
     */
    fun openCategoryManager(server: ServerProfile) {
        loadCategoryManager(serverId = server.id, serverName = server.name)
    }

    /** 重试当前「管理分类」弹窗的分类拉取（保持弹窗打开）。 */
    fun retryCategoryManager() {
        val manager = currentContent()?.categoryManager ?: return
        loadCategoryManager(serverId = manager.serverId, serverName = manager.serverName)
    }

    private fun loadCategoryManager(serverId: ServerId, serverName: String) {
        val content = currentContent() ?: return
        val generation = ++categoryManagerGeneration
        categoryManagerServerId = serverId
        cachedCategoryLibraries = emptyList()
        cachedCategoryPreference = LibraryCategoryPreference.Empty
        _state.value = content.copy(
            categoryManager = ServerCategoryManagerUiState(
                serverId = serverId,
                serverName = serverName,
                phase = ServerCategoryManagerPhase.Loading,
            ),
        )
        scope.launch {
            val librariesResult = mediaRepo.libraries(LibraryQuery(serverId))
            if (categoryManagerServerId != serverId || generation != categoryManagerGeneration) return@launch
            val libraries = when (librariesResult) {
                is DomainResult.Success -> librariesResult.value
                is DomainResult.Failure -> {
                    updateCategoryPhase(serverId, ServerCategoryManagerPhase.Error(librariesResult.error.toDisplayMessage()))
                    return@launch
                }
            }
            // 读取偏好失败不阻断分类管理：退回空偏好，reconcile 时全部默认可见。
            val prefResult = categoryPreferenceRepo.get(serverId)
            if (categoryManagerServerId != serverId || generation != categoryManagerGeneration) return@launch
            val preference = when (prefResult) {
                is DomainResult.Success -> prefResult.value
                is DomainResult.Failure -> LibraryCategoryPreference.Empty
            }
            val reconciled = preference.reconcile(libraries)
            // 添加新服务器后首次打开本弹窗时偏好为空，reconcile 会把全部分类按服务器在
            // libraries 中给出的原始顺序生成默认排序（见 LibraryCategoryPreference.reconcile 规则 2）。
            // 对齐后若与存储不一致（剔除失效分类 / 落地新分类默认可见），回写清理后的偏好。
            // 只有读取成功才回写：读失败时的空偏好不是存储真值，写回会覆盖用户的隐藏与排序。
            if (prefResult is DomainResult.Success && reconciled.changed) {
                categoryPreferenceRepo.set(serverId, reconciled.preference)
            }
            // 弹窗打开期间用户可能已关闭或切换到别的服务器；仅当仍在管理同一服务器且代次最新时落地。
            if (categoryManagerServerId != serverId || generation != categoryManagerGeneration) return@launch
            cachedCategoryLibraries = reconciled.orderedLibraries
            cachedCategoryPreference = reconciled.preference
            updateCategoryPhase(serverId, ServerCategoryManagerPhase.Ready(buildServerCategories()))
        }
    }

    /** 关闭「管理分类」弹窗并重置缓存。 */
    fun closeCategoryManager() {
        ++categoryManagerGeneration
        categoryManagerServerId = null
        cachedCategoryLibraries = emptyList()
        cachedCategoryPreference = LibraryCategoryPreference.Empty
        val content = currentContent() ?: return
        if (content.categoryManager != null) {
            _state.value = content.copy(categoryManager = null)
        }
    }

    /** 打开服务器自定义标签编辑器，并以当前 profile 标签作为最后成功基线。 */
    fun openTagEditor(server: ServerProfile) {
        val content = currentContent() ?: return
        val currentServer = content.servers.firstOrNull { it.id == server.id } ?: return
        _state.value = content.copy(
            tagEditor = ServerTagEditorUiState(
                serverId = currentServer.id,
                serverName = currentServer.name,
                tags = currentServer.customTags,
                lastPersistedTags = currentServer.customTags,
            ),
        )
    }

    /** 关闭标签编辑器不取消已发出的持久化请求。 */
    fun closeTagEditor() {
        val content = currentContent() ?: return
        if (content.tagEditor != null) {
            _state.value = content.copy(tagEditor = null)
        }
    }

    /**
     * 乐观替换标签完整列表。保存中拒绝重入；失败时恢复最后成功列表并按弹窗是否仍打开展示错误。
     */
    fun replaceServerCustomTags(serverId: ServerId, tags: List<String>) {
        val content = currentContent() ?: return
        val editor = content.tagEditor
        if (editor?.serverId != serverId || editor.saving) return
        val rollbackTags = editor.lastPersistedTags
        val optimisticServers = content.servers.map { server ->
            if (server.id == serverId) server.copy(customTags = tags) else server
        }
        _state.value = content.copy(
            servers = optimisticServers,
            tagEditor = editor.copy(tags = tags, saving = true, message = null),
        )
        scope.launch {
            when (val result = serverRepo.updateServerCustomTags(serverId, tags)) {
                is DomainResult.Success -> {
                    val latest = currentContent() ?: return@launch
                    val latestEditor = latest.tagEditor
                    if (latestEditor?.serverId == serverId) {
                        _state.value = latest.copy(
                            tagEditor = latestEditor.copy(
                                tags = tags,
                                lastPersistedTags = tags,
                                saving = false,
                                message = null,
                            ),
                        )
                    }
                }
                is DomainResult.Failure -> {
                    val latest = currentContent() ?: return@launch
                    val rolledBackServers = latest.servers.map { server ->
                        if (server.id == serverId) server.copy(customTags = rollbackTags) else server
                    }
                    val failureMessage = serverCustomTagsSaveFailedMessage(result.error)
                    val latestEditor = latest.tagEditor
                    _state.value = if (latestEditor?.serverId == serverId) {
                        latest.copy(
                            servers = rolledBackServers,
                            tagEditor = latestEditor.copy(
                                tags = rollbackTags,
                                lastPersistedTags = rollbackTags,
                                saving = false,
                                message = failureMessage,
                            ),
                        )
                    } else {
                        latest.copy(servers = rolledBackServers, message = failureMessage)
                    }
                }
            }
        }
    }

    /** 打开「聚合服务器管理」弹窗（ADR-0042）。弹窗内容直接读当前 servers 的参与聚合标记。 */
    fun openAggregationManager() {
        val content = currentContent() ?: return
        if (!content.aggregationManagerOpen) {
            _state.value = content.copy(aggregationManagerOpen = true)
        }
    }

    /** 关闭「聚合服务器管理」弹窗。 */
    fun closeAggregationManager() {
        val content = currentContent() ?: return
        if (content.aggregationManagerOpen) {
            _state.value = content.copy(aggregationManagerOpen = false)
        }
    }

    /**
     * 勾选 / 取消某服务器的「参与聚合」标记（ADR-0042）。即时更新 servers 中该条目后异步持久化。
     * 持久化失败不伪造成功：回滚该条目并显式暴露错误信息。
     */
    fun setServerParticipatesInAggregation(serverId: ServerId, participates: Boolean) {
        val content = currentContent() ?: return
        val previousServers = content.servers
        val updatedServers = previousServers.map { server ->
            if (server.id == serverId) server.copy(participatesInAggregation = participates) else server
        }
        _state.value = content.copy(servers = updatedServers)
        scope.launch {
            when (val result = serverRepo.updateServerParticipatesInAggregation(serverId, participates)) {
                is DomainResult.Success -> Unit
                is DomainResult.Failure -> {
                    val latest = currentContent() ?: return@launch
                    // 回滚该条目为旧值，并显式暴露真实错误（不吞错、不假装成功）。
                    val rolledBack = latest.servers.map { server ->
                        if (server.id == serverId) {
                            previousServers.firstOrNull { it.id == serverId } ?: server
                        } else {
                            server
                        }
                    }
                    _state.value = latest.copy(
                        servers = rolledBack,
                        message = result.error.toDisplayMessage(),
                    )
                }
            }
        }
    }

    /** 修改单个分类的勾选状态，即时更新弹窗后异步持久化。 */
    fun setCategoryVisible(libraryId: LibraryId, visible: Boolean) {
        val serverId = categoryManagerServerId ?: return
        val updatedEntries = cachedCategoryPreference.entries.map { entry ->
            if (entry.libraryId == libraryId) entry.copy(visible = visible) else entry
        }
        persistCategoryPreference(serverId, LibraryCategoryPreference(updatedEntries), reorderLibraries = false)
    }

    /** 按新顺序重排分类偏好，即时更新弹窗后异步持久化。 */
    fun reorderCategories(orderedIds: List<LibraryId>) {
        val serverId = categoryManagerServerId ?: return
        val entriesById = cachedCategoryPreference.entries.associateBy { it.libraryId }
        val reordered = orderedIds.mapNotNull { entriesById[it] }
        // 保底：把未在 orderedIds 中出现的条目按原顺序追加到末尾，避免顺序上报不全时丢条目。
        val missing = cachedCategoryPreference.entries.filter { it.libraryId !in orderedIds }
        persistCategoryPreference(serverId, LibraryCategoryPreference(reordered + missing), reorderLibraries = true)
    }

    /**
     * 更新偏好并即时刷新弹窗数据源，随后异步持久化。
     *
     * @param reorderLibraries 是否同时按新偏好顺序重排缓存的分类列表（拖拽排序时为 true；
     *   仅勾选变化时为 false，保持列表顺序不动，让复选框就地更新）。
     */
    private fun persistCategoryPreference(
        serverId: ServerId,
        preference: LibraryCategoryPreference,
        reorderLibraries: Boolean,
    ) {
        cachedCategoryPreference = preference
        if (reorderLibraries) {
            val orderIndex = preference.entries.withIndex().associate { (index, entry) -> entry.libraryId to index }
            cachedCategoryLibraries = cachedCategoryLibraries.sortedBy { orderIndex[it.id] ?: Int.MAX_VALUE }
        }
        updateCategoryPhase(serverId, ServerCategoryManagerPhase.Ready(buildServerCategories()))
        scope.launch {
            categoryPreferenceRepo.set(serverId, preference)
        }
    }

    /** 从缓存的分类列表（顺序）与偏好（勾选）构建弹窗展示用分类列表（含未勾选）。 */
    private fun buildServerCategories(): List<ServerLibraryCategory> {
        val visibleIds = cachedCategoryPreference.entries
            .filter { it.visible }
            .mapTo(mutableSetOf()) { it.libraryId }
        return cachedCategoryLibraries.map { lib ->
            ServerLibraryCategory(library = lib, visible = lib.id in visibleIds)
        }
    }

    /** 仅当弹窗仍在管理指定服务器时，更新其 phase。 */
    private fun updateCategoryPhase(serverId: ServerId, phase: ServerCategoryManagerPhase) {
        val content = currentContent() ?: return
        val manager = content.categoryManager ?: return
        if (manager.serverId != serverId) return
        _state.value = content.copy(categoryManager = manager.copy(phase = phase))
    }

    private suspend fun load(
        message: String? = null,
        messageSeverity: ServerManagementMessageSeverity = ServerManagementMessageSeverity.Error,
    ) {
        val previous = currentContent()
        val iconPresentation = previous?.iconPresentation ?: readIconPresentationSafely()
        val displayMode = previous?.displayMode ?: readDisplayModeSafely()
        val usernameVisibility = when (val existing = previous?.usernameVisibility) {
            is ServerUsernameVisibilityState.Ready -> existing
            else -> readUsernameVisibilityState()
        }
        val lastPlayedVisibility = when (val existing = previous?.lastPlayedVisibility) {
            is ServerLastPlayedVisibilityState.Ready -> existing
            else -> readLastPlayedVisibilityState()
        }
        if (previous == null) _state.value = ServerManagementUiState.Loading
        when (val result = serverRepo.servers()) {
            is DomainResult.Success -> {
                val latest = currentContent() ?: previous
                val inProgress = latest?.sidebarPinUpdatesInProgress.orEmpty()
                val latestById = latest?.servers.orEmpty().associateBy { it.id }
                val loadedServers = result.value.map { server ->
                    if (server.id in inProgress) latestById.getValue(server.id) else server
                }
                val cardDetails = loadedServers.associate { server ->
                    server.id to if (server.loggedIn) {
                        ServerCardDetails(
                            username = ServerCardFieldState.Loading,
                            lastPlayedDate = ServerCardFieldState.Loading,
                            collectionCounts = ServerCardFieldState.Loading,
                        )
                    } else {
                        ServerCardDetails()
                    }
                }
                val visibilityFailureMessage = (usernameVisibility as? ServerUsernameVisibilityState.Failure)?.message
                    ?: (lastPlayedVisibility as? ServerLastPlayedVisibilityState.Failure)?.message
                val resolvedMessage = message ?: visibilityFailureMessage
                val resolvedSeverity = if (message != null) {
                    messageSeverity
                } else {
                    ServerManagementMessageSeverity.Error
                }
                _state.value = latest?.copy(
                    servers = loadedServers,
                    operation = ServerManagementOperation.Idle,
                    message = resolvedMessage,
                    messageSeverity = resolvedSeverity,
                    displayMode = displayMode,
                    iconPresentation = iconPresentation,
                    cardDetails = cardDetails,
                    usernameVisibility = usernameVisibility,
                    lastPlayedVisibility = lastPlayedVisibility,
                ) ?: ServerManagementUiState.Content(
                    servers = loadedServers,
                    message = resolvedMessage,
                    messageSeverity = resolvedSeverity,
                    displayMode = displayMode,
                    iconPresentation = iconPresentation,
                    cardDetails = cardDetails,
                    usernameVisibility = usernameVisibility,
                    lastPlayedVisibility = lastPlayedVisibility,
                )
                val loggedInServerIds = loadedServers.filter { it.loggedIn }.mapTo(mutableSetOf()) { it.id }
                cardRefreshJobs.keys.toList()
                    .filterNot { it in loggedInServerIds }
                    .forEach { invalidateCardRefresh(it) }
                loadCardDetails(loadedServers)
            }
            is DomainResult.Failure -> {
                val latest = currentContent() ?: previous
                _state.value = latest?.copy(
                    operation = ServerManagementOperation.Idle,
                    message = result.error.toDisplayMessage(),
                    messageSeverity = ServerManagementMessageSeverity.Error,
                    usernameVisibility = usernameVisibility,
                    lastPlayedVisibility = lastPlayedVisibility,
                ) ?: ServerManagementUiState.Error(result.error.toDisplayMessage())
            }
        }
    }

    private suspend fun readIconPresentationSafely(): ServerIconPresentation = try {
        readIconPresentation()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        onSettingsReadFailure("readIconPresentation", error)
        ServerIconPresentation.Leading
    }

    private suspend fun readDisplayModeSafely(): ServerDisplayMode = try {
        readDisplayMode()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        onSettingsReadFailure("readDisplayMode", error)
        ServerDisplayMode.List
    }

    private suspend fun readCardDetailsCacheSafely(
        serverId: ServerId,
        expectedUserId: UserId,
    ): ServerCardDetailsCache? = try {
        cacheStore.read(serverId, expectedUserId)
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        onSettingsReadFailure("readServerCardDetailsCache", error)
        null
    }

    private suspend fun writeCardDetailsCacheSafely(cache: ServerCardDetailsCache) {
        try {
            cacheStore.write(cache)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            onSettingsWriteFailure("writeServerCardDetailsCache", error)
        }
    }

    private suspend fun deleteCardDetailsCacheSafely(serverId: ServerId) {
        try {
            cacheStore.delete(serverId)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            onSettingsWriteFailure("deleteServerCardDetailsCache", error)
        }
    }

    private fun invalidateCardRefresh(serverId: ServerId): Long {
        cardRefreshJobs.remove(serverId)?.cancel()
        val generation = ++nextCardRefreshGeneration
        cardRefreshGenerations[serverId] = generation
        return generation
    }

    private fun isCardRefreshStillValid(
        serverId: ServerId,
        generation: Long,
        expectedUserId: UserId?,
    ): Boolean {
        if (cardRefreshGenerations[serverId] != generation) return false
        val server = currentContent()?.servers?.firstOrNull { it.id == serverId } ?: return false
        if (!server.loggedIn) return false
        return server.loggedInUserId == expectedUserId
    }

    private suspend fun readUsernameVisibilityState(): ServerUsernameVisibilityState = try {
        ServerUsernameVisibilityState.Ready(readUsernameVisibleServerIds())
    } catch (error: Throwable) {
        if (error is CancellationException) throw error
        onSettingsReadFailure("readUsernameVisibleServerIds", error)
        ServerUsernameVisibilityState.Failure(usernameVisibilityLoadFailedMessage())
    }

    private suspend fun readLastPlayedVisibilityState(): ServerLastPlayedVisibilityState = try {
        ServerLastPlayedVisibilityState.Ready(readLastPlayedVisibleServerIds())
    } catch (error: Throwable) {
        if (error is CancellationException) throw error
        onSettingsReadFailure("readLastPlayedVisibleServerIds", error)
        ServerLastPlayedVisibilityState.Failure(lastPlayedVisibilityLoadFailedMessage())
    }

    /**
     * 刷新单个服务器的卡片详情（手动刷新）。
     *
     * 立即从网络拉取最新信息，更新缓存并刷新 UI。同时验证账号登录状态。
     */
    fun refreshServerCardDetails(serverId: ServerId) {
        val content = currentContent() ?: return
        val server = content.servers.firstOrNull { it.id == serverId } ?: return
        if (!server.loggedIn) return

        val expectedUserId = server.loggedInUserId
        val generation = invalidateCardRefresh(serverId)

        val job = scope.launch {
            val currentJob = coroutineContext[Job]
            // 标记为刷新中
            updateCardDetails(serverId) { it.copy(isRefreshing = true) }

            try {
                // 并发请求三项独立卡片信息，缩短单次刷新等待时间
                val (currentUserResult, lastPlayedResult, countsResult) = coroutineScope {
                    val currentUserDeferred = async { serverRepo.currentUser(serverId) }
                    val lastPlayedDeferred = async { mediaRepo.lastPlayedDate(serverId) }
                    val countsDeferred = async { mediaRepo.collectionCounts(serverId) }
                    Triple(
                        currentUserDeferred.await(),
                        lastPlayedDeferred.await(),
                        countsDeferred.await(),
                    )
                }

                if (!isCardRefreshStillValid(serverId, generation, expectedUserId)) return@launch

                val fetchedUserId = (currentUserResult as? DomainResult.Success)?.value?.profile?.id
                if (expectedUserId != null && fetchedUserId != null && fetchedUserId != expectedUserId) {
                    return@launch
                }

                // 提取数据
                val username = (currentUserResult as? DomainResult.Success)?.value?.profile?.displayName
                val serverVersion = (currentUserResult as? DomainResult.Success)?.value?.server?.serverVersion
                val lastPlayedDate = (lastPlayedResult as? DomainResult.Success)?.value
                val counts = (countsResult as? DomainResult.Success)?.value
                val now = kotlin.time.Clock.System.now()

                // 保存缓存：null 字段既可能是服务器真实给出的「没有」，也可能是本次失败，缓存模型分不开两者，
                // 所以失败字段绝不以 null 落盘。全部成功时整份刷新并前移 cachedAt；部分成功时只把成功字段
                // 合并进已有缓存，cachedAt 保持旧值，过期后仍会自动重试失败字段；全部失败或没有旧缓存可合并时不写。
                val userSucceeded = currentUserResult is DomainResult.Success
                val lastPlayedSucceeded = lastPlayedResult is DomainResult.Success
                val countsSucceeded = countsResult is DomainResult.Success
                val allSucceeded = userSucceeded && lastPlayedSucceeded && countsSucceeded
                val cacheUserId = expectedUserId ?: fetchedUserId
                // 有字段失败时才读一次已存缓存：既供部分成功合并，也作为界面上失败字段的旧值来源。
                val storedCache = if (allSucceeded || cacheUserId == null) {
                    null
                } else {
                    readCardDetailsCacheSafely(serverId, cacheUserId)
                }
                if (!isCardRefreshStillValid(serverId, generation, expectedUserId)) return@launch

                val cache = if (allSucceeded) {
                    cacheUserId?.let {
                        ServerCardDetailsCache(
                            serverId = serverId.value,
                            userId = it.value,
                            username = username,
                            serverVersion = serverVersion,
                            movieCount = counts?.movieCount,
                            seriesCount = counts?.seriesCount,
                            lastPlayedDate = lastPlayedDate?.toEpochMilliseconds(),
                            cachedAt = now.toEpochMilliseconds(),
                        )
                    }
                } else if (userSucceeded || lastPlayedSucceeded || countsSucceeded) {
                    storedCache?.let { previous ->
                        previous.copy(
                            userId = cacheUserId?.value ?: previous.userId,
                            username = if (userSucceeded) username else previous.username,
                            serverVersion = if (userSucceeded) serverVersion else previous.serverVersion,
                            movieCount = if (countsSucceeded) counts?.movieCount else previous.movieCount,
                            seriesCount = if (countsSucceeded) counts?.seriesCount else previous.seriesCount,
                            lastPlayedDate = if (lastPlayedSucceeded) {
                                lastPlayedDate?.toEpochMilliseconds()
                            } else {
                                previous.lastPlayedDate
                            },
                        )
                    }
                } else {
                    null
                }
                cache?.let { writeCardDetailsCacheSafely(it) }
                if (!isCardRefreshStillValid(serverId, generation, expectedUserId)) return@launch

                // 更新卡片详情状态：失败字段保留旧值（本页已显示的 Ready 优先，其次已存缓存，即使已过期），
                // 两者都没有时才显示失败；失败只经 notifyCardRefreshFailed 一次性提示，不清空卡片。
                serverVersion?.let { updateServerVersion(serverId, it) }
                updateCardDetails(serverId) {
                    it.copy(
                        username = when (currentUserResult) {
                            is DomainResult.Success -> ServerCardFieldState.Ready(username)
                            is DomainResult.Failure -> it.username.keptOnFailure(
                                stored = storedCache?.let { stored -> ServerCardFieldState.Ready(stored.username) },
                                failure = currentUserResult,
                            )
                        },
                        lastPlayedDate = when (lastPlayedResult) {
                            is DomainResult.Success -> ServerCardFieldState.Ready(lastPlayedDate)
                            is DomainResult.Failure -> it.lastPlayedDate.keptOnFailure(
                                stored = storedCache?.let { stored ->
                                    ServerCardFieldState.Ready(stored.lastPlayedDate?.let { ms -> Instant.fromEpochMilliseconds(ms) })
                                },
                                failure = lastPlayedResult,
                            )
                        },
                        collectionCounts = when (countsResult) {
                            is DomainResult.Success -> ServerCardFieldState.Ready(
                                ServerCardCollectionCounts(
                                    movieCount = counts?.movieCount,
                                    seriesCount = counts?.seriesCount,
                                ),
                            )
                            is DomainResult.Failure -> it.collectionCounts.keptOnFailure(
                                stored = storedCache?.let { stored ->
                                    ServerCardFieldState.Ready(
                                        ServerCardCollectionCounts(
                                            movieCount = stored.movieCount,
                                            seriesCount = stored.seriesCount,
                                        ),
                                    )
                                },
                                failure = countsResult,
                            )
                        },
                        serverVersion = if (userSucceeded) {
                            serverVersion
                        } else {
                            it.serverVersion ?: storedCache?.serverVersion
                        },
                        // cachedAt 表示所显示数据的获取时间：只有全部成功才前移，否则沿用旧值。
                        cachedAt = if (allSucceeded) {
                            now
                        } else {
                            it.cachedAt ?: storedCache?.cachedAt?.let { ms -> Instant.fromEpochMilliseconds(ms) }
                        },
                        isRefreshing = false,
                    )
                }
                // Unsupported 表示数据源不提供该字段（卡片一直显示「—」），不是本次刷新失败，不提示。
                val failure = listOf(currentUserResult, lastPlayedResult, countsResult)
                    .filterIsInstance<DomainResult.Failure>()
                    .firstOrNull { it.error !is DomainError.Unsupported }
                if (failure != null) {
                    notifyCardRefreshFailed(
                        ServerCardRefreshFailure(
                            serverId = serverId,
                            message = cardRefreshFailedMessage(server.name, failure.error),
                        ),
                    )
                }
            } finally {
                if (cardRefreshJobs[serverId] === currentJob) {
                    cardRefreshJobs.remove(serverId)
                }
                if (cardRefreshGenerations[serverId] == generation) {
                    updateCardDetails(serverId) {
                        if (it.isRefreshing) it.copy(isRefreshing = false) else it
                    }
                }
            }
        }
        if (job.isActive) {
            cardRefreshJobs[serverId] = job
        }
    }

    private fun <T> ServerCardFieldState<T>.keptOnFailure(
        stored: ServerCardFieldState.Ready<T>?,
        failure: DomainResult.Failure,
    ): ServerCardFieldState<T> = when (this) {
        is ServerCardFieldState.Ready -> this
        else -> stored ?: ServerCardFieldState.Failure(failure)
    }

    /**
     * 刷新全部已登录服务器的卡片详情（手动刷新）。
     */
    fun refreshAllServerCardDetails() {
        scope.launch {
            val content = currentContent() ?: return@launch
            val loggedInServers = content.servers.filter { it.loggedIn }
            loggedInServers.forEach { server ->
                refreshServerCardDetails(server.id)
            }
        }
    }

    private fun loadCardDetails(servers: List<ServerProfile>) {
        servers.filter { it.loggedIn }.forEach { server ->
            val expectedUserId = server.loggedInUserId
            val generation = invalidateCardRefresh(server.id)
            val job = scope.launch {
                val currentJob = coroutineContext[Job]
                try {
                    // 1. 先尝试读取缓存
                    val cache = expectedUserId?.let { readCardDetailsCacheSafely(server.id, it) }
                    if (!isCardRefreshStillValid(server.id, generation, expectedUserId)) {
                        return@launch
                    }
                    val now = kotlin.time.Clock.System.now()
                    val cacheExpired = cache?.let {
                        ServerCardDetailsCache.isExpired(
                            cachedAt = kotlin.time.Instant.fromEpochMilliseconds(it.cachedAt),
                            now = now,
                        )
                    } ?: true

                    // 2. 如果缓存有效，立即显示缓存数据
                    if (cache != null && !cacheExpired) {
                        val cachedAt = kotlin.time.Instant.fromEpochMilliseconds(cache.cachedAt)
                        cache.serverVersion?.let { updateServerVersion(server.id, it) }
                        updateCardDetails(server.id) {
                            it.copy(
                                username = ServerCardFieldState.Ready(cache.username),
                                lastPlayedDate = ServerCardFieldState.Ready(
                                    cache.lastPlayedDate?.let { ms -> kotlin.time.Instant.fromEpochMilliseconds(ms) },
                                ),
                                collectionCounts = ServerCardFieldState.Ready(
                                    ServerCardCollectionCounts(
                                        movieCount = cache.movieCount,
                                        seriesCount = cache.seriesCount,
                                    ),
                                ),
                                serverVersion = cache.serverVersion,
                                cachedAt = cachedAt,
                            )
                        }
                        return@launch
                    }

                    // 3. 缓存不存在或已过期，自动触发刷新
                    if (cardRefreshJobs[server.id] === currentJob) {
                        cardRefreshJobs.remove(server.id)
                    }
                    refreshServerCardDetails(server.id)
                } finally {
                    if (cardRefreshJobs[server.id] === currentJob) {
                        cardRefreshJobs.remove(server.id)
                    }
                }
            }
            if (job.isActive) {
                cardRefreshJobs[server.id] = job
            }
        }
    }

    private fun updateServerVersion(serverId: ServerId, version: String) {
        val content = currentContent() ?: return
        _state.value = content.copy(
            servers = content.servers.map { server ->
                if (server.id == serverId) server.copy(serverVersion = version) else server
            },
        )
    }

    private fun updateCardDetails(serverId: ServerId, transform: (ServerCardDetails) -> ServerCardDetails) {
        val content = currentContent() ?: return
        val server = content.servers.firstOrNull { it.id == serverId } ?: return
        if (!server.loggedIn) return
        val currentDetails = content.cardDetails[serverId] ?: return
        _state.value = content.copy(cardDetails = content.cardDetails + (serverId to transform(currentDetails)))
    }

    private fun currentContent(): ServerManagementUiState.Content? = _state.value as? ServerManagementUiState.Content

    private fun applyReorderFailure(
        previous: ServerManagementUiState.Content,
        attemptedServerIds: List<ServerId>,
        error: DomainError,
    ) {
        val latest = currentContent() ?: return
        val message = serverOrderSaveFailedMessage(error)
        _state.value = if (latest.servers.map { it.id } == attemptedServerIds) {
            previous.copy(message = message)
        } else {
            latest.copy(message = message)
        }
    }
}

private fun ServerManagementUiState.Content?.displayModeOrDefault(): ServerDisplayMode =
    this?.displayMode ?: ServerDisplayMode.List

private fun ServerManagementUiState.Content?.iconPresentationOrDefault(): ServerIconPresentation =
    this?.iconPresentation ?: ServerIconPresentation.Leading

private fun DomainError.toDisplayMessage(): String = presentDomainError(this)

private fun logoutFailedMessage(error: DomainError): String = presentDomainError(error)

private fun serverOrderSaveFailedMessage(error: DomainError): String =
    resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.server_order_save_failed, error.toDisplayMessage())

private fun usernameVisibilityLoadFailedMessage(): String =
    presentOperationalError(OperationalErrorCode.ServerUsernameVisibilityLoadFailed)

private fun usernameVisibilitySaveFailedMessage(): String =
    presentOperationalError(OperationalErrorCode.ServerUsernameVisibilitySaveFailed)

private fun lastPlayedVisibilityLoadFailedMessage(): String =
    presentOperationalError(OperationalErrorCode.ServerLastPlayedVisibilityLoadFailed)

private fun lastPlayedVisibilitySaveFailedMessage(): String =
    presentOperationalError(OperationalErrorCode.ServerLastPlayedVisibilitySaveFailed)

private fun serverCustomTagsSaveFailedMessage(error: DomainError): String =
    resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.server_custom_tags_save_failed, error.toDisplayMessage())

private fun cardRefreshFailedMessage(serverName: String, error: DomainError): String =
    resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.server_card_refresh_failed, serverName, error.toDisplayMessage())

private fun sidebarPinSaveFailedMessage(error: DomainError): String =
    resolveAppString(AppLanguageSettings.lockedDisplayLanguage, AppStrings.server_sidebar_pin_save_failed, error.toDisplayMessage())

private fun serverCardCacheDeleteFailedMessage(): String =
    presentOperationalError(OperationalErrorCode.ServerCardCacheDeleteFailed)
