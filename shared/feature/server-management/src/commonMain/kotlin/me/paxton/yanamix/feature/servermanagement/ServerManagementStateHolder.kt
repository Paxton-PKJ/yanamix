package me.paxton.yanamix.feature.servermanagement

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.reconcile
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.domain.server.ServerProfile

class ServerManagementStateHolder(
    private val serverRepo: ServerRepository,
    private val mediaRepo: MediaRepository,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val scope: CoroutineScope,
    private val readIconPresentation: suspend () -> ServerIconPresentation,
    private val writeIconPresentation: suspend (ServerIconPresentation) -> Unit,
) {
    private val _state = MutableStateFlow<ServerManagementUiState>(ServerManagementUiState.Loading)
    val state: StateFlow<ServerManagementUiState> = _state.asStateFlow()

    // 「管理分类」弹窗当前对齐后的真实分类列表与偏好，供勾选/排序即时更新（ADR-0034）。
    // 仅在弹窗打开期间有效；关闭或切换服务器时重置。与 LibraryStateHolder 同思路：
    // 改动即时反映到弹窗 UI，随后异步持久化。
    private var categoryManagerServerId: ServerId? = null
    private var cachedCategoryLibraries: List<LibrarySummary> = emptyList()
    private var cachedCategoryPreference: LibraryCategoryPreference = LibraryCategoryPreference.Empty

    init {
        scope.launch { load() }
    }

    fun retry() {
        scope.launch { load() }
    }

    fun refreshAfterExternalChange() {
        scope.launch { load() }
    }

    fun clearDialogMessage() {
        val current = _state.value
        if (current is ServerManagementUiState.Content && current.dialogMessage != null) {
            _state.value = current.copy(dialogMessage = null)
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
                    val latest = currentContent() ?: previous
                    _state.value = latest?.copy(
                        operation = ServerManagementOperation.Idle,
                        dialogMessage = ServerManagementDialogMessage(
                            text = "连接测试成功",
                            type = ServerManagementDialogMessageType.Success,
                        ),
                    ) ?: ServerManagementUiState.Content(
                        servers = previousServers,
                        dialogMessage = ServerManagementDialogMessage(
                            text = "连接测试成功",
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
                    load(message = "已退出登录")
                    onLoggedOut()
                }
                is DomainResult.Failure -> {
                    val latest = currentContent() ?: previous
                    _state.value = latest?.copy(
                        operation = ServerManagementOperation.Idle,
                        message = logoutFailedMessage(result.error),
                    ) ?: ServerManagementUiState.Content(
                        servers = previousServers,
                        message = logoutFailedMessage(result.error),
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
                    // 直接更新状态而不是走 load()→Loading→Content，
                    // 避免 Loading 闪烁中断 item 消失动画和网格重排动画。
                    val remainingServers = previousServers.filter { it.id != server.id }
                    val latest = currentContent() ?: previous
                    _state.value = latest?.copy(
                        servers = latest.servers.filter { it.id != server.id },
                        operation = ServerManagementOperation.Idle,
                        sidebarPinUpdatesInProgress = latest.sidebarPinUpdatesInProgress - server.id,
                    ) ?: ServerManagementUiState.Content(
                        servers = remainingServers,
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

    fun setDisplayMode(mode: ServerDisplayMode) {
        val current = _state.value
        if (current is ServerManagementUiState.Content) {
            _state.value = current.copy(displayMode = mode)
        }
    }

    fun setIconPresentation(presentation: ServerIconPresentation) {
        val current = _state.value
        if (current is ServerManagementUiState.Content) {
            _state.value = current.copy(iconPresentation = presentation)
            scope.launch {
                writeIconPresentation(presentation)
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
            _state.value = previous.copy(
                message = serverOrderSaveFailedMessage(
                    DomainError.Validation("Server order does not match current servers."),
                ),
            )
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
        val content = currentContent() ?: return
        categoryManagerServerId = server.id
        cachedCategoryLibraries = emptyList()
        cachedCategoryPreference = LibraryCategoryPreference.Empty
        _state.value = content.copy(
            categoryManager = ServerCategoryManagerUiState(
                serverId = server.id,
                serverName = server.name,
                phase = ServerCategoryManagerPhase.Loading,
            ),
        )
        scope.launch {
            val librariesResult = mediaRepo.libraries(LibraryQuery(server.id))
            val libraries = when (librariesResult) {
                is DomainResult.Success -> librariesResult.value
                is DomainResult.Failure -> {
                    updateCategoryPhase(server.id, ServerCategoryManagerPhase.Error(librariesResult.error.toDisplayMessage()))
                    return@launch
                }
            }
            // 读取偏好失败不阻断分类管理：退回空偏好，reconcile 时全部默认可见。
            val preference = when (val prefResult = categoryPreferenceRepo.get(server.id)) {
                is DomainResult.Success -> prefResult.value
                is DomainResult.Failure -> LibraryCategoryPreference.Empty
            }
            val reconciled = preference.reconcile(libraries)
            // 添加新服务器后首次打开本弹窗时偏好为空，reconcile 会把全部分类按服务器在
            // libraries 中给出的原始顺序生成默认排序（见 LibraryCategoryPreference.reconcile 规则 2）。
            // 对齐后若与存储不一致（剔除失效分类 / 落地新分类默认可见），回写清理后的偏好。
            if (reconciled.changed) {
                categoryPreferenceRepo.set(server.id, reconciled.preference)
            }
            // 弹窗打开期间用户可能已关闭或切换到别的服务器；仅当仍在管理同一服务器时落地。
            if (categoryManagerServerId != server.id) return@launch
            cachedCategoryLibraries = reconciled.orderedLibraries
            cachedCategoryPreference = reconciled.preference
            updateCategoryPhase(server.id, ServerCategoryManagerPhase.Ready(buildServerCategories()))
        }
    }

    /** 关闭「管理分类」弹窗并重置缓存。 */
    fun closeCategoryManager() {
        categoryManagerServerId = null
        cachedCategoryLibraries = emptyList()
        cachedCategoryPreference = LibraryCategoryPreference.Empty
        val content = currentContent() ?: return
        if (content.categoryManager != null) {
            _state.value = content.copy(categoryManager = null)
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

    private suspend fun load(message: String? = null) {
        val previous = currentContent()
        val iconPresentation = previous?.iconPresentation ?: readIconPresentation()
        if (previous == null) _state.value = ServerManagementUiState.Loading
        when (val result = serverRepo.servers()) {
            is DomainResult.Success -> {
                val latest = currentContent() ?: previous
                val inProgress = latest?.sidebarPinUpdatesInProgress.orEmpty()
                val latestById = latest?.servers.orEmpty().associateBy { it.id }
                val loadedServers = result.value.map { server ->
                    if (server.id in inProgress) latestById.getValue(server.id) else server
                }
                _state.value = latest?.copy(
                    servers = loadedServers,
                    operation = ServerManagementOperation.Idle,
                    message = message,
                    iconPresentation = iconPresentation,
                ) ?: ServerManagementUiState.Content(
                    servers = loadedServers,
                    message = message,
                    iconPresentation = iconPresentation,
                )
            }
            is DomainResult.Failure -> {
                val latest = currentContent() ?: previous
                _state.value = latest?.copy(
                    operation = ServerManagementOperation.Idle,
                    message = result.error.toDisplayMessage(),
                ) ?: ServerManagementUiState.Error(result.error.toDisplayMessage())
            }
        }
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

private fun DomainError.toDisplayMessage(): String = when (this) {
    is DomainError.ExternalFailure -> cause?.takeIf { it.isNotBlank() }?.let { "$message $it" } ?: message
    else -> message
}

private const val LocalLogoutSessionClearFailure = "Failed to clear local Emby session."

private fun logoutFailedMessage(error: DomainError): String {
    if (error !is DomainError.ExternalFailure || error.message != LocalLogoutSessionClearFailure) {
        return error.toDisplayMessage()
    }
    return when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> buildString {
            append("退出登录失败：无法清除本地 Emby 会话。")
            error.cause?.takeIf { it.isNotBlank() }?.let { cause ->
                append(' ')
                append(cause.toSimplifiedChineseLogoutStorageDiagnostic())
            }
        }
        else -> error.toDisplayMessage()
    }
}

private fun String.toSimplifiedChineseLogoutStorageDiagnostic(): String =
    replace("; rollback: ", "；回滚失败：")
        .replace("token rollback failed: ", "令牌回滚失败：")
        .replace("server rollback failed: ", "服务器记录回滚失败：")

private fun serverOrderSaveFailedMessage(error: DomainError): String {
    val detail = error.toDisplayMessage()
    return when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> "服务器顺序保存失败：$detail"
        else -> "Failed to save server order: $detail"
    }
}

private fun sidebarPinSaveFailedMessage(error: DomainError): String {
    val detail = error.toDisplayMessage()
    return when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> "侧边栏钉选设置保存失败：$detail"
        else -> "Failed to save sidebar pin setting: $detail"
    }
}
