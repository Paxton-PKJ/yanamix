package me.paxton.yanamix.feature.persondetails

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.repository.MediaRepository

class PersonDetailsStateHolder(
    private val mediaRepo: MediaRepository,
    private val ref: PersonRef,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<PersonDetailsUiState>(PersonDetailsUiState.Loading)
    val state: StateFlow<PersonDetailsUiState> = _state.asStateFlow()

    init {
        scope.launch { load() }
    }

    fun retry() {
        scope.launch { load() }
    }

    // 人物详情与参演作品视为同一页面加载事务：单一整页 loading；任一失败进入错误态，
    // 重试时重新拉取人物详情与参演作品（personDetails 内部为同一调用）。
    private suspend fun load() {
        _state.value = PersonDetailsUiState.Loading
        _state.value = when (val result = mediaRepo.personDetails(ref)) {
            is DomainResult.Success -> PersonDetailsUiState.Content(result.value)
            is DomainResult.Failure -> PersonDetailsUiState.Error(result.error.message)
        }
    }
}
