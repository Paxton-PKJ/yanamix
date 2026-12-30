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
import me.paxton.yanamix.ui.foundation.i18n.getAppPluralString
import yanamix.shared.ui.foundation.generated.resources.Res
import yanamix.shared.ui.foundation.generated.resources.icon_pack_occupied_by_servers

class IconManagementStateHolder(
    private val iconPackRepository: IconPackRepository,
    private val mode: IconManagementMode,
    private val scope: CoroutineScope,
    private val displayLanguage: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
) {
    private val cachingIconKeys = mutableSetOf<String>()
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
            val previous = contentOrNull()
            setOperation(IconManagementOperation.Importing, previous)
            when (val result = iconPackRepository.importOrUpdate(sourceUrl)) {
                is DomainResult.Success -> refreshPacks(
                    message = iconManagementStateStrings().imported(result.value.name),
                    selectedPackId = result.value.id.value,
                )
                is DomainResult.Failure -> showError(previous, result.error)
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
            _state.value = current.copy(operation = IconManagementOperation.Updating, updatingPackId = packId)
            when (val result = iconPackRepository.update(IconPackId(packId))) {
                is DomainResult.Success -> {
                    val latest = contentOrNull() ?: return@launch
                    _state.value = latest.copy(
                        // 原地替换被更新的包，保留标签顺序与当前选中项。
                        packs = latest.packs.map { if (it.id == result.value.id) result.value else it },
                        operation = IconManagementOperation.Idle,
                        updatingPackId = null,
                        message = iconManagementStateStrings().updated(result.value.name),
                    )
                }
                is DomainResult.Failure -> showError(contentOrNull() ?: current, result.error)
            }
        }
    }

    fun reorderPacks(orderedIds: List<IconPackId>) {
        val current = contentOrNull() ?: return
        scope.launch {
            when (val result = iconPackRepository.reorder(orderedIds)) {
                // 直接用返回列表更新 state（保持选中项），不重新 load，避免标签条闪烁。
                is DomainResult.Success -> _state.value = current.copy(packs = result.value)
                is DomainResult.Failure -> showError(current, result.error)
            }
        }
    }

    fun updateAll() {
        scope.launch {
            val previous = contentOrNull()
            setOperation(IconManagementOperation.UpdatingAll, previous)
            when (val result = iconPackRepository.updateAll()) {
                // 保留当前选中项（selectedPackId = null 表示沿用旧选中）。
                is DomainResult.Success -> refreshPacks(message = iconManagementStateStrings().updatedAll)
                is DomainResult.Failure -> showError(previous, result.error)
            }
        }
    }

    fun deleteSelectedPack(confirmClearServerIcons: Boolean = true) {
        val current = contentOrNull() ?: return
        val packId = current.selectedPackId ?: return
        scope.launch {
            setOperation(IconManagementOperation.Deleting, current)
            when (val result = iconPackRepository.delete(IconPackId(packId), confirmClearServerIcons)) {
                is DomainResult.Success -> refreshPacks(message = iconManagementStateStrings().deleted)
                is DomainResult.Failure -> showError(current, result.error)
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
                    showError(contentOrNull(), result.error)
                }
            }
        }
    }

    fun pickIcon(icon: IconPackIcon, onPicked: () -> Unit) {
        val current = _state.value
        if (current !is IconManagementUiState.Content) return
        if (mode !is IconManagementMode.PickForServer) return
        scope.launch {
            setOperation(IconManagementOperation.Picking, current)
            when (val result = iconPackRepository.setServerIcon(mode.serverId, icon)) {
                is DomainResult.Success -> {
                    onPicked()
                }
                is DomainResult.Failure -> {
                    showError(current, result.error)
                }
            }
        }
    }

    private suspend fun load(message: String? = null, selectedPackId: String? = null) {
        _state.value = IconManagementUiState.Loading
        when (val result = iconPackRepository.iconPacks()) {
            is DomainResult.Success -> {
                val selected = selectedPackId?.takeIf { id ->
                    result.value.any { it.id.value == id }
                } ?: result.value.firstOrNull()?.id?.value
                _state.value = IconManagementUiState.Content(
                    packs = result.value,
                    selectedPackId = selected,
                    message = message,
                )
            }
            is DomainResult.Failure -> _state.value = IconManagementUiState.Error(result.error.toDisplayMessage(displayLanguage))
        }
    }

    /**
     * 重新拉取图标包列表并更新内容，但**不**切换到全页 [IconManagementUiState.Loading]。
     * 用于导入/更新全部/删除后刷新：保持页面内容与标签条可见，加载态由内容区局部指示器承担。
     * @param selectedPackId 传入具体 id 则选中它（如导入新包）；传 null 则沿用当前选中项，
     *   若当前选中项已不存在（如删除）则回退到第一项。
     */
    private suspend fun refreshPacks(message: String? = null, selectedPackId: String? = null) {
        val current = contentOrNull()
        when (val result = iconPackRepository.iconPacks()) {
            is DomainResult.Success -> {
                val preferredId = selectedPackId ?: current?.selectedPackId
                val selected = preferredId?.takeIf { id -> result.value.any { it.id.value == id } }
                    ?: result.value.firstOrNull()?.id?.value
                _state.value = (current ?: IconManagementUiState.Content(packs = emptyList())).copy(
                    packs = result.value,
                    selectedPackId = selected,
                    operation = IconManagementOperation.Idle,
                    updatingPackId = null,
                    message = message,
                )
            }
            is DomainResult.Failure -> showError(current, result.error)
        }
    }

    private fun setOperation(operation: IconManagementOperation, previous: IconManagementUiState.Content?) {
        _state.value = previous?.copy(operation = operation) ?: IconManagementUiState.Content(
            packs = emptyList(),
            operation = operation,
        )
    }

    private fun contentOrNull(): IconManagementUiState.Content? = _state.value as? IconManagementUiState.Content

    private fun replacePack(pack: IconPack, cachedIconNames: List<String>) {
        cachedIconNames.forEach { iconName -> cachingIconKeys -= cacheKey(pack.id, iconName) }
        val current = contentOrNull() ?: return
        _state.value = current.copy(
            packs = current.packs.map { existing -> if (existing.id == pack.id) pack else existing },
            operation = IconManagementOperation.Idle,
        )
    }

    private fun cacheKey(packId: IconPackId, iconName: String): String = "${packId.value}:$iconName"

    private suspend fun showError(previous: IconManagementUiState.Content?, error: DomainError) {
        val displayMessage = error.toDisplayMessage(displayLanguage)
        _state.value = previous?.copy(
            operation = IconManagementOperation.Idle,
            updatingPackId = null,
            message = displayMessage,
        ) ?: IconManagementUiState.Error(displayMessage)
    }
}

internal suspend fun DomainError.toDisplayMessage(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = when (this) {
    is DomainError.ExternalFailure -> cause?.takeIf { it.isNotBlank() }?.let { "$message $it" } ?: message
    is DomainError.Validation -> when (val structured = detail) {
        is DomainError.ValidationDetail.IconPackOccupiedByServers -> getAppPluralString(
            resource = Res.plurals.icon_pack_occupied_by_servers,
            quantity = structured.serverCount,
            structured.serverCount,
            language = language,
        )
        null -> message
    }
    else -> message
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





