package me.paxton.yanamix.feature.iconmanagement

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackIcon
import me.paxton.yanamix.domain.icon.IconPackId
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.ui.foundation.i18n.getAppPluralString
import me.paxton.yanamix.ui.foundation.i18n.presentDomainError
import yanamix.shared.ui.foundation.generated.resources.Res
import yanamix.shared.ui.foundation.generated.resources.icon_pack_occupied_by_servers

class IconManagementStateHolder(
    private val iconPackRepository: IconPackRepository,
    private val mode: IconManagementMode,
    private val scope: CoroutineScope,
    private val displayLanguage: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
) {
    private val cachingIconKeys = mutableSetOf<String>()
    private var nextOperationId: Long = 0L
    private var activeOperationId: Long? = null
    private var nextListVersion: Long = 0L
    private var appliedListVersion: Long = 0L
    private var latestPackMutationVersion: Long = 0L
    private val _state = MutableStateFlow<IconManagementUiState>(IconManagementUiState.Loading)
    val state: StateFlow<IconManagementUiState> = _state.asStateFlow()

    init {
        scope.launch { load() }
    }

    fun retry() {
        scope.launch { load() }
    }

    fun updateQuery(query: String) {
        val current = _state.value
        if (current is IconManagementUiState.Content) {
            _state.value = current.copy(query = query)
        }
    }

    fun selectPack(pack: IconPack) {
        val current = _state.value
        if (current is IconManagementUiState.Content) {
            _state.value = current.copy(selectedPackId = pack.id.value)
        }
    }

    fun importPack(sourceUrl: String) {
        scope.launch {
            val operationId = beginOperation(IconManagementOperation.Importing)
            when (val result = iconPackRepository.importOrUpdate(sourceUrl)) {
                is DomainResult.Success -> refreshPacks(
                    operationId = operationId,
                    message = iconManagementStateStrings().imported(result.value.name),
                    selectedPackId = result.value.id.value,
                )
                is DomainResult.Failure -> showError(result.error, operationId = operationId)
            }
        }
    }

    /**
     * 更新指定 id 的图标包。更新中的加载态仅限定在该标签自身（updatingPackId），
     * 不切换当前选中标签、不重新 load 整页（避免焦点跳变与全页加载覆盖）。
     */
    fun updatePack(packId: String) {
        val current = contentOrNull() ?: return
        if (current.packs.none { it.id.value == packId }) return
        scope.launch {
            val operationId = beginOperation(IconManagementOperation.Updating, updatingPackId = packId)
            when (val result = iconPackRepository.update(IconPackId(packId))) {
                is DomainResult.Success -> {
                    val latest = contentOrNull() ?: return@launch
                    val finishOperation = finishOperationIfActive(operationId)
                    latestPackMutationVersion = ++nextListVersion
                    _state.value = latest.copy(
                        // 原地替换被更新的包，保留标签顺序、当前选中项及可能正在进行的新操作。
                        packs = latest.packs.map { if (it.id == result.value.id) result.value else it },
                        operation = if (finishOperation) IconManagementOperation.Idle else latest.operation,
                        updatingPackId = if (finishOperation) null else latest.updatingPackId,
                        message = iconManagementStateStrings().updated(result.value.name),
                    )
                }
                is DomainResult.Failure -> showError(result.error, operationId = operationId)
            }
        }
    }

    fun reorderPacks(orderedIds: List<IconPackId>) {
        if (contentOrNull() == null) return
        scope.launch {
            val version = ++nextListVersion
            when (val result = iconPackRepository.reorder(orderedIds)) {
                // 直接用返回列表更新最新 state（保持选中项与当前操作态），不重新 load，避免标签条闪烁。
                is DomainResult.Success -> {
                    if (version < appliedListVersion) return@launch
                    appliedListVersion = version
                    val latest = contentOrNull() ?: return@launch
                    val selected = latest.selectedPackId?.takeIf { id -> result.value.any { it.id.value == id } }
                        ?: result.value.firstOrNull()?.id?.value
                    _state.value = latest.copy(packs = result.value, selectedPackId = selected)
                }
                is DomainResult.Failure -> showError(result.error)
            }
        }
    }

    fun updateAll() {
        scope.launch {
            val operationId = beginOperation(IconManagementOperation.UpdatingAll)
            when (val result = iconPackRepository.updateAll()) {
                // 保留当前选中项（selectedPackId = null 表示沿用旧选中）。
                is DomainResult.Success -> refreshPacks(
                    operationId = operationId,
                    message = iconManagementStateStrings().updatedAll,
                )
                is DomainResult.Failure -> showError(result.error, operationId = operationId)
            }
        }
    }

    fun deleteSelectedPack(confirmClearServerIcons: Boolean = true) {
        val current = contentOrNull() ?: return
        val packId = current.selectedPackId ?: return
        scope.launch {
            val operationId = beginOperation(IconManagementOperation.Deleting)
            when (val result = iconPackRepository.delete(IconPackId(packId), confirmClearServerIcons)) {
                is DomainResult.Success -> refreshPacks(
                    operationId = operationId,
                    message = iconManagementStateStrings().deleted,
                )
                is DomainResult.Failure -> showError(result.error, operationId = operationId)
            }
        }
    }

    fun cacheVisibleIcons(pack: IconPack, iconUrls: List<String>) {
        val currentPack = contentOrNull()?.packs?.find { it.id == pack.id } ?: pack
        val uncachedIconUrls = iconUrls.distinct().filter { remoteUrl ->
            val key = cacheKey(currentPack.id, remoteUrl)
            currentPack.icons.any { it.remoteUrl == remoteUrl && it.localFilePath.isBlank() } && key !in cachingIconKeys
        }
        if (uncachedIconUrls.isEmpty()) return
        uncachedIconUrls.forEach { remoteUrl -> cachingIconKeys += cacheKey(currentPack.id, remoteUrl) }
        scope.launch {
            when (val result = iconPackRepository.cacheIcons(currentPack.id, uncachedIconUrls)) {
                is DomainResult.Success -> replacePack(result.value, uncachedIconUrls)
                is DomainResult.Failure -> {
                    uncachedIconUrls.forEach { remoteUrl -> cachingIconKeys -= cacheKey(pack.id, remoteUrl) }
                    showError(result.error)
                }
            }
        }
    }

    fun pickIcon(icon: IconPackIcon, onPicked: () -> Unit) {
        if (contentOrNull() == null) return
        if (mode !is IconManagementMode.PickForServer) return
        scope.launch {
            val operationId = beginOperation(IconManagementOperation.Picking)
            when (val result = iconPackRepository.setServerIcon(mode.serverId, icon)) {
                is DomainResult.Success -> {
                    finishOperationIfActive(operationId)
                    onPicked()
                }
                is DomainResult.Failure -> showError(result.error, operationId = operationId)
            }
        }
    }

    private suspend fun load(message: String? = null, selectedPackId: String? = null) {
        activeOperationId = null
        val version = ++nextListVersion
        _state.value = IconManagementUiState.Loading
        when (val result = iconPackRepository.iconPacks()) {
            is DomainResult.Success -> {
                if (version < appliedListVersion) return
                appliedListVersion = version
                val selected = selectedPackId?.takeIf { id ->
                    result.value.any { it.id.value == id }
                } ?: result.value.firstOrNull()?.id?.value
                _state.value = IconManagementUiState.Content(
                    packs = result.value,
                    selectedPackId = selected,
                    message = message,
                )
            }
            is DomainResult.Failure -> {
                if (version < appliedListVersion) return
                val displayMessage = result.error.toDisplayMessage(displayLanguage)
                if (version < appliedListVersion) return
                _state.value = IconManagementUiState.Error(displayMessage)
            }
        }
    }

    /**
     * 重新拉取图标包列表并更新内容，但**不**切换到全页 [IconManagementUiState.Loading]。
     * 用于导入/更新全部/删除后刷新：保持页面内容与标签条可见，加载态由内容区局部指示器承担。
     * @param selectedPackId 传入具体 id 则选中它（如导入新包）；传 null 则沿用当前选中项，
     *   若当前选中项已不存在（如删除）则回退到第一项。
     */
    private suspend fun refreshPacks(
        operationId: Long? = null,
        message: String? = null,
        selectedPackId: String? = null,
    ) {
        var version = ++nextListVersion
        var result = iconPackRepository.iconPacks()
        while (result is DomainResult.Success && version >= appliedListVersion && version < latestPackMutationVersion) {
            version = ++nextListVersion
            result = iconPackRepository.iconPacks()
        }
        when (val finalResult = result) {
            is DomainResult.Success -> {
                val latest = contentOrNull()
                val finishOperation = finishOperationIfActive(operationId)
                if (version < appliedListVersion) {
                    if (finishOperation && latest != null) {
                        _state.value = latest.copy(
                            operation = IconManagementOperation.Idle,
                            updatingPackId = null,
                        )
                    }
                    return
                }
                appliedListVersion = version
                val preferredId = if (finishOperation) {
                    selectedPackId ?: latest?.selectedPackId
                } else {
                    latest?.selectedPackId ?: selectedPackId
                }
                val selected = preferredId?.takeIf { id -> finalResult.value.any { it.id.value == id } }
                    ?: finalResult.value.firstOrNull()?.id?.value
                _state.value = (latest ?: IconManagementUiState.Content(packs = emptyList())).copy(
                    packs = finalResult.value,
                    selectedPackId = selected,
                    operation = if (finishOperation) {
                        IconManagementOperation.Idle
                    } else {
                        latest?.operation ?: IconManagementOperation.Idle
                    },
                    updatingPackId = if (finishOperation) null else latest?.updatingPackId,
                    message = message ?: latest?.message,
                )
            }
            is DomainResult.Failure -> showError(finalResult.error, operationId = operationId)
        }
    }

    private fun beginOperation(
        operation: IconManagementOperation,
        updatingPackId: String? = null,
    ): Long {
        val operationId = ++nextOperationId
        activeOperationId = operationId
        val current = contentOrNull()
        _state.value = current?.copy(
            operation = operation,
            updatingPackId = updatingPackId,
        ) ?: IconManagementUiState.Content(
            packs = emptyList(),
            operation = operation,
            updatingPackId = updatingPackId,
        )
        return operationId
    }

    private fun finishOperationIfActive(operationId: Long?): Boolean {
        if (operationId == null || activeOperationId != operationId) return false
        activeOperationId = null
        return true
    }

    private fun contentOrNull(): IconManagementUiState.Content? = _state.value as? IconManagementUiState.Content

    private fun replacePack(pack: IconPack, cachedIconNames: List<String>) {
        cachedIconNames.forEach { iconName -> cachingIconKeys -= cacheKey(pack.id, iconName) }
        val current = contentOrNull() ?: return
        latestPackMutationVersion = ++nextListVersion
        _state.value = current.copy(
            packs = current.packs.map { existing -> if (existing.id == pack.id) pack else existing },
        )
    }

    private fun cacheKey(packId: IconPackId, iconName: String): String = "${packId.value}:$iconName"

    private suspend fun showError(error: DomainError, operationId: Long? = null) {
        val displayMessage = error.toDisplayMessage(displayLanguage)
        val latest = contentOrNull()
        val finishOperation = finishOperationIfActive(operationId)
        _state.value = latest?.copy(
            operation = if (finishOperation) IconManagementOperation.Idle else latest.operation,
            updatingPackId = if (finishOperation) null else latest.updatingPackId,
            message = displayMessage,
        ) ?: IconManagementUiState.Error(displayMessage)
    }
}

