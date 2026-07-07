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

class IconManagementStateHolder(
    private val iconPackRepository: IconPackRepository,
    private val mode: IconManagementMode,
    private val scope: CoroutineScope,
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
                is DomainResult.Success -> load(
                    message = iconManagementStateStrings().imported(result.value.name),
                    selectedPackId = result.value.id.value,
                )
                is DomainResult.Failure -> showError(previous, result.error)
            }
        }
    }

    fun updateSelectedPack() {
        val current = contentOrNull() ?: return
        val packId = current.selectedPackId ?: return
        scope.launch {
            setOperation(IconManagementOperation.Updating, current)
            when (val result = iconPackRepository.update(IconPackId(packId))) {
                is DomainResult.Success -> load(message = iconManagementStateStrings().updated(result.value.name))
                is DomainResult.Failure -> showError(current, result.error)
            }
        }
    }

    fun updateAll() {
        scope.launch {
            val previous = contentOrNull()
            setOperation(IconManagementOperation.UpdatingAll, previous)
            when (val result = iconPackRepository.updateAll()) {
                is DomainResult.Success -> load(message = iconManagementStateStrings().updatedAll)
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
                is DomainResult.Success -> load(message = iconManagementStateStrings().deleted)
                is DomainResult.Failure -> showError(current, result.error)
            }
        }
    }

    fun cacheVisibleIcons(pack: IconPack, iconNames: List<String>) {
        val currentPack = contentOrNull()?.packs?.find { it.id == pack.id } ?: pack
        val uncachedIconNames = iconNames.distinct().filter { iconName ->
            val key = cacheKey(currentPack.id, iconName)
            currentPack.icons.any { it.name == iconName && it.localFilePath.isBlank() } && key !in cachingIconKeys
        }
        if (uncachedIconNames.isEmpty()) return
        uncachedIconNames.forEach { iconName -> cachingIconKeys += cacheKey(currentPack.id, iconName) }
        scope.launch {
            when (val result = iconPackRepository.cacheIcons(currentPack.id, uncachedIconNames)) {
                is DomainResult.Success -> replacePack(result.value, uncachedIconNames)
                is DomainResult.Failure -> {
                    uncachedIconNames.forEach { iconName -> cachingIconKeys -= cacheKey(pack.id, iconName) }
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
                is DomainResult.Success -> onPicked()
                is DomainResult.Failure -> showError(current, result.error)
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
            is DomainResult.Failure -> _state.value = IconManagementUiState.Error(result.error.toDisplayMessage())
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

    private fun showError(previous: IconManagementUiState.Content?, error: DomainError) {
        _state.value = previous?.copy(operation = IconManagementOperation.Idle, message = error.toDisplayMessage())
            ?: IconManagementUiState.Error(error.toDisplayMessage())
    }
}

private fun DomainError.toDisplayMessage(): String = when (this) {
    is DomainError.ExternalFailure -> cause?.takeIf { it.isNotBlank() }?.let { "$message $it" } ?: message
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