internal suspend fun DomainError.toDisplayMessage(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val occupiedCount = when (val errorCode = code) {
        is DomainErrorCode.IconPackOccupiedByServers -> errorCode.serverCount
        else -> (this as? DomainError.Validation)
            ?.let { it.detail as? DomainError.ValidationDetail.IconPackOccupiedByServers }
            ?.serverCount
    }
    if (occupiedCount != null) {
        return getAppPluralString(
            resource = Res.plurals.icon_pack_occupied_by_servers,
            quantity = occupiedCount,
            occupiedCount,
            language = language,
        )
    }
    return presentDomainError(this, language)
}

private fun iconManagementStateStrings(): IconManagementStateStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> IconManagementStateStrings(
            imported = { packName -> "已导入图标包：$packName" },
            updated = { packName -> "已更新图标包：$packName" },
            updatedAll = "已更新全部图标包",
            deleted = "已删除图标包",
        )
        else -> IconManagementStateStrings(
            imported = { packName -> "Imported icon pack: $packName" },
            updated = { packName -> "Updated icon pack: $packName" },
            updatedAll = "Updated all icon packs",
            deleted = "Deleted icon pack",
        )
    }

private data class IconManagementStateStrings(
    val imported: (String) -> String,
    val updated: (String) -> String,
    val updatedAll: String,
    val deleted: String,
)





